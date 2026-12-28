package main

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/Eyevinn/mp4ff/mp4"
)

type encryptedFixture struct {
	media    []byte
	playlist string
	key      []byte
	iv       []byte
	samples  [][]byte
}

func makeEncryptedFixture(t *testing.T) encryptedFixture {
	t.Helper()
	key := []byte("0123456789abcdef")
	iv := []byte("abcdef0123456789")
	init := mp4.CreateEmptyInit()
	init.AddEmptyTrack(48000, "audio", "eng")
	if err := init.Moov.Trak.SetAACDescriptor(2, 48000); err != nil {
		t.Fatal(err)
	}
	kid, err := mp4.NewUUIDFromHex("11112222333344445555666677778888")
	if err != nil {
		t.Fatal(err)
	}
	protection, err := mp4.InitProtect(init, key, iv, "cbcs", kid, nil)
	if err != nil {
		t.Fatal(err)
	}
	stsd := init.Moov.Trak.Mdia.Minf.Stbl.Stsd
	stsd.AddChild(stsd.Children[0])
	var initBox bytes.Buffer
	if err := init.Encode(&initBox); err != nil {
		t.Fatal(err)
	}
	initLen := initBox.Len()
	var media bytes.Buffer
	media.Write(initBox.Bytes())
	playlist := fmt.Sprintf("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n"+
		"#EXT-X-MAP:URI=\"media.mp4\",BYTERANGE=\"%d@0\"\n", initLen)
	var samples [][]byte
	for i := 0; i < 3; i++ {
		frag, err := mp4.CreateFragment(uint32(i+1), 1)
		if err != nil {
			t.Fatal(err)
		}
		plain := bytes.Repeat([]byte{byte(0x31 + i)}, 64)
		frag.AddFullSample(mp4.FullSample{Sample: mp4.Sample{Dur: 1024, Size: uint32(len(plain))}, Data: append([]byte(nil), plain...)})
		frag.Moof.Traf.Tfdt.SetBaseMediaDecodeTime(uint64(i * 1024))
		frag.Moof.Traf.Tfhd.Flags |= 2
		frag.Moof.Traf.Tfhd.SampleDescriptionIndex = 2
		if err := mp4.EncryptFragment(frag, key, iv, protection); err != nil {
			t.Fatal(err)
		}
		var encoded bytes.Buffer
		if err := frag.Encode(&encoded); err != nil {
			t.Fatal(err)
		}
		offset := media.Len()
		media.Write(encoded.Bytes())
		playlist += fmt.Sprintf("#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.apple.streamingkeydelivery\",URI=\"skd://itunes.apple.com/fixture%d\"\n"+
			"#EXTINF:0.021333333,\n#EXT-X-BYTERANGE:%d@%d\nmedia.mp4\n", i, encoded.Len(), offset)
		samples = append(samples, plain)
	}
	playlist += "#EXT-X-ENDLIST\n"
	return encryptedFixture{media: media.Bytes(), playlist: playlist, key: key, iv: iv, samples: samples}
}

func decryptCBC(t *testing.T, key, iv, data []byte) []byte {
	t.Helper()
	block, err := aes.NewCipher(key)
	if err != nil {
		t.Fatal(err)
	}
	if len(data) == 0 || len(data)%aes.BlockSize != 0 {
		t.Fatalf("invalid CBC block length %d", len(data))
	}
	out := append([]byte(nil), data...)
	cipher.NewCBCDecrypter(block, iv).CryptBlocks(out, out)
	return out
}

