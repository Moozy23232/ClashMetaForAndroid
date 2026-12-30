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
	if err := testMember(nodes, checks(first), "unavailable"); err != missingTarget {
		t.Fatal("stale member")
	}
	if err := testMember(nodes, checks(first), p.Name()); err != nil {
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
	if err := testMember(nodes, checks(second), p.Name()); err != nil {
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
	if err := testMember([]C.Proxy{adapter.NewProxy(outbound.NewDirect()), adapter.NewProxy(outbound.NewDirect())}, nil, "DIRECT"); err != missingTarget {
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
