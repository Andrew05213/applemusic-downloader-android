package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

const testCapability = "0123456789abcdef0123456789abcdef"

func TestFetchPlaylistRequiresCapabilityAndApprovedHost(t *testing.T) {
	var gotCapability string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotCapability = r.Header.Get(capHeader)
		if r.URL.Path != "/m3u8" || r.URL.Query().Get("adamId") != "123456" || gotCapability != testCapability {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"code":0,"msg":"SUCCESS","data":{"m3u8":"https://audio-ssl.itunes.apple.com/fixture.m3u8?token=1"}}`)
	}))
	defer server.Close()

	playlist, err := fetchPlaylist(context.Background(), server.URL, testCapability, "123456")
	if err != nil {
		t.Fatal(err)
	}
	if playlist != "https://audio-ssl.itunes.apple.com/fixture.m3u8?token=1" {
		t.Fatalf("unexpected playlist: %q", playlist)
	}
	if _, err := fetchPlaylist(context.Background(), server.URL, strings.Repeat("f", 32), "123456"); err == nil {
		t.Fatal("wrong capability accepted")
	}

	bad := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, `{"code":0,"data":{"m3u8":"https://example.invalid/fixture.m3u8"}}`)
	}))
	defer bad.Close()
	if _, err := fetchPlaylist(context.Background(), bad.URL, testCapability, "123456"); err == nil {
		t.Fatal("unapproved media host accepted")
	}
}

func writeFramedString(t *testing.T, conn io.Writer, value string) {
	t.Helper()
	if len(value) > 255 {
		t.Fatal("fixture string too long")
	}
	if _, err := conn.Write(append([]byte{byte(len(value))}, value...)); err != nil {
		t.Fatal(err)
	}
}

func writeBlock(t *testing.T, conn io.Writer, block []byte) {
	t.Helper()
	var size [4]byte
	binary.LittleEndian.PutUint32(size[:], uint32(len(block)))
	if _, err := conn.Write(size[:]); err != nil {
		t.Fatal(err)
	}
	if _, err := conn.Write(block); err != nil {
		t.Fatal(err)
	}
}

func TestDecryptorBridgeFramesBlocksAndKeySwitch(t *testing.T) {
	var mu sync.Mutex
	var streams []string
	var requests []string
	closed := make(chan string, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get(capHeader) != testCapability || len(r.Header.Get(streamHeader)) != 32 {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		stream := r.Header.Get(streamHeader)
		mu.Lock()
		streams = append(streams, stream)
		mu.Unlock()
		if r.Method == http.MethodDelete {
			closed <- stream
			w.WriteHeader(http.StatusOK)
			io.WriteString(w, `{}`)
			return
		}
		if r.Method != http.MethodPost || r.URL.Path != "/native/decrypt" {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		body, err := io.ReadAll(r.Body)
		if err != nil || len(body) == 0 || len(body)%16 != 0 {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		mu.Lock()
		requests = append(requests, r.URL.Query().Get("adamId")+"|"+r.URL.Query().Get("uri"))
		mu.Unlock()
		// Identity is sufficient to verify framing and response ownership.
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Write(body)
	}))
	defer server.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	conn, err := wrapperDecryptorConn(ctx, server.URL, testCapability)
	if err != nil {
		t.Fatal(err)
	}
	writeFramedString(t, conn, "42")
	writeFramedString(t, conn, "skd://itunes.apple.com/first")
	first := bytes.Repeat([]byte{0x11}, 16)
	if _, err := conn.Write(append([]byte{16, 0, 0, 0}, first...)); err != nil {
		t.Fatal(err)
	}
	gotFirst := make([]byte, 16)
	if _, err := io.ReadFull(conn, gotFirst); err != nil || !bytes.Equal(gotFirst, first) {
		t.Fatalf("first block mismatch: %v %v", gotFirst, err)
	}
	// A zero length ends the current key context; strings start the next one.
	if _, err := conn.Write([]byte{0, 0, 0, 0}); err != nil {
		t.Fatal(err)
	}
	writeFramedString(t, conn, "42")
	writeFramedString(t, conn, "skd://itunes.apple.com/second")
	second := bytes.Repeat([]byte{0x22}, 32)
	if _, err := conn.Write(append([]byte{32, 0, 0, 0}, second...)); err != nil {
		t.Fatal(err)
	}
	gotSecond := make([]byte, 32)
	if _, err := io.ReadFull(conn, gotSecond); err != nil || !bytes.Equal(gotSecond, second) {
		t.Fatalf("second block mismatch: %v %v", gotSecond, err)
	}
	conn.Close()

	select {
	case <-closed:
	case <-time.After(2 * time.Second):
		t.Fatal("decrypt stream was not closed")
	}
	mu.Lock()
	defer mu.Unlock()
	if len(streams) == 0 {
		t.Fatal("missing stream identity")
	}
	for _, stream := range streams {
		if stream != streams[0] {
			t.Fatal("stream identity changed within one connection")
		}
	}
	if strings.Join(requests, ",") != "42|skd://itunes.apple.com/first,42|skd://itunes.apple.com/second" {
		t.Fatalf("unexpected decrypt requests: %v", requests)
	}
}

func TestCapabilityLoopbackAndArgumentValidation(t *testing.T) {
	if validCapability("short") || validCapability(strings.Repeat("A", 32)) || !validCapability(testCapability) {
		t.Fatal("capability validation mismatch")
	}
	if validLoopback("http://localhost:1234") || validLoopback("http://127.0.0.1:1234/path") ||
		!validLoopback("http://127.0.0.1:1234") {
		t.Fatal("loopback validation mismatch")
	}
	if validAdamID("0") || validAdamID("012") || validAdamID("12a") || !validAdamID("123456") {
		t.Fatal("adamId validation mismatch")
	}
}