func TestDownloadEndToEndThroughSyntheticEncryptedHLS(t *testing.T) {
	fixture := makeEncryptedFixture(t)
	var decryptCalls atomic.Int32
	var closeCalls atomic.Int32
	var keyURIsMu sync.Mutex
	var keyURIs []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/index.m3u8":
			w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
			io.WriteString(w, fixture.playlist)
		case "/media.mp4":
			http.ServeContent(w, r, "media.mp4", time.Time{}, bytes.NewReader(fixture.media))
		case "/native/decrypt":
			if r.Header.Get(capHeader) != testCapability {
				w.WriteHeader(http.StatusNotFound)
				return
			}
			if r.Method == http.MethodDelete {
				closeCalls.Add(1)
				w.WriteHeader(http.StatusOK)
				io.WriteString(w, `{}`)
				return
			}
			if r.Method != http.MethodPost || r.URL.Query().Get("adamId") != "42" {
				w.WriteHeader(http.StatusNotFound)
				return
			}
			uri := r.URL.Query().Get("uri")
			keyURIsMu.Lock()
			keyURIs = append(keyURIs, uri)
			keyURIsMu.Unlock()
			body, err := io.ReadAll(r.Body)
			if err != nil {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			decryptCalls.Add(1)
			w.Header().Set("Content-Type", "application/octet-stream")
			w.Write(decryptCBC(t, fixture.key, fixture.iv, body))
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()

	out := filepath.Join(t.TempDir(), "track.m4a")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := downloadWithPlaylist(ctx, server.URL, testCapability, "42", server.URL+"/index.m3u8", out); err != nil {
		t.Fatal(err)
	}
	got, err := os.ReadFile(out)
	if err != nil || len(got) == 0 {
		t.Fatalf("downloaded file invalid: %v", err)
	}
	if _, err := mp4.DecodeFile(bytes.NewReader(got)); err != nil {
		t.Fatalf("finalized MP4 cannot be decoded: %v", err)
	}
	for i, sample := range fixture.samples {
		if !bytes.Contains(got, sample) {
			t.Fatalf("decrypted sample %d missing from output", i)
		}
	}
	if decryptCalls.Load() < 3 {
		t.Fatalf("decrypt calls = %d, want at least 3", decryptCalls.Load())
	}
	deadline := time.Now().Add(2 * time.Second)
	for closeCalls.Load() == 0 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	if closeCalls.Load() == 0 {
		t.Fatal("native decrypt stream was not closed")
	}
	keyURIsMu.Lock()
	defer keyURIsMu.Unlock()
	if len(keyURIs) == 0 || !strings.HasPrefix(keyURIs[0], "skd://itunes.apple.com/fixture") {
		t.Fatalf("unexpected key URIs: %v", keyURIs)
	}
}

func TestDownloadContextCancellationStopsDecryptor(t *testing.T) {
	fixture := makeEncryptedFixture(t)
	started := make(chan struct{})
	release := make(chan struct{})
	var once sync.Once
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/index.m3u8":
			io.WriteString(w, fixture.playlist)
		case "/media.mp4":
			http.ServeContent(w, r, "media.mp4", time.Time{}, bytes.NewReader(fixture.media))
		case "/native/decrypt":
			if r.Method == http.MethodPost {
				once.Do(func() { close(started) })
				<-release
				return
			}
			w.WriteHeader(http.StatusOK)
			io.WriteString(w, `{}`)
		}
	}))
	defer server.Close()
	defer close(release)

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		done <- downloadWithPlaylist(ctx, server.URL, testCapability, "42", server.URL+"/index.m3u8",
			filepath.Join(t.TempDir(), "cancel.m4a"))
	}()
	select {
	case <-started:
	case <-time.After(3 * time.Second):
		t.Fatal("download never reached decryptor")
	}
	cancel()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("cancelled download reported success")
		}
	case <-time.After(3 * time.Second):
		t.Fatal("cancelled download did not stop")
	}
}

func TestPublicErrorSanitizesControlCharactersAndBoundsLength(t *testing.T) {
	message := publicError(fmt.Errorf("line1\nline2\x00%0100d", 7))
	if strings.ContainsAny(message, "\n\x00") || len(message) > 240 {
		t.Fatalf("unexpected sanitized error: %q", message)
	}
}
