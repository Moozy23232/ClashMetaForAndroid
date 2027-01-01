package adapter

import (
	"sync"
	"sync/atomic"

	C "github.com/metacubex/mihomo/constant"
)

// The same proxy can be checked manually and by several groups. Publish a
// complete observation only after the bounded history has been updated.
type internalProxyState struct {
	key string // immutable for the lifetime of an extra test URL
	// Zero means initially alive, no observation. Failure is -1. URLTest
	// clamps a successful sample to at least 1 ms, up to and including 65535.
	result  atomic.Int32
	mu      sync.Mutex
	used    int
	history [defaultHistoriesNum]C.DelayHistory
}

func (s *internalProxyState) alive() bool { return s.result.Load() >= 0 }

func (s *internalProxyState) record(h C.DelayHistory, alive bool) {
	value := int32(h.Delay)
	if !alive {
		value = -1
	} else if value == 0 {
		value = 65535 // Reserve zero for the initial state.
	}
	s.mu.Lock()
	if s.used == len(s.history) {
		copy(s.history[:], s.history[1:])
	} else {
		s.used++
	}
	s.history[s.used-1] = h
	s.result.Store(value)
	s.mu.Unlock()
}

func (s *internalProxyState) latest() (C.DelayHistory, int32) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.history[s.used-1], s.result.Load()
}

func (s *internalProxyState) snapshot() C.ProxyState {
	s.mu.Lock()
	defer s.mu.Unlock()
	return C.ProxyState{Alive: s.alive(), History: append([]C.DelayHistory{}, s.history[:s.used]...)}
}

// Do not allocate a multi-bucket map for every never-tested proxy. This
// append-only index publishes each new URL with its first completed sample.
type delayIndex struct {
	entries sync.Map // string to *internalProxyState
	// Most nodes have one test URL. The map is append-only, so its first
	// published entry can serve routing liveness reads without hashing.
	first atomic.Pointer[internalProxyState]
}

func (d *delayIndex) lookup(key string) *internalProxyState {
	if state := d.first.Load(); state != nil && state.key == key {
		return state
	}
	entry, _ := d.entries.Load(key)
	state, _ := entry.(*internalProxyState)
	return state
}

// Keep transport success separate from the per-URL HTTP status check.
func (p *Proxy) recordDelay(key string, h C.DelayHistory, alive, satisfied bool) {
	p.record(h, alive)
	if !satisfied {
		h.Delay = 0
		alive = false
	}
	state := p.extra.lookup(key)
	if state == nil {
		first := &internalProxyState{key: key}
		first.record(h, alive)
		existing, loaded := p.extra.entries.LoadOrStore(key, first)
		if !loaded {
			p.extra.first.CompareAndSwap(nil, first)
			return
		}
		state = existing.(*internalProxyState)
	}
	state.record(h, alive)
}

func (p *Proxy) DelayHistory() []C.DelayHistory {
	return p.snapshot().History
}

func (p *Proxy) DelayHistoryForTestUrl(key string) []C.DelayHistory {
	if state := p.extra.lookup(key); state != nil {
		return state.snapshot().History
	}
	return []C.DelayHistory{}
}

func (p *Proxy) ExtraDelayHistories() map[string]C.ProxyState {
	out := map[string]C.ProxyState{}
	p.extra.entries.Range(func(key, entry any) bool {
		out[key.(string)] = entry.(*internalProxyState).snapshot()
		return true
	})
	return out
}

func (p *Proxy) AliveForTestUrl(key string) bool {
	if state := p.extra.lookup(key); state != nil {
		return state.alive()
	}
	return p.alive()
}

func (p *Proxy) LastDelayForTestUrl(key string) uint16 {
	if state := p.extra.lookup(key); state != nil {
		if value := state.result.Load(); value > 0 {
			return uint16(value)
		}
	}
	return 65535
}

// SampleDelayForURL is the Android list's read-only projection. An absent
// observation (0) differs from a completed failure (65535). Only a group
// without a chosen URL may fall back to the latest result for another URL.
func (p *Proxy) SampleDelayForURL(target string) (string, int) {
	var value int32
	if p.result.Load() == 0 {
		if target == "" {
			target = C.DefaultTestURL
		}
		return target, 0
	}
	if target != "" {
		if state := p.extra.lookup(target); state != nil {
			value = state.result.Load()
		}
	} else {
		var newest C.DelayHistory
		p.extra.entries.Range(func(k, v any) bool {
			key := k.(string)
			if key == "" {
				return true
			}
			h, result := v.(*internalProxyState).latest()
			if target == "" || h.Time.After(newest.Time) || (h.Time.Equal(newest.Time) && key < target) {
				target, newest, value = key, h, result
			}
			return true
		})
		if target == "" {
			target = C.DefaultTestURL
		}
	}
	if value < 0 {
		return target, 65535
	}
	return target, int(value)
}
