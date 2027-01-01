package outboundgroup

import (
	"sync/atomic"

	C "github.com/metacubex/mihomo/constant"
)

type fallbackPosition struct {
	revision uint64
	index    int
}

type fallbackChoice struct {
	name     string
	position atomic.Pointer[fallbackPosition]
}

func (f *Fallback) findAliveProxy(touch bool) C.Proxy {
	p, _ := f.pickFallback(touch)
	return p
}

// Identity belongs to the user decision, not a particular provider list.
// Reselecting the same name must also supersede any in-flight check.
func (f *Fallback) ForceSet(name string) {
	var next *fallbackChoice
	if name != "" {
		next = &fallbackChoice{name: name}
	}
	f.selected.Store(next)
}

// Cache only the position of a fixed name in one immutable provider
// revision. Never cache health, an adapter, or an automatic selection.
func (choice *fallbackChoice) locate(proxies []C.Proxy, revision uint64) int {
	if hint := choice.position.Load(); hint != nil && hint.revision == revision {
		return hint.index
	}
	for i, p := range proxies {
		if p.Name() == choice.name {
			if revision != 0 {
				choice.position.Store(&fallbackPosition{revision: revision, index: i})
			}
			return i
		}
	}
	return -1
}

func (f *Fallback) pickFallback(touch bool) (C.Proxy, string) {
	choice := f.selected.Load()
	proxies, revision := f.versionedProxies(touch)
	start := 0
	if choice != nil {
		i := choice.locate(proxies, revision)
		if i < 0 {
			// Retain the requested name if a refresh temporarily removes it.
			return proxies[0], choice.name
		}
		if p := proxies[i]; p.AliveForTestUrl(f.testUrl) {
			return p, choice.name
		}
		f.selected.CompareAndSwap(choice, nil)
		// The pinned algorithm continues after the failed fixed node. It only
		// starts at the first node again on the following lookup.
		start = i + 1
	}
	for _, p := range proxies[start:] {
		if p.AliveForTestUrl(f.testUrl) {
			return p, ""
		}
	}
	return proxies[0], ""
}
