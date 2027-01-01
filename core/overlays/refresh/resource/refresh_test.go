package resource

import (
	"context"
	"errors"
	"io/fs"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"testing/fstest"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/common/utils"
)

// Exercise the actual Initial -> pullLoop -> Update path without sockets or
// real-time sleeps. Read, Write and parser failures are deliberately distinct.
type refreshVehicle struct {
	*HTTPVehicle
	mode  string
	reads atomic.Int32
	wait  time.Duration
}

var refreshFailure = errors.New("synthetic failure")

func (v *refreshVehicle) Read(ctx context.Context, old utils.HashType) ([]byte, utils.HashType, error) {
	if err := ctx.Err(); err != nil {
		return nil, old, err
	}
	attempt := v.reads.Add(1)
	if v.mode == "backoff" && attempt <= 2 {
		return nil, old, refreshFailure
	}
	data := []byte("new")
	if attempt == 1 {
		if v.wait > 0 {
			select {
			case <-time.After(v.wait):
			case <-ctx.Done():
				return nil, old, ctx.Err()
			}
		}
		switch v.mode {
		case "same":
			data = []byte("cached")
		case "304":
			return nil, old, nil
		case "read":
			return nil, old, refreshFailure
		case "parse":
			data = []byte("invalid")
		}
	}
	return data, utils.MakeHash(data), nil
}

func (v *refreshVehicle) Write(buf []byte) error {
	if v.mode == "write" && v.reads.Load() == 1 {
		return refreshFailure
	}
	return v.HTTPVehicle.Write(buf)
}

func TestProviderRefresh(t *testing.T) {
	const interval = time.Hour
	timer := time.NewTimer(interval)
	timer.Stop()
	if cap(timer.C) != 0 {
		t.Skip("synctest requires GODEBUG=asynctimerchan=0")
	}
	for _, mode := range []string{
		"new", "same", "304", "slow", "bundle", "fresh", "future", "cold",
		"read", "parse", "write", "disabled", "backoff", "manual", "cancel",
	} {
		t.Run(mode, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "fixture")
			synctest.Test(t, func(t *testing.T) {
				now := time.Now()
				stamp := now.Add(-2 * interval)
				delay := interval
				first := 1
				var bundle BundleFile
				v := &refreshVehicle{HTTPVehicle: NewHTTPVehicle("http://fixture.invalid", path, "", nil, time.Minute, 0), mode: mode}
				switch mode {
				case "fresh":
					stamp = now.Add(-time.Minute)
					delay = interval - time.Minute
					first = 0
				case "future":
					stamp = now.Add(time.Minute)
					first = 0
				case "disabled":
					first = 0
				case "read", "parse", "write":
					first = 2 // preserve immediate recovery
				case "slow", "cancel":
					v.wait = time.Minute * 2
				case "bundle":
					bundle = func() (fs.File, error) {
						return fstest.MapFS{"asset": &fstest.MapFile{Data: []byte("cached"), ModTime: stamp}}.Open("asset")
					}
				}
				if mode != "cold" && mode != "bundle" {
					if err := v.Write([]byte("cached")); err != nil {
						t.Fatal(err)
					}
					if err := os.Chtimes(path, stamp, stamp); err != nil {
						t.Fatal(err)
					}
				}
				period := interval
				if mode == "disabled" {
					period = 0
				}
				var current atomic.Value
				f := NewFetcher("synthetic", period, v, bundle, func(b []byte) (string, error) {
					if string(b) == "invalid" {
						return "", refreshFailure
					}
					return string(b), nil
				}, func(content string) { current.Store(content) })
				if _, err := f.Initial(); err != nil {
					t.Fatal(err)
				}
				defer f.Close()
				check := func(want int) {
					t.Helper()
					synctest.Wait()
					if got := int(v.reads.Load()); got != want {
						t.Fatalf("after %s: reads %d, want %d", time.Since(now), got, want)
					}
				}
				synctest.Wait()
				switch mode {
				case "backoff":
					// A failed initial refresh and prompt retry retain the
					// normal 10 s * 2^2 delay before the third read.
					check(2)
					time.Sleep(40*time.Second - time.Nanosecond)
					check(2)
					time.Sleep(time.Nanosecond)
					first = 3
				case "cancel":
					check(1)
					if err := f.Close(); err != nil {
						t.Fatal(err)
					}
					time.Sleep(24 * time.Hour)
					check(1)
					return
				case "manual":
					check(1)
					if _, _, err := f.Update(); err != nil {
						t.Fatal(err)
					}
					first = 2
				default:
					time.Sleep(v.wait)
				}
				check(first)
				want := "new"
				if first == 0 || mode == "304" || mode == "same" {
					want = "cached"
				}
				if got := current.Load(); got != want {
					t.Fatalf("got %q, want %q", got, want)
				}
				if period == 0 {
					time.Sleep(24 * time.Hour)
					check(0)
					return
				}
				time.Sleep(delay - time.Nanosecond)
				check(first)
				time.Sleep(time.Nanosecond)
				check(first + 1)
				time.Sleep(interval)
				check(first + 2)
				if err := f.Close(); err != nil {
					t.Fatal(err)
				}
				time.Sleep(24 * time.Hour)
				check(first + 2)
			})
		})
	}
}

