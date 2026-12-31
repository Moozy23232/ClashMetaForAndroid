package common

import (
	"net/netip"
	"strings"
	"testing"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

func TestFastRuleMatchers(t *testing.T) {
	ds := NewDomainSuffix("GitHub.COM", "PROXY")
	dk := NewDomainKeyword("Google", "PROXY")
	de := NewDomain("Example.ORG", "DIRECT")
	ps, err := NewProcess("com.Example.*", "PROXY", C.ProcessNameWildcard)
	if err != nil {
		t.Fatal(err)
	}

	cases := []struct {
		host     string
		wantSuf  bool
		wantKey  bool
		wantEx   bool
	}{
		{"github.com", true, false, false},
		{"API.GitHub.COM", true, false, false},
		{"notgithub.com", false, false, false},
		{"com", false, false, false},
		{"dl.GOOGLE.com", false, true, false},
		{"example.org", false, false, true},
		{"EXAMPLE.ORG", false, false, true},
		{"sub.example.org", false, false, false},
	}
	for _, tc := range cases {
		m := &C.Metadata{Host: tc.host}
		if got, _ := ds.Match(m, C.RuleMatchHelper{}); got != tc.wantSuf {
			t.Errorf("suffix(%q) = %v, want %v", tc.host, got, tc.wantSuf)
		}
		if got, _ := dk.Match(m, C.RuleMatchHelper{}); got != tc.wantKey {
			t.Errorf("keyword(%q) = %v, want %v", tc.host, got, tc.wantKey)
		}
		if got, _ := de.Match(m, C.RuleMatchHelper{}); got != tc.wantEx {
			t.Errorf("exact(%q) = %v, want %v", tc.host, got, tc.wantEx)
		}
	}
	if ok, _ := ps.Match(&C.Metadata{Process: "com.example.app"}, C.RuleMatchHelper{}); !ok {
		t.Fatal("expected wildcard process match")
	}
	if ok, _ := ps.Match(&C.Metadata{Process: "com.other.app"}, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected wildcard process match")
	}
}

func TestIPCIDRPayloadAndIPSuffixZeroAlloc(t *testing.T) {
	cidr, err := NewIPCIDR("192.0.2.0/24", "DIRECT")
	if err != nil {
		t.Fatal(err)
	}
	if got := cidr.Payload(); got != "192.0.2.0/24" {
		t.Fatalf("IPCIDR.Payload() = %q, want 192.0.2.0/24", got)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if cidr.Payload() == "" {
			t.Fatal("empty")
		}
	}); allocs != 0 {
		t.Fatalf("IPCIDR.Payload() allocs = %v, want 0", allocs)
	}

	s4, err := NewIPSuffix("0.0.0.10/8", "PROXY", false, true)
	if err != nil {
		t.Fatal(err)
	}
	s6, err := NewIPSuffix("::1234/16", "PROXY", false, true)
	if err != nil {
		t.Fatal(err)
	}
	m4 := &C.Metadata{DstIP: netip.MustParseAddr("198.51.100.10")}
	m4Miss := &C.Metadata{DstIP: netip.MustParseAddr("198.51.100.11")}
	m4Mapped := &C.Metadata{DstIP: netip.MustParseAddr("::ffff:198.51.100.10")}
	m6 := &C.Metadata{DstIP: netip.MustParseAddr("2001:db8::1234")}
	mInvalid := &C.Metadata{}

	if ok, _ := s4.Match(m4, C.RuleMatchHelper{}); !ok {
		t.Fatal("expected v4 IPSuffix match")
	}
	if ok, _ := s4.Match(m4Miss, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected v4 IPSuffix match")
	}
	if ok, _ := s4.Match(m4Mapped, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected v4-in-v6 IPSuffix match against v4 rule")
	}
	if ok, _ := s6.Match(m6, C.RuleMatchHelper{}); !ok {
		t.Fatal("expected v6 IPSuffix match")
	}
	if ok, _ := s4.Match(mInvalid, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected invalid IPSuffix match")
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if ok, _ := s4.Match(m4, C.RuleMatchHelper{}); !ok {
			t.Fatal("expected match")
		}
		if ok, _ := s6.Match(m6, C.RuleMatchHelper{}); !ok {
			t.Fatal("expected match")
		}
	}); allocs != 0 {
		t.Fatalf("IPSuffix.Match() allocs = %v, want 0", allocs)
	}
}

func BenchmarkDomainSuffixScan(b *testing.B) {
	ds := NewDomainSuffix("githubusercontent.com", "PROXY")
	m := &C.Metadata{Host: "API.example-service.com"}
	helper := C.RuleMatchHelper{}

	b.Run("overlay-fast-suffix", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			ds.Match(m, helper)
		}
	})

	suffix := ds.suffix
	b.Run("upstream-alloc-suffix", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			d := strings.ToLower(m.RuleHost())
			_ = strings.HasSuffix(d, "."+suffix) || d == suffix
		}
	})
}

