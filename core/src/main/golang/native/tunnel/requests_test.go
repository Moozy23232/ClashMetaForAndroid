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
	if uid := ConnectionOwner(r.ID, func(n, s, d string) int {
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
	if sampleConnections(statistic.DefaultManager, adapterIndex{}).Total != 0 || ConnectionOwner(r.ID, nil) != -1 {
		t.Fatal("closed connection resurrected")
	}
}

func TestRequestsTerminalAndSensitiveFields(t *testing.T) {
	real := adapter.NewProxy(outbound.NewDirect())
	providerNode := namedRoute{real, "remote", C.AnyTLS}
	index := adapterIndex{local: map[string]C.Proxy{"remote": real}, providers: map[string]P.ProxyProvider{"fixture": fixtureProvider{proxies: []C.Proxy{providerNode}}}, indexed: map[string]map[string]C.Proxy{}}
	f := &statistic.TrackerInfo{Metadata: &C.Metadata{NetWork: C.UDP, Host: "https://invalid.example/path?token=hidden", SniffHost: "api.example"}, Chain: C.Chain{"remote", "DIRECT"}, ProviderChain: C.Chain{"fixture", ""}, Rule: "RuleSet", RulePayload: "domestic"}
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
