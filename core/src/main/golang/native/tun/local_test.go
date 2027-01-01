//go:build go1.25

package tun

import (
	"context"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mipstack"
)

type appSink struct {
	inboundTunnel
	conn     net.Conn
	metadata *C.Metadata
	calls    int
}

func (s *appSink) HandleTCPConn(c net.Conn, m *C.Metadata) {
	s.conn, s.metadata = c, m
	s.calls++
}

func TestForwardingContract(t *testing.T) {
	sink := &appSink{inboundTunnel: tunnel.Tunnel}
	for _, other := range []C.TUNStack{C.TunMixed, C.TunSystem, C.TunGvisor} {
		if localInbound(other, sink) != sink {
			t.Fatal("replaced other stack")
		}
	}
	tun := localInbound(C.TunMips, sink)
	if tun.RuleUpdateCallback() != sink.RuleUpdateCallback() {
		t.Fatal("lost rule updates")
	}
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	for i, meta := range []*C.Metadata{nil, {Type: C.TUN, NetWork: C.TCP}, {Type: C.TUN, NetWork: C.UDP}} {
		tun.HandleTCPConn(a, meta)
		if sink.conn != a || sink.metadata != meta || sink.calls != i+1 {
			t.Fatal("changed forwarding")
		}
	}
}

// Two real TCP stacks joined in memory. No DNS, sockets, or network I/O.
// The server uses sing-tun v0.4.30's accepted-socket defaults.
type link struct {
	count atomic.Int64
	drop  atomic.Bool
}

func (l *link) pump(from, to *mipstack.Stack) {
	buf := make([]byte, 1600)
	sizes := []int{0}
	for {
		n, err := from.Read([][]byte{buf}, sizes, 0)
		if err != nil {
			return
		}
		if n == 0 {
			continue
		}
		l.count.Add(1)
		if l.drop.Load() {
			continue
		}
		if _, err = to.Write([][]byte{buf[:sizes[0]]}, 0); err != nil {
			return
		}
	}
}

func runLocalTCP(t *testing.T, ipv6 bool, enable, tune bool, body func(*testing.T, net.Conn, net.Conn, *link, *link)) {
	t.Helper()
	// The module still selects the old Go 1.20 timer default. Only these
	// in-memory virtual-clock cases require synchronous timer channels.
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		network, left, right := "tcp4", "192.0.2.1/24", "192.0.2.2/24"
		if ipv6 {
			network, left, right = "tcp6", "2001:db8::1/64", "2001:db8::2/64"
		}
		stack := func(addr string, ka bool) *mipstack.Stack {
			s, err := mipstack.New(mipstack.Config{
				LocalAddresses: []netip.Prefix{netip.MustParsePrefix(addr)}, MTU: 1500,
				TCP: mipstack.TCPSocketDefaults{
					KeepAlive:       ka,
					KeepAliveConfig: mipstack.KeepAliveConfig{Idle: 15 * time.Second, Interval: 15 * time.Second},
				},
			})
			if err != nil {
				t.Fatal(err)
			}
			if err = s.Start(); err != nil {
				t.Fatal(err)
			}
			return s
		}
		srv, app := stack(left, enable), stack(right, false)
		defer srv.Close()
		defer app.Close()
		var probes, replies link
		go probes.pump(srv, app)
		go replies.pump(app, srv)
		addr := netip.AddrPortFrom(netip.MustParsePrefix(left).Addr(), 443)
		ctx, cancel := context.WithTimeout(t.Context(), time.Second)
		defer cancel()
		listener, err := srv.ListenTCP(ctx, network, addr)
		if err != nil {
			t.Fatal(err)
		}
		defer listener.Close()
		client, err := app.DialTCP(ctx, network, netip.AddrPort{}, addr)
		if err != nil {
			t.Fatal(err)
		}
		defer client.Close()
		accepted, err := listener.Accept()
		if err != nil {
			t.Fatal(err)
		}
		defer accepted.Close()
		sink := &appSink{inboundTunnel: tunnel.Tunnel}
		meta := &C.Metadata{Type: C.TUN, NetWork: C.TCP}
		var in C.Tunnel = sink
		if tune {
			in = localInbound(C.TunMips, sink)
		}
		in.HandleTCPConn(accepted, meta)
		if sink.conn != accepted || sink.metadata != meta || sink.calls != 1 {
			t.Fatal("changed flow")
		}
		time.Sleep(250 * time.Millisecond)
		synctest.Wait()
		probes.count.Store(0)
		replies.count.Store(0)
		body(t, accepted, client, &probes, &replies)
	})
}

func exchangeByte(t *testing.T, w, r net.Conn) {
	t.Helper()
	if _, err := w.Write([]byte{'x'}); err != nil {
		t.Fatal(err)
	}
	var buf [1]byte
	if _, err := io.ReadFull(r, buf[:]); err != nil || buf[0] != 'x' {
		t.Fatalf("read %q, %v", buf, err)
	}
}

