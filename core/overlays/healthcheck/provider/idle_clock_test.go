package provider

import (
	"context"
	"runtime"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	matomic "github.com/metacubex/mihomo/common/atomic"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
)

type countingProxy struct {
	*adapter.Proxy
	calls atomic.Int64
	hold  time.Duration
}

func newCountingProxy(name string, hold time.Duration) *countingProxy {
	base := outbound.NewBase(outbound.BaseOption{Name: name, Type: C.Direct})
	return &countingProxy{
		Proxy: adapter.NewProxy(base),
		hold:  hold,
	}
}

func (p *countingProxy) URLTest(ctx context.Context, _ string, _ utils.IntRanges[uint16]) (uint16, error) {
	if p.hold > 0 {
		select {
		case <-time.After(p.hold):
		case <-ctx.Done():
			return 0, ctx.Err()
		}
	}
	p.calls.Add(1)
	return 18, nil
}

func TestLazyHealthCheckSleepsUntilTouchedAndKeepsGrid(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := newCountingProxy("node-a", 0)
		// singleDo caches for 1s; use a 10s interval so every scheduled tick executes.
		hc := NewHealthCheck([]C.Proxy{p}, "https://cp.cloudflare.com/generate_204", 2000, 10, true, nil)
		defer hc.close()

		go hc.process()
		synctest.Wait()
		// Initial startup check runs once, while periodic timer stays asleep.
		if got := p.calls.Load(); got != 1 {
			t.Fatalf("startup calls = %d, want 1", got)
		}
		if hc.clock.active.Load() {
			t.Fatal("untouched lazy HealthCheck should not arm periodic timer")
		}

		// Two hours of standby with zero traffic: zero periodic wakeups or checks.
		time.Sleep(2*time.Hour + 3*time.Second)
		synctest.Wait()
		if got := p.calls.Load(); got != 1 {
			t.Fatalf("idle calls = %d, want 1", got)
		}
		if hc.clock.active.Load() {
			t.Fatal("clock became active without touch")
		}

		// Touch at +3s into a 10s grid bucket -> must fire at the +10s grid mark (7s later).
		hc.touch()
		hc.touch()
		synctest.Wait()
		if !hc.clock.active.Load() {
			t.Fatal("clock should be active after touch")
		}
		time.Sleep(6900 * time.Millisecond)
		synctest.Wait()
		if got := p.calls.Load(); got != 1 {
			t.Fatalf("fired early before 10s grid boundary: calls = %d", got)
		}

		time.Sleep(100 * time.Millisecond)
		synctest.Wait()
		if got := p.calls.Load(); got != 2 {
			t.Fatalf("grid check calls = %d, want 2", got)
		}
		// Immediately returns to sleep with no extra empty-interval wakeup.
		if hc.clock.active.Load() {
			t.Fatal("clock remained active after consuming the latest touch")
		}

		// Another idle hour produces zero checks.
		time.Sleep(time.Hour)
		synctest.Wait()
		if got := p.calls.Load(); got != 2 {
			t.Fatalf("post-sleep calls = %d, want 2", got)
		}
	})
}

func TestTouchDuringCheckAndAtSleepBoundary(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := newCountingProxy("node-b", 400*time.Millisecond)
		hc := NewHealthCheck([]C.Proxy{p}, "https://cp.cloudflare.com/generate_204", 2000, 5, true, nil)
		defer hc.close()

		origin := time.Now()
		go hc.process()
		time.Sleep(500 * time.Millisecond)
		synctest.Wait()
		if got := p.calls.Load(); got != 1 {
			t.Fatalf("initial calls = %d, want 1", got)
		}

		for round := 0; round < 30; round++ {
			before := p.calls.Load()
			// Anchor each round cleanly at origin + (round*10 + 2)s so the boundary check
			// always fires at +5s..+5.4s and half the goroutines touch mid-check at +5.2s.
			base := origin.Add(time.Duration(round*10) * time.Second)
			time.Sleep(time.Until(base.Add(2 * time.Second)))
			hc.touch()
			var wg sync.WaitGroup
			for i := 0; i < 16; i++ {
				wg.Add(1)
				go func(id int) {
					defer wg.Done()
					if id%2 == 0 {
						time.Sleep(time.Until(base.Add(5 * time.Second)))
					} else {
						time.Sleep(time.Until(base.Add(5200 * time.Millisecond)))
					}
					runtime.Gosched()
					hc.touch()
				}(i)
			}
			wg.Wait()
			// Wait past both the +5s check and the follow-up +10s check.
			time.Sleep(time.Until(base.Add(10*time.Second + 700*time.Millisecond)))
			synctest.Wait()
			if got := p.calls.Load(); got != before+2 {
				t.Fatalf("round %d calls = %d, want %d", round, got, before+2)
			}
			if hc.clock.active.Load() {
				t.Fatalf("round %d clock did not sleep after follow-up check", round)
			}
		}
	})
}

