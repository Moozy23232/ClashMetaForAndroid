package executor

import (
	"context"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

type probeNode struct {
	C.Proxy
	started chan context.Context
}

func (p *probeNode) URLTest(ctx context.Context, _ string, _ utils.IntRanges[uint16]) (uint16, error) {
	p.started <- ctx
	<-ctx.Done()
	return 0, ctx.Err()
}

func runningCheck(t *testing.T) (*provider.CompatibleProvider, context.Context) {
	t.Helper()
	node := &probeNode{adapter.NewProxy(outbound.NewDirect()), make(chan context.Context, 1)}
	nodes := []C.Proxy{node}
	check := provider.NewHealthCheck(nodes, "http://test.invalid/check", 30000, 60, false, nil)
	group, err := provider.NewCompatibleProvider("group", nodes, check)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = group.Close() })
	if err := group.Initial(); err != nil {
		t.Fatal(err)
	}
	select {
	case ctx := <-node.started:
		return group, ctx
	case <-time.After(3 * time.Second):
		t.Fatal("group did not start its initial check")
		return nil, nil
	}
}

type otherProvider struct {
	P.ProxyProvider
	closed bool
}

func (p *otherProvider) Close() error {
	p.closed = true
	return nil
}

func TestAndroidGeneralRetireReplacedGroupOnly(t *testing.T) {
	old, oldRequest := runningCheck(t)
	next, nextRequest := runningCheck(t)
	other := new(otherProvider)
	previous := map[string]P.ProxyProvider{"group": old, "alias": old, "other": other}
	current := map[string]P.ProxyProvider{"group": next}
	stopRetiredChecks(previous, current)
	if oldRequest.Err() != context.Canceled || nextRequest.Err() != nil || other.closed {
		t.Fatalf("old %v, replacement %v, unrelated provider closed %t", oldRequest.Err(), nextRequest.Err(), other.closed)
	}
	if len(previous) != 3 || len(current) != 1 || current["group"] != next {
		t.Fatal("modified provider maps")
	}
	stopRetiredChecks(current, nil)
	if nextRequest.Err() != context.Canceled {
		t.Fatal("reset did not cancel the old group check")
	}
}

func TestAndroidGeneralKeepGroupStillInstalled(t *testing.T) {
	group, request := runningCheck(t)
	active := map[string]P.ProxyProvider{"group": group}
	stopRetiredChecks(nil, active)
	stopRetiredChecks(active, active)
	stopRetiredChecks(active, map[string]P.ProxyProvider{"renamed": group})
	if request.Err() != nil {
		t.Fatalf("group still installed under another key: %v", request.Err())
	}
}
