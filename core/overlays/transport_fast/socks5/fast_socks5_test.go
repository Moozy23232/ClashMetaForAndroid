package socks5

import (
	"bytes"
	"net/netip"
	"testing"
)

func TestSocks5UDPAndAddrPortAllocs(t *testing.T) {
	ap6 := netip.MustParseAddrPort("[2001:db8::42]:443")
	var addr Addr
	if allocs := testing.AllocsPerRun(100, func() {
		addr = AddrFromStdAddrPort(ap6)
	}); allocs != 1 {
		t.Fatalf("AddrFromStdAddrPort(v6) allocs = %v, want 1", allocs)
	}
	payload := []byte("socks5-udp-payload")

	var pkt []byte
	if allocs := testing.AllocsPerRun(100, func() {
		var err error
		pkt, err = EncodeUDPPacket(addr, payload)
		if err != nil {
			t.Fatal(err)
		}
	}); allocs != 1 {
		t.Fatalf("EncodeUDPPacket allocs = %v, want 1", allocs)
	}

	if allocs := testing.AllocsPerRun(100, func() {
		gotAddr, gotPayload, err := DecodeUDPPacket(pkt)
		if err != nil || !bytes.Equal(gotAddr, addr) || !bytes.Equal(gotPayload, payload) {
			t.Fatalf("DecodeUDPPacket = (%v, %q, %v)", gotAddr, gotPayload, err)
		}
	}); allocs != 0 {
		t.Fatalf("DecodeUDPPacket allocs = %v, want 0", allocs)
	}

	bad := append([]byte(nil), pkt...)
	bad[1] = 1
	if _, _, err := DecodeUDPPacket(bad); err == nil {
		t.Fatal("expected error for non-zero reserved byte")
	}
}

func BenchmarkSocks5EncodeDecodeUDP(b *testing.B) {
	addr := AddrFromStdAddrPort(netip.MustParseAddrPort("198.51.100.5:53"))
	payload := make([]byte, 128)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		pkt, err := EncodeUDPPacket(addr, payload)
		if err != nil {
			b.Fatal(err)
		}
		if _, _, err := DecodeUDPPacket(pkt); err != nil {
			b.Fatal(err)
		}
	}
}