// Exercise real HTTPVehicle and timer channels, including the legacy timer
// mode where Go's virtual clock is unavailable. No public server is used.
func TestOverdueHTTP(t *testing.T) {
	var requests atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		w.Header().Set("Connection", "close")
		_, _ = w.Write([]byte("new"))
	}))
	defer srv.Close()
	path := filepath.Join(t.TempDir(), "local")
	vehicle := NewHTTPVehicle(srv.URL, path, "", nil, 3*time.Second, 0)
	if err := vehicle.Write([]byte("old")); err != nil {
		t.Fatal(err)
	}
	old := time.Now().Add(-2 * time.Hour)
	if err := os.Chtimes(path, old, old); err != nil {
		t.Fatal(err)
	}
	ready := make(chan struct{}, 1)
	f := NewFetcher("local", time.Hour, vehicle, nil, func(b []byte) (string, error) { return string(b), nil }, func(v string) {
		if v == "new" {
			ready <- struct{}{}
		}
	})
	defer f.Close()
	if _, err := f.Initial(); err != nil {
		t.Fatal(err)
	}
	select {
	case <-ready:
	case <-time.After(5 * time.Second):
		t.Fatal("no initial refresh")
	}
	// Before the fix a second GET was triggered by an already-due timer.
	time.Sleep(200 * time.Millisecond)
	if n := requests.Load(); n != 1 {
		t.Fatalf("got %d GETs after successful refresh", n)
	}
}

type countedFile struct {
	*FileVehicle
	reads atomic.Int32
}

func (f *countedFile) Read(ctx context.Context, old utils.HashType) ([]byte, utils.HashType, error) {
	f.reads.Add(1)
	return f.FileVehicle.Read(ctx, old)
}

func TestDelayedFileChangeAfterClose(t *testing.T) {
	path := filepath.Join(t.TempDir(), "local")
	build := func() (*Fetcher[string], *countedFile, *atomic.Int32) {
		v := &countedFile{FileVehicle: NewFileVehicle(path)}
		var published atomic.Int32
		f := NewFetcher("local", 0, v, nil, func(b []byte) (string, error) {
			return string(b), nil
		}, func(string) { published.Add(1) })
		return f, v, &published
	}

	// Invoke exactly the callback registered with fswatch. Deliver it by
	// hand to place Close deterministically inside the debounce window.
	old, previous, sent := build()
	if err := previous.Write([]byte("first")); err != nil {
		t.Fatal(err)
	}
	old.updateCallback(path)
	if err := previous.Write([]byte("second")); err != nil {
		t.Fatal(err)
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	current, active, got := build()
	defer current.Close()
	old.updateCallback(path)
	current.updateCallback(path)
	current.updateCallback(path) // Same contents still suppress publication.

	if previous.reads.Load() != 1 || sent.Load() != 1 {
		t.Fatalf("retired provider read %d, published %d", previous.reads.Load(), sent.Load())
	}
	if active.reads.Load() != 2 || got.Load() != 1 {
		t.Fatalf("current provider read %d, published %d", active.reads.Load(), got.Load())
	}
}
