package outboundgroup

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

type nodeList struct {
	number uint32
	nodes  []C.Proxy
}
type sourceFixture struct {
	P.ProxyProvider
	list    atomic.Pointer[nodeList]
	touches atomic.Int64
}

func (s *sourceFixture) replace(nodes ...C.Proxy) {
	var next uint32
	if old := s.list.Load(); old != nil {
		next = old.number + 1
	}
	s.list.Store(&nodeList{next, nodes})
}
func (s *sourceFixture) Version() uint32            { return s.list.Load().number }
func (s *sourceFixture) Proxies() []C.Proxy         { return s.list.Load().nodes }
func (s *sourceFixture) VehicleType() P.VehicleType { return P.HTTP }
func (s *sourceFixture) Touch()                     { s.touches.Add(1) }

var reached = errors.New("synthetic endpoint")

type endpointFixture struct {
	*adapter.Proxy
	reads atomic.Int64
}

func endpoint(name string) *endpointFixture {
	return &endpointFixture{Proxy: adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: name, Type: C.Direct}))}
}
func (p *endpointFixture) Name() string { p.reads.Add(1); return p.Proxy.Name() }
func (p *endpointFixture) DialContext(context.Context, *C.Metadata) (C.Conn, error) {
	return nil, reached
}
func (p *endpointFixture) ListenPacketContext(context.Context, *C.Metadata) (C.PacketConn, error) {
	return nil, reached
}

func TestSelectorRefreshAndFallback(t *testing.T) {
	a, b, other := endpoint("a"), endpoint("b"), endpoint("fallback")
	pd := &sourceFixture{}
	pd.replace(a, b)
	sel, _ := NewSelector(GroupCommonOption{}, SelectorOption{DefaultSelected: "b"}, other, []P.ProxyProvider{pd})
	if sel.Unwrap(nil, false) != b {
		t.Fatal("default")
	}
	for i := 0; i < 50; i++ {
		if sel.Unwrap(nil, true) != b {
			t.Fatal("unexpected proxy")
		}
	}
	if pd.touches.Load() != 50 || a.reads.Load() != 1 || b.reads.Load() != 1 {
		t.Fatal("cache hit lost a touch or rescanned names")
	}
	if sel.Set("missing") == nil || sel.Unwrap(nil, false) != b {
		t.Fatal("invalid selection was committed")
	}
	newer := endpoint("b")
	pd.replace(a, newer)
	if sel.Unwrap(nil, true) != newer {
		t.Fatal("same name and length, old endpoint")
	}
	pd.replace(newer, a)
	if sel.Unwrap(nil, false) != newer {
		t.Fatal("order changed")
	}
	pd.replace(a)
	if sel.Unwrap(nil, false) != a {
		t.Fatal("temporarily absent")
	}
	pd.replace()
	if sel.Unwrap(nil, false) != other {
		t.Fatal("empty fallback")
	}
	if sel.snapshot.Load() != nil {
		t.Fatal("empty provider kept old proxies")
	}
	pd.replace(a, b, newer)
	if sel.Unwrap(nil, false) != b {
		t.Fatal("restore first matching name")
	}
	sel.ForceSet("future")
	if sel.Unwrap(nil, false) != a {
		t.Fatal("unknown forced name")
	}
	f := endpoint("future")
	pd.replace(a, f)
	if sel.Unwrap(nil, false) != f {
		t.Fatal("forced name was discarded")
	}
}

func TestGroupProviderOrderAndTouches(t *testing.T) {
	left, right := &sourceFixture{}, &sourceFixture{}
	a, b, c := endpoint("a"), endpoint("b"), endpoint("c")
	left.replace(a, endpoint("a-hidden"))
	right.replace(b, c)
	sel, _ := NewSelector(GroupCommonOption{Filter: "^b\x60^a", ExcludeFilter: "hidden"}, SelectorOption{DefaultSelected: "a"}, c, []P.ProxyProvider{left, right})
	for round := 0; round < 6; round++ {
		nodes := sel.Proxies()
		if len(nodes) != 2 || nodes[0] != b || nodes[1] != a {
			t.Fatal("filter or ordering changed")
		}
		if sel.Unwrap(nil, true) != a {
			t.Fatal("selection outside provider order")
		}
		if left.touches.Load() != int64(round+1) || right.touches.Load() != int64(round+1) {
			t.Fatal("wrong touch count")
		}
		a = endpoint("a")
		left.replace(a)
	}
}

func TestEmptyRefreshInvalidatesPreviousIndex(t *testing.T) {
	x, y, other := endpoint("x"), endpoint("y"), endpoint("fallback")
	pd := &sourceFixture{}
	pd.replace(x, y)
	sel, _ := NewSelector(GroupCommonOption{}, SelectorOption{}, other, []P.ProxyProvider{pd})
	if err := sel.Set("y"); err != nil {
		t.Fatal(err)
	}
	pd.replace()
	if list := sel.Proxies(); len(list) != 1 || list[0] != other {
		t.Fatal("empty result")
	}
	pd.replace(y)
	if sel.Unwrap(nil, false) != y {
		t.Fatal("reused stale index after empty provider")
	}
}

type pausedEndpoint struct {
	*endpointFixture
	started, release chan struct{}
	once             sync.Once
}

func (p *pausedEndpoint) Name() string {
	p.once.Do(func() { close(p.started); <-p.release })
	return p.Proxy.Name()
}

func TestSlowLookupCannotUndoSelection(t *testing.T) {
	a := &pausedEndpoint{endpointFixture: endpoint("a"), started: make(chan struct{}), release: make(chan struct{})}
	b := endpoint("b")
	pd := &sourceFixture{}
	pd.replace(a, b)
	sel, _ := NewSelector(GroupCommonOption{}, SelectorOption{DefaultSelected: "a"}, b, []P.ProxyProvider{pd})
	done := make(chan C.Proxy, 1)
	go func() { done <- sel.Unwrap(nil, false) }()
	<-a.started
	sel.ForceSet("b")
	close(a.release)
	<-done
	if sel.Unwrap(nil, true) != b {
		t.Fatal("late lookup replaced newer user selection")
	}
}

func TestConcurrentSwitchRefreshAndDial(t *testing.T) {
	old, newer, last := endpoint("a"), endpoint("a"), endpoint("b")
	pd := &sourceFixture{}
	pd.replace(old, last)
	sel, _ := NewSelector(GroupCommonOption{}, SelectorOption{DefaultSelected: "b"}, old, []P.ProxyProvider{pd})
	var wg sync.WaitGroup
	wg.Add(3)
	go func() {
		defer wg.Done()
		for i := 0; i < 500; i++ {
			pd.replace(last, newer)
			pd.replace(old, last)
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 500; i++ {
			if sel.Set("a") != nil {
				t.Error("known proxy rejected")
				return
			}
			sel.ForceSet("b")
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 500; i++ {
			if _, err := sel.DialContext(context.Background(), &C.Metadata{NetWork: C.TCP}); err != reached {
				t.Error("tcp")
			}
			if _, err := sel.ListenPacketContext(context.Background(), &C.Metadata{NetWork: C.UDP}); err != reached {
				t.Error("udp")
			}
			_ = sel.Now()
		}
	}()
	wg.Wait()
	if got := sel.Unwrap(nil, false); got != last || pd.touches.Load() != 1000 {
		t.Fatal("stale selection or skipped touch")
	}
}
