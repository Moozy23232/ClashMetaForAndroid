package config

import (
	"context"
	"fmt"
	"sync/atomic"
	"testing"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

type checkedEndpoint struct {
	*adapter.Proxy
	probes *atomic.Int64
}

func (p *checkedEndpoint) URLTest(context.Context, string, utils.IntRanges[uint16]) (uint16, error) {
	p.probes.Add(1)
	return 125, nil
}

// Use the real check queue and permanent subscriber. Replace only the probes.
// A final application marker drains the relay before measuring the next batch.
func BenchmarkAndroidCheckLogs(b *testing.B) {
	old, oldFloor := log.Level(), logcatLevel.Load()
	defer log.SetLevel(old)
	defer logcatLevel.Store(oldFloor)
	log.SetLevel(log.INFO)
	cfg := &config.Config{General: &config.General{LogLevel: log.INFO}, Controller: &config.Controller{}}
	configureLogcat(cfg)
	var calls, relayed atomic.Int64
	nodes := make([]C.Proxy, 174)
	for i := range nodes {
		base := outbound.NewBase(outbound.BaseOption{Name: fmt.Sprintf("item-%d", i), Type: C.Direct})
		nodes[i] = &checkedEndpoint{adapter.NewProxy(base), &calls}
	}
	sub := SubscribeLogcat()
	defer log.UnSubscribe(sub)
	barrier := make(chan bool)
	go func() {
		for e := range sub {
			if e.Payload == "[APP] barrier" {
				barrier <- true
				continue
			}
			if e.LogLevel == log.DEBUG {
				relayed.Add(1)
				if MirrorToLogcat(e) {
					b.Error("unexpected debug delivery")
				}
			}
		}
	}()
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		for j := 0; j < 2; j++ {
			hc := provider.NewHealthCheck(nodes, "https://fixture.invalid/check", 5000, 0, false, nil)
			pd, err := provider.NewCompatibleProvider("group", nodes, hc)
			if err != nil {
				b.Fatal(err)
			}
			pd.HealthCheck()
			if err := pd.Close(); err != nil {
				b.Fatal(err)
			}
		}
		log.Debugln("[APP] barrier")
		<-barrier
	}
	b.StopTimer()
	if calls.Load() != int64(b.N)*348 {
		b.Fatal("changed probe count")
	}
	b.ReportMetric(float64(calls.Load())/float64(b.N), "probes/op")
	b.ReportMetric(float64(relayed.Load())/float64(b.N), "relay/op")
}
