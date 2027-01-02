package outboundgroup

import (
	"context"
	"errors"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

type firstWriteProbe struct{ *measuredProxy }

func (*firstWriteProbe) Type() C.AdapterType { return C.Vless }
func (*firstWriteProbe) DialContext(_ context.Context, m *C.Metadata) (C.Conn, error) {
	return &firstWriteOutcome{fail: m.DstPort == 8}, nil
}

type firstWriteOutcome struct {
	C.Conn
	fail bool
}

func (*firstWriteOutcome) NeedHandshake() bool           { return true }
func (*firstWriteOutcome) AppendToChains(C.ProxyAdapter) {}
func (*firstWriteOutcome) Close() error                  { return nil }
func (w *firstWriteOutcome) Write(b []byte) (int, error) {
	if w.fail {
		return 0, net.ErrClosed
	}
	return len(b), nil
}

// Exercise the actual fallback callback. A separate connection per request,
// with one successful or failed first write on that connection.
func TestSimultaneousGroupFirstWrites(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		source := &sourceFixture{}
		source.replace(&firstWriteProbe{timed("early", 1)})
		f, err := NewFallback(GroupCommonOption{Name: "early", MaxFailedTimes: 512}, FallbackOption{}, timed("empty", 1), []P.ProxyProvider{source})
		if err != nil {
			t.Fatal(err)
		}
		start := make(chan struct{})
		var wg sync.WaitGroup
		for i := 0; i < 80; i++ {
			dst := uint16(8 + i%2)
			c, err := f.DialContext(context.Background(), &C.Metadata{NetWork: C.TCP, DstPort: dst})
			if err != nil {
				t.Fatal(err)
			}
			wg.Add(1)
			go func(c C.Conn, fail bool) {
				defer wg.Done()
				defer c.Close()
				<-start
				n, e := c.Write([]byte{1})
				if fail && (n != 0 || !errors.Is(e, net.ErrClosed)) || !fail && (n != 1 || e != nil) {
					t.Errorf("wrong first write %d %v", n, e)
				}
			}(c, dst == 8)
		}
		close(start)
		wg.Wait()
		synctest.Wait()
	})
}

// Use a real GroupBase with a gate in place of the provider's HTTP calls.
type gatedChecks struct {
	*sourceFixture
	calls atomic.Int64
	gate  chan struct{}
}

func (p *gatedChecks) HealthCheck() {
	p.calls.Add(1)
	if p.gate != nil {
		<-p.gate
	}
}

func (p *gatedChecks) group(threshold int) *GroupBase {
	return NewGroupBase(GroupBaseOption{
		Name: "fixture", Providers: []P.ProxyProvider{p}, MaxFailedTimes: threshold,
	})
}

func checkFailures(t *testing.T, gb *GroupBase, pending uint64, count int, checking bool) {
	t.Helper()
	synctest.Wait()
	f := &gb.failures
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.pending != pending || f.count != count || f.checking != checking {
		t.Fatalf("pending=%d count=%d checking=%t, want %d %d %t", f.pending, f.count, f.checking, pending, count, checking)
	}
}

func TestFailureBacklogReleasesReporters(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := &gatedChecks{gate: make(chan struct{})}
		gb := p.group(3)
		for i := 0; i < 3; i++ {
			gb.onDialFailed(C.Http, net.ErrClosed, gb.healthCheck)
		}
		checkFailures(t, gb, 1, 3, true)

		// All 11 reporters must exit even with the first check blocked. A
		// successful first write during the check does not cancel that round.
		var returned atomic.Int64
		for i := 0; i < 11; i++ {
			go func() {
				gb.recordDialFailure(gb.healthCheck)
				returned.Add(1)
			}()
		}
		gb.onDialSuccess()
		gb.onDialFailed(C.Http, errors.New("connection refused"), gb.healthCheck)
		checkFailures(t, gb, 12, 3, true)
		if returned.Load() != 11 || p.calls.Load() != 1 {
			t.Fatalf("returned=%d checks=%d", returned.Load(), p.calls.Load())
		}

		// As in the original queue, the next credits start their own window
		// after the first check completes, even if the check was slow.
		time.Sleep(6 * time.Second)
		close(p.gate)
		checkFailures(t, gb, 0, 2, false)
		if p.calls.Load() != 4 {
			t.Fatalf("lost threshold crossings: %d", p.calls.Load())
		}
		gb.onDialFailed(C.Http, net.ErrClosed, gb.healthCheck)
		checkFailures(t, gb, 0, 0, false)
		if p.calls.Load() != 5 {
			t.Fatalf("last partial batch lost: %d", p.calls.Load())
		}
	})
}

