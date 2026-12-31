package tunnel

import (
	"net"
	"net/netip"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

func TestOwnerTupleWithoutRawAddresses(t *testing.T) {
	for _, tt := range []struct {
		src, dst string
		network  C.NetWork
	}{
		{"192.0.2.1", "198.51.100.8", C.TCP},
		{"2001:db8::1", "2001:db8::2", C.UDP},
	} {
		m := C.Metadata{Type: C.TUN, NetWork: tt.network, SrcIP: netip.MustParseAddr(tt.src), DstIP: netip.MustParseAddr(tt.dst), SrcPort: 50000, DstPort: 443}
		a, b, ok := ownerSocket(&m, nil)
		if !ok || a != m.SourceAddrPort() || b.Addr() != m.DstIP || b.Port() != 443 {
			t.Fatal("numeric socket not recovered")
		}
		for _, change := range []func(*C.Metadata){
			func(x *C.Metadata) { x.Host = "example.org" },
			func(x *C.Metadata) { x.SniffHost = "example.org" },
			func(x *C.Metadata) { x.DNSMode = C.DNSFakeIP },
			func(x *C.Metadata) { x.DstPort = 0 },
			func(x *C.Metadata) { x.RawSrcAddr = &net.IPAddr{IP: net.IPv4(192, 0, 2, 1)} },
			func(x *C.Metadata) { x.Type = C.SOCKS5 },
			func(x *C.Metadata) { x.SrcIP = netip.IPv6Unspecified() },
		} {
			copy := m
			change(&copy)
			if _, _, valid := ownerSocket(&copy, nil); valid {
				t.Fatal("ambiguous tuple accepted")
			}
		}
		m.Host, m.DNSMode = "example.org", C.DNSFakeIP
		m.RawDstAddr = net.TCPAddrFromAddrPort(b)
		m.DstIP = netip.Addr{}
		if _, dst, valid := ownerSocket(&m, nil); !valid || dst != b {
			t.Fatal("raw destination lost")
		}
	}
}

func TestOwnerLocalProxyAndCloseDuringLookup(t *testing.T) {
	for _, kind := range []C.Type{C.HTTP, C.HTTPS} {
		src := net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 40000}
		dst := net.TCPAddr{IP: net.IPv4(127, 12, 3, 4), Port: 50001}
		m := &C.Metadata{Type: kind, NetWork: C.TCP, RawSrcAddr: &src, RawDstAddr: &dst, Host: "example.org", DstPort: 443}
		own := func(endpoint string) bool { return endpoint == dst.String() }
		if _, _, ok := ownerSocket(m, nil); ok {
			t.Fatal("unverified listener")
		}
		if _, _, ok := ownerSocket(m, func(string) bool { return false }); ok {
			t.Fatal("stale listener")
		}
		bad := *m
		bad.RawSrcAddr = &net.TCPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 40000}
		if _, _, ok := ownerSocket(&bad, own); ok {
			t.Fatal("remote proxy client")
		}
		a, b := net.Pipe()
		tracker := statistic.NewTCPTracker(outbound.NewConn(a, adapter.NewProxy(outbound.NewDirect())), statistic.DefaultManager, m, nil, 0, 0, false)
		id := tracker.Info().UUID.String()
		query := func(network, source, target string) int {
			if network != "tcp" || source != src.String() || target != dst.String() {
				t.Fatal("used remote host instead of app socket")
			}
			return 10101
		}
		if ConnectionOwner(id, own, query) != 10101 {
			t.Fatal("missing HTTP owner")
		}
		var called bool
		result := ConnectionOwner(id, own, func(n, s, d string) int {
			called = true
			tracker.Close()
			return query(n, s, d)
		})
		b.Close()
		if !called || result != -1 {
			t.Fatal("late owner attached to closed tracker")
		}
	}
}

func TestOwnerCallbackIsScopedToOneObjectAndSession(t *testing.T) {
	ObserveOwners(false)
	defer ObserveOwners(false)
	m := &C.Metadata{Type: C.TUN, NetWork: C.UDP, SrcPort: 12345, DstPort: 443}
	ActiveOwners().Remember(m, 10101)
	if observedUID(m) != 0 {
		t.Fatal("inactive owner")
	}
	ObserveOwners(true)
	session := ActiveOwners()
	session.Remember(m, -1)
	session.Remember(m, 0)
	if observedUID(m) != 0 {
		t.Fatal("invalid uid")
	}
	session.Remember(m, 10101)
	dup := *m
	if observedUID(m) != 10101 || m.Uid != 0 || observedUID(&dup) != 0 {
		t.Fatal("owner changed routing data or escaped to reused tuple")
	}
	m.Uid = 10102
	if observedUID(m) != 10102 {
		t.Fatal("core uid must win")
	}
	m.Uid = 0
	for i := 0; i < ownerLimit; i++ {
		session.Remember(&C.Metadata{Type: C.TUN}, 10101)
	}
	if len(session.entries) != ownerLimit || observedUID(m) != 0 {
		t.Fatal("owner ring unbounded")
	}
	ObserveOwners(false)
	ObserveOwners(true)
	session.Remember(m, 10103)
	if observedUID(m) != 0 {
		t.Fatal("cross-session callback")
	}
}

func TestOwnerSocketZeroAlloc(t *testing.T) {
	tcpSrc := &net.TCPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 50000}
	tcpDst := &net.TCPAddr{IP: net.IPv4(198, 51, 100, 8), Port: 443}
	udpSrc := &net.UDPAddr{IP: net.IPv4(192, 0, 2, 2), Port: 50001}
	udpDst := &net.UDPAddr{IP: net.IPv4(198, 51, 100, 9), Port: 53}
	mTCP := &C.Metadata{Type: C.TUN, NetWork: C.TCP, RawSrcAddr: tcpSrc, RawDstAddr: tcpDst}
	mUDP := &C.Metadata{Type: C.TUN, NetWork: C.UDP, RawSrcAddr: udpSrc, RawDstAddr: udpDst}
	if allocs := testing.AllocsPerRun(100, func() {
		a, b, ok := ownerSocket(mTCP, nil)
		if !ok || a.Port() != 50000 || b.Port() != 443 {
			t.Fatal("bad tcp socket")
		}
		a, b, ok = ownerSocket(mUDP, nil)
		if !ok || a.Port() != 50001 || b.Port() != 53 {
			t.Fatal("bad udp socket")
		}
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs on ownerSocket with TCPAddr/UDPAddr, got %v", allocs)
	}
	zoned := &net.TCPAddr{IP: net.ParseIP("fe80::1"), Port: 443, Zone: "eth0"}
	if socketAddress(zoned, netip.Addr{}, 0).IsValid() {
		t.Fatal("zoned address must be rejected")
	}
}

func BenchmarkOwnerSocketTCPAddr(b *testing.B) {
	m := &C.Metadata{
		Type:       C.TUN,
		NetWork:    C.TCP,
		RawSrcAddr: &net.TCPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 50000},
		RawDstAddr: &net.TCPAddr{IP: net.IPv4(198, 51, 100, 8), Port: 443},
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if _, _, ok := ownerSocket(m, nil); !ok {
			b.Fatal("invalid socket")
		}
	}
}
