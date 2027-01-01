package outboundgroup

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/component/resource"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

type measuredProxy struct {
	*endpointFixture
	delay      uint16
	down       bool
	dialResult error
}

func timed(name string, delay uint16) *measuredProxy {
	return &measuredProxy{endpointFixture: endpoint(name), delay: delay, dialResult: errors.New("synthetic " + name)}
}
func (p *measuredProxy) AliveForTestUrl(string) bool       { return !p.down }
func (p *measuredProxy) LastDelayForTestUrl(string) uint16 { return p.delay }

func (p *measuredProxy) DialContext(context.Context, *C.Metadata) (C.Conn, error) {
	return nil, p.dialResult
}
func (p *measuredProxy) ListenPacketContext(context.Context, *C.Metadata) (C.PacketConn, error) {
	return nil, p.dialResult
}

func TestURLTestReplacesSameNameOnFileUpdate(t *testing.T) {
	a := timed("first", 50)
	b, newB := timed("second", 10), timed("second", 15)
	fallback := timed("empty", 3)
	file := filepath.Join(t.TempDir(), "nodes")
	pd, err := provider.NewProxySetProvider("source", 0, nil, func(data []byte) ([]C.Proxy, error) {
		switch string(data) {
		case "old":
			return []C.Proxy{a, b}, nil
		case "empty":
			return nil, nil
		case "reverse":
			return []C.Proxy{newB, a}, nil
		default:
			return []C.Proxy{a, newB}, nil
		}
	}, resource.NewFileVehicle(file), provider.NewHealthCheck(nil, "", 0, 0, true, nil))
	if err != nil {
		t.Fatal(err)
	}
	defer pd.Close()
	update := func(state string) {
		t.Helper()
		if err := os.WriteFile(file, []byte(state), 0600); err != nil {
			t.Fatal(err)
		}
		if err := pd.Update(); err != nil {
			t.Fatal(err)
		}
	}
	update("old")
	u, err := NewURLTest(GroupCommonOption{}, URLTestOption{Tolerance: 10}, fallback, []P.ProxyProvider{pd})
	if err != nil {
		t.Fatal(err)
	}
	check := func(want C.Proxy) {
		t.Helper()
		if got := u.Unwrap(nil, true); got != want {
			t.Fatalf("unexpected adapter %p, want %p", got, want)
		}
	}
	check(b)
	update("same names")
	if _, e := u.DialContext(context.Background(), &C.Metadata{}); e != newB.dialResult {
		t.Fatal("TCP used a retired endpoint")
	}
	check(newB)
	u.ForceSet("") // The tolerance check must also drop the retired adapter.
	if _, e := u.ListenPacketContext(context.Background(), &C.Metadata{}); e != newB.dialResult {
		t.Fatal("UDP used a retired endpoint")
	}
	check(newB)
	newB.delay = 58
	update("inside tolerance")
	check(newB)
	newB.delay = 61
	update("outside tolerance")
	check(a)
	if err := u.Set("second"); err != nil {
		t.Fatal(err)
	}
	check(newB)
	update("empty")
	check(fallback)
	update("reverse")
	check(newB)
	newB.down = true
	update("down")
	check(a)
	newB.down = false
	update("up")
	check(newB)
}

func TestURLTestClockAndTouch(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		a, b := timed("a", 30), timed("b", 20)
		pd := &sourceFixture{}
		pd.replace(a, b)
		u, err := NewURLTest(GroupCommonOption{}, URLTestOption{Tolerance: 10}, a, []P.ProxyProvider{pd})
		if err != nil {
			t.Fatal(err)
		}
		check := func(want C.Proxy) {
			t.Helper()
			before := pd.touches.Load()
			if u.Unwrap(nil, true) != want || u.Now() != want.Name() {
				t.Fatal("unexpected decision")
			}
			if pd.touches.Load() != before+1 {
				t.Fatal("provider must be touched exactly once")
			}
		}
		check(b)
		a.delay = 9
		time.Sleep(10*time.Second - time.Nanosecond)
		check(b)
		time.Sleep(time.Nanosecond)
		check(a)
		a.delay, b.delay = 50, 20
		time.Sleep(10 * time.Second)
		check(b)
		a.delay = 10
		time.Sleep(10 * time.Second)
		check(b) // equal to fastest + tolerance
		pd.replace(timed("a", 1), timed("b", 80))
		if u.Now() != "a" {
			t.Fatal("tolerance used the old delay")
		}
	})
}

func TestURLTestConcurrentChoice(t *testing.T) {
	a, b := timed("a", 35), timed("b", 25)
	pd := &sourceFixture{}
	pd.replace(a, b)
	u, err := NewURLTest(GroupCommonOption{}, URLTestOption{}, a, []P.ProxyProvider{pd})
	if err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	wg.Add(3)
	go func() {
		defer wg.Done()
		for i := 0; i < 300; i++ {
			u.ForceSet("b")
			u.ForceSet("a")
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 300; i++ {
			_ = u.Unwrap(nil, true)
			u.invalidatePick(nil)
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 100; i++ {
			if _, e := u.MarshalJSON(); e != nil {
				t.Error(e)
				return
			}
		}
	}()
	wg.Wait()
	if u.Unwrap(nil, false) != a || u.fixedName() != "a" {
		t.Fatal("user choice lost during invalidation")
	}
}
