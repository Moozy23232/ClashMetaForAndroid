package config

import (
	"sync"
	"testing"

	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/log"
)

func TestAndroidLogMirror(t *testing.T) {
	old := logcatLevel.Load()
	defer logcatLevel.Store(old)
	cfg := &config.Config{General: &config.General{}, Controller: &config.Controller{}}
	for _, level := range []log.LogLevel{log.INFO, log.WARNING, log.SILENT, log.DEBUG, log.ERROR, log.INFO} {
		cfg.General.LogLevel = level
		configureLogcat(cfg)
		for severity := log.DEBUG; severity <= log.ERROR; severity++ {
			e := log.Event{LogLevel: severity, Payload: "example [APP]"}
			if MirrorToLogcat(e) != (severity >= level || severity >= log.WARNING) {
				t.Errorf("level=%v severity=%v", level, severity)
			}
			e.Payload = "[APP] example"
			if !MirrorToLogcat(e) {
				t.Error("missing application event")
			}
		}
	}
	debug := log.Event{LogLevel: log.DEBUG}
	for _, controller := range []config.Controller{
		{ExternalController: "test"}, {ExternalControllerTLS: "test"},
		{ExternalControllerUnix: "test"}, {ExternalControllerPipe: "test"},
	} {
		cfg.Controller = &controller
		configureLogcat(cfg)
		if !MirrorToLogcat(debug) {
			t.Error("live debug suppressed")
		}
	}
	cfg.Controller = &config.Controller{}
	configureLogcat(cfg)
	if MirrorToLogcat(debug) {
		t.Error("stale live controller")
	}
}

func TestAndroidLogMirrorDuringLoad(t *testing.T) {
	old := logcatLevel.Load()
	defer logcatLevel.Store(old)
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; i < 10000; i++ {
			if !MirrorToLogcat(log.Event{LogLevel: log.DEBUG, Payload: "[APP] test"}) {
				t.Error("missing application event")
				return
			}
		}
	}()
	cfg := &config.Config{General: &config.General{}, Controller: &config.Controller{}}
	for i := 0; i < 10000; i++ {
		cfg.General.LogLevel = log.LogLevel(i % 5)
		configureLogcat(cfg)
	}
	wg.Wait()
}
