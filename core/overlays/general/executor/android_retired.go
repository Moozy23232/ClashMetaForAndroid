package executor

import (
	"github.com/metacubex/mihomo/adapter/provider"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/tunnel"
)

// The executor serializes commits. Retire only automatic checks belonging
// to groups that are no longer installed. A parent group can keep a child
// reachable through several GC cycles, even after a service reset.
func replaceGroupChecks(proxies map[string]C.Proxy, providers map[string]P.ProxyProvider) {
	_, previous := tunnel.UpdateProxies(proxies, providers)
	stopRetiredChecks(previous, providers)
}

func stopRetiredChecks(previous, current map[string]P.ProxyProvider) {
	var retired map[*provider.CompatibleProvider]struct{}
	for _, p := range previous {
		if group, ok := p.(*provider.CompatibleProvider); ok && group != nil {
			if retired == nil {
				retired = make(map[*provider.CompatibleProvider]struct{})
			}
			retired[group] = struct{}{}
		}
	}
	if len(retired) == 0 {
		return
	}
	for _, p := range current {
		if group, ok := p.(*provider.CompatibleProvider); ok {
			delete(retired, group)
		}
	}
	for group := range retired {
		// This concrete Close only stops its HealthCheck. Do not close
		// proxies, user connections, resource fetchers or arbitrary providers.
		_ = group.Close()
	}
}
