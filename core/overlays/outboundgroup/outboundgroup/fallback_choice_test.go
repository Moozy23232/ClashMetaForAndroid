package outboundgroup

import (
	"context"
	"encoding/json"
	"sync"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

type fallbackNode struct {
	*measuredProxy
	check func() bool
	tests int
}

func (p *fallbackNode) AliveForTestUrl(url string) bool {
	if p.check != nil {
		return p.check()
	}
	return p.measuredProxy.AliveForTestUrl(url)
}
func (p *fallbackNode) URLTest(context.Context, string, utils.IntRanges[uint16]) (uint16, error) {
	p.tests++
	return 0, nil
}
func fallbackFixture(t *testing.T) (*Fallback, *sourceFixture, *fallbackNode, *fallbackNode, *fallbackNode) {
	t.Helper()
	n := func(name string) *fallbackNode { return &fallbackNode{measuredProxy: timed(name, 1)} }
	a, b, c := n("a"), n("b"), n("c")
	pd := &sourceFixture{}
	pd.replace(a, b, c)
	f, err := NewFallback(GroupCommonOption{Name: "fallback", URL: "https://example.invalid"}, FallbackOption{}, n("empty"), []P.ProxyProvider{pd})
	if err != nil {
		t.Fatal(err)
	}
	return f, pd, a, b, c
}
func TestFallbackPreservesOrderAndProbes(t *testing.T) {
	f, pd, a, b, c := fallbackFixture(t)
	if f.Unwrap(nil, true) != a || pd.touches.Load() != 1 {
		t.Fatal("automatic selection or touch")
	}
	if f.Set("b") != nil || f.Now() != "b" || b.tests != 0 {
		t.Fatal("live fixed proxy")
	}
	if f.Set("missing") == nil || f.Now() != "b" {
		t.Fatal("invalid choice changed selection")
	}
	b.down = true
	// A is alive but precedes B. Continue to C in this pass, then restart
	// at A on the next pass, just as in the pinned implementation.
	if f.Now() != "c" || f.Now() != "a" {
		t.Fatal("did not resume scan after failed choice")
	}
	a.down = true
	if f.Set("b") != nil || b.tests != 1 || f.Now() != "c" {
		t.Fatal("manual probe or first usable proxy")
	}
	f.ForceSet("missing")
	if f.Now() != "a" {
		t.Fatal("missing fixed name must retain the original first-proxy fallback")
	}
	f.ForceSet("")
	if f.Now() != "c" {
		t.Fatal("clear")
	}
	c.down = true
	if f.Now() != "a" {
		t.Fatal("all down")
	}
	pd.replace()
	if f.Now() != "empty" {
		t.Fatal("empty provider")
	}
	pd.replace(c, b, a)
	c.down = false
	if f.Now() != "c" || pd.touches.Load() != 1 {
		t.Fatal("refresh or extra touch")
	}
}

func TestFallbackStaleFailureCannotClearNewSelection(t *testing.T) {
	for _, name := range []string{"b", "c"} {
		t.Run(name, func(t *testing.T) {
			f, _, _, b, _ := fallbackFixture(t)
			f.ForceSet("b")
			entered, release := make(chan struct{}), make(chan struct{})
			b.check = func() bool { close(entered); <-release; return false }
			result := make(chan string, 1)
			go func() { result <- f.Now() }()
			select {
			case <-entered:
			case <-time.After(2 * time.Second):
				close(release)
				t.Fatal("health lookup did not start")
			}
			f.ForceSet(name)
			close(release)
			if <-result != "c" {
				t.Fatal("stale lookup changed traversal")
			}
			b.check = nil
			if got := f.Now(); got != name {
				t.Fatalf("reselection cleared, got %s", got)
			}
		})
	}
}

func TestFallbackConcurrentSnapshot(t *testing.T) {
	f, _, _, _, _ := fallbackFixture(t)
	var wg sync.WaitGroup
	for k := 0; k < 4; k++ {
		wg.Add(1)
		go func(role int) {
			defer wg.Done()
			for i := 0; i < 160; i++ {
				name := []string{"a", "b", "c"}[i%3]
				switch role {
				case 0:
					f.ForceSet(name)
				case 1:
					if err := f.Set(name); err != nil {
						t.Error(err)
						return
					}
				case 2:
					if f.Unwrap(nil, true) == nil {
						t.Error("empty route")
						return
					}
				case 3:
					data, err := f.MarshalJSON()
					var state struct{ Now, Fixed string }
					if err != nil || json.Unmarshal(data, &state) != nil || state.Now == "" || (state.Fixed != "" && state.Fixed != state.Now) {
						t.Error("inconsistent route and fixed name")
						return
					}
				}
			}
		}(k)
	}
	wg.Wait()
}

func TestFallbackUsesOrderedCandidateOnBothTransports(t *testing.T) {
	f, pd, a, b, c := fallbackFixture(t)
	// No sockets. Each synthetic adapter returns its own sentinel.
	for _, packet := range []bool{false, true} {
		b.down = false
		if err := f.Set("b"); err != nil {
			t.Fatal(err)
		}
		b.down = true
		var err error
		if packet {
			_, err = f.ListenPacketContext(context.Background(), &C.Metadata{})
		} else {
			_, err = f.DialContext(context.Background(), &C.Metadata{})
		}
		if err != c.dialResult || f.Now() != a.Name() {
			t.Fatalf("packet=%v unexpected destination %v", packet, err)
		}
	}
	if pd.touches.Load() != 2 || a.tests+b.tests+c.tests != 0 {
		t.Fatal("extra provider touches or probes")
	}
}

func TestFallbackPositionOnlyForCurrentProvider(t *testing.T) {
	f, pd, a, b, c := fallbackFixture(t)
	f.ForceSet("b")
	if f.Unwrap(nil, false) != b {
		t.Fatal("choice")
	}
	reads := a.reads.Load() + b.reads.Load() + c.reads.Load()
	for i := 0; i < 128; i++ {
		if f.Unwrap(nil, true) != b {
			t.Fatal("index changed")
		}
	}
	if pd.touches.Load() != 128 || a.reads.Load()+b.reads.Load()+c.reads.Load() != reads {
		t.Fatal("provider touch lost or list rescanned")
	}
	replacement := &fallbackNode{measuredProxy: timed("b", 2)}
	pd.replace(replacement, c, b)
	if f.Unwrap(nil, false) != replacement {
		t.Fatal("did not use first current match")
	}
	pd.replace(c)
	if f.Unwrap(nil, false) != c {
		t.Fatal("provider shrink")
	}
	pd.replace()
	if f.Now() != "empty" {
		t.Fatal("empty")
	}
	pd.replace(a, b, c)
	if f.Unwrap(nil, false) != b {
		t.Fatal("lost missing fixed name")
	}
	b.down = true
	if f.Unwrap(nil, false) != c || f.Unwrap(nil, false) != a {
		t.Fatal("cached stale health")
	}
}

func TestFallbackConcurrentRefresh(t *testing.T) {
	f, pd, a, b, c := fallbackFixture(t)
	f.ForceSet("b")
	var wg sync.WaitGroup
	for k := 0; k < 4; k++ {
		wg.Add(1)
		go func(writer bool) {
			defer wg.Done()
			for i := 0; i < 300; i++ {
				if writer {
					if i%2 == 0 {
						pd.replace(c, a, b)
					} else {
						pd.replace(b)
					}
				} else if f.Unwrap(nil, true) != b {
					t.Error("choice not from the current revision")
					return
				}
			}
		}(k == 0)
	}
	wg.Wait()
}
