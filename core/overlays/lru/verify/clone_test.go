package verify

import (
	"fmt"
	"net/netip"
	"sync"
	"testing"

	"github.com/metacubex/mihomo/component/fakeip"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/dns"
)

func enhancer() *dns.ResolverEnhancer {
	return dns.NewEnhancer(dns.EnhancerConfig{EnhancedMode: C.DNSMapping})
}

var refIP = netip.MustParseAddr("192.0.2.1")

func TestLateResult(t *testing.T) {
	a, b := enhancer(), enhancer()
	a.InsertHostByIP(refIP, "before.invalid")
	b.PatchFrom(a)
	a.InsertHostByIP(refIP, "late.invalid")
	if v, hit := b.FindHostByIP(refIP); !hit || v != "before.invalid" {
		t.Fatalf("late result crossed snapshot: %q", v)
	}
}
func TestEviction(t *testing.T) {
	a, b := enhancer(), enhancer()
	first := netip.MustParseAddr("198.18.0.1")
	ip := first
	for i := 0; i < 4096; i++ {
		a.InsertHostByIP(ip, fmt.Sprintf("original-%d.invalid", i))
		ip = ip.Next()
	}
	b.PatchFrom(a)
	b.InsertHostByIP(ip, "new.invalid")
	if _, ok := b.FindHostByIP(first); ok {
		t.Fatal("no eviction")
	}
	if v, hit := a.FindHostByIP(first); !hit || v != "original-0.invalid" {
		t.Fatalf("eviction overwrote original mapping: %q", v)
	}
}
func TestMemoryPool(t *testing.T) {
	for _, prefix := range []string{"198.18.0.0/16", "2001:db8::/64"} {
		t.Run(prefix, func(t *testing.T) {
			opts := fakeip.Options{IPNet: netip.MustParsePrefix(prefix), Size: 2}
			a, err := fakeip.New(opts)
			if err != nil {
				t.Fatal(err)
			}
			b, err := fakeip.New(opts)
			if err != nil {
				t.Fatal(err)
			}
			first := a.Lookup("one.invalid")
			a.Lookup("two.invalid")
			b.CloneFrom(a)
			third := b.Lookup("third.invalid")
			if first == third {
				t.Fatal("address reuse not expected")
			}
			if v, ok := a.LookBack(first); !ok || v != "one.invalid" {
				t.Errorf("wrong reverse mapping %q", v)
			}
			if v := a.Lookup("ONE.invalid"); v != first {
				t.Errorf("wrong forward mapping %s", v)
			}
			if v, ok := b.LookBack(third); !ok || v != "third.invalid" {
				t.Fatal("new pool forgot new mapping")
			}
			if _, ok := b.LookBack(first); ok {
				t.Fatal("new pool still has evicted address")
			}
		})
	}
}
func TestOverlap(t *testing.T) {
	a, b := enhancer(), enhancer()
	a.InsertHostByIP(refIP, "before.invalid")
	b.PatchFrom(a)
	start := make(chan struct{})
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		<-start
		for i := 0; i < 3000; i++ {
			a.InsertHostByIP(refIP, "late.invalid")
		}
	}()
	go func() {
		defer wg.Done()
		<-start
		for i := 0; i < 3000; i++ {
			b.FindHostByIP(refIP)
		}
	}()
	close(start)
	wg.Wait()
}
