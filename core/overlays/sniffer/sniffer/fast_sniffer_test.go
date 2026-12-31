package sniffer

import (
	"net/netip"
	"testing"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

func TestReplaceDomainZeroAllocWhenDebugSuppressed(t *testing.T) {
	prev := log.Level()
	log.SetLevel(log.WARNING)
	t.Cleanup(func() { log.SetLevel(prev) })

	meta := &C.Metadata{
		NetWork: C.TCP,
		SrcIP:   netip.MustParseAddr("192.0.2.10"),
		SrcPort: 54321,
		DstIP:   netip.MustParseAddr("198.51.100.20"),
		DstPort: 443,
		Host:    "198.51.100.20",
		DNSMode: C.DNSMapping,
	}

	allocs := testing.AllocsPerRun(100, func() {
		meta.Host = "198.51.100.20"
		meta.DstIP = netip.MustParseAddr("198.51.100.20")
		meta.DNSMode = C.DNSMapping
		replaceDomain(meta, "api.example.com", true)
	})
	if allocs != 0 {
		t.Fatalf("expected 0 allocs on replaceDomain when DEBUG is suppressed, got %v", allocs)
	}
	if meta.Host != "api.example.com" || meta.SniffHost != "api.example.com" || meta.DNSMode != C.DNSNormal || meta.DstIP.IsValid() {
		t.Fatalf("unexpected replaced metadata: %+v", meta)
	}
}

func BenchmarkReplaceDomainSuppressed(b *testing.B) {
	prev := log.Level()
	log.SetLevel(log.WARNING)
	b.Cleanup(func() { log.SetLevel(prev) })

	dstIP := netip.MustParseAddr("198.51.100.20")
	meta := &C.Metadata{
		NetWork: C.TCP,
		SrcIP:   netip.MustParseAddr("192.0.2.10"),
		SrcPort: 54321,
		DstIP:   dstIP,
		DstPort: 443,
		Host:    "198.51.100.20",
		DNSMode: C.DNSMapping,
	}

	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		meta.Host = "198.51.100.20"
		meta.DstIP = dstIP
		meta.DNSMode = C.DNSMapping
		replaceDomain(meta, "api.example.com", true)
	}
}
