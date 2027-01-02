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

// Load and FetchAndValid share the service process and its cachefile singleton.
// Use a child to avoid changing other tests' resolver, cache or global settings.
func TestValidationKeepsActiveFakeIP(t *testing.T) {
	const flag = "CMFA_FETCH_ACTIVE_CHILD"
	if os.Getenv(flag) != "1" {
		cmd := exec.Command(os.Args[0], "-test.run=^TestValidationKeepsActiveFakeIP$")
		cmd.Env = append(os.Environ(), flag+"=1")
		if output, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("validation child: %v\n%s", err, output)
		}
		return
	}
	C.SetHomeDir(t.TempDir())
	const prefix = "198.18.0.1/16"
	profile := func(subnet, extra string) string {
		t.Helper()
		dir := t.TempDir()
		text := "ipv6: true\nproxies: [{name: current, type: direct}]\nrules: [\"MATCH,DIRECT\"]\n" +
			"dns:\n  enable: true\n  ipv6: true\n  enhanced-mode: fake-ip\n  nameserver: [127.0.0.1:30530]\n" +
			"  fake-ip-range: " + subnet + "\n  fake-ip-range6: 'fd00:18::/112'\n" + extra
		if err := os.WriteFile(filepath.Join(dir, "config.yaml"), []byte(text), 0600); err != nil {
			t.Fatal(err)
		}
		return dir
	}
	if err := Load(profile(prefix, "")); err != nil {
		t.Fatal(err)
	}
	active := resolver.DefaultService
	const host = "watch.fixture.invalid"
	for _, tc := range []struct {
		label, subnet, extra string
		save, invalid        bool
	}{
		{"before first cursor save", prefix, "", false, false},
		{"different range after save", "198.19.0.1/16", "", true, false},
		{"rejected after parsing DNS", prefix, "sniffer:\n  enable: true\n  sniff: {UNKNOWN: {ports: [443]}}\n", false, true},
	} {
		if err := resolver.FlushFakeIP(); err != nil {
			t.Fatal(err)
		}
		for _, typ := range []uint16{D.TypeA, D.TypeAAAA} {
			if _, err := resolver.ServeMsg(context.Background(), new(D.Msg).SetQuestion(host+".", typ)); err != nil {
				t.Fatal(err)
			}
		}
		if tc.save {
			resolver.StoreFakePoolState()
		}
		db := cachefile.Cache()
		v4, ok4 := db.FakeIpStore().GetByHost(host)
		v6, ok6 := db.FakeIpStore6().GetByHost(host)
		if !ok4 || !ok6 || !v4.Is4() || !v6.Is6() {
			t.Fatal("active profile must persist both addresses")
		}
		err := FetchAndValid(profile(tc.subnet, tc.extra), "", false, func(string) {})
		if (err != nil) != tc.invalid {
			t.Fatalf("%s: unexpected validation result: %v", tc.label, err)
		}
		if resolver.DefaultService != active {
			t.Fatal("validation published a DNS service")
		}
		for _, ip := range []netip.Addr{v4, v6} {
			if name, ok := resolver.FindHostByIP(ip); !ok || name != host {
				t.Errorf("%s: lost reverse mapping for %v", tc.label, ip)
			}
		}
		if got, ok := db.FakeIpStore().GetByHost(host); !ok || got != v4 {
			t.Errorf("%s: lost IPv4 assignment", tc.label)
		}
		if got, ok := db.FakeIpStore6().GetByHost(host); !ok || got != v6 {
			t.Errorf("%s: lost IPv6 assignment", tc.label)
		}
	}
}
