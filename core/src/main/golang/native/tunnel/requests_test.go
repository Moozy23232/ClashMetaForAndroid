package tunnel

import (
	"encoding/json"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	rules "github.com/metacubex/mihomo/rules/common"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

type namedRoute struct {
	C.Proxy
	name string
	kind C.AdapterType
}

func (p namedRoute) Name() string        { return p.name }
func (p namedRoute) Type() C.AdapterType { return p.kind }

func TestRequestsRealTracker(t *testing.T) {
	direct := adapter.NewProxy(outbound.NewDirect())
	left, right := net.Pipe()
	defer right.Close()
	conn := outbound.NewConn(left, direct)
	conn.AppendToChains(namedRoute{direct, "Auto", C.URLTest})
	conn.AppendToChains(namedRoute{direct, "Routing", C.Selector})
	src := net.TCPAddr{IP: net.IPv4(192, 0, 2, 41), Port: 12345}
	dst := net.TCPAddr{IP: net.IPv4(198, 18, 0, 10), Port: 443}
	meta := &C.Metadata{Type: C.TUN, NetWork: C.TCP, RawSrcAddr: &src, RawDstAddr: &dst, SrcIP: src.AddrPort().Addr(),
		Host: "shop.example", DstIP: netip.MustParseAddr("203.0.113.10"), DstPort: 443, Process: "org.example.app",
		InUser: "never-serialize", ProcessPath: "never-serialize"}
	rule := rules.NewDomainSuffix("example", direct.Name())
	if ok, _ := rule.Match(meta, C.RuleMatchHelper{}); !ok {
		t.Fatal("fixture does not match")
	}
	tracker := statistic.NewTCPTracker(conn, statistic.DefaultManager, meta, rule, 700, 2300, false)
	defer tracker.Close()
	batch := sampleConnections(statistic.DefaultManager, adapterIndex{local: map[string]C.Proxy{direct.Name(): direct}})
	if len(batch.Rows) != 1 {
		t.Fatalf("got %d live", len(batch.Rows))
	}
	r := batch.Rows[0]
	if r.Route != "direct" || r.Host != "shop.example" || r.IP != "203.0.113.10" || r.Port != 443 || r.Process != meta.Process ||
		r.Rule != "DomainSuffix" || r.Payload != "example" || r.Net != "tcp" || strings.Join(r.Path, ",") != "DIRECT,Auto,Routing" ||
		r.Up != 700 || r.Down != 2300 || r.Start <= 0 {
		t.Fatalf("%+v", r)
	}
	if uid := ConnectionOwner(r.ID, nil, func(n, s, d string) int {
		if n != "tcp" || s != src.String() || d != dst.String() {
			t.Fatal("wrong tuple")
		}
		return 10101
	}); uid != 10101 {
		t.Fatal("owner")
	}
	raw, _ := json.Marshal(batch)
	if strings.Contains(string(raw), "never-serialize") || strings.Contains(string(raw), "192.0.2.41") {
		t.Fatal("private metadata escaped")
	}
	tracker.Close()
	if sampleConnections(statistic.DefaultManager, adapterIndex{}).Total != 0 || ConnectionOwner(r.ID, nil, nil) != -1 {
		t.Fatal("closed connection resurrected")
	}
}

func TestRequestsTerminalAndSensitiveFields(t *testing.T) {
	real := adapter.NewProxy(outbound.NewDirect())
	providerNode := namedRoute{real, "remote", C.AnyTLS}
	index := adapterIndex{local: map[string]C.Proxy{"remote": real}, providers: map[string]P.ProxyProvider{"fixture": &versionedFixture{nodes: []C.Proxy{providerNode}}}, indexed: map[string]map[string]C.Proxy{}}
	index.versions = map[string]providerEpoch{"fixture": {}}
	f := &statistic.TrackerInfo{Start: time.Now(), Metadata: &C.Metadata{NetWork: C.UDP, Host: "https://invalid.example/path?token=hidden", SniffHost: "api.example"}, Chain: C.Chain{"remote", "DIRECT"}, ProviderChain: C.Chain{"fixture", ""}, Rule: "RuleSet", RulePayload: "domestic"}
	r := index.project(f)
	if r.Route != "proxy" || r.Host != "api.example" || r.Net != "udp" || r.Payload != "domestic" {
		t.Fatal("provider")
	}
	f.ProviderChain = nil
	for _, typ := range []C.AdapterType{C.Reject, C.RejectDrop, C.Pass, C.Dns, C.Compatible, C.Selector, C.PassRule, C.Rematch} {
		index.local["remote"] = namedRoute{real, "remote", typ}
		if index.project(f).Route != "unknown" {
			t.Fatal("special target")
		}
	}
	f.Metadata.SniffHost = ""
	f.Chain = C.Chain{"https://secret.example/sub?key=abc"}
	f.Rule = C.InUser.String()
	f.RulePayload = "credential"
	r = index.project(f)
	if r.Payload != "" || r.Host != "" || r.Route != "unknown" || r.Path[0] != "—" {
		t.Fatal("unsafe metadata")
	}
	f.Chain = nil
	if index.project(f).Route != "unknown" || label("192.0.2.0/24", 24) == "" {
		t.Fatal("missing chain or CIDR")
	}
}

func TestRequestsBoundedAndNoInventedShortConnection(t *testing.T) {
	manager := new(statistic.Manager)
	real := adapter.NewProxy(outbound.NewDirect())
	for i := 0; i < maxLive+3; i++ {
		a, b := net.Pipe()
		defer b.Close()
		tracker := statistic.NewTCPTracker(outbound.NewConn(a, real), manager, &C.Metadata{Type: C.TUN}, nil, int64(i), 0, false)
		tracker.Info().Start = time.Unix(int64(i), 0)
		defer tracker.Close()
		if i == 0 {
			tracker.Close()
		}
	}
	batch := sampleConnections(manager, adapterIndex{})
	if batch.Total != maxLive+2 || len(batch.Rows) != maxLive || batch.Rows[0].Up != maxLive+2 || batch.Rows[maxLive-1].Up != 3 {
		t.Fatal("newest first and bounded")
	}
}

type versionedFixture struct {
	P.ProxyProvider
	nodes   []C.Proxy
	version uint32
	race    bool
}

func (p *versionedFixture) Version() uint32 { return p.version }
func (p *versionedFixture) Proxies() []C.Proxy {
	if p.race {
		p.version++
	}
	return p.nodes
}

func TestRequestsProfilesAndProvidersCannotRelabelOldTrackers(t *testing.T) {
	base := time.Now()
	old := &statistic.TrackerInfo{Start: base, Metadata: &C.Metadata{}, Chain: C.Chain{"same", "selector"}}
	fresh := &statistic.TrackerInfo{Start: base.Add(3 * time.Second), Metadata: &C.Metadata{}, Chain: old.Chain}
	for _, pair := range []struct {
		before, after C.AdapterType
		first, next   string
	}{
		{C.Direct, C.AnyTLS, "direct", "proxy"}, {C.AnyTLS, C.Direct, "proxy", "direct"},
	} {
		old.ProviderChain = nil
		fresh.ProviderChain = nil
		x := adapterIndex{local: map[string]C.Proxy{"same": namedRoute{nil, "same", pair.before}}, since: base.Add(-time.Second)}
		if x.project(old).Route != pair.first {
			t.Fatal("first route")
		}
		x.local["same"] = namedRoute{nil, "same", pair.after}
		x.since = base.Add(time.Second)
		if x.project(old).Route != "unknown" || x.project(fresh).Route != pair.next {
			t.Fatal("late first observation across profile reload")
		}
		old.ProviderChain = C.Chain{"list"}
		fresh.ProviderChain = old.ProviderChain
		provider := &versionedFixture{nodes: []C.Proxy{namedRoute{nil, "same", pair.before}}, version: 1}
		e := connectionEpoch{providers: make(map[string]providerEpoch)}
		x = adapterIndex{providers: map[string]P.ProxyProvider{"list": provider}, indexed: make(map[string]map[string]C.Proxy)}
		x.versions = e.versions(x.providers, func() time.Time { return base.Add(-time.Second) })
		if x.project(old).Route != pair.first {
			t.Fatal("old provider mapping")
		}
		provider.version++
		provider.nodes = []C.Proxy{namedRoute{nil, "same", pair.after}}
		if x.project(old).Route != "unknown" {
			t.Fatal("cached provider changed mid-read")
		}
		x.indexed = make(map[string]map[string]C.Proxy)
		x.versions = e.versions(x.providers, func() time.Time { return base.Add(time.Second) })
		if x.project(old).Route != "unknown" || x.project(fresh).Route != pair.next {
			t.Fatal("late first observation across provider replacement")
		}
		x.indexed = make(map[string]map[string]C.Proxy)
		provider.race = true
		if x.project(fresh).Route != "unknown" {
			t.Fatal("provider changed while materializing")
		}
	}
}

func TestRequestsDiscardSamplesDuringReload(t *testing.T) {
	if err := ObserveConfigLoad(func() error {
		if QueryConnections() != nil {
			t.Fatal("in-flight load returned a complete snapshot")
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if QueryConnections() == nil {
		t.Fatal("successful load did not publish a new epoch")
	}
}

func TestLabelFastPathEquivalence(t *testing.T) {
	cases := []struct {
		in    string
		limit int
		want  string
	}{
		{"example.com", 253, "example.com"},
		{"abcdefghij", 5, "abcde…"},
		{"user@example.com", 64, ""},
		{"a?b=c", 64, ""},
		{"a\\b", 64, ""},
		{"https://example.com/path", 64, ""},
		{"192.0.2.0/24", 24, "192.0.2.0/24"},
		{"/etc/passwd", 64, ""},
		{"bad\nline", 64, ""},
		{"bidi\u202ehost", 64, ""},
		{"中文域名测试", 6, "中文…"},
		{string([]byte{0xff, 0xfe}), 64, ""},
	}
	for _, tc := range cases {
		if got := label(tc.in, tc.limit); got != tc.want {
			t.Fatalf("label(%q, %d) = %q, want %q", tc.in, tc.limit, got, tc.want)
		}
	}
}

func TestRecentTrackersUUIDOrderMatchesString(t *testing.T) {
	same := time.Unix(100, 0)
	var a, b statistic.TrackerInfo
	a.Start = same
	b.Start = same
	a.UUID = [16]byte{0x01, 0x23, 0x45, 0x67, 0x89, 0xab, 0xcd, 0xef, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01}
	b.UUID = [16]byte{0x01, 0x23, 0x45, 0x67, 0x89, 0xab, 0xcd, 0xef, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02}
	q := recentTrackers{&a, &b}
	if !q.Less(0, 1) || q.Less(1, 0) {
		t.Fatal("raw UUID byte ordering disagreed")
	}
}

func BenchmarkLabelASCII(b *testing.B) {
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if label("api.github.com", 253) == "" {
			b.Fatal("empty")
		}
	}
}

func TestSampleConnectionsEmptyZeroAllocAndJSONArray(t *testing.T) {
	empty := new(statistic.Manager)
	idx := adapterIndex{}
	batch := sampleConnections(empty, idx)
	if batch.Total != 0 || batch.Rows == nil || len(batch.Rows) != 0 {
		t.Fatalf("unexpected empty batch: %+v", batch)
	}
	raw, err := json.Marshal(batch)
	if err != nil {
		t.Fatal(err)
	}
	if string(raw) != `{"total":0,"rows":[]}` {
		t.Fatalf("unexpected empty JSON: %s", raw)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		if s := sampleConnections(empty, idx); s.Total != 0 || len(s.Rows) != 0 {
			t.Fatal("non-empty")
		}
	}); allocs != 0 {
		t.Fatalf("empty sampleConnections allocs = %v, want 0", allocs)
	}
}

func BenchmarkSampleConnections(b *testing.B) {
	empty := new(statistic.Manager)
	b.Run("empty", func(b *testing.B) {
		b.ReportAllocs()
		idx := adapterIndex{}
		for i := 0; i < b.N; i++ {
			_ = sampleConnections(empty, idx)
		}
	})

	manager := new(statistic.Manager)
	real := adapter.NewProxy(outbound.NewDirect())
	conns := make([]net.Conn, 200)
	trackers := make([]statistic.Tracker, 200)
	for i := range conns {
		a, peer := net.Pipe()
		conns[i] = peer
		meta := &C.Metadata{
			Type:    C.TUN,
			NetWork: C.TCP,
			Host:    "api.github.com",
			DstIP:   netip.MustParseAddr("140.82.121.6"),
			DstPort: 443,
			Process: "org.example.app",
		}
		tr := statistic.NewTCPTracker(outbound.NewConn(a, real), manager, meta, nil, int64(i), int64(i*2), false)
		tr.Info().Start = time.Unix(int64(i+1), 0)
		trackers[i] = tr
	}
	defer func() {
		for i := range trackers {
			trackers[i].Close()
			conns[i].Close()
		}
	}()
	b.Run("200-active-local", func(b *testing.B) {
		b.ReportAllocs()
		idx := adapterIndex{local: map[string]C.Proxy{real.Name(): real}}
		for i := 0; i < b.N; i++ {
			s := sampleConnections(manager, idx)
			if s.Total != 200 || len(s.Rows) != maxLive {
				b.Fatalf("unexpected sample: total=%d rows=%d", s.Total, len(s.Rows))
			}
		}
	})
}
