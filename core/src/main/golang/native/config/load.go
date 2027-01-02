package config

import (
	"context"
	"net/netip"
	"os"
	P "path"
	"runtime"
	"strings"
	"sync"

	"cfa/native/app"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/component/fakeip"
	"github.com/metacubex/mihomo/component/resolver"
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

	// Parsing may fail or be superseded and must not flush a bucket still
	// serving the VPN. Bind validated ranges only at publication.
	persist := rawCfg.Profile.StoreFakeIP
	rawCfg.Profile.StoreFakeIP = false
	cfg, err := Parse(rawCfg)
	if err != nil {
		log.Errorln("Load %s: %s", path, err.Error())

		return err
	}

	cfg.Profile.StoreFakeIP = persist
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
	if cfg.Profile.StoreFakeIP {
		var err error
		if cfg.DNS.FakeIPPool, err = persistentPool(cfg.DNS.FakeIPPool); err != nil {
			return err
		}
		if cfg.DNS.FakeIPPool6, err = persistentPool(cfg.DNS.FakeIPPool6); err != nil {
			return err
		}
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

// Use the live, persistent allocator only when the Android overlay recognizes
// this exact family and network. A reload may still have DNS replies in flight
// against the previous resolver. Two cursors for one bucket can issue duplicates.
func persistentPool(pool *fakeip.Pool) (*fakeip.Pool, error) {
	if pool == nil {
		return nil, nil
	}
	if live, ok := resolver.DefaultHostMapper.(interface {
		PersistentFakeIPPool(netip.Prefix) *fakeip.Pool
	}); ok {
		if p := live.PersistentFakeIPPool(pool.IPNet()); p != nil {
			return p, nil
		}
	}
	return fakeip.New(fakeip.Options{IPNet: pool.IPNet(), Persistence: true})
}
