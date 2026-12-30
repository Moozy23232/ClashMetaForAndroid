package tunnel

import (
	"sync"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/tunnel"
)

func HealthCheck(name, node string) error {
	p := tunnel.Proxies()[name]
	if p == nil {
		return missingTarget
	}
	g, ok := p.Adapter().(outboundgroup.ProxyGroup)
	if !ok {
		return missingTarget
	}
	if node != "" {
		urls, expected := groupChecks(g, true)
		return testMember(g.Proxies(), urls, node, expected)
	}
	wg := &sync.WaitGroup{}

	for _, pr := range g.Providers() {
		wg.Add(1)

		go func(provider provider.ProxyProvider) {
			provider.HealthCheck()

			wg.Done()
		}(pr)
	}

	wg.Wait()
	return nil
}

func HealthCheckAll() {
	for _, g := range QueryProxyGroupNames(false) {
		go func(group string) {
			_ = HealthCheck(group, "")
		}(g)
	}
}
