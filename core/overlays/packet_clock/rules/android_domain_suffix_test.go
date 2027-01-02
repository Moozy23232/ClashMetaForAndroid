package common_test

import (
	"math/rand"
	"strings"
	"testing"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/rules"
	R "github.com/metacubex/mihomo/rules/common"
	W "github.com/metacubex/mihomo/rules/wrapper"
)

// Check the exact original predicate including malformed bytes; this rule
// matches labels literally and does not trim a root dot or expand wildcards.
func TestAndroidSuffixPredicate(t *testing.T) {
	check := func(host, sniff, pattern string) {
		t.Helper()
		m := &C.Metadata{Host: host, SniffHost: sniff}
		rule := R.NewDomainSuffix(pattern, "chosen")
		domain, suffix := strings.ToLower(m.RuleHost()), strings.ToLower(pattern)
		want := domain == suffix || strings.HasSuffix(domain, "."+suffix)
		got, adapter := rule.Match(m, C.RuleMatchHelper{})
		if got != want || adapter != "chosen" || rule.Payload() != suffix {
			t.Fatalf("host=%q sniff=%q suffix=%q: got %v, %q; want %v", host, sniff, pattern, got, adapter, want)
		}
	}
	for _, p := range []string{"", "Example.COM", "Example.COM.", ".", "..", ".A", "x\\..y", "*.example", "例子.测试", "İ.Σ", "\xff.", "\x00", strings.Repeat("foo.", 23) + "com"} {
		for _, prefix := range []string{"", ".", "sub.", "sub", "sub..", "例。"} {
			check(prefix+p, "", p)
			check("other.invalid", prefix+p, p)
			check(prefix+p, "other.invalid", p)
		}
	}
	r := rand.New(rand.NewSource(5077))
	draw := func(n int) string {
		b := make([]byte, r.Intn(n))
		r.Read(b)
		return string(b)
	}
	for i := 0; i < 4096; i++ {
		p, h := draw(96), draw(128)
		check(h, "", p)
		check(h, h+"."+p, p)
		check(h+p, "", p)
	}
}

func TestAndroidSuffixOrder(t *testing.T) {
	makeRule := func(kind, pattern, target string) C.RuleWrapper {
		t.Helper()
		rule, err := rules.ParseRule(kind, pattern, target, nil, nil)
		if err != nil {
			t.Fatal(err)
		}
		return W.NewRuleWrapper(rule)
	}
	for _, reverse := range []bool{false, true} {
		first := makeRule("DOMAIN-SUFFIX", "Example.COM", "REJECT")
		second := makeRule("DOMAIN", "X.Example.COM", "DIRECT")
		if reverse {
			first, second = second, first
		}
		lookup := func(m *C.Metadata) string {
			for _, w := range []C.RuleWrapper{first, second} {
				if ok, target := w.Match(m, C.RuleMatchHelper{}); ok {
					return target
				}
			}
			return ""
		}
		m := &C.Metadata{Host: "x.EXAMPLE.com", DNSMode: C.DNSFakeIP}
		if got := lookup(m); got != first.Adapter() || first.HitCount() != 1 || second.HitCount()+second.MissCount() != 0 {
			t.Fatal("first match", got)
		}
		m.SniffHost = "x.example.com."
		if got := lookup(m); got != "" || first.MissCount() != 1 || second.MissCount() != 1 {
			t.Fatal("sniff and trailing dot", got)
		}
		m.Host, m.SniffHost = "else.invalid", "X.example.com"
		first.SetDisabled(true)
		if got := lookup(m); got != second.Adapter() || first.HitCount() != 1 || first.MissCount() != 1 || second.HitCount() != 1 {
			t.Fatal("disabled", got)
		}
	}
}

func BenchmarkAndroidSuffixLongMiss(b *testing.B) {
	m := &C.Metadata{Host: "stream.example.test"}
	rule := R.NewDomainSuffix("a-long-unrelated-suffix.media.example.test", "other")
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if ok, _ := rule.Match(m, C.RuleMatchHelper{}); ok {
			b.Fatal("unexpected match")
		}
	}
}
