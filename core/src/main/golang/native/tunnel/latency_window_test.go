package tunnel

import (
	"context"
	"fmt"
	"sync"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
)

// A wrapper can inherit the optimized method while exposing different
// observations from ExtraDelayHistories. The public API remains authoritative.
type overrideDelayHistory struct{ *adapter.Proxy }

func (p *overrideDelayHistory) ExtraDelayHistories() map[string]C.ProxyState {
	return map[string]C.ProxyState{"test": {Alive: true, History: []C.DelayHistory{{Delay: 71}}}}
}

func TestDelayProjectionDoesNotBypassWrapper(t *testing.T) {
	p := &overrideDelayHistory{adapter.NewProxy(outbound.NewDirect())}
	if u, v := (checkTargets{}).sample(p); u != "test" || v != 71 {
		t.Fatalf("got %s %d", u, v)
	}
}

func TestConcurrentReadersAndProbes(t *testing.T) {
	p := adapter.NewProxy(outbound.NewDirect())
	if _, ok := any(p).(interface{ SampleDelayForURL(string) (string, int) }); !ok {
		t.Skip("requires the Android adapter overlay")
	}
	const key = "://invalid" // URLTest returns before opening any socket.
	if _, err := p.URLTest(context.Background(), key, nil); err == nil {
		t.Fatal("unexpected successful invalid URL")
	}
	start := make(chan struct{})
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(reader bool) {
			defer wg.Done()
			<-start
			for j := 0; j < 120; j++ {
				if reader {
					_ = p.LastDelayForTestUrl(key)
					if _, v := (checkTargets{}).sample(p); v != 65535 {
						t.Errorf("invalid sample %v", v)
						break
					}
				} else {
					_, _ = p.URLTest(context.Background(), key, nil)
				}
			}
		}(i%2 == 0)
	}
	close(start)
	wg.Wait()
	if l := len(p.DelayHistoryForTestUrl(key)); l != 10 {
		t.Fatalf("wrong number of records %v", l)
	}
}

func BenchmarkConvertTestedGroup(b *testing.B) {
	const url = "://invalid" // Run the real URLTest completion path without any network.
	nodes := make([]C.Proxy, 174)
	targets := make(checkTargets, len(nodes))
	for i := range nodes {
		p := adapter.NewProxy(outbound.NewDirect())
		nodes[i], targets[p] = p, url
		for _, key := range []string{url, "://second", "://third"} {
			for j := 0; j < 10; j++ {
				if _, err := p.URLTest(context.Background(), key, nil); err == nil {
					b.Fatal("invalid URL accepted")
				}
			}
		}
	}
	for _, known := range []bool{false, true} {
		var checks checkTargets
		if known {
			checks = targets
		}
		b.Run(fmt.Sprintf("known=%v", known), func(b *testing.B) {
			b.ReportAllocs()
			for j := 0; j < b.N; j++ {
				if got := convertProxies(nodes, checks, nil); len(got) != len(nodes) || got[0].Delay != 65535 {
					b.Fatal("incorrect delay")
				}
			}
		})
	}
}
