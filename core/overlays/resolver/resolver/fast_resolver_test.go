package resolver

import (
	"net/netip"
	"testing"
)

func TestSortationAddrFamiliesAndAllocations(t *testing.T) {
	if v4, v6 := SortationAddr(nil); v4 != nil || v6 != nil {
		t.Fatalf("empty input returned %v, %v", v4, v6)
	}

	mapped := netip.MustParseAddr("::ffff:192.0.2.10")
	onlyV4 := []netip.Addr{
		netip.MustParseAddr("192.0.2.1"),
		mapped,
		netip.MustParseAddr("198.51.100.2"),
	}
	if allocs := testing.AllocsPerRun(100, func() {
		v4, v6 := SortationAddr(onlyV4)
		if len(v4) != 3 || v6 != nil || v4[1] != mapped || cap(v4) != 3 {
			t.Fatalf("unexpected v4-only result: %v %v cap=%d", v4, v6, cap(v4))
		}
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs for IPv4-only SortationAddr, got %v", allocs)
	}

	onlyV6 := []netip.Addr{
		netip.MustParseAddr("2001:db8::1"),
		netip.MustParseAddr("2001:db8::2"),
	}
	if allocs := testing.AllocsPerRun(100, func() {
		v4, v6 := SortationAddr(onlyV6)
		if v4 != nil || len(v6) != 2 || cap(v6) != 2 {
			t.Fatalf("unexpected v6-only result: %v %v cap=%d", v4, v6, cap(v6))
		}
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs for IPv6-only SortationAddr, got %v", allocs)
	}

	mixed := []netip.Addr{
		netip.MustParseAddr("2001:db8::1"),
		netip.MustParseAddr("192.0.2.1"),
		netip.MustParseAddr("2001:db8::2"),
		mapped,
		netip.MustParseAddr("198.51.100.3"),
	}
	if allocs := testing.AllocsPerRun(100, func() {
		v4, v6 := SortationAddr(mixed)
		if len(v4) != 3 || len(v6) != 2 || cap(v4) != 3 || cap(v6) != 2 {
			t.Fatalf("unexpected mixed result: %v %v", v4, v6)
		}
		if v4[1] != mapped || v6[0] != mixed[0] || v6[1] != mixed[2] {
			t.Fatalf("mixed ordering mismatch: v4=%v v6=%v", v4, v6)
		}
	}); allocs != 1 {
		t.Fatalf("expected 1 slab alloc for mixed SortationAddr, got %v", allocs)
	}
}

func BenchmarkSortationAddrIPv4(b *testing.B) {
	ips := []netip.Addr{
		netip.MustParseAddr("192.0.2.1"),
		netip.MustParseAddr("192.0.2.2"),
		netip.MustParseAddr("192.0.2.3"),
		netip.MustParseAddr("192.0.2.4"),
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		v4, v6 := SortationAddr(ips)
		if len(v4) != 4 || v6 != nil {
			b.Fatal("bad result")
		}
	}
}

func BenchmarkSortationAddrMixed(b *testing.B) {
	ips := []netip.Addr{
		netip.MustParseAddr("2001:db8::1"),
		netip.MustParseAddr("192.0.2.1"),
		netip.MustParseAddr("2001:db8::2"),
		netip.MustParseAddr("192.0.2.2"),
		netip.MustParseAddr("2001:db8::3"),
		netip.MustParseAddr("192.0.2.3"),
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		v4, v6 := SortationAddr(ips)
		if len(v4) != 3 || len(v6) != 3 {
			b.Fatal("bad result")
		}
	}
}
