package config

import (
	"context"
	"os"
	P "path"
	"runtime"
	"strings"
	"sync"

	"cfa/native/app"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/log"
)

func logDns(cfg *config.RawConfig) {
	bytes, err := yaml.Marshal(&cfg.DNS)
	if err != nil {
		log.Warnln("Marshal dns: %s", err.Error())

		return
	}

	log.Infoln("dns:")

	for _, line := range strings.Split(string(bytes), "\n") {
		log.Infoln("  %s", line)
	}
}

func UnmarshalAndPatch(profilePath string) (*config.RawConfig, error) {
	configPath := P.Join(profilePath, "config.yaml")

	configData, err := os.ReadFile(configPath)
	if err != nil {
		return nil, err
	}

	rawConfig, err := config.UnmarshalRawConfig(configData)
	if err != nil {
		return nil, err
	}

	if err := process(rawConfig, profilePath); err != nil {
		return nil, err
	}

	return rawConfig, nil
}

func Parse(rawConfig *config.RawConfig) (*config.Config, error) {
	cfg, err := config.ParseRawConfig(rawConfig)
	if err != nil {
		return nil, err
	}

	return cfg, nil
}

func applyConfig(cfg *config.Config) {
	configureLogcat(cfg)
	hub.ApplyConfig(cfg)
}

// Capture the session before dispatch to the JNI worker.
func PrepareLoad(path string) func() error {
	session := tunnel.CurrentConfigSession()
	return func() error {
		return session.ObserveConfigLoad(func() error { return load(path, session) })
	}
}

func Load(path string) error {
	return PrepareLoad(path)()
}

func load(path string, session *tunnel.ConfigSession) error {
	rawCfg, err := UnmarshalAndPatch(path)
	if err != nil {
		log.Errorln("Load %s: %s", path, err.Error())

		return err
	}

	if session != tunnel.CurrentConfigSession() {
		return context.Canceled
	}
	logDns(rawCfg)

	cfg, err := Parse(rawCfg)
	if err != nil {
		log.Errorln("Load %s: %s", path, err.Error())

		return err
	}

	if err := publish(session, cfg, rawCfg.ClashForAndroid.UiSubtitlePattern); err != nil {
		destroyProviders(cfg)
		return err
	}

	runtime.GC()

	return nil
}

// Mihomo already serializes executor.ApplyConfig. Include route setup,
// the session check and subtitle in the publication boundary, not file I/O,
// parsing, GC or JNI completion. A reset can overtake a slow parse.
var publishing sync.Mutex

func publish(session *tunnel.ConfigSession, cfg *config.Config, pattern string) error {
	publishing.Lock()
	defer publishing.Unlock()
	if session == nil || session != tunnel.CurrentConfigSession() {
		return context.Canceled
	}
	applyConfig(cfg)
	app.ApplySubtitlePattern(pattern)
	return nil
}

func LoadDefault() {
	cfg, err := config.Parse([]byte{})
	if err != nil {
		panic(err.Error())
	}

	publishing.Lock()
	defer publishing.Unlock()
	tunnel.ResetConfigSession(func() { applyConfig(cfg) })
}
