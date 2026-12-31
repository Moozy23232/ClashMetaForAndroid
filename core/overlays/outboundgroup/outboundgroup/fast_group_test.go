package outboundgroup

import (
	"fmt"
	"sync"
	"sync/atomic"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

type fakeGroupProvider struct {
	P.ProxyProvider
	version atomic.Uint32
	proxies atomic.Pointer[[]C.Proxy]
}

func (f *fakeGroupProvider) Touch()                {}
func (f *fakeGroupProvider) Version() uint32       { return f.version.Load() }
func (f *fakeGroupProvider) Proxies() []C.Proxy    { return *f.proxies.Load() }
func (f *fakeGroupProvider) VehicleType() P.VehicleType { return P.Compatible }

type namedTestProxy struct {
	C.Proxy
	name string
}

func (n *namedTestProxy) Name() string { return n.name }

func makeTestSelector(n int) (*Selector, *fakeGroupProvider, []string) {
	list := make([]C.Proxy, n)
	names := make([]string, n)
	for i := 0; i < n; i++ {
		name := fmt.Sprintf("Node-%03d", i)
		names[i] = name
		list[i] = &namedTestProxy{Proxy: adapter.NewProxy(outbound.NewDirect()), name: name}
	}
	pd := &fakeGroupProvider{}
	pd.version.Store(1)
	pd.proxies.Store(&list)
	fallback := adapter.NewProxy(outbound.NewReject())
	sel, err := NewSelector(GroupCommonOption{Name: "Proxy"}, SelectorOption{DefaultSelected: names[n-1]}, fallback, []P.ProxyProvider{pd})
	if err != nil {
		panic(err)
	}
	return sel, pd, names
}

func TestSelectorLockFreeCacheAndConcurrentSwitch(t *testing.T) {
	sel, pd, names := makeTestSelector(120)
	if got := sel.Now(); got != names[119] {
		t.Fatalf("initial Now=%q want %q", got, names[119])
	}
	if allocs := testing.AllocsPerRun(100, func() {
		_ = sel.Unwrap(nil, false)
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs on cached Selector.Unwrap, got %v", allocs)
	}

	// Switching selection and bumping provider version must stay race-free and accurate.
	var wg sync.WaitGroup
	for g := 0; g < 6; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				_ = sel.Unwrap(nil, true)
				if id == 0 && i%20 == 0 {
					sel.ForceSet(names[(i/20)%len(names)])
				}
				if id == 1 && i%40 == 0 {
					pd.version.Add(1)
				}
			}
		}(g)
	}
	wg.Wait()
	sel.ForceSet(names[5])
	if got := sel.Now(); got != names[5] {
		t.Fatalf("post-switch Now=%q want %q", got, names[5])
	}
}

func BenchmarkSelectorUnwrapParallel(b *testing.B) {
	sel, _, _ := makeTestSelector(200)
	_ = sel.Unwrap(nil, false)
	b.ReportAllocs()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			if sel.Unwrap(nil, false) == nil {
				b.Fatal("nil proxy")
			}
		}
	})
}

func TestIsLikelyDomainHostAndGetKey(t *testing.T) {
	if !isLikelyDomainHost("api.example.com") || !isLikelyDomainHost("EXAMPLE.IO") {
		t.Fatal("expected domains to be classified as likely domain hosts")
	}
	for _, nonDomain := range []string{"", "192.0.2.1", "2001:db8::1", "fe80::1%eth0"} {
		if isLikelyDomainHost(nonDomain) {
			t.Fatalf("unexpected domain classification for %q", nonDomain)
		}
	}
	mDomain := &C.Metadata{Host: "sub.api.example.com"}
	if got := getKey(mDomain); got != "example.com" {
		t.Fatalf("getKey(domain)=%q want example.com", got)
	}
	mIPv4 := &C.Metadata{Host: "198.51.100.7"}
	if got := getKey(mIPv4); got != "198.51.100.7" {
		t.Fatalf("getKey(ipv4)=%q", got)
	}
	mIPv6 := &C.Metadata{Host: "2001:db8::1"}
	if got := getKey(mIPv6); got != "2001:db8::1" {
		t.Fatalf("getKey(ipv6)=%q", got)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if getKey(mIPv4) != "198.51.100.7" {
			t.Fatal("bad ipv4 key")
		}
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs on getKey(ipv4), got %v", allocs)
	}
}

