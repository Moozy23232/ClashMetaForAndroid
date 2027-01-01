package config

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync/atomic"
	"testing"

	C "github.com/metacubex/mihomo/constant"
)

func TestFetchAndValidHTTPStatus(t *testing.T) {
	home := t.TempDir()
	defer C.SetHomeDir(C.Path.HomeDir())
	C.SetHomeDir(home)
	const old = "proxies:\n  - {name: previous, type: direct}\n"
	const next = "proxies:\n  - {name: current, type: direct}\nrules:\n  - MATCH,DIRECT\n"

	for _, tc := range []struct {
		status            int
		redirect, success bool
	}{
		{200, false, true}, {203, false, true}, {200, true, true},
		{204, false, false}, {205, false, false}, {206, false, false},
		{302, false, false}, {304, false, false}, {401, false, false},
		{429, false, false}, {500, false, false}, {503, true, false},
	} {
		t.Run(fmt.Sprintf("%d/redirect=%t", tc.status, tc.redirect), func(t *testing.T) {
			var requests atomic.Int32
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				requests.Add(1)
				if tc.redirect && r.URL.Path == "/start" {
					http.Redirect(w, r, "/final", http.StatusFound)
					return
				}
				w.Header().Set("subscription-userinfo", "upload=2; download=4; total=8")
				w.Header().Set("profile-update-interval", "1")
				w.WriteHeader(tc.status)
				// Even a parseable body is not a complete successful download.
				_, _ = io.WriteString(w, next)
			}))
			defer srv.Close()

			path := filepath.Join(home, "config.yaml")
			if err := os.WriteFile(path, []byte(old), 0600); err != nil {
				t.Fatal(err)
			}
			var reported, verified int
			err := FetchAndValid(home, srv.URL+"/start?fixture=private", true, func(s string) {
				if strings.Contains(s, `"action":"SubscriptionInfo"`) {
					reported++
				}
				if strings.Contains(s, `"action":"Verifying"`) {
					verified++
				}
			})
			count := int32(1)
			if tc.redirect {
				count++
			}
			if requests.Load() != count {
				t.Fatalf("got %d HTTP requests, want %d", requests.Load(), count)
			}
			data, readErr := os.ReadFile(path)
			if readErr != nil {
				t.Fatal(readErr)
			}
			if tc.success {
				if err != nil || string(data) != next || reported != 1 || verified != 1 {
					t.Fatalf("complete download not applied: err=%v, metadata=%d verify=%d", err, reported, verified)
				}
			} else {
				if err == nil || err.Error() != fmt.Sprintf("download failed: HTTP %d", tc.status) {
					t.Fatalf("expected a status-only error, got %v", err)
				}
				if string(data) != old || reported != 0 || verified != 0 {
					t.Fatalf("failed response reached staging, metadata=%d verify=%d", reported, verified)
				}
			}
		})
	}
}

// The JNI bridge relies on successful validation collecting temporary
// providers before returning. It only forces another GC on error.
func TestSuccessfulValidationCollectsBeforeReturning(t *testing.T) {
	home := t.TempDir()
	defer C.SetHomeDir(C.Path.HomeDir())
	C.SetHomeDir(home)
	const content = "proxies:\n  - {name: current, type: direct}\nrules:\n  - MATCH,DIRECT\n"
	if err := os.WriteFile(filepath.Join(home, "config.yaml"), []byte(content), 0600); err != nil {
		t.Fatal(err)
	}
	var before, after runtime.MemStats
	runtime.ReadMemStats(&before)
	if err := FetchAndValid(home, "", false, func(string) {}); err != nil {
		t.Fatal(err)
	}
	runtime.ReadMemStats(&after)
	if before.NumForcedGC == after.NumForcedGC {
		t.Fatal("no explicit collection during successful validation")
	}
}
