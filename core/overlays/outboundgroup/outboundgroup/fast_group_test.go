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
