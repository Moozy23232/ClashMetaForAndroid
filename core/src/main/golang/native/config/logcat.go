package config

import (
	"strings"
	"sync/atomic"

	"github.com/metacubex/mihomo/common/observable"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/log"
)

// Keep standalone Go builds on the stock API. The Android delivery overlay
// registers this one permanent subscriber with its existing logcat filter.
// Interactive capture and external controllers stay on log.Subscribe.
func SubscribeLogcat() observable.Subscription[log.Event] {
	return log.Subscribe()
}

// Zero keeps the original debug stream until the first config is applied.
var logcatLevel atomic.Int32

func configureLogcat(cfg *config.Config) {
	// Only trim debug and informational copies. Never suppress system
	// warnings or errors that Android diagnostics received before.
	level := cfg.General.LogLevel
	if level > log.WARNING {
		level = log.WARNING
	}
	c := cfg.Controller
	// A controller can change log levels without another Android profile load.
	// Keep the original mirror in that case, including live debug sessions.
	if c.ExternalController != "" || c.ExternalControllerTLS != "" ||
		c.ExternalControllerUnix != "" || c.ExternalControllerPipe != "" {
		level = log.DEBUG
	}
	logcatLevel.Store(int32(level))
}

// MirrorToLogcat only governs Android's system log, not the app's log subscriber.
func MirrorToLogcat(event log.Event) bool {
	return event.LogLevel >= log.LogLevel(logcatLevel.Load()) || strings.HasPrefix(event.Payload, "[APP]")
}
