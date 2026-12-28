package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
	"unsafe"

	"github.com/Andrew05213/applemusic_downloader/utils/runv2"
	"github.com/Andrew05213/applemusic_downloader/utils/structs"
)

const (
	maxDecryptBlock = 1 << 20
	maxPlaylistSize = 32 << 10
	capHeader       = "X-AMDL-Capability"
	streamHeader    = "X-AMDL-Stream"
)

var (
	downloadGate sync.Mutex
	cancelMu     sync.Mutex
	activeCancel context.CancelFunc
	loopbackHTTP = &http.Client{
		Timeout: 2 * time.Minute,
		Transport: &http.Transport{
			Proxy:               nil,
			MaxIdleConns:        4,
			IdleConnTimeout:     30 * time.Second,
			TLSHandshakeTimeout: 10 * time.Second,
		},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
)

func main() {}

func validAdamID(value string) bool {
	if len(value) == 0 || len(value) > 20 || value[0] == '0' {
		return false
	}
	for _, c := range value {
		if c < '0' || c > '9' {
			return false
		}
	}
	return true
}

func validCapability(value string) bool {
	if len(value) < 32 || len(value) > 128 {
		return false
	}
	for _, c := range value {
		if !((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) {
			return false
		}
	}
	return true
}

func validLoopback(base string) bool {
	u, err := url.Parse(base)
	if err != nil || u.Scheme != "http" || u.Hostname() != "127.0.0.1" || u.User != nil ||
		u.Path != "" || u.RawQuery != "" || u.Fragment != "" {
		return false
	}
	port, err := strconv.Atoi(u.Port())
	return err == nil && port >= 1 && port <= 65535
}

func validReferenceURL(raw string) bool {
	if len(raw) == 0 || len(raw) > 16384 {
		return false
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "https" || u.User != nil || u.Port() != "" || u.Fragment != "" {
		return false
	}
	h := strings.ToLower(u.Hostname())
	return strings.HasSuffix(h, ".apple.com") || strings.HasSuffix(h, ".itunes.apple.com") ||
		strings.HasSuffix(h, ".mzstatic.com")
}

func publicError(err error) string {
	if err == nil {
		return ""
	}
	clean := strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f {
			return ' '
		}
		return r
	}, err.Error())
	if len(clean) > 240 {
		clean = clean[:240]
	}
	return clean
}

func cError(message string) *C.char { return C.CString(message) }

func fetchPlaylist(ctx context.Context, base, capability, adamID string) (string, error) {
	u := base + "/m3u8?adamId=" + url.QueryEscape(adamID)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return "", errors.New("manifest_request_invalid")
	}
	req.Header.Set(capHeader, capability)
	req.Header.Set("Accept", "application/json")
	response, err := loopbackHTTP.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		return "", errors.New("manifest_transport_failed")
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return "", fmt.Errorf("manifest_http_%d", response.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(response.Body, maxPlaylistSize+1))
	if err != nil || len(raw) > maxPlaylistSize {
		return "", errors.New("manifest_response_invalid")
	}
	var body struct {
		Code *int `json:"code"`
		Data struct {
			M3U8 string `json:"m3u8"`
		} `json:"data"`
	}
	if json.Unmarshal(raw, &body) != nil || body.Code == nil || *body.Code != 0 ||
		!validReferenceURL(body.Data.M3U8) {
		return "", errors.New("manifest_rejected_or_invalid")
	}
	return body.Data.M3U8, nil
}

func decryptOnce(ctx context.Context, base, capability, stream, adamID, keyURI string, block []byte) ([]byte, error) {
	query := "adamId=" + url.QueryEscape(adamID) + "&uri=" + url.QueryEscape(keyURI)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, base+"/native/decrypt?"+query, bytes.NewReader(block))
	if err != nil {
		return nil, errors.New("decrypt_request_invalid")
	}
	req.ContentLength = int64(len(block))
	req.Header.Set(capHeader, capability)
	req.Header.Set(streamHeader, stream)
	req.Header.Set("Content-Type", "application/octet-stream")
	req.Header.Set("Cache-Control", "no-store")
	response, err := loopbackHTTP.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, errors.New("decrypt_transport_failed")
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("decrypt_http_%d", response.StatusCode)
	}
	out, err := io.ReadAll(io.LimitReader(response.Body, int64(len(block))+1))
	if err != nil || len(out) != len(block) {
		return nil, errors.New("decrypt_response_invalid")
	}
	return out, nil
}