func TestEagerNonLazyAndPreProcessTouchAndClose(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		// Pre-process touch on a lazy checker + interval adopted via registerHealthCheckTask.
		lazyProxy := newCountingProxy("lazy-node", 0)
		lazyHC := NewHealthCheck([]C.Proxy{lazyProxy}, "https://cp.cloudflare.com/generate_204", 2000, 0, true, nil)
		lazyHC.registerHealthCheckTask("https://www.gstatic.com/generate_204", nil, "", 4)
		lazyHC.touch()
		go lazyHC.process()
		synctest.Wait()
		if !lazyHC.clock.active.Load() {
			t.Fatal("pre-process touch should arm lazy clock once process() starts")
		}
		time.Sleep(4 * time.Second)
		synctest.Wait()
		// Initial check (2 URLs) + 4s scheduled check (2 URLs) = 4 URLTest calls.
		if got := lazyProxy.calls.Load(); got != 4 {
			t.Fatalf("lazy calls = %d, want 4", got)
		}
		if lazyHC.clock.active.Load() {
			t.Fatal("lazy clock should sleep after consuming pre-process touch")
		}
		lazyHC.close()
		lazyHC.touch()
		synctest.Wait()
		if lazyHC.clock.active.Load() {
			t.Fatal("closed HealthCheck must not re-arm")
		}

		// Non-lazy checker runs every interval without any touch().
		eagerProxy := newCountingProxy("eager-node", 0)
		eagerHC := NewHealthCheck([]C.Proxy{eagerProxy}, "https://cp.cloudflare.com/generate_204", 2000, 4, false, nil)
		go eagerHC.process()
		time.Sleep(12*time.Second + 100*time.Millisecond)
		synctest.Wait()
		eagerHC.close()
		synctest.Wait()
		if got := eagerProxy.calls.Load(); got != 4 {
			t.Fatalf("eager calls = %d, want 4 (initial + 3 ticks)", got)
		}
	})
}

