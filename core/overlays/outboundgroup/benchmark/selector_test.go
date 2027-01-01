// Run this file directly from the pinned Mihomo module with either overlay.
package benchmark_test

import (
	"context"
	"errors"
	"fmt"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/adapter/provider"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

var dialed = errors.New("test endpoint reached")

type target struct{ *adapter.Proxy }

func (*target) DialContext(context.Context, *C.Metadata) (C.Conn, error) { return nil, dialed }

func BenchmarkSelectorDial(b *testing.B) {
	for _, size := range []int{1, 174, 1000} {
		b.Run(fmt.Sprint(size), func(b *testing.B) {
			nodes := make([]C.Proxy, size)
			for i := range nodes {
				nodes[i] = &target{adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: fmt.Sprintf("synthetic-%04d", i), Type: C.Direct}))}
			}
			hc := provider.NewHealthCheck(nodes, "https://fixture.invalid/204", 2000, 0, true, nil)
			pd, err := provider.NewCompatibleProvider("fixture", nodes, hc)
			if err != nil {
				b.Fatal(err)
			}
			defer pd.Close()
			if err := pd.Initial(); err != nil {
				b.Fatal(err)
			}
			last := nodes[size-1]
			sel, err := outboundgroup.NewSelector(outboundgroup.GroupCommonOption{}, outboundgroup.SelectorOption{DefaultSelected: last.Name()}, nodes[0], []P.ProxyProvider{pd})
			if err != nil || sel.Unwrap(nil, false) != last {
				b.Fatal("wrong initial selection", err)
			}
			md := &C.Metadata{NetWork: C.TCP}
			b.ReportAllocs()
			b.ResetTimer()
			for i := 0; i < b.N; i++ {
				if _, err := sel.DialContext(context.Background(), md); err != dialed {
					b.Fatal("unexpected endpoint", err)
				}
			}
		})
	}
}
