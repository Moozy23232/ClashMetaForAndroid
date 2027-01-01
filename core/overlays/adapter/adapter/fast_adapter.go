package adapter

import (
	"time"

	C "github.com/metacubex/mihomo/constant"
)

// SampleDelayForURL returns the effective test URL and latest delay status
// without allocating an ExtraDelayHistories map or copying history slices.
func (p *Proxy) SampleDelayForURL(target string) (string, int) {
	if p.extra.Size() == 0 {
		if target == "" {
			return C.DefaultTestURL, 0
		}
		return target, 0
	}
	if target == "" {
		var newest time.Time
		p.extra.Range(func(key string, state *internalProxyState) bool {
			if key == "" {
				return true
			}
			last, ok := state.history.LastWithOk()
			if !ok {
				return true
			}
			at := last.Time
			if target == "" || at.After(newest) || (at.Equal(newest) && key < target) {
				newest, target = at, key
			}
			return true
		})
		if target == "" {
			target = C.DefaultTestURL
		}
	}

	state, ok := p.extra.Load(target)
	if !ok {
		return target, 0
	}
	last, has := state.history.LastWithOk()
	if !has {
		return target, 0
	}
	if !state.alive.Load() || last.Delay == 0 {
		return target, 65535
	}
	return target, int(last.Delay)
}
