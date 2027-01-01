package provider

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/component/resource"
	C "github.com/metacubex/mihomo/constant"
)

// Keep the file vehicle, provider and check queue real. No network calls.
type refreshProxy struct {
	*adapter.Proxy
	checks  atomic.Int64
	entered chan struct{}
	release chan struct{}
	waiting chan<- struct{}
}

func (r *refreshProxy) URLTest(ctx context.Context, _ string, _ utils.IntRanges[uint16]) (uint16, error) {
	attempt := r.checks.Add(1)
	if r.waiting != nil {
		r.waiting <- struct{}{}
		<-ctx.Done()
		return 0, ctx.Err()
	}
	if r.entered != nil {
		if attempt == 1 {
			close(r.entered)
		}
		select {
		case <-ctx.Done():
			return 0, ctx.Err()
		case <-r.release:
		}
	}
	return 100, nil
}

func newRefreshProxy() *refreshProxy {
	return &refreshProxy{Proxy: adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: "same-name", Type: C.Direct}))}
}

func TestAndroidHealthCheckDuringFileUpdate(t *testing.T) {
	path := filepath.Join(t.TempDir(), "group.yaml")
	first, second := newRefreshProxy(), newRefreshProxy()
	parser := func(data []byte) ([]C.Proxy, error) {
		switch string(data) {
		case "one":
			return []C.Proxy{first}, nil
		case "two":
			return []C.Proxy{second, second, second}, nil
		}
		return nil, fmt.Errorf("unexpected fixture")
	}
	hc := NewHealthCheck(nil, "https://fixture.invalid/", 1000, 0, false, nil)
	pd, err := NewProxySetProvider("file", 0, nil, parser, resource.NewFileVehicle(path), hc)
	if err != nil {
		t.Fatal(err)
	}
	defer pd.Close()
	update := func(s string) {
		if err := os.WriteFile(path, []byte(s), 0600); err != nil {
			t.Fatal(err)
		}
		if err := pd.Update(); err != nil {
			t.Fatal(err)
		}
	}
	update("one")
	if err := os.WriteFile(path, []byte("two"), 0600); err != nil {
		t.Fatal(err)
	}
	// A manual resource refresh can replace nodes as a test starts.
	gate := make(chan struct{})
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		<-gate
		pd.HealthCheck()
	}()
	close(gate)
	if err := pd.Update(); err != nil {
		t.Fatal(err)
	}
	wg.Wait()
	if !((first.checks.Load() == 1 && second.checks.Load() == 0) || (first.checks.Load() == 0 && second.checks.Load() == 3)) {
		t.Fatal("mixed membership")
	}
	if pd.Version() != 2 || pd.Count() != 3 || pd.Proxies()[0] != second {
		t.Fatal("stale provider")
	}
}

func TestAndroidHealthCheckDoesNotBlockRefresh(t *testing.T) {
	prev, next := newRefreshProxy(), newRefreshProxy()
	prev.entered, prev.release = make(chan struct{}), make(chan struct{})
	// Fill the ten slots and block the eleventh submission. The extra URL
	// cannot start until after the replacement has been published.
	members := make([]C.Proxy, 11)
	for i := range members {
		members[i] = prev
	}
	hc := NewHealthCheck(members, "https://fixture.invalid/", 5000, 0, true, nil)
	defer hc.close()
	hc.registerHealthCheckTask("https://fixture.invalid/extra", nil, "", 300)
	finished := make(chan struct{})
	go func() { hc.check(); close(finished) }()
	select {
	case <-prev.entered:
	case <-time.After(2 * time.Second):
		t.Fatal("old check didn't start")
	}
	swapped := make(chan struct{})
	go func() { hc.setProxies([]C.Proxy{next}); close(swapped) }()
	select {
	case <-swapped:
	case <-time.After(2 * time.Second):
		close(prev.release)
		t.Fatal("update blocked by probe")
	}
	close(prev.release)
	select {
	case <-finished:
	case <-time.After(2 * time.Second):
		t.Fatal("didn't finish")
	}
	// Match the upstream boundary. A subsequent URL sees the replacement.
	if prev.checks.Load() != 11 || next.checks.Load() != 1 {
		t.Fatal("extra URL used stale membership")
	}
	hc.singleDo.Reset()
	hc.check()
	if prev.checks.Load() != 11 || next.checks.Load() != 3 {
		t.Fatal("same-name replacement not tested")
	}
}

func TestAndroidHealthCloseWithQueuedChecks(t *testing.T) {
	// The first ten probes fill the worker slots. The rest are not failures.
	const count = 48
	started := make(chan struct{}, 2*count)
	node := newRefreshProxy()
	node.waiting = started
	nodes := make([]C.Proxy, count)
	for i := range nodes {
		nodes[i] = node
	}
	hc := NewHealthCheck(nodes, "https://fixture.invalid/", 30000, 0, true, nil)
	p, err := NewCompatibleProvider("group", nodes, hc)
	if err != nil {
		t.Fatal(err)
	}
	p.RegisterHealthCheckTask("https://fixture.invalid/extra", nil, "", 300)
	done := make(chan struct{})
	go func() { p.HealthCheck(); close(done) }()
	timeout := time.NewTimer(5 * time.Second)
	defer timeout.Stop()
	for i := 0; i < 10; i++ {
		select {
		case <-started:
		case <-timeout.C:
			p.Close()
			t.Fatal("worker limit not reached")
		}
	}
	p.Close()
	select {
	case <-done:
	case <-timeout.C:
		t.Fatal("health check did not drain")
	}
	if got := node.checks.Load(); got != 10 {
		t.Fatalf("%d checks started, want 10", got)
	}
}
