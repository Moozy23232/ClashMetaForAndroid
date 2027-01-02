//go:build cmfa

package tunnel_test

import (
	"context"
	"errors"
	"io"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/dns"
	"github.com/metacubex/mihomo/tunnel"
	D "github.com/miekg/dns"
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
		{"ip-with-dns", C.TUN, C.Direct, false, false, true},
		{"hostname", C.TUN, C.Direct, false, false, false},
		{"host-and-ip", C.TUN, C.Direct, false, false, false},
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
			ip, host := dst.Addr(), ""
			var checkDNS func()
			if tc.label == "hostname" || tc.label == "host-and-ip" {
				host = "direct-clock.fixture.invalid"
				if tc.label == "hostname" {
					ip = netip.Addr{}
				}
			}
			if host != "" || tc.label == "ip-with-dns" {
				checkDNS = delayedAAAA(t, host)
			}
			done := make(chan struct{})
			go func() {
				defer close(done)
				tunnel.Tunnel.HandleTCPConn(client, &C.Metadata{
					Type: tc.inbound, NetWork: C.TCP, SpecialProxy: p.Name(),
					Host: host, DstIP: ip, DstPort: dst.Port(),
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
			if checkDNS != nil {
				checkDNS()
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

// A numeric DstIP alone does not imply an IP dial. With Host present,
// Metadata.String prefers the name. Hold the real AAAA reply beyond
// ipv6-timeout, until the successful IPv4 connection has relayed data.
func delayedAAAA(t *testing.T, domain string) func() {
	t.Helper()
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = pc.Close() })
	var a, aaaa atomic.Int32
	started, held, resume := make(chan struct{}), make(chan struct{}), make(chan struct{})
	var once sync.Once
	release := func() { once.Do(func() { close(resume) }) }
	handler := D.HandlerFunc(func(w D.ResponseWriter, req *D.Msg) {
		msg := new(D.Msg).SetReply(req)
		h := D.RR_Header{Name: req.Question[0].Name, Class: D.ClassINET, Rrtype: req.Question[0].Qtype, Ttl: 120}
		switch h.Rrtype {
		case D.TypeA:
			a.Add(1)
			msg.Answer = []D.RR{&D.A{Hdr: h, A: net.IPv4(127, 0, 0, 1)}}
		case D.TypeAAAA:
			if aaaa.Add(1) == 1 {
				close(held)
			}
			<-resume
			msg.Answer = []D.RR{&D.AAAA{Hdr: h, AAAA: net.IPv6loopback}}
		}
		_ = w.WriteMsg(msg)
	})
	srv := &D.Server{PacketConn: pc, Handler: handler, NotifyStartedFunc: func() { close(started) }}
	go func() { _ = srv.ActivateAndServe() }()
	select {
	case <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("local DNS did not start")
	}
	old, disabled := resolver.DirectHostResolver, resolver.DisableIPv6
	r := dns.NewResolver(dns.Config{
		IPv6: true, IPv6Timeout: 10,
		Main: []dns.NameServer{{Net: "udp", Addr: pc.LocalAddr().String()}},
	}).Resolver
	resolver.DirectHostResolver, resolver.DisableIPv6 = r, false
	t.Cleanup(func() {
		release()
		_ = srv.Shutdown()
		resolver.DirectHostResolver, resolver.DisableIPv6 = old, disabled
	})
	return func() {
		if domain == "" {
			if a.Load() != 0 || aaaa.Load() != 0 {
				t.Fatal("IP dial reached upstream DNS")
			}
			return
		}
		select {
		case <-held:
		case <-time.After(time.Second):
			t.Fatal("missing AAAA lookup")
		}
		release()
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		for i := 0; i < 2; i++ {
			v, err := r.LookupIPv6(ctx, domain)
			if err != nil || len(v) != 1 || v[0] != netip.IPv6Loopback() {
				t.Fatalf("late AAAA: %v, %v", v, err)
			}
		}
		if a.Load() != 1 || aaaa.Load() != 1 {
			t.Fatalf("query counts A=%d AAAA=%d", a.Load(), aaaa.Load())
		}
	}
}