func TestFallbackURLTestSelectorConcurrentRaceFree(t *testing.T) {
	list := make([]C.Proxy, 6)
	names := make([]string, 6)
	for i := range list {
		names[i] = fmt.Sprintf("Node-%d", i)
		list[i] = &namedTestProxy{Proxy: adapter.NewProxy(outbound.NewDirect()), name: names[i]}
	}
	pd := &fakeGroupProvider{}
	pd.version.Store(1)
	pd.proxies.Store(&list)
	empty := adapter.NewProxy(outbound.NewReject())
	fb, err := NewFallback(GroupCommonOption{Name: "FB"}, FallbackOption{}, empty, []P.ProxyProvider{pd})
	if err != nil {
		t.Fatal(err)
	}
	ut, err := NewURLTest(GroupCommonOption{Name: "UT"}, URLTestOption{}, empty, []P.ProxyProvider{pd})
	if err != nil {
		t.Fatal(err)
	}
	sel, err := NewSelector(GroupCommonOption{Name: "SEL"}, SelectorOption{DefaultSelected: names[0]}, empty, []P.ProxyProvider{pd})
	if err != nil {
		t.Fatal(err)
	}

	var wg sync.WaitGroup
	for g := 0; g < 6; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 100; i++ {
				n := names[(i+id)%len(names)]
				fb.ForceSet(n)
				_ = fb.Unwrap(nil, false)
				ut.ForceSet(n)
				_ = ut.Unwrap(nil, false)
				sel.ForceSet(n)
				_ = sel.Unwrap(nil, false)
				if i%25 == 0 {
					_, _ = fb.MarshalJSON()
					_, _ = ut.MarshalJSON()
					_, _ = sel.MarshalJSON()
				}
			}
		}(g)
	}
	wg.Wait()
}

func BenchmarkLoadBalanceConsistentHashDomain(b *testing.B) {
	list := make([]C.Proxy, 16)
	for i := range list {
		list[i] = &namedTestProxy{Proxy: adapter.NewProxy(outbound.NewDirect()), name: fmt.Sprintf("Node-%02d", i)}
	}
	pd := &fakeGroupProvider{}
	pd.version.Store(1)
	pd.proxies.Store(&list)
	lb, err := NewLoadBalance(GroupCommonOption{Name: "LB"}, LoadBalanceOption{Strategy: "consistent-hashing"}, adapter.NewProxy(outbound.NewReject()), []P.ProxyProvider{pd})
	if err != nil {
		b.Fatal(err)
	}
	meta := &C.Metadata{Host: "api.example.com"}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if lb.Unwrap(meta, false) == nil {
			b.Fatal("nil proxy")
		}
	}
}

func BenchmarkLoadBalanceRoundRobinParallel(b *testing.B) {
	list := make([]C.Proxy, 16)
	for i := range list {
		list[i] = &namedTestProxy{Proxy: adapter.NewProxy(outbound.NewDirect()), name: fmt.Sprintf("Node-%02d", i)}
	}
	pd := &fakeGroupProvider{}
	pd.version.Store(1)
	pd.proxies.Store(&list)
	lb, err := NewLoadBalance(GroupCommonOption{Name: "RR"}, LoadBalanceOption{Strategy: "round-robin"}, adapter.NewProxy(outbound.NewReject()), []P.ProxyProvider{pd})
	if err != nil {
		b.Fatal(err)
	}
	b.ReportAllocs()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			if lb.Unwrap(nil, true) == nil {
				b.Fatal("nil proxy")
			}
		}
	})
}
