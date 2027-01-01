package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
	"time"
)

func TestDualStackDialContextSingleShotTimer(t *testing.T) {
	ips := []netip.Addr{
		netip.MustParseAddr("192.0.2.1"),
		netip.MustParseAddr("2001:db8::1"),
	}

	// 1. Primary wins immediately.
	c1, c2 := net.Pipe()
	defer c2.Close()
	start := time.Now()
	got, err := dualStackDialContext(context.Background(), func(ctx context.Context, _ string, addrs []netip.Addr, _ string, _ option) (net.Conn, error) {
		if addrs[0].Is4() {
			time.Sleep(150 * time.Millisecond)
			return nil, errors.New("slow secondary")
		}
		return c1, nil
	}, "tcp", ips, "443", option{})
	if err != nil || got != c1 {
		t.Fatalf("expected primary win, got conn=%v err=%v", got, err)
	}
	if time.Since(start) > 100*time.Millisecond {
		t.Fatalf("primary win delayed: %v", time.Since(start))
	}
	_ = got.Close()

	// 2. Primary stalls while secondary connects just after dualStackFallbackTimeout (300ms).
	// Single-shot timer returns immediately when secondary arrives (<450ms), not waiting until 600ms.
	p1, p2 := net.Pipe()
	defer p2.Close()
	var primaryDone atomic.Bool
	start = time.Now()
	got, err = dualStackDialContext(context.Background(), func(ctx context.Context, _ string, addrs []netip.Addr, _ string, _ option) (net.Conn, error) {
		if addrs[0].Is6() {
			time.Sleep(900 * time.Millisecond)
			primaryDone.Store(true)
			return nil, errors.New("primary timeout")
		}
		time.Sleep(dualStackFallbackTimeout + 25*time.Millisecond)
		return p1, nil
	}, "tcp", ips, "443", option{})
	elapsed := time.Since(start)
	if err != nil || got != p1 {
		t.Fatalf("expected fallback win, got conn=%v err=%v", got, err)
	}
	if elapsed >= 2*dualStackFallbackTimeout-50*time.Millisecond {
		t.Fatalf("fallback waited for second ticker period: %v", elapsed)
	}
	if primaryDone.Load() {
		t.Fatal("expected fallback to return before primary finished")
	}
	_ = got.Close()

	// 3. Both fail -> returns joined error.
	_, err = dualStackDialContext(context.Background(), func(context.Context, string, []netip.Addr, string, option) (net.Conn, error) {
		return nil, errors.New("boom")
	}, "tcp", ips, "443", option{})
	if err == nil {
		t.Fatal("expected error when both families fail")
	}
}
