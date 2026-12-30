package tunnel

import (
	"context"
	"crypto/x509"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	P "github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
)

type fixtureProvider struct {
	provider.ProxyProvider
	proxies []C.Proxy
	url     string
}

func (f fixtureProvider) Proxies() []C.Proxy     { return f.proxies }
func (f fixtureProvider) HealthCheckURL() string { return f.url }

func TestScopedCheckAndLatestHistory(t *testing.T) {
	// Exercise the pinned adapter's real HEAD and status history on loopback only.
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodHead || r.URL.Path != "/check" {
			t.Errorf("unexpected probe")
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()
	p := adapter.NewProxy(outbound.NewDirect())
	nodes := []C.Proxy{p}
	first := server.URL + "/check"
	second := first + "?other"
	checks := func(url string) checkTargets {
		return targetsFor([]provider.ProxyProvider{fixtureProvider{proxies: nodes, url: url}})
	}
	if p.LastDelayForTestUrl(first) != 65535 {
		t.Fatal("core sentinel changed")
	}
	if _, ms := checks(first).sample(p); ms != 0 {
		t.Fatal("untested")
	}
	if err := testMember(nodes, checks(first), "unavailable", nil); err != missingTarget {
		t.Fatal("stale member")
	}
	if err := testMember(nodes, checks(first), p.Name(), nil); err != nil {
		t.Fatal("loopback check")
	}
	if _, ms := checks(first).sample(p); ms < 1 || ms >= 65535 {
		t.Fatal("missing valid check")
	}
	if _, ms := checks(second).sample(p); ms != 0 {
		t.Fatal("wrong URL")
	}

	want, err := utils.NewUnsignedRanges[uint16]("201")
	if err != nil {
		t.Fatal("creating expected status")
	}
	if _, err := p.URLTest(context.Background(), second, want); err != nil {
		t.Fatal("loopback status check")
	}
	for i := 0; i < 100; i++ {
		if _, ms := checks(second).sample(p); ms != 65535 {
			t.Fatal("failure lost")
		}
		if url, ms := (checkTargets{}).sample(p); url != second || ms != 65535 {
			t.Fatal("latest")
		}
		if ms := convertProxies(nodes, checks(first), nil)[0].Delay; ms < 1 || ms >= 65535 {
			t.Fatal("unrelated check overwrote success")
		}
	}
	if err := testMember(nodes, checks(second), p.Name(), nil); err != nil {
		t.Fatal("retry")
	}
	if _, ms := checks(second).sample(p); ms <= 0 || ms >= 65535 {
		t.Fatal("stale failure")
	}
}

type fakeHistory struct {
	C.Proxy
	samples map[string]C.ProxyState
}

func (f *fakeHistory) ExtraDelayHistories() map[string]C.ProxyState { return f.samples }

func TestUnmeasuredAndAmbiguousCases(t *testing.T) {
	p := &fakeHistory{}
	if url, delay := (checkTargets{}).sample(p); url != C.DefaultTestURL || delay != 0 {
		t.Fatal("missing history")
	}
	at := time.Unix(10, 0)
	p.samples = map[string]C.ProxyState{
		"b": {Alive: false, History: []C.DelayHistory{{Time: at}}},
		"a": {Alive: true, History: []C.DelayHistory{{Time: at, Delay: 45000}}},
		"c": {Alive: true},
	}
	for i := 0; i < 100; i++ {
		if url, delay := (checkTargets{}).sample(p); url != "a" || delay != 45000 {
			t.Fatal("tie not stable")
		}
		if _, ms := (checkTargets{p: "c"}).sample(p); ms != 0 {
			t.Fatal("empty history")
		}
	}
	if err := testMember([]C.Proxy{adapter.NewProxy(outbound.NewDirect()), adapter.NewProxy(outbound.NewDirect())}, nil, "DIRECT", nil); err != missingTarget {
		t.Fatal("ambiguous member")
	}
}

func TestSafeCheckErrors(t *testing.T) {
	for _, tc := range []struct {
		err  error
		code string
	}{
		{context.Canceled, "CANCELLED"}, {context.DeadlineExceeded, "TIMEOUT"},
		{&net.DNSError{Name: "private.invalid"}, "DNS"},
		{x509.UnknownAuthorityError{}, "TLS"},
		{&net.OpError{Op: "dial", Err: errors.New("sensitive")}, "CONNECT"},
		{errors.New("sensitive"), "PROBE_FAILED"},
	} {
		if err := checkError(fmt.Errorf("private: %w", tc.err)); err.Error() != tc.code {
			t.Fatal("unexpected status")
		}
	}
	if checkError(nil) != nil {
		t.Fatal("false error")
	}
}

func TestExternalProviderWithExtraGroupCheck(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()
	p := adapter.NewProxy(outbound.NewDirect())
	nodes := []C.Proxy{p}
	primary, extra := server.URL+"/main", server.URL+"/extra"
	hc := P.NewHealthCheck(nodes, primary, 2500, 0, true, nil)
	pd, err := P.NewInlineProvider("fixture", nil, func([]byte) ([]C.Proxy, error) { return nodes, nil }, hc)
	if err != nil {
		t.Fatal("provider creation")
	}
	defer pd.Close()
	g, err := outboundgroup.ParseProxyGroup(map[string]any{
		"name": "fixture group", "type": "url-test", "use": []string{"fixture"},
		"url": extra, "expected-status": "201",
	}, map[string]C.Proxy{"COMPATIBLE": p}, map[string]provider.ProxyProvider{"fixture": pd}, nil, nil)
	if err != nil {
		t.Fatal("group creation")
	}
	pd.HealthCheck()
	if _, ms := targetsFor(g.Providers()).sample(p); ms == 0 || ms == 65535 {
		t.Fatal("provider did not pass")
	}
	display, _ := groupChecks(g, false)
	if target, ms := display.sample(p); target != extra || ms != 65535 {
		t.Fatal("group result masked by provider")
	}
	urls, status := groupChecks(g, true)
	if err := testMember(g.Proxies(), urls, p.Name(), status); err == nil || err.Error() != "PROBE_FAILED" {
		t.Fatal("retry ignored the group's expected status")
	}
	if _, ms := display.sample(p); ms != 65535 {
		t.Fatal("retry changed to a different check")
	}
}

func TestEmptyProviderAndSharedInlineGroups(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodHead {
			t.Error("unexpected method")
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()
	p := adapter.NewProxy(outbound.NewDirect())
	nodes := []C.Proxy{p}
	empty := P.NewHealthCheck(nodes, "", 2500, 0, true, nil)
	pd, err := P.NewInlineProvider("fixture", nil, func([]byte) ([]C.Proxy, error) { return nodes, nil }, empty)
	if err != nil {
		t.Fatal("provider creation")
	}
	defer pd.Close()
	providers := map[string]provider.ProxyProvider{"fixture": pd}
	makeGroup := func(kind, name string, external bool) outboundgroup.ProxyGroup {
		config := map[string]any{"name": name, "type": kind, "url": server.URL + "/" + name}
		if external {
			config["use"] = []string{"fixture"}
		} else {
			config["proxies"] = []string{p.Name()}
		}
		group, err := outboundgroup.ParseProxyGroup(config, map[string]C.Proxy{"COMPATIBLE": p, p.Name(): p}, providers, nil, nil)
		if err != nil {
			t.Fatal("group creation")
		}
		return group
	}
	for _, tc := range []struct {
		kind, name string
		external   bool
	}{
		{"url-test", "extra", true}, {"url-test", "auto", false}, {"fallback", "backup", false}, {"select", "choose", false},
	} {
		group := makeGroup(tc.kind, tc.name, tc.external)
		urls, expected := groupChecks(group, true)
		want := server.URL + "/" + tc.name
		if url, ms := urls.sample(p); url != want || ms != 0 {
			t.Fatal("did not isolate an untested group")
		}
		// Never permit a request to an address outside the loopback fixture.
		if err := testMember(group.Proxies(), urls, p.Name(), expected); err != nil {
			t.Fatal("initial single probe")
		}
		view, _ := groupChecks(group, false)
		if url, ms := view.sample(p); url != want || ms < 1 || ms >= 65535 {
			t.Fatal("single probe not visible in group")
		}
		before := len(p.ExtraDelayHistories()[want].History)
		for _, pr := range group.Providers() {
			pr.HealthCheck()
		}
		if len(p.ExtraDelayHistories()[want].History) != before+1 {
			t.Fatal("group check used a different address")
		}
	}
}