func closeStream(base, capability, stream string) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodDelete, base+"/native/decrypt", nil)
	if err != nil {
		return
	}
	req.Header.Set(capHeader, capability)
	req.Header.Set(streamHeader, stream)
	response, err := loopbackHTTP.Do(req)
	if err == nil {
		io.Copy(io.Discard, io.LimitReader(response.Body, 4096))
		response.Body.Close()
	}
}

// wrapperDecryptorConn adapts runv2's framed decryptor protocol to the
// capability-protected Wrapper Lite loopback endpoints.
func wrapperDecryptorConn(ctx context.Context, base, capability string) (net.Conn, error) {
	raw := make([]byte, 16)
	if _, err := rand.Read(raw); err != nil {
		return nil, errors.New("decrypt_stream_id_failed")
	}
	stream := hex.EncodeToString(raw)
	client, server := net.Pipe()
	go func() {
		defer server.Close()
		defer closeStream(base, capability, stream)
		reader := bufio.NewReader(server)
		readString := func() (string, error) {
			size, err := reader.ReadByte()
			if err != nil {
				return "", err
			}
			if size == 0 {
				return "", io.EOF
			}
			buf := make([]byte, int(size))
			_, err = io.ReadFull(reader, buf)
			return string(buf), err
		}
		for {
			adam, err := readString()
			if err != nil {
				return
			}
			uri, err := readString()
			if err != nil {
				return
			}
			if !(adam == "0" || validAdamID(adam)) || !strings.HasPrefix(uri, "skd://itunes.apple.com/") || len(uri) > 2048 {
				return
			}
			for {
				var size uint32
				if binary.Read(reader, binary.LittleEndian, &size) != nil {
					return
				}
				if size == 0 {
					break
				}
				if size > maxDecryptBlock || size%16 != 0 {
					return
				}
				block := make([]byte, int(size))
				if _, err := io.ReadFull(reader, block); err != nil {
					return
				}
				out, err := decryptOnce(ctx, base, capability, stream, adam, uri, block)
				if err != nil {
					return
				}
				if _, err := server.Write(out); err != nil {
					return
				}
			}
		}
	}()
	return client, nil
}

func download(ctx context.Context, base, capability, adamID, outPath string) error {
	playlist, err := fetchPlaylist(ctx, base, capability, adamID)
	if err != nil {
		return err
	}
	return downloadWithPlaylist(ctx, base, capability, adamID, playlist, outPath)
}

func downloadWithPlaylist(ctx context.Context, base, capability, adamID, playlist, outPath string) error {
	dial := func(dialCtx context.Context) (net.Conn, error) {
		return wrapperDecryptorConn(dialCtx, base, capability)
	}
	return runv2.RunContext(runv2.WithDecryptor(ctx, dial), adamID, playlist, outPath,
		structs.ConfigSet{MaxMemoryLimit: 0})
}

//export amdl_wrapper_download
func amdl_wrapper_download(baseURL, capability, adamID, outPath *C.char) *C.char {
	if baseURL == nil || capability == nil || adamID == nil || outPath == nil {
		return cError("invalid_argument")
	}
	base, cap, id, path := C.GoString(baseURL), C.GoString(capability), C.GoString(adamID), C.GoString(outPath)
	if !validLoopback(base) || !validCapability(cap) || !validAdamID(id) || len(path) == 0 || len(path) > 4096 {
		return cError("invalid_argument")
	}
	if !downloadGate.TryLock() {
		return cError("download_busy")
	}
	defer downloadGate.Unlock()
	ctx, cancel := context.WithCancel(context.Background())
	cancelMu.Lock()
	activeCancel = cancel
	cancelMu.Unlock()
	defer func() {
		cancelMu.Lock()
		activeCancel = nil
		cancelMu.Unlock()
		cancel()
	}()
	if err := download(ctx, base, cap, id, path); err != nil {
		return cError(publicError(err))
	}
	return nil
}

//export amdl_wrapper_cancel
func amdl_wrapper_cancel() {
	cancelMu.Lock()
	cancel := activeCancel
	cancelMu.Unlock()
	if cancel != nil {
		cancel()
	}
}

//export amdl_wrapper_free
func amdl_wrapper_free(value *C.char) {
	if value != nil {
		C.free(unsafe.Pointer(value))
	}
}
