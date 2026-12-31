package tunnel

import (
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
	"time"

	C "github.com/metacubex/mihomo/constant"
)

type countingPacketConn struct {
	C.PacketConn
	deadlines atomic.Int64
}

func (c *countingPacketConn) SetReadDeadline(time.Time) error {
	c.deadlines.Add(1)
	return nil
}

func TestFastUDPOriginKeyAndNATRewrite(t *testing.T) {
	s := newPacketSender().(*packetSender)
	ipOrigin := &C.Metadata{DstIP: netip.MustParseAddr("198.18.0.5"), DstPort: 443}
	ipTarget := &C.Metadata{DstIP: netip.MustParseAddr("93.184.216.34"), DstPort: 443}

	// Same IP mapping does not activate the NAT rewrite lock path.
	sameOrigin := &C.Metadata{DstIP: netip.MustParseAddr("1.1.1.1"), DstPort: 53}
	s.AddMapping(sameOrigin, sameOrigin)
	if s.hasNATRewrite.Load() {
		t.Fatal("identity mapping should not enable NAT rewrite lock")
	}
	if got := s.RestoreReadFrom(netip.MustParseAddr("1.1.1.1")); got != netip.MustParseAddr("1.1.1.1") {
		t.Fatalf("identity restore = %s", got)
	}

	// Distinct origin/target activates rewrite and preserves round-trip mapping.
	s.AddMapping(ipOrigin, ipTarget)
	if !s.hasNATRewrite.Load() {
		t.Fatal("expected NAT rewrite flag after distinct mapping")
	}
	if got := s.originToTarget[makeOriginKey(ipOrigin)]; got != ipTarget.DstIP {
		t.Fatalf("originToTarget = %s, want %s", got, ipTarget.DstIP)
	}
	if got := s.RestoreReadFrom(ipTarget.DstIP); got != ipOrigin.DstIP {
		t.Fatalf("RestoreReadFrom = %s, want %s", got, ipOrigin.DstIP)
	}
}

func TestFastUDPDeadlineCoalescing(t *testing.T) {
	s := newPacketSender().(*packetSender)
	pc := &countingPacketConn{}
	for i := 0; i < 1000; i++ {
		s.RefreshReadDeadline(pc)
	}
	if got := pc.deadlines.Load(); got != 1 {
		t.Fatalf("deadline calls for 1000 burst packets = %d, want 1", got)
	}
}

func BenchmarkUDPOriginLookup(b *testing.B) {
	m := &C.Metadata{DstIP: netip.MustParseAddr("93.184.216.34"), DstPort: 443}
	s := newPacketSender().(*packetSender)
	s.AddMapping(m, m)

	b.Run("overlay-originKey", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			k := makeOriginKey(m)
			if !s.originToTarget[k].IsValid() {
				b.Fatal("miss")
			}
		}
	})

	legacy := map[string]netip.Addr{m.String(): m.DstIP}
	b.Run("upstream-metadata-String", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			k := m.String()
			if !legacy[k].IsValid() {
				b.Fatal("miss")
			}
		}
	})
}

func BenchmarkUDPDeadlineCoalescing(b *testing.B) {
	s := newPacketSender().(*packetSender)
	pc := &countingPacketConn{}
	var _ net.PacketConn = pc
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		s.RefreshReadDeadline(pc)
	}
}
