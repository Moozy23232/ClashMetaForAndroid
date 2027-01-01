package verify

import (
	"fmt"
	"net/netip"
	"testing"

	"github.com/metacubex/mihomo/component/fakeip"
)

func BenchmarkMapping(b *testing.B) {
	addresses := make([]netip.Addr, 8192)
	hosts := make([]string, len(addresses))
	ip := netip.MustParseAddr("198.18.0.4")
	for i := range addresses {
		addresses[i], hosts[i] = ip, fmt.Sprintf("node-%04d.invalid", i)
		ip = ip.Next()
	}
	b.Run("insert", func(b *testing.B) {
		m := enhancer()
		for i := 0; i < 4096; i++ {
			m.InsertHostByIP(addresses[i], hosts[i])
		}
		b.ReportAllocs()
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			k := (i + 4096) % len(hosts)
			m.InsertHostByIP(addresses[k], hosts[k])
		}
	})
	b.Run("hit", func(b *testing.B) {
		m := enhancer()
		for i := 0; i < 4096; i++ {
			m.InsertHostByIP(addresses[i], hosts[i])
		}
		b.ReportAllocs()
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			k := (i * 1951) % 4096
			if v, ok := m.FindHostByIP(addresses[k]); !ok || v != hosts[k] {
				b.Fatal("miss")
			}
		}
	})
	b.Run("clone", func(b *testing.B) {
		a, d := enhancer(), enhancer()
		for i := 0; i < 4096; i++ {
			a.InsertHostByIP(addresses[i], hosts[i])
		}
		b.ReportAllocs()
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			d.PatchFrom(a)
		}
	})
	b.Run("lookup", func(b *testing.B) {
		p, err := fakeip.New(fakeip.Options{IPNet: netip.MustParsePrefix("2001:db8::/64"), Size: 4096})
		if err != nil {
			b.Fatal(err)
		}
		for i := 0; i < 4096; i++ {
			p.Lookup(hosts[i])
		}
		b.ReportAllocs()
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			if !p.Lookup(hosts[(i+4096)%len(hosts)]).IsValid() {
				b.Fatal("no address")
			}
		}
	})
}