func TestResponsiveApp(t *testing.T) {
	for _, v6 := range []bool{false, true} {
		for _, tuned := range []bool{false, true} {
			runLocalTCP(t, v6, true, tuned, func(t *testing.T, server, app net.Conn, p, r *link) {
				time.Sleep(301 * time.Second)
				synctest.Wait()
				want := int64(20)
				if tuned {
					want = 5
				}
				if p.count.Load() != want || r.count.Load() != want {
					t.Fatalf("ipv6=%v tuned=%v probes %d replies %d want %d", v6, tuned, p.count.Load(), r.count.Load(), want)
				}
				exchangeByte(t, app, server)
				exchangeByte(t, server, app)
			})
		}
	}
}

func TestLocalPeerLost(t *testing.T) {
	for _, tuned := range []bool{false, true} {
		runLocalTCP(t, false, true, tuned, func(t *testing.T, server, app net.Conn, p, r *link) {
			p.drop.Store(true)
			server.SetReadDeadline(time.Now().Add(149 * time.Second))
			var b [1]byte
			if _, err := server.Read(b[:]); !errors.Is(err, os.ErrDeadlineExceeded) {
				t.Fatalf("closed early: %v", err)
			}
			if got := p.count.Load(); got != 9 {
				t.Fatalf("probes %d", got)
			}
			server.SetReadDeadline(time.Now().Add(2 * time.Second))
			if _, err := server.Read(b[:]); err == nil || errors.Is(err, os.ErrDeadlineExceeded) {
				t.Fatalf("orphan retained: %v", err)
			}
		})
	}
}

func TestLateLocalReply(t *testing.T) {
	for _, replyAt := range []time.Duration{63 * time.Second, 119 * time.Second, 139 * time.Second} {
		runLocalTCP(t, true, true, true, func(t *testing.T, server, app net.Conn, p, r *link) {
			r.drop.Store(true)
			time.Sleep(replyAt)
			synctest.Wait()
			if p.count.Load() == 0 || r.count.Load() == 0 {
				t.Fatal("no dropped packets")
			}
			r.drop.Store(false)
			time.Sleep(20 * time.Second)
			synctest.Wait()
			before := p.count.Load()
			time.Sleep(20 * time.Second)
			if p.count.Load() != before {
				t.Fatal("did not return to idle cadence")
			}
			exchangeByte(t, app, server)
			exchangeByte(t, server, app)
		})
	}
}

func TestDataResetsIdleAndProbeDeadline(t *testing.T) {
	runLocalTCP(t, false, true, true, func(t *testing.T, server, app net.Conn, p, r *link) {
		for i := 0; i < 6; i++ {
			time.Sleep(55 * time.Second)
			if got := p.count.Load(); got != 0 {
				t.Fatalf("extra idle traffic: %d", got)
			}
			if i%2 == 0 {
				exchangeByte(t, server, app)
			} else {
				exchangeByte(t, app, server)
			}
			time.Sleep(250 * time.Millisecond)
			synctest.Wait()
			p.count.Store(0)
		}
		r.drop.Store(true)
		time.Sleep(145 * time.Second)
		if p.count.Load() != 9 {
			t.Fatal("expected last keepalive")
		}
		r.drop.Store(false)
		exchangeByte(t, app, server)
		time.Sleep(25 * time.Second)
		exchangeByte(t, server, app)
	})
}

func TestNoForcedKeepAlive(t *testing.T) {
	runLocalTCP(t, false, false, true, func(t *testing.T, server, app net.Conn, p, r *link) {
		time.Sleep(10 * time.Minute)
		if p.count.Load()+r.count.Load() != 0 {
			t.Fatal("enabled probes against socket policy")
		}
		exchangeByte(t, app, server)
	})
}

func TestOtherInboundAndOptionFailureStillForward(t *testing.T) {
	runLocalTCP(t, false, true, false, func(t *testing.T, server, app net.Conn, p, r *link) {
		sink := &appSink{inboundTunnel: tunnel.Tunnel}
		in := localInbound(C.TunMips, sink)
		other := &C.Metadata{Type: C.HTTP, NetWork: C.TCP}
		in.HandleTCPConn(server, other)
		time.Sleep(21 * time.Second)
		synctest.Wait()
		if sink.metadata != other || p.count.Load() != 1 || r.count.Load() != 1 {
			t.Fatal("modified unrelated socket")
		}

		// The peer can disappear between acceptance and setting the timer.
		server.Close()
		tunFlow := &C.Metadata{Type: C.TUN, NetWork: C.TCP}
		in.HandleTCPConn(server, tunFlow)
		if sink.conn != server || sink.metadata != tunFlow || sink.calls != 2 {
			t.Fatal("option failure swallowed flow")
		}
	})
}
