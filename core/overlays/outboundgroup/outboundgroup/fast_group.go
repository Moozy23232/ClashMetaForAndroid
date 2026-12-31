package outboundgroup

import C "github.com/metacubex/mihomo/constant"

type proxiesSnapshot struct {
	versions []uint32
	proxies  []C.Proxy
}

type selectorCache struct {
	selected string
	head     *C.Proxy
	count    int
	resolved C.Proxy
}

func (s *Selector) currentSelected() string {
	if p := s.selName.Load(); p != nil {
		return *p
	}
	return s.selected
}

func (s *Selector) setSelected(name string) {
	n := name
	s.selected = name
	s.selName.Store(&n)
	s.selCache.Store(nil)
}

func (s *Selector) fastSelectedProxy(touch bool) C.Proxy {
	proxies := s.GetProxies(touch)
	if len(proxies) == 0 {
		return nil
	}
	want := s.currentSelected()
	head := &proxies[0]
	if c := s.selCache.Load(); c != nil && c.selected == want && c.head == head && c.count == len(proxies) {
		return c.resolved
	}
	resolved := proxies[0]
	for _, proxy := range proxies {
		if proxy.Name() == want {
			resolved = proxy
			break
		}
	}
	s.selCache.Store(&selectorCache{
		selected: want,
		head:     head,
		count:    len(proxies),
		resolved: resolved,
	})
	return resolved
}