func TestScreenSuspendStopsLazyAndNonLazyTimers(t *testing.T) {
	defer SetScreenSuspended(false)
	synctest.Test(t, func(t *testing.T) {
		SetScreenSuspended(false)
		lazyProxy := newCountingProxy("lazy-suspend", 0)
		lazyHC := NewHealthCheck([]C.Proxy{lazyProxy}, "https://cp.cloudflare.com/generate_204", 2000, 10, true, nil)
		eagerProxy := newCountingProxy("eager-suspend", 0)
		eagerHC := NewHealthCheck([]C.Proxy{eagerProxy}, "https://cp.cloudflare.com/generate_204", 2000, 10, false, nil)
		defer lazyHC.close()
		defer eagerHC.close()

		go lazyHC.process()
		go eagerHC.process()
		synctest.Wait()
		if lazyProxy.calls.Load() != 1 || eagerProxy.calls.Load() != 1 {
			t.Fatalf("startup calls = (%d, %d), want (1, 1)", lazyProxy.calls.Load(), eagerProxy.calls.Load())
		}

		// Screen turns off while timers are armed.
		lazyHC.touch()
		synctest.Wait()
		if !lazyHC.clock.active.Load() || !eagerHC.clock.active.Load() {
			t.Fatal("expected both clocks armed before suspend")
		}
		SetScreenSuspended(true)
		synctest.Wait()
		if lazyHC.clock.active.Load() || eagerHC.clock.active.Load() {
			t.Fatal("expected zero armed timers while screen is suspended")
		}

		// Over 10 intervals with repeated lazy touch() calls, zero periodic probes fire.
		for i := 0; i < 10; i++ {
			time.Sleep(10 * time.Second)
			lazyHC.touch()
			synctest.Wait()
		}
		if lazyProxy.calls.Load() != 1 || eagerProxy.calls.Load() != 1 {
			t.Fatalf("suspended periodic calls = (%d, %d), want (1, 1)", lazyProxy.calls.Load(), eagerProxy.calls.Load())
		}

		// Direct failover check() must still run while suspended.
		eagerHC.check()
		synctest.Wait()
		if eagerProxy.calls.Load() != 2 {
			t.Fatalf("direct failover check calls = %d, want 2", eagerProxy.calls.Load())
		}

		// Move past singleDo's 1s coalescing window before unlocking so the
		// resume catch-up probe is not deduplicated with the failover check above.
		time.Sleep(2 * time.Second)
		synctest.Wait()
		if lazyProxy.calls.Load() != 1 || eagerProxy.calls.Load() != 2 {
			t.Fatalf("pre-resume suspended calls = (%d, %d), want (1, 2)", lazyProxy.calls.Load(), eagerProxy.calls.Load())
		}

		// Screen turns on: single coalesced catch-up check runs on both, then resumes.
		SetScreenSuspended(false)
		synctest.Wait()
		if lazyProxy.calls.Load() != 2 || eagerProxy.calls.Load() != 3 {
			t.Fatalf("resume catch-up calls = (%d, %d), want (2, 3)", lazyProxy.calls.Load(), eagerProxy.calls.Load())
		}
		if lazyHC.clock.active.Load() {
			t.Fatal("lazy clock should return to sleep after catch-up check")
		}
		if !eagerHC.clock.active.Load() {
			t.Fatal("eager clock should re-arm after screen-on")
		}

		// Next interval fires only for eager, while lazy remains asleep.
		time.Sleep(8 * time.Second)
		synctest.Wait()
		if lazyProxy.calls.Load() != 2 || eagerProxy.calls.Load() != 4 {
			t.Fatalf("post-resume calls = (%d, %d), want (2, 4)", lazyProxy.calls.Load(), eagerProxy.calls.Load())
		}

		// Starting a HealthCheck while already suspended defers its initial probe until unlock.
		SetScreenSuspended(true)
		deferredProxy := newCountingProxy("deferred-suspend", 0)
		deferredHC := NewHealthCheck([]C.Proxy{deferredProxy}, "https://cp.cloudflare.com/generate_204", 2000, 10, false, nil)
		defer deferredHC.close()
		go deferredHC.process()
		time.Sleep(30 * time.Second)
		synctest.Wait()
		if deferredProxy.calls.Load() != 0 {
			t.Fatalf("suspended startup calls = %d, want 0", deferredProxy.calls.Load())
		}
		SetScreenSuspended(false)
		synctest.Wait()
		if deferredProxy.calls.Load() != 1 {
			t.Fatalf("deferred startup calls after resume = %d, want 1", deferredProxy.calls.Load())
		}
	})
}

func BenchmarkHealthCheckTouch(b *testing.B) {
	p := newCountingProxy("bench-node", 0)
	hc := NewHealthCheck([]C.Proxy{p}, "https://cp.cloudflare.com/generate_204", 2000, 300, true, nil)
	go hc.process()
	defer hc.close()
	hc.touch()
	b.ReportAllocs()
	b.ResetTimer()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			hc.touch()
		}
	})
}

func BenchmarkUpstreamTouchTypedValue(b *testing.B) {
	var lastTouch matomic.TypedValue[time.Time]
	b.ReportAllocs()
	b.ResetTimer()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			lastTouch.Store(time.Now())
		}
	})
}
