package trie_test

import (
	"strings"
	"testing"

	"github.com/metacubex/mihomo/component/trie"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestFastTrieEquivalenceAndEdgeCases(t *testing.T) {
	empty := trie.New[int]()
	assert.Nil(t, empty.Search("www.googleapis.com"))
	assert.Nil(t, empty.Search(""))
	assert.Nil(t, empty.Search("WWW.GOOGLE.COM"))

	tree := trie.New[int]()
	entries := map[string]int{
		"example.com":        1,
		"*.example.com":      2,
		"sub.*.example.com":  3,
		".example.org":       4,
		"+.foo.com":          5,
		"stun.*.*.*":         6,
		"localhost":          7,
		"mijia cloud":        8,
		"a.b.c.d.e.f.g.h.i.j.k.l.m.n.o.p.q.r.com": 9,
		".long.com":          10,
	}
	for k, v := range entries {
		require.NoError(t, tree.Insert(k, v))
	}

	longLabel := strings.Repeat("a", 60)
	longDomain := strings.ToUpper(strings.Repeat(longLabel+".", 5) + "long.com")
	require.Greater(t, len(longDomain), 256)

	cases := []struct {
		domain string
		want   int
		found  bool
	}{
		{"example.com", 1, true},
		{"EXAMPLE.COM", 1, true},
		{"Sub.Example.COM", 2, true},
		{"sub.Bar.EXAMPLE.com", 3, true},
		{"a.example.org", 4, true},
		{"A.B.EXAMPLE.ORG", 4, true},
		{"example.org", 0, false},
		{"foo.com", 5, true},
		{"BAR.FOO.COM", 5, true},
		{"stun.a.b.c", 6, true},
		{"LOCALHOST", 7, true},
		{"Mijia Cloud", 8, true},
		{"A.B.C.D.E.F.G.H.I.J.K.L.M.N.O.P.Q.R.COM", 9, true},
		{longDomain, 10, true},
		// Valid literal "+" first segment matches wildcard patterns identically to upstream ValidAndSplitDomain.
		{"+.example.com", 2, true},
		{"+.foo.com", 5, true},
		// Invalid queries matching ValidAndSplitDomain + parts[0] == "" rejection
		{"", 0, false},
		{".", 0, false},
		{"example.com.", 0, false},
		{".example.com", 0, false},
		{" example.com", 0, false},
		{"example.com\t", 0, false},
		{"\u00a0example.com", 0, false},
		{"example.com\u00a0", 0, false},
		{"a..example.com", 0, false},
		{"a*b.example.com", 0, false},
		{"a+b.example.com", 0, false},
		{"a.+.example.com", 0, false},
		{"+", 0, false},
	}

	for _, tc := range cases {
		node := tree.Search(tc.domain)
		if tc.found {
			if assert.NotNil(t, node, tc.domain) {
				assert.Equal(t, tc.want, node.Data(), tc.domain)
			}
		} else {
			assert.Nil(t, node, tc.domain)
		}
	}

	// Zero-allocation verification on empty, lowercase, uppercase, and wildcard DomainSet lookups.
	assert.Zero(t, testing.AllocsPerRun(100, func() {
		_ = empty.Search("www.googleapis.com")
	}))
	assert.Zero(t, testing.AllocsPerRun(100, func() {
		_ = tree.Search("sub.bar.example.com")
	}))
	assert.Zero(t, testing.AllocsPerRun(100, func() {
		_ = tree.Search("Sub.Bar.EXAMPLE.COM")
	}))

	var builder trie.DomainSetBuilder
	require.NoError(t, builder.Insert("+.example.com"))
	require.NoError(t, builder.Insert("stun.*.*.*"))
	require.NoError(t, builder.Insert("*.googleapis.com"))
	ds := builder.Build()
	assert.True(t, ds.Has("stun.a.b.c"))
	assert.Zero(t, testing.AllocsPerRun(100, func() {
		_ = ds.Has("stun.a.b.c")
	}))
}

func BenchmarkDomainTrieSearchEmpty(b *testing.B) {
	empty := trie.New[int]()
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if empty.Search("www.googleapis.com") != nil {
			b.Fatal("unexpected hit")
		}
	}
}

func BenchmarkDomainTrieSearchPopulatedLower(b *testing.B) {
	tree := trie.New[int]()
	for _, d := range []string{"example.com", "*.example.com", "sub.*.example.com", "+.googleapis.com", ".org"} {
		_ = tree.Insert(d, 1)
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if tree.Search("sub.bar.example.com") == nil {
			b.Fatal("expected hit")
		}
	}
}

func BenchmarkDomainTrieSearchPopulatedUpper(b *testing.B) {
	tree := trie.New[int]()
	for _, d := range []string{"example.com", "*.example.com", "sub.*.example.com", "+.googleapis.com", ".org"} {
		_ = tree.Insert(d, 1)
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if tree.Search("Sub.Bar.EXAMPLE.COM") == nil {
			b.Fatal("expected hit")
		}
	}
}

func BenchmarkDomainSetHasWildcard(b *testing.B) {
	var builder trie.DomainSetBuilder
	_ = builder.Insert("+.example.com")
	_ = builder.Insert("stun.*.*.*")
	_ = builder.Insert("*.googleapis.com")
	ds := builder.Build()
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if !ds.Has("stun.a.b.c") {
			b.Fatal("expected hit")
		}
	}
}
