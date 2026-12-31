package tunnel

import (
	"fmt"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
)

func makeBenchProxies(n int) []C.Proxy {
	list := make([]C.Proxy, n)
	for i := 0; i < n; i++ {
		d := outbound.NewDirect()
		p := adapter.NewProxy(d)
		list[i] = &namedBenchProxy{Proxy: p, name: fmt.Sprintf("Node-%03d", i)}
	}
	return list
}

type namedBenchProxy struct {
	C.Proxy
	name string
}

func (n *namedBenchProxy) Name() string { return n.name }

func (n *namedBenchProxy) SampleDelayForURL(target string) (string, int) {
	if s, ok := n.Proxy.(interface{ SampleDelayForURL(string) (string, int) }); ok {
		return s.SampleDelayForURL(target)
	}
	return C.DefaultTestURL, 0
}

func TestConvertProxiesSlabAllocation(t *testing.T) {
	proxies := makeBenchProxies(20)
	got := convertProxies(proxies, nil, nil)
	if len(got) != 20 {
		t.Fatalf("len=%d want 20", len(got))
	}
	if got[0].Name != "Node-000" || got[19].Name != "Node-019" || got[0].Type != "Direct" || got[0].IsGroup {
		t.Fatalf("unexpected proxy entry: %+v / %+v", got[0], got[19])
	}
	allocs := testing.AllocsPerRun(50, func() {
		_ = convertProxies(proxies, nil, nil)
	})
	// 2 allocations for result/backing slabs; SampleDelayForURL is zero-alloc.
	if allocs > 3 {
		t.Fatalf("expected slab allocation (<=3 allocs for 20 proxies), got %v", allocs)
	}
}

func BenchmarkConvertProxies(b *testing.B) {
	proxies := makeBenchProxies(200)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		res := convertProxies(proxies, nil, nil)
		if len(res) != 200 {
			b.Fatal("bad length")
		}
	}
}
