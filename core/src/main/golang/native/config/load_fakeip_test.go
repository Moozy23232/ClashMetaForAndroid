//go:build cmfa

package config

import (
	"context"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"testing"

	"github.com/metacubex/mihomo/component/profile/cachefile"
	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
	D "github.com/miekg/dns"
)

// Run with the Android FakeIP overlay. Keep the cachefile and published
// resolver in their own process, as in TestValidationKeepsActiveFakeIP.
func TestLiveFakeIPReload(t *testing.T) {
	const flag = "CMFA_RELOAD_FAKEIP_CHILD"
	if os.Getenv(flag) != "1" {
		cmd := exec.Command(os.Args[0], "-test.run=^TestLiveFakeIPReload$")
		cmd.Env = append(os.Environ(), flag+"=1")
		if output, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("reload child: %v\n%s", err, output)
		}
		return
	}
	C.SetHomeDir(t.TempDir())
	dir := t.TempDir()
	loadProfile := func(v4, ttl, extra string) error {
		t.Helper()
		yaml := "ipv6: true\nproxies: [{name: current, type: direct}]\nrules: [\"MATCH,DIRECT\"]\n" +
			"dns:\n  enable: true\n  ipv6: true\n  enhanced-mode: fake-ip\n  nameserver: [127.0.0.1:30530]\n" +
			"  fake-ip-ttl: " + ttl + "\n  fake-ip-range: " + v4 + "\n  fake-ip-range6: 'fd00:18::/112'\n" + extra
		if err := os.WriteFile(filepath.Join(dir, "config.yaml"), []byte(yaml), 0600); err != nil {
			t.Fatal(err)
		}
		return Load(dir)
	}
	ask := func(service resolver.Service, name string, typ uint16, ttl uint32) netip.Addr {
		t.Helper()
		msg, err := service.ServeMsg(context.Background(), new(D.Msg).SetQuestion(name+".", typ))
		if err != nil || msg == nil || len(msg.Answer) != 1 || msg.Answer[0].Header().Ttl != ttl {
			t.Fatalf("bad reply for %q: %v (%v)", name, msg, err)
		}
		if typ == D.TypeA {
			return netip.AddrFrom4([4]byte(msg.Answer[0].(*D.A).A.To4()))
		}
		return netip.AddrFrom16([16]byte(msg.Answer[0].(*D.AAAA).AAAA))
	}
	verify := func(ip netip.Addr, name string) {
		t.Helper()
		db := cachefile.Cache().FakeIpStore()
		if ip.Is6() {
			db = cachefile.Cache().FakeIpStore6()
		}
		if got, ok := db.GetByHost(name); !ok || got != ip {
			t.Errorf("%s lost forward mapping for %v", name, ip)
		}
		if got, ok := resolver.FindHostByIP(ip); !ok || got != name {
			t.Errorf("%s reverse mapping changed to %q", name, got)
		}
	}
	const prefix = "198.18.0.1/16"
	if err := loadProfile(prefix, "3", ""); err != nil {
		t.Fatal(err)
	}
	old := resolver.DefaultService
	const cached = "watch.fixture.invalid"
	cached4 := ask(old, cached, D.TypeA, 3)
	cached6 := ask(old, cached, D.TypeAAAA, 3)
	if err := loadProfile("198.19.0.1/16", "5", "sniffer:\n  enable: true\n  sniff: {UNKNOWN: {ports: [443]}}\n"); err == nil {
		t.Fatal("expected rejection after DNS parse")
	}
	verify(cached4, cached)
	verify(cached6, cached)
	if err := loadProfile(prefix, "7", ""); err != nil {
		t.Fatal(err)
	}
	current := resolver.DefaultService
	verify(cached4, cached)
	verify(cached6, cached)
	// The older DNS exchange obtained its service before publication and
	// finishes late. It must not issue an address the new service just used.
	for _, typ := range []uint16{D.TypeA, D.TypeAAAA} {
		const now, late = "new.fixture.invalid", "late.fixture.invalid"
		started := ask(current, now, typ, 7)
		delayed := ask(old, late, typ, 3)
		verify(started, now)
		verify(delayed, late)
	}
	resolver.StoreFakePoolState()
	if err := loadProfile("198.19.0.1/16", "11", ""); err != nil {
		t.Fatal(err)
	}
	actual := ask(resolver.DefaultService, cached, D.TypeA, 11)
	if !netip.MustParsePrefix("198.19.0.0/16").Contains(actual) {
		t.Fatalf("reused old subnet: %v", actual)
	}
	verify(actual, cached)
	verify(cached6, cached)
}
