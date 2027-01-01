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

type noopPacketSender struct{}

func (noopPacketSender) Send(C.PacketAdapter)                           {}
func (noopPacketSender) Process(C.PacketConn, C.WriteBackProxy)         {}
func (noopPacketSender) DoSniff(*C.Metadata) error                      { return nil }
func (noopPacketSender) Close()                                         {}
func (noopPacketSender) AddMapping(*C.Metadata, *C.Metadata)            {}
func (noopPacketSender) RestoreReadFrom(addr netip.Addr) netip.Addr     { return addr }

func TestQuicDoSniffCompletedZeroAlloc(t *testing.T) {
	done := make(chan struct{})
	close(done)
	var replaced string
	q := &quicPacketSender{
		PacketSender: noopPacketSender{},
		done:         done,
		closed:       true,
		result:       "quic.example.com",
		replaceDomain: func(m *C.Metadata, host string) {
			replaced = host
			m.Host = host
		},
	}
	meta := &C.Metadata{Host: "198.51.100.20"}
	allocs := testing.AllocsPerRun(100, func() {
		if err := q.DoSniff(meta); err != nil {
			t.Fatal(err)
		}
	})
	if allocs != 0 {
		t.Fatalf("expected 0 allocs on completed quicPacketSender.DoSniff, got %v", allocs)
	}
	if replaced != "quic.example.com" || meta.Host != "quic.example.com" {
		t.Fatalf("unexpected replaced domain: %q / %q", replaced, meta.Host)
	}
}

func BenchmarkQuicDoSniffCompleted(b *testing.B) {
	done := make(chan struct{})
	close(done)
	q := &quicPacketSender{
		PacketSender: noopPacketSender{},
		done:         done,
		closed:       true,
		result:       "quic.example.com",
		replaceDomain: func(m *C.Metadata, host string) {
			m.Host = host
		},
	}
	meta := &C.Metadata{}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if err := q.DoSniff(meta); err != nil {
			b.Fatal(err)
		}
	}
}
