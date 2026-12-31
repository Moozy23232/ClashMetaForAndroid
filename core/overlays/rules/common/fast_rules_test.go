package common

import (
	"strings"
	"testing"

	C "github.com/metacubex/mihomo/constant"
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
