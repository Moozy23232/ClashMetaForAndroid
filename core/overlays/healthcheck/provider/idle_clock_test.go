package provider

import (
	"context"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
)

// Drive the real provider and check queue, replacing only the network operation.
type clockProxy struct {
	*adapter.Proxy
	calls      atomic.Int64
	holdSecond chan struct{}
}

func (p *clockProxy) URLTest(ctx context.Context, _ string, _ utils.IntRanges[uint16]) (uint16, error) {
	if p.calls.Add(1) == 2 && p.holdSecond != nil {
		select {
		case <-ctx.Done():
			return 0, ctx.Err()
		case <-p.holdSecond:
		}
	}
	return 10, nil
}
func clockFixture(t *testing.T, period uint, lazy bool) (*CompatibleProvider, *HealthCheck, *clockProxy) {
	t.Helper()
	node := &clockProxy{Proxy: adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: "fixture", Type: C.Direct}))}
	nodes := []C.Proxy{node}
	hc := NewHealthCheck(nodes, "https://example.invalid/a", 30000, period, lazy, nil)
	p, err := NewCompatibleProvider("fixture", nodes, hc)
	if err != nil {
		t.Fatal(err)
	}
	return p, hc, node
}
func (p *clockProxy) expect(t *testing.T, elapsed time.Duration, want int64) {
	t.Helper()
	time.Sleep(elapsed)
	synctest.Wait()
	if got := p.calls.Load(); got != want {
		t.Fatalf("after %v got %d probes, want %d", elapsed, got, want)
	}
}

func TestAndroidHealthIdleAndResume(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p, hc, node := clockFixture(t, 300, true)
		defer p.Close()
		if err := p.Initial(); err != nil {
			t.Fatal(err)
		}
		node.expect(t, 0, 1)
		c := hc.clock.Load()
		if c == nil || c.stamp.Load() != 0 {
			t.Fatal("unused provider armed a timer")
		}
		node.expect(t, time.Hour+time.Second, 1)
		p.Touch()
		for i := 0; i < 4; i++ {
			node.expect(t, time.Minute, 1)
			p.Touch()
		}
		node.expect(t, 59*time.Second-time.Nanosecond, 1)
		node.expect(t, time.Nanosecond, 2)
		if c.stamp.Load() != 0 {
			t.Fatal("clock did not retire after the last check")
		}
		node.expect(t, 6*time.Hour, 2)
		p.HealthCheck()
		node.expect(t, 0, 3)
		if c.stamp.Load() != 0 {
			t.Fatal("manual check scheduled periodic work")
		}
		time.Sleep(time.Second)
		p.Touch()
		node.expect(t, 299*time.Second, 4)
		time.Sleep(time.Second)
		p.Touch()
		p.Close()
		p.Touch()
		node.expect(t, time.Hour, 4)
		if hc.clock.Load() != nil {
			t.Fatal("closed provider still accepts touches")
		}
	})
}

func TestAndroidHealthStrictIntervalAndExtraURL(t *testing.T) {
	for _, lazy := range []bool{true, false} {
		synctest.Test(t, func(t *testing.T) {
			p, _, node := clockFixture(t, 0, lazy)
			defer p.Close()
			p.RegisterHealthCheckTask("https://example.invalid/b", nil, "", 4)
			p.Touch()
			if err := p.Initial(); err != nil {
				t.Fatal(err)
			}
			node.expect(t, 0, 2)
			p.Touch()
			if !lazy {
				node.expect(t, 12*time.Second, 8)
				return
			}
			// At equality upstream uses a strict elapsed < interval.
			node.expect(t, 4*time.Second, 2)
			time.Sleep(time.Nanosecond)
			p.Touch()
			node.expect(t, 4*time.Second-time.Nanosecond, 4)
			node.expect(t, time.Hour, 4)
		})
	}
}

func TestAndroidHealthTouchDuringCheck(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p, hc, node := clockFixture(t, 4, true)
		defer p.Close()
		node.holdSecond = make(chan struct{})
		if err := p.Initial(); err != nil {
			t.Fatal(err)
		}
		node.expect(t, time.Second, 1)
		p.Touch()
		node.expect(t, 3*time.Second, 2)
		time.Sleep(time.Second)
		p.Touch()
		close(node.holdSecond)
		node.expect(t, 0, 2)
		node.expect(t, 3*time.Second, 3)
		if hc.clock.Load().stamp.Load() != 0 {
			t.Fatal("clock still active")
		}
	})
}

func TestAndroidHealthCloseConcurrent(t *testing.T) {
	for n := 0; n < 8; n++ {
		p, hc, _ := clockFixture(t, 300, true)
		if err := p.Initial(); err != nil {
			t.Fatal(err)
		}
		var wg sync.WaitGroup
		for j := 0; j < 8; j++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for i := 0; i < 200; i++ {
					p.Touch()
				}
			}()
		}
		p.Close()
		wg.Wait()
		if hc.clock.Load() != nil {
			t.Fatal("close raced with startup")
		}
	}
}

func BenchmarkAndroidHealthTouch(b *testing.B) {
	hc := NewHealthCheck(nil, "https://example.invalid/", 1000, 300, true, nil)
	hc.process()
	defer hc.close()
	hc.touch()
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		hc.touch()
	}
}
