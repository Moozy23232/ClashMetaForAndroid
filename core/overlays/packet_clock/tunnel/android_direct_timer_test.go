//go:build cmfa

package tunnel_test

import (
	"context"
	"errors"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel"
)

// Intercept the setup context while still using the real direct TCP adapter.
type observeDial struct {
	C.Proxy
	dial func(context.Context, *C.Metadata) (C.Conn, error)
	kind C.AdapterType
}

func (p *observeDial) Type() C.AdapterType { return p.kind }
func (p *observeDial) DialContext(ctx context.Context, m *C.Metadata) (C.Conn, error) {
	return p.dial(ctx, m)
}

func installDialProxy(t *testing.T, p *observeDial) {
	t.Helper()
	before := tunnel.Status()
	old, providers := tunnel.UpdateProxies(map[string]C.Proxy{p.Name(): p}, nil)
	tunnel.OnRunning()
	t.Cleanup(func() {
		tunnel.UpdateProxies(old, providers)
		switch before {
		case tunnel.Inner:
			tunnel.OnInnerLoading()
		case tunnel.Suspend:
			tunnel.OnSuspend()
		}
	})
}

func TestAndroidDirectSetupEndsBeforeRelay(t *testing.T) {
	for _, tc := range []struct {
		label             string
		inbound           C.Type
		kind              C.AdapterType
		named, retry, end bool
	}{
		{"builtin", C.TUN, C.Direct, false, false, true},
		{"ipv6", C.TUN, C.Direct, false, false, true},
		{"retry", C.TUN, C.Direct, false, true, true},
		{"named", C.TUN, C.Direct, true, false, false},
		{"other-type", C.TUN, C.Selector, false, false, false},
		{"http", C.HTTPS, C.Direct, false, false, false},
	} {
		t.Run(tc.label, func(t *testing.T) {
			addr := netip.MustParseAddr("127.0.0.1")
			network := "tcp4"
			if tc.label == "ipv6" {
				network, addr = "tcp6", netip.IPv6Loopback()
				previous := resolver.DisableIPv6
				resolver.DisableIPv6 = false
				defer func() { resolver.DisableIPv6 = previous }()
			}
			l, err := net.ListenTCP(network, &net.TCPAddr{IP: addr.AsSlice()})
			if err != nil && addr.Is6() {
				t.Skipf("no loopback IPv6: %v", err)
			}
			if err != nil {
				t.Fatal(err)
			}
			defer l.Close()
			bound := time.Now().Add(3 * time.Second)
			if err = l.SetDeadline(bound); err != nil {
				t.Fatal(err)
			}
			peer, client := net.Pipe()
			defer peer.Close()
			if err = peer.SetDeadline(bound); err != nil {
				t.Fatal(err)
			}
			direct := outbound.NewDirect()
			if tc.named {
				direct = outbound.NewDirectWithOption(outbound.DirectOption{Name: "local-direct"})
			}
			p := &observeDial{Proxy: adapter.NewProxy(direct), kind: tc.kind}
			attempts := make(chan context.Context, 10)
			p.dial = func(ctx context.Context, m *C.Metadata) (C.Conn, error) {
				attempts <- ctx
				if tc.retry && len(attempts) == 1 {
					return nil, errors.New("first dial failed")
				}
				return p.Proxy.DialContext(ctx, m)
			}
			installDialProxy(t, p)
			dst := l.Addr().(*net.TCPAddr).AddrPort()
			done := make(chan struct{})
			go func() {
				defer close(done)
				tunnel.Tunnel.HandleTCPConn(client, &C.Metadata{
					Type: tc.inbound, NetWork: C.TCP, SpecialProxy: p.Name(),
					DstIP: dst.Addr(), DstPort: dst.Port(),
				})
			}()
			// Join before global proxy state is restored, including on failure.
			defer func() {
				peer.Close()
				select {
				case <-done:
				case <-time.After(7 * time.Second):
					t.Fatal("handler did not finish")
				}
			}()
			server, err := l.AcceptTCP()
			if err != nil {
				t.Fatal(err)
			}
			defer server.Close()
			if err = server.SetDeadline(bound); err != nil {
				t.Fatal(err)
			}
			transfer := func(from, to net.Conn, value byte) {
				t.Helper()
				if _, err := from.Write([]byte{value}); err != nil {
					t.Fatal(err)
				}
				var got [1]byte
				if _, err := io.ReadFull(to, got[:]); err != nil || got[0] != value {
					t.Fatalf("transfer: %v %v", got, err)
				}
			}
			transfer(peer, server, 1)
			want := 1
			if tc.retry {
				want++
			}
			if len(attempts) != want {
				t.Fatalf("dial count %d, want %d", len(attempts), want)
			}
			ctx := <-attempts
			if tc.retry && ctx != <-attempts {
				t.Fatal("retry got a different timeout")
			}
			if _, ok := ctx.Deadline(); !ok {
				t.Fatal("dial without deadline")
			}
			var wantErr error
			if tc.end {
				wantErr = context.Canceled
			}
			if ctx.Err() != wantErr {
				t.Fatalf("unexpected context error %v", ctx.Err())
			}
			transfer(server, peer, 2)
			transfer(peer, server, 3)
			peer.Close()
			server.Close()
			select {
			case <-done:
			case <-time.After(4 * time.Second):
				t.Fatal("relay did not close")
			}
			if ctx.Err() != context.Canceled {
				t.Fatalf("after relay: %v", ctx.Err())
			}
		})
	}
}

func TestAndroidPendingDirectStillTimesOut(t *testing.T) {
	p := &observeDial{Proxy: adapter.NewProxy(outbound.NewDirect()), kind: C.Direct}
	installDialProxy(t, p)

	peer, client := net.Pipe()
	defer peer.Close()
	start := time.Now()
	calls := 0
	p.dial = func(ctx context.Context, _ *C.Metadata) (C.Conn, error) {
		calls++
		deadline, ok := ctx.Deadline()
		if !ok || deadline.Before(start.Add(C.DefaultTCPTimeout)) || deadline.After(time.Now().Add(C.DefaultTCPTimeout)) {
			t.Fatal("expected the original TCP timeout")
		}
		<-ctx.Done()
		if ctx.Err() != context.DeadlineExceeded {
			t.Fatalf("pending dial: %v", ctx.Err())
		}
		return nil, ctx.Err()
	}
	tunnel.Tunnel.HandleTCPConn(client, &C.Metadata{
		Type: C.TUN, NetWork: C.TCP, SpecialProxy: p.Name(),
		DstIP: netip.MustParseAddr("127.0.0.1"), DstPort: 443,
	})
	if calls != 1 || time.Since(start) < C.DefaultTCPTimeout {
		t.Fatalf("%d calls over %v", calls, time.Since(start))
	}
}
