package tunnel

import (
	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/component/fakeip"
	"github.com/metacubex/mihomo/component/resource"
)

func Suspend(s bool) {
	// Caused by ACTION_SCREEN_OFF / ACTION_SCREEN_ON.
	// Pause periodic background health-check and provider pull/retry timers,
	// and flush pending FakeIP write-behind batches so zero maintenance timers
	// wake the CPU/radio while locked.
	//
	// WARNING: don't call core's Tunnel.OnSuspend/OnRunning at here,
	// this will cause the core to stop processing new incoming connections when the screen is locked.
	provider.SetScreenSuspended(s)
	resource.SetScreenSuspended(s)
	if s {
		fakeip.FlushPending()
	}
}
