package constant

import (
	"net/netip"
	"testing"
)

func TestMetadataFormatters(t *testing.T) {
	v4 := &Metadata{
		Type:    TUN,
		SrcIP:   netip.MustParseAddr("192.168.1.10"),
		SrcPort: 54321,
		DstIP:   netip.MustParseAddr("1.1.1.1"),
		DstPort: 443,
		Process: "chrome",
		Uid:     10123,
	}
	if got := v4.RemoteAddress(); got != "1.1.1.1:443" {
		t.Fatalf("v4 RemoteAddress = %q", got)
	}
	if got := v4.SourceAddress(); got != "192.168.1.10:54321" {
		t.Fatalf("v4 SourceAddress = %q", got)
	}
	if got := v4.SourceDetail(); got != "192.168.1.10:54321(chrome, uid=10123)" {
		t.Fatalf("v4 SourceDetail = %q", got)
	}

	v6 := &Metadata{
		Type:    TUN,
		SrcIP:   netip.MustParseAddr("2001:db8::1"),
		SrcPort: 1234,
		DstIP:   netip.MustParseAddr("2606:4700:4700::1111"),
		DstPort: 53,
		Uid:     1000,
	}
	if got := v6.RemoteAddress(); got != "[2606:4700:4700::1111]:53" {
		t.Fatalf("v6 RemoteAddress = %q", got)
	}
	if got := v6.SourceAddress(); got != "[2001:db8::1]:1234" {
		t.Fatalf("v6 SourceAddress = %q", got)
	}
	if got := v6.SourceDetail(); got != "[2001:db8::1]:1234(uid=1000)" {
		t.Fatalf("v6 SourceDetail = %q", got)
	}

	domain := &Metadata{
		Type:    HTTP,
		Host:    "example.com",
		DstPort: 8443,
		SrcIP:   netip.MustParseAddr("127.0.0.1"),
		SrcPort: 8080,
		Process: "curl",
	}
	if got := domain.RemoteAddress(); got != "example.com:8443" {
		t.Fatalf("domain RemoteAddress = %q", got)
	}
	if got := domain.SourceDetail(); got != "127.0.0.1:8080(curl)" {
		t.Fatalf("domain SourceDetail = %q", got)
	}

	inner := &Metadata{Type: INNER}
	if got := inner.SourceDetail(); got != MihomoName {
		t.Fatalf("inner SourceDetail = %q", got)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		_ = inner.SourceDetail()
	}); allocs != 0 {
		t.Fatalf("inner SourceDetail allocs = %v, want 0", allocs)
	}

	if allocs := testing.AllocsPerRun(100, func() {
		_ = v4.RemoteAddress()
	}); allocs > 1 {
		t.Fatalf("v4 RemoteAddress allocs = %v, want <= 1", allocs)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		_ = v4.SourceDetail()
	}); allocs > 1 {
		t.Fatalf("v4 SourceDetail allocs = %v, want <= 1", allocs)
	}

	v6Host := &Metadata{Host: "::1", DstPort: 8080}
	if got := v6Host.RemoteAddress(); got != "[::1]:8080" {
		t.Fatalf("v6Host RemoteAddress = %q", got)
	}
	nilHost := &Metadata{DstPort: 443}
	if got := nilHost.RemoteAddress(); got != "<nil>:443" {
		t.Fatalf("nilHost RemoteAddress = %q", got)
	}
	invalidSrc := &Metadata{SrcPort: 0}
	if got := invalidSrc.SourceAddress(); got != "invalid IP:0" {
		t.Fatalf("invalidSrc SourceAddress = %q", got)
	}
}

func BenchmarkMetadataRemoteAddress(b *testing.B) {
	m := &Metadata{DstIP: netip.MustParseAddr("1.1.1.1"), DstPort: 443}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_ = m.RemoteAddress()
	}
}

func BenchmarkMetadataSourceDetail(b *testing.B) {
	m := &Metadata{
		Type:    TUN,
		SrcIP:   netip.MustParseAddr("192.168.1.10"),
		SrcPort: 54321,
		Process: "chrome",
		Uid:     10123,
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_ = m.SourceDetail()
	}
}
