package sing

import (
	"context"
	"net"
	"net/netip"
	"testing"

	"github.com/metacubex/mihomo/adapter/inbound"
	C "github.com/metacubex/mihomo/constant"
	M "github.com/metacubex/sing/common/metadata"
)

type captureTunnel struct {
	C.Tunnel
	tcpMeta *C.Metadata
	udpMeta *C.Metadata
}

func (t *captureTunnel) HandleTCPConn(conn net.Conn, metadata *C.Metadata) {
	t.tcpMeta = metadata
}

func (t *captureTunnel) HandleUDPPacket(pkt C.UDPPacket, metadata *C.Metadata) {
	t.udpMeta = metadata
}

func TestSingMetadataAddrParity(t *testing.T) {
	mapped := M.SocksaddrFrom(netip.MustParseAddr("::ffff:192.0.2.1"), 443)
	fqdn := M.Socksaddr{Fqdn: "example.com", Port: 8443}
	zeroPort := M.SocksaddrFrom(netip.MustParseAddr("198.51.100.2"), 0)
	src := M.SocksaddrFrom(netip.MustParseAddr("10.0.0.2"), 54321)
	inTCP := &net.TCPAddr{IP: net.ParseIP("::ffff:127.0.0.1"), Port: 7890}
	inUDP := &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 7891}

	for _, tc := range []struct {
		name   string
		dst    M.Socksaddr
		src    M.Socksaddr
		inAddr net.Addr
	}{
		{"mapped-tcp", mapped, src, inTCP},
		{"fqdn-udp", fqdn, src, inUDP},
		{"zero-port", zeroPort, fqdn, nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var want, got C.Metadata
			inbound.ApplyAdditions(&want, inbound.WithDstAddr(tc.dst), inbound.WithSrcAddr(tc.src), inbound.WithInAddr(tc.inAddr))
			applySingDstAddr(&got, tc.dst)
			applySingSrcAddr(&got, tc.src)
			applySingInAddr(&got, tc.inAddr)
			if want.DstIP != got.DstIP || want.DstPort != got.DstPort || want.Host != got.Host ||
				want.SrcIP != got.SrcIP || want.SrcPort != got.SrcPort ||
				want.InIP != got.InIP || want.InPort != got.InPort {
				t.Fatalf("got %+v, want %+v", got, want)
			}
		})
	}
}

func BenchmarkSingHandlePacketMeta(b *testing.B) {
	dst := M.SocksaddrFrom(netip.MustParseAddr("1.1.1.1"), 53)
	src := M.SocksaddrFrom(netip.MustParseAddr("10.0.0.2"), 54321)
	var m C.Metadata
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		m = C.Metadata{NetWork: C.UDP, Type: C.TUN}
		applySingDstAddr(&m, dst)
		applySingSrcAddr(&m, src)
		applySingInAddr(&m, nil)
	}
	_ = m
}

func BenchmarkSingHandlePacket(b *testing.B) {
	tun := &captureTunnel{}
	h, err := NewListenerHandler(ListenerConfig{Tunnel: tun, Type: C.TUN})
	if err != nil {
		b.Fatal(err)
	}
	ctx := context.Background()
	dst := M.SocksaddrFrom(netip.MustParseAddr("1.1.1.1"), 53)
	src := M.SocksaddrFrom(netip.MustParseAddr("10.0.0.2"), 54321)
	pkt := &packet{lAddr: nil}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		h.handlePacket(ctx, pkt, src, dst)
	}
}