func TestGroupFailureWindowAndFilters(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := &gatedChecks{}
		gb := p.group(2)
		refusal := errors.New("connect: connection refused")
		for _, kind := range []C.AdapterType{C.Direct, C.Compatible, C.Reject, C.Pass, C.RejectDrop} {
			gb.onDialFailed(kind, refusal, gb.healthCheck)
		}
		gb.onDialFailed(C.Http, C.ErrNotSupport, gb.healthCheck)
		checkFailures(t, gb, 0, 0, false)
		if p.calls.Load() != 0 {
			t.Fatal("unexpected check for ignored failure")
		}
		fail := func() { gb.onDialFailed(C.Http, net.ErrClosed, gb.healthCheck) }
		fail()
		checkFailures(t, gb, 0, 1, false)
		gb.onDialSuccess()
		checkFailures(t, gb, 0, 0, false)
		fail()
		checkFailures(t, gb, 0, 1, false)
		time.Sleep(5*time.Second + time.Nanosecond)
		fail()
		checkFailures(t, gb, 0, 0, false)
		if p.calls.Load() != 0 {
			t.Fatal("expired window still triggered")
		}
		fail()
		checkFailures(t, gb, 0, 1, false)
		time.Sleep(5 * time.Second)
		fail()
		checkFailures(t, gb, 0, 0, false)
		if p.calls.Load() != 1 {
			t.Fatal("exact boundary must still count")
		}
		// Upstream's first failure starts a window even for a threshold of 1.
		one := p.group(1)
		one.onDialFailed(C.Http, net.ErrClosed, one.healthCheck)
		checkFailures(t, one, 0, 1, false)
		one.onDialFailed(C.Http, net.ErrClosed, one.healthCheck)
		checkFailures(t, one, 0, 0, false)
		if p.calls.Load() != 2 {
			t.Fatal("changed threshold of one")
		}
	})
}

func TestRefusalGateIsLocalToOneGroup(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := &gatedChecks{gate: make(chan struct{})}
		a, b := p.group(5), p.group(5)
		refusal := errors.New("connect: connection refused")
		for i := 0; i < 20; i++ {
			a.onDialFailed(C.Http, refusal, a.healthCheck)
		}
		checkFailures(t, a, 0, 0, true)
		if p.calls.Load() != 1 {
			t.Fatal("overlapping refusal checks")
		}
		b.onDialFailed(C.Http, refusal, b.healthCheck)
		go p.HealthCheck()
		checkFailures(t, b, 0, 0, true)
		if p.calls.Load() != 3 {
			t.Fatal("blocked another group or an explicit provider check")
		}
		close(p.gate)
		checkFailures(t, a, 0, 0, false)
		checkFailures(t, b, 0, 0, false)
		a.onDialFailed(C.Http, refusal, a.healthCheck)
		checkFailures(t, a, 0, 0, false)
		if p.calls.Load() != 4 {
			t.Fatal("refusal gate did not reopen")
		}
	})
}

// A threshold decision can be made immediately before a refusal starts
// and finishes. Like the original callback, it still makes one attempt.
// The provider may share results. Do not promise one probe per burst.
func TestRefusalAfterThresholdDecision(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := &gatedChecks{}
		gb := p.group(2)
		resume := make(chan struct{})
		threshold := func() { <-resume; gb.healthCheck() }
		gb.onDialFailed(C.Http, net.ErrClosed, threshold)
		gb.onDialFailed(C.Http, net.ErrClosed, threshold)
		checkFailures(t, gb, 1, 2, false)
		gb.onDialFailed(C.Http, errors.New("connection refused"), gb.healthCheck)
		checkFailures(t, gb, 1, 0, false)
		if p.calls.Load() != 1 {
			t.Fatal("refusal did not finish")
		}
		close(resume)
		checkFailures(t, gb, 0, 0, false)
		if p.calls.Load() != 2 {
			t.Fatal("lost or repeated a decided callback")
		}
	})
}

type cancellableProbe struct {
	*measuredProxy
	calls atomic.Int64
}

func (p *cancellableProbe) URLTest(ctx context.Context, _ string, _ utils.IntRanges[uint16]) (uint16, error) {
	p.calls.Add(1)
	<-ctx.Done()
	return 0, ctx.Err()
}

func TestFailureBacklogDoesNotReviveRetiredProvider(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		create := func() (*GroupBase, *provider.CompatibleProvider, *cancellableProbe) {
			node := &cancellableProbe{measuredProxy: timed("common", 1)}
			nodes := []C.Proxy{node}
			hc := provider.NewHealthCheck(nodes, "http://check.invalid/", 30000, 60, false, nil)
			pd, err := provider.NewCompatibleProvider("same", nodes, hc)
			if err != nil {
				t.Fatal(err)
			}
			gb := NewGroupBase(GroupBaseOption{Name: "same", Providers: []P.ProxyProvider{pd}})
			return gb, pd, node
		}
		old, pd, node := create()
		resume := make(chan struct{})
		var callbacks atomic.Int64
		check := func() {
			old.healthCheck()
			if callbacks.Add(1) == 1 {
				<-resume
			}
		}
		for i := 0; i < 125; i++ {
			old.onDialFailed(C.Http, net.ErrClosed, check)
		}
		checkFailures(t, old, 121, 5, true)
		if node.calls.Load() != 1 {
			t.Fatal("first check did not start")
		}
		if err := pd.Close(); err != nil {
			t.Fatal(err)
		}
		checkFailures(t, old, 121, 0, false)
		// Let the provider's one-second result cache expire before the rest of
		// the credits drain. The canceled provider context must stop URLTest.
		time.Sleep(2 * time.Second)
		next, live, replacement := create()
		close(resume)
		for i := 0; i < 5; i++ {
			next.onDialFailed(C.Http, net.ErrClosed, next.healthCheck)
		}
		checkFailures(t, old, 0, 0, false)
		checkFailures(t, next, 1, 5, true)
		if callbacks.Load() != 25 || node.calls.Load() != 1 || replacement.calls.Load() != 1 {
			t.Fatalf("callbacks=%d old=%d replacement=%d", callbacks.Load(), node.calls.Load(), replacement.calls.Load())
		}
		if err := live.Close(); err != nil {
			t.Fatal(err)
		}
		checkFailures(t, next, 0, 0, false)
	})
}
