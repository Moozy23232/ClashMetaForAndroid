package outboundgroup

import (
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/adapter/provider"
	C "github.com/metacubex/mihomo/constant"
)

// Cache a position only within its provider revision. Remember the chosen name
// for tolerance across refreshes, never the adapter that used to have the name.
type urlPick struct {
	fixed    string
	name     string
	revision uint64
	index    int
	at       time.Time
}
type urlChoices struct {
	refresh sync.Mutex
	last    atomic.Pointer[urlPick]
}

func (u *URLTest) fixedName() string {
	if current := u.choices.last.Load(); current != nil {
		return current.fixed
	}
	return ""
}

func (u *URLTest) ForceSet(name string) {
	u.invalidatePick(&name)
}

// Called with nil before and after an explicit health check. Concurrent manual
// choices take precedence over a late lookup or invalidation.
func (u *URLTest) invalidatePick(fixed *string) {
	for {
		current := u.choices.last.Load()
		next := urlPick{}
		if current != nil {
			next = *current
			next.at = time.Time{}
		}
		if fixed != nil {
			next.fixed = *fixed
		}
		if u.choices.last.CompareAndSwap(current, &next) {
			return
		}
	}
}

func (p *urlPick) valid(revision uint64) bool {
	return p != nil && p.revision == revision && time.Since(p.at) < 10*time.Second
}

// In the pinned provider package these two types build their member list
// once. File, HTTP, mixed and custom providers must still check Version.
func (u *URLTest) currentProxies(touch bool) ([]C.Proxy, uint64) {
	if len(u.providers) == 1 {
		switch u.providers[0].(type) {
		case *provider.CompatibleProvider, *provider.InlineProvider:
			if snap := u.snapshot.Load(); snap != nil {
				if touch {
					u.Touch()
				}
				return snap.proxies, snap.revision
			}
		}
	}
	return u.versionedProxies(touch)
}

func (u *URLTest) fast(touch bool) C.Proxy {
	proxies, revision := u.currentProxies(touch)
	if p := u.choices.last.Load(); p.valid(revision) {
		return proxies[p.index]
	}

	u.choices.refresh.Lock()
	defer u.choices.refresh.Unlock()
	// Another request may have refreshed this choice or updated a provider.
	// Re-check without duplicating the connection's Touch.
	proxies, revision = u.versionedProxies(false)
	current := u.choices.last.Load()
	if current.valid(revision) {
		return proxies[current.index]
	}
	var fixed string
	if current != nil {
		fixed = current.fixed
	}
	i := u.pickIndex(proxies, revision, current, fixed)
	next := &urlPick{fixed, proxies[i].Name(), revision, i, time.Now()}
	u.choices.last.CompareAndSwap(current, next)
	return proxies[i]
}

func (u *URLTest) pickIndex(proxies []C.Proxy, revision uint64, current *urlPick, fixed string) int {
	if fixed != "" {
		for i, p := range proxies {
			if p.AliveForTestUrl(u.testUrl) && p.Name() == fixed {
				return i
			}
		}
	}
	fastest := 0
	minDelay := proxies[0].LastDelayForTestUrl(u.testUrl)
	previous := -1
	// Keep the pinned core's first-entry and tie rules. A name match in a
	// replacement list must use that list's current liveness and delay.
	for i := 1; i < len(proxies); i++ {
		p := proxies[i]
		if current != nil && previous < 0 && p.Name() == current.name {
			previous = i
			if current.revision == revision {
				previous = current.index
			}
		}
		if !p.AliveForTestUrl(u.testUrl) {
			continue
		}
		if delay := p.LastDelayForTestUrl(u.testUrl); delay < minDelay {
			minDelay = delay
			fastest = i
		}
	}
	if previous >= 0 {
		p := proxies[previous]
		if p.AliveForTestUrl(u.testUrl) && p.LastDelayForTestUrl(u.testUrl) <= proxies[fastest].LastDelayForTestUrl(u.testUrl)+u.tolerance {
			return previous
		}
	}
	return fastest
}
