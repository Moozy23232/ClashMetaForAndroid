package outboundgroup

import (
	"strings"
	"sync/atomic"

	C "github.com/metacubex/mihomo/constant"
)

var emptyGroupSelection = ""

type atomicString struct {
	ptr atomic.Pointer[string]
}

func (a *atomicString) Load() string {
	if p := a.ptr.Load(); p != nil {
		return *p
	}
	return ""
}

func (a *atomicString) Store(s string) {
	if s == "" {
		a.ptr.Store(&emptyGroupSelection)
		return
	}
	v := s
	a.ptr.Store(&v)
}

func (a *atomicString) ClearIfEqual(expected string) {
	cur := a.ptr.Load()
	if cur == nil || *cur != expected {
		return
	}
	a.ptr.CompareAndSwap(cur, &emptyGroupSelection)
}

type atomicProxy struct {
	ptr atomic.Pointer[C.Proxy]
}

func (a *atomicProxy) Load() C.Proxy {
	if p := a.ptr.Load(); p != nil {
		return *p
	}
	return nil
}

func (a *atomicProxy) Store(proxy C.Proxy) {
	if proxy == nil {
		a.ptr.Store(nil)
		return
	}
	p := proxy
	a.ptr.Store(&p)
}

// isLikelyDomainHost returns true when host ends with an ASCII letter and
// contains neither ':' nor '%', guaranteeing it cannot be an IPv4/IPv6 literal.
func isLikelyDomainHost(host string) bool {
	if len(host) == 0 {
		return false
	}
	last := host[len(host)-1] | 0x20
	if last < 'a' || last > 'z' {
		return false
	}
	return strings.IndexByte(host, ':') < 0 && strings.IndexByte(host, '%') < 0
}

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
