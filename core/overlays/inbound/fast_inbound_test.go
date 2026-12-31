package inbound

import (
	"net"
	"net/netip"
	"testing"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/transport/socks5"

	"github.com/metacubex/http"
)

type stubUDPPacket struct {
	data   []byte
	laddr  net.Addr
	inAddr net.Addr
}

func (p *stubUDPPacket) Data() []byte             { return p.data }
func (p *stubUDPPacket) WriteBack([]byte, net.Addr) (int, error) { return 0, nil }
func (p *stubUDPPacket) LocalAddr() net.Addr      { return p.laddr }
func (p *stubUDPPacket) InAddr() net.Addr         { return p.inAddr }
func (p *stubUDPPacket) Drop()                    {}

func TestInboundFastHelpers(t *testing.T) {
	v4Target := socks5.Addr{socks5.AtypIPv4, 1, 1, 1, 1, 0x01, 0xbb}
	m4 := parseSocksAddr(v4Target)
	if m4.DstIP != netip.MustParseAddr("1.1.1.1") || m4.DstPort != 443 {
		t.Fatalf("parseSocksAddr v4 = %+v", m4)
	}

	domTarget := socks5.Addr{socks5.AtypDomainName, 12}
	domTarget = append(domTarget, "example.com."...)
	domTarget = append(domTarget, 0x00, 0x50)
	md := parseSocksAddr(domTarget)
	if md.Host != "example.com" || md.DstPort != 80 {
		t.Fatalf("parseSocksAddr domain = %+v", md)
	}

	req, _ := http.NewRequest("GET", "http://198.51.100.5:8080/path", nil)
	mh := parseHTTPAddr(req)
	if mh.DstIP != netip.MustParseAddr("198.51.100.5") || mh.DstPort != 8080 {
		t.Fatalf("parseHTTPAddr ip = %+v", mh)
	}
	reqDom, _ := http.NewRequest("GET", "http://example.org./path", nil)
	mhd := parseHTTPAddr(reqDom)
	if mhd.Host != "example.org" || mhd.DstPort != 80 {
		t.Fatalf("parseHTTPAddr domain = %+v", mhd)
	}

	src := &net.UDPAddr{IP: net.IPv4(192, 0, 2, 10), Port: 54321}
	in := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 7890}
	pkt := &stubUDPPacket{laddr: src, inAddr: in}
	_, mp := NewPacket(v4Target, pkt, C.SOCKS5)
	if mp.SrcIP != netip.MustParseAddr("192.0.2.10") || mp.SrcPort != 54321 ||
		mp.InIP != netip.MustParseAddr("127.0.0.1") || mp.InPort != 7890 ||
		mp.DstIP != netip.MustParseAddr("1.1.1.1") || mp.DstPort != 443 {
		t.Fatalf("NewPacket = %+v", mp)
	}

	var m C.Metadata
	if allocs := testing.AllocsPerRun(100, func() {
		setSrcAddr(&m, src)
		setInAddr(&m, in)
	}); allocs != 0 {
		t.Fatalf("setSrcAddr/setInAddr allocs = %v, want 0", allocs)
	}
}

func BenchmarkInboundNewPacket(b *testing.B) {
	v4Target := socks5.Addr{socks5.AtypIPv4, 1, 1, 1, 1, 0x00, 0x35}
	pkt := &stubUDPPacket{
		laddr:  &net.UDPAddr{IP: net.IPv4(192, 0, 2, 10), Port: 54321},
		inAddr: &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 7890},
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_, m := NewPacket(v4Target, pkt, C.SOCKS5)
		if m.DstPort != 53 {
			b.Fatal("bad port")
		}
	}
}
