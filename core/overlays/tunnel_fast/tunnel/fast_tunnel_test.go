package tunnel

import (
	"net/netip"
	"testing"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

func TestUpperNetworkAndPreCheckMetadataZeroAlloc(t *testing.T) {
	if got := upperNetwork(C.TCP); got != "TCP" {
		t.Fatalf("TCP=%q", got)
	}
	if got := upperNetwork(C.UDP); got != "UDP" {
		t.Fatalf("UDP=%q", got)
	}
	if got := upperNetwork(C.ALLNet); got != "ALL" {
		t.Fatalf("ALL=%q", got)
	}
	if got := upperNetwork(C.InvalidNet); got != "INVALID" {
		t.Fatalf("Invalid=%q", got)
	}

	meta := &C.Metadata{
		NetWork: C.UDP,
		SrcIP:   netip.MustParseAddr("192.0.2.1"),
		SrcPort: 12345,
		DstIP:   netip.MustParseAddr("198.51.100.2"),
		DstPort: 53,
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if err := preCheckMetadata(meta); err != nil {
			t.Fatal(err)
		}
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs on preCheckMetadata, got %v", allocs)
	}

	// Verify fixMetadata skips ParseAddr when Host is empty and preserves valid IPv4/IPv6.
	fixMetadata(meta)
	if !meta.DstIP.IsValid() || meta.Host != "" {
		t.Fatalf("unexpected metadata after fixMetadata: %+v", meta)
	}
}

func TestLogMetadataZeroAllocWhenSuppressed(t *testing.T) {
	prev := log.Level()
	log.SetLevel(log.WARNING)
	t.Cleanup(func() { log.SetLevel(prev) })

	meta := &C.Metadata{
		NetWork: C.TCP,
		SrcIP:   netip.MustParseAddr("192.0.2.10"),
		SrcPort: 54321,
		DstIP:   netip.MustParseAddr("198.51.100.20"),
		DstPort: 443,
		Host:    "api.example.com",
		Process: "com.example.app",
		Uid:     10123,
	}
	conn := &fakeLogConn{chains: C.Chain{"NodeA", "Auto", "GLOBAL"}}

	allocs := testing.AllocsPerRun(100, func() {
		logMetadata(meta, nil, conn)
	})
	if allocs != 0 {
		t.Fatalf("expected 0 allocs on suppressed logMetadata, got %v", allocs)
	}
}

type fakeLogConn struct {
	C.Conn
	chains C.Chain
}

func (f *fakeLogConn) Chains() C.Chain { return f.chains }

func BenchmarkUDPPreCheckMetadata(b *testing.B) {
	meta := &C.Metadata{
		NetWork: C.UDP,
		SrcIP:   netip.MustParseAddr("192.0.2.1"),
		SrcPort: 12345,
		DstIP:   netip.MustParseAddr("198.51.100.2"),
		DstPort: 53,
	}
	b.Run("overlay-preCheck", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if err := preCheckMetadata(meta); err != nil {
				b.Fatal(err)
			}
		}
	})
	b.Run("upstream-Clone-preHandle", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if err := preHandleMetadata(meta.Clone()); err != nil {
				b.Fatal(err)
			}
		}
	})
}

func BenchmarkLogMetadataSuppressed(b *testing.B) {
	prev := log.Level()
	log.SetLevel(log.WARNING)
	b.Cleanup(func() { log.SetLevel(prev) })

	meta := &C.Metadata{
		NetWork: C.TCP,
		SrcIP:   netip.MustParseAddr("192.0.2.10"),
		SrcPort: 54321,
		DstIP:   netip.MustParseAddr("198.51.100.20"),
		DstPort: 443,
		Host:    "api.example.com",
		Process: "com.example.app",
		Uid:     10123,
	}
	conn := &fakeLogConn{chains: C.Chain{"NodeA", "Auto", "GLOBAL"}}

	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		logMetadata(meta, nil, conn)
	}
}