func BenchmarkIPCIDRPayload(b *testing.B) {
	cidr, err := NewIPCIDR("192.0.2.0/24", "DIRECT")
	if err != nil {
		b.Fatal(err)
	}
	b.Run("cached", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if cidr.Payload() == "" {
				b.Fatal("empty")
			}
		}
	})
	b.Run("upstream-ipnet-string", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if cidr.ipnet.String() == "" {
				b.Fatal("empty")
			}
		}
	})
}

func BenchmarkIPSuffixMatch(b *testing.B) {
	s4, err := NewIPSuffix("0.0.0.10/8", "PROXY", false, true)
	if err != nil {
		b.Fatal(err)
	}
	m4 := &C.Metadata{DstIP: netip.MustParseAddr("198.51.100.10")}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if ok, _ := s4.Match(m4, C.RuleMatchHelper{}); !ok {
			b.Fatal("no match")
		}
	}
}

func TestUidNonMatchNoWarnAndZeroAlloc(t *testing.T) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)

	var warns int
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(e log.Event) {
		if e.LogLevel == log.WARNING {
			warns++
		}
	})

	u, err := NewUid("10999", "PROXY")
	if err != nil {
		t.Fatal(err)
	}
	nonMatch := &C.Metadata{Host: "api.example.com", Uid: 10123}
	if ok, _ := u.Match(nonMatch, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected UID match")
	}
	if warns != 0 {
		t.Fatalf("non-matching valid UID emitted %d warnings, want 0", warns)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if ok, _ := u.Match(nonMatch, C.RuleMatchHelper{}); ok {
			t.Fatal("unexpected UID match")
		}
	}); allocs != 0 {
		t.Fatalf("Uid.Match() non-match allocs = %v, want 0", allocs)
	}

	match := &C.Metadata{Host: "api.example.com", Uid: 10999}
	if ok, adapter := u.Match(match, C.RuleMatchHelper{}); !ok || adapter != "PROXY" {
		t.Fatalf("Uid.Match() match = (%v, %q), want (true, PROXY)", ok, adapter)
	}

	missing := &C.Metadata{Host: "api.example.com", Uid: 0}
	if ok, _ := u.Match(missing, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected UID=0 match")
	}
	if warns != 1 {
		t.Fatalf("UID=0 emitted %d warnings, want 1", warns)
	}
}

func TestIPASNCachedAndDomainWildcard(t *testing.T) {
	aDst := &ASN{asn: "13335", adapter: "PROXY", noResolveIP: true}
	mDst := &C.Metadata{DstIP: netip.MustParseAddr("1.1.1.1"), DstIPASN: "13335 Cloudflare"}
	if ok, ad := aDst.Match(mDst, C.RuleMatchHelper{}); !ok || ad != "PROXY" {
		t.Fatalf("cached DstIPASN match = (%v, %q), want (true, PROXY)", ok, ad)
	}
	mDstMiss := &C.Metadata{DstIP: netip.MustParseAddr("8.8.8.8"), DstIPASN: "15169 Google"}
	if ok, _ := aDst.Match(mDstMiss, C.RuleMatchHelper{}); ok {
		t.Fatal("unexpected DstIPASN match")
	}
	aSrc := &ASN{asn: "15169", adapter: "DIRECT", isSourceIP: true, noResolveIP: true}
	mSrc := &C.Metadata{SrcIP: netip.MustParseAddr("8.8.8.8"), SrcIPASN: "15169"}
	if ok, ad := aSrc.Match(mSrc, C.RuleMatchHelper{}); !ok || ad != "DIRECT" {
		t.Fatalf("cached SrcIPASN match = (%v, %q), want (true, DIRECT)", ok, ad)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if ok, _ := aDst.Match(mDst, C.RuleMatchHelper{}); !ok {
			t.Fatal("expected match")
		}
	}); allocs != 0 {
		t.Fatalf("cached ASN.Match allocs = %v, want 0", allocs)
	}

	dw, err := NewDomainWildcard("*.example.com", "PROXY")
	if err != nil {
		t.Fatal(err)
	}
	mWild := &C.Metadata{Host: "api.example.com"}
	if ok, ad := dw.Match(mWild, C.RuleMatchHelper{}); !ok || ad != "PROXY" {
		t.Fatalf("DomainWildcard lower ASCII = (%v, %q)", ok, ad)
	}
	if ok, _ := dw.Match(&C.Metadata{Host: "API.Example.COM"}, C.RuleMatchHelper{}); !ok {
		t.Fatal("DomainWildcard upper ASCII failed")
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if ok, _ := dw.Match(mWild, C.RuleMatchHelper{}); !ok {
			t.Fatal("expected match")
		}
	}); allocs != 0 {
		t.Fatalf("DomainWildcard.Match lower ASCII allocs = %v, want 0", allocs)
	}
}

func BenchmarkIPASNCached(b *testing.B) {
	a := &ASN{asn: "13335", adapter: "PROXY", noResolveIP: true}
	m := &C.Metadata{DstIP: netip.MustParseAddr("1.1.1.1"), DstIPASN: "13335 Cloudflare"}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if ok, _ := a.Match(m, C.RuleMatchHelper{}); !ok {
			b.Fatal("expected match")
		}
	}
}
