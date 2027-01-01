package outboundgroup

import (
	"errors"
	"slices"

	C "github.com/metacubex/mihomo/constant"
)

// One immutable version vector and list are published together. The providers
// and filter order are fixed for the life of a group. An empty result is not
// cached, so the original empty fallback and retry behavior is preserved.
type proxySnapshot struct {
	versions []uint32
	proxies  []C.Proxy
	revision uint64
}

func (gb *GroupBase) GetProxies(touch bool) []C.Proxy {
	proxies, _ := gb.versionedProxies(touch)
	return proxies
}

func (gb *GroupBase) versionedProxies(touch bool) ([]C.Proxy, uint64) {
	snap := gb.snapshot.Load()
	hit := snap != nil && len(snap.versions) == len(gb.providers)
	for i, pd := range gb.providers {
		if touch {
			pd.Touch()
		}
		if hit && pd.Version() != snap.versions[i] {
			hit = false
		}
	}
	if hit {
		return snap.proxies, snap.revision
	}

	gb.getProxiesMutex.Lock()
	defer gb.getProxiesMutex.Unlock()
	// Another lookup may have rebuilt while we waited. Sample versions
	// inside the writer lock, never touching the providers a second time.
	snap = gb.snapshot.Load()
	versions := make([]uint32, len(gb.providers))
	for i, pd := range gb.providers {
		versions[i] = pd.Version()
	}
	if snap != nil && slices.Equal(snap.versions, versions) {
		return snap.proxies, snap.revision
	}

	proxies := gb.collectProxies()
	if len(proxies) == 0 {
		// Retry an empty group on every read as upstream does, without
		// retaining adapters from the last non-empty provider generation.
		gb.snapshot.Store(nil)
		return []C.Proxy{gb.EmptyFallback()}, 0
	}
	gb.nextRevision++
	revision := gb.nextRevision
	gb.snapshot.Store(&proxySnapshot{versions: versions, proxies: proxies, revision: revision})
	return proxies, revision
}

// Keep the requested name even if it temporarily disappears. An index is
// valid only in one group revision. Holding a proxy or a pointer into the
// old list here would keep every retired adapter in that list alive.
type selection struct {
	name     string
	revision uint64
	index    int
}

func (s *Selector) Set(name string) error {
	proxies, revision := s.versionedProxies(false)
	for i, p := range proxies {
		if p.Name() == name {
			s.choice.Store(&selection{name, revision, i})
			return nil
		}
	}
	return errors.New("proxy not exist")
}

func (s *Selector) ForceSet(name string) {
	s.choice.Store(&selection{name: name})
}

func (s *Selector) selectedProxy(touch bool) C.Proxy {
	current := s.choice.Load()
	proxies, revision := s.versionedProxies(touch)
	name := s.selected // constructor default, never mutated after publication
	if current != nil {
		if revision != 0 && current.revision == revision {
			return proxies[current.index]
		}
		name = current.name
	}
	index := 0
	for i, p := range proxies {
		if p.Name() == name {
			index = i
			break
		}
	}
	if revision != 0 {
		// Do not overwrite a user selection made while we were resolving.
		s.choice.CompareAndSwap(current, &selection{name, revision, index})
	}
	return proxies[index]
}
