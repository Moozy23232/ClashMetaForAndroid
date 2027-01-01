package tunnel

import (
	"container/heap"
	"context"
	"net/netip"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	M "github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

// Never serialize TrackerInfo or Metadata. They may contain credentials, a source
// address, paths and the remote proxy server. Only these fields cross JNI.
type connectionRow struct {
	ID      string   `json:"id"`
	Start   int64    `json:"start"`
	Net     string   `json:"net"`
	Host    string   `json:"host,omitempty"`
	IP      string   `json:"ip,omitempty"`
	Port    uint16   `json:"port,omitempty"`
	UID     uint32   `json:"uid,omitempty"`
	Process string   `json:"process,omitempty"`
	Rule    string   `json:"rule,omitempty"`
	Payload string   `json:"payload,omitempty"`
	Path    []string `json:"path,omitempty"`
	Route   string   `json:"route"`
	Up      int64    `json:"up"`
	Down    int64    `json:"down"`
}

type connectionSample struct {
	Total int             `json:"total"`
	Rows  []connectionRow `json:"rows"`
}

const maxLive = 128

type recentTrackers []*statistic.TrackerInfo

func (q recentTrackers) Len() int { return len(q) }
func (q recentTrackers) Less(i, j int) bool {
	if q[i].Start.Equal(q[j].Start) {
		return q[i].UUID.String() < q[j].UUID.String()
	}
	return q[i].Start.Before(q[j].Start)
}
func (q recentTrackers) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *recentTrackers) Push(x any)   { *q = append(*q, x.(*statistic.TrackerInfo)) }
func (q *recentTrackers) Pop() any     { old := *q; i := len(old) - 1; *q = old[:i]; return old[i] }

func label(value string, limit int) string {
	if !utf8.ValidString(value) || strings.ContainsAny(value, "@?\\") ||
		strings.Contains(value, "://") || strings.IndexFunc(value, func(r rune) bool { return unicode.IsControl(r) || unicode.Is(unicode.Cf, r) }) >= 0 {
		return ""
	}
	// Permit a CIDR rule, never a path or a URL.
	if strings.Contains(value, "/") {
		if _, err := netip.ParsePrefix(value); err != nil {
			return ""
		}
	}
	if len(value) <= limit {
		return value
	}
	for !utf8.RuneStart(value[limit]) {
		limit--
	}
	return value[:limit] + "…"
}

// The tracker stores the terminal adapter first, followed by the outer groups.
// Never infer the transport from a node's display name or the number of groups.
func routeType(p C.Proxy) string {
	if p != nil {
		switch p.Type() {
		case C.Direct:
			return "direct"
		case C.Shadowsocks, C.ShadowsocksR, C.Snell, C.Socks5, C.Http, C.Vmess, C.Vless,
			C.Trojan, C.Hysteria, C.Hysteria2, C.WireGuard, C.Tuic, C.Ssh, C.Mieru, C.AnyTLS,
			C.Sudoku, C.Masque, C.TrustTunnel, C.Naive, C.ShadowQuic, C.OpenVPN, C.GostRelay:
			return "proxy"
		}
	}
	return "unknown"
}

// TrackerInfo carries names, not an immutable adapter type. The monotonic
// Start time must be strictly newer than both the loaded profile and the last
// observed replacement of that provider's proxies. No wall-clock comparison.
type providerEpoch struct {
	version uint32
	since   time.Time
}
type connectionEpoch struct {
	since     time.Time
	providers map[string]providerEpoch
}

// ConfigSession owns only loads submitted in one run of the Android core.
// Its count and the published epoch are protected by catalog.
type ConfigSession struct {
	loading int
}

var catalog = struct {
	sync.Mutex
	session *ConfigSession
	epoch   *connectionEpoch
}{session: new(ConfigSession)}

func CurrentConfigSession() *ConfigSession {
	catalog.Lock()
	defer catalog.Unlock()
	return catalog.session
}

// The caller serializes default and profile publication. Retire old readers
// before the core changes providers. Submissions during reset get no session.
func ResetConfigSession(applyDefault func()) {
	catalog.Lock()
	catalog.session = nil
	catalog.epoch = nil
	catalog.Unlock()

	applyDefault()

	catalog.Lock()
	catalog.session = new(ConfigSession)
	catalog.Unlock()
}

// Never hold the catalog lock over a load, provider I/O or tracker scans.
func (s *ConfigSession) ObserveConfigLoad(load func() error) error {
	catalog.Lock()
	if s == nil || s != catalog.session {
		catalog.Unlock()
		return context.Canceled
	}
	s.loading++
	catalog.epoch = nil
	catalog.Unlock()
	err := load()
	catalog.Lock()
	defer catalog.Unlock()
	s.loading--
	if s != catalog.session {
		return context.Canceled
	}
	if err == nil && s.loading == 0 {
		e := &connectionEpoch{providers: make(map[string]providerEpoch)}
		e.versions(M.Providers(), time.Now)
		e.since = time.Now()
		catalog.epoch = e
	}
	return err
}

// Version() changes under the same core mutex as the provider's node slice.
// The first observation of a new version is a safe, conservative lower bound.
func (e *connectionEpoch) versions(providers map[string]P.ProxyProvider, now func() time.Time) map[string]providerEpoch {
	result := make(map[string]providerEpoch, len(providers))
	for name, p := range providers {
		version := p.Version()
		previous, known := e.providers[name]
		if !known || previous.version != version {
			previous = providerEpoch{version: version, since: now()}
		}
		result[name] = previous
	}
	e.providers = result
	return result
}

type adapterIndex struct {
	since     time.Time
	versions  map[string]providerEpoch
	local     map[string]C.Proxy
	providers map[string]P.ProxyProvider
	indexed   map[string]map[string]C.Proxy
}

func (a *adapterIndex) terminal(info *statistic.TrackerInfo) C.Proxy {
	if !a.since.IsZero() && !info.Start.After(a.since) {
		return nil
	}
	node := info.Chain.Last()
	if node == "" {
		return nil
	}
	name := info.ProviderChain.Last()
	if name == "" {
		return a.local[node]
	}
	// Read already-loaded provider entries. Do not touch, update or test them.
	p := a.providers[name]
	if p == nil {
		return nil
	}
	epoch, known := a.versions[name]
	if !known || !info.Start.After(epoch.since) || epoch.version != p.Version() {
		return nil
	}
	if a.indexed[name] == nil {
		byName := map[string]C.Proxy{}
		for _, item := range p.Proxies() {
			if _, dup := byName[item.Name()]; dup {
				byName[item.Name()] = nil
			} else {
				byName[item.Name()] = item
			}
		}
		if p.Version() != epoch.version {
			return nil
		}
		a.indexed[name] = byName
	}
	return a.indexed[name][node]
}

func (a *adapterIndex) project(info *statistic.TrackerInfo) connectionRow {
	m := info.Metadata
	row := connectionRow{
		ID: info.UUID.String(), Start: info.Start.UnixMilli(), Net: m.NetWork.String(),
		Host: label(m.RuleHost(), 253), Port: m.DstPort, UID: observedUID(m), Process: label(m.Process, 128),
		Rule: label(info.Rule, 48), Payload: label(info.RulePayload, 164),
		Up: info.UploadTotal.Load(), Down: info.DownloadTotal.Load(), Route: routeType(a.terminal(info)),
	}
	if info.Rule == C.InUser.String() || strings.HasPrefix(info.Rule, "Src") || strings.HasPrefix(info.Rule, "ProcessPath") {
		row.Payload = ""
	}
	if m.DstIP.IsValid() {
		row.IP = m.DstIP.Unmap().WithZone("").String()
	}
	for i, name := range info.Chain {
		if i == 8 {
			row.Path = append(row.Path, "…")
			break
		}
		display := label(name, 84)
		if display == "" {
			display = "—"
		}
		row.Path = append(row.Path, display)
	}
	return row
}

func sampleConnections(m *statistic.Manager, index adapterIndex) connectionSample {
	newest := make(recentTrackers, 0, maxLive)
	batch := connectionSample{Rows: []connectionRow{}}
	m.Range(func(t statistic.Tracker) bool {
		info := t.Info()
		if info == nil || info.Metadata == nil || info.Metadata.Type == C.INNER {
			return true
		}
		batch.Total++
		if len(newest) < maxLive {
			heap.Push(&newest, info)
		} else if info.Start.After(newest[0].Start) || (info.Start.Equal(newest[0].Start) && info.UUID.String() > newest[0].UUID.String()) {
			newest[0] = info
			heap.Fix(&newest, 0)
		}
		return true
	})
	sort.Sort(sort.Reverse(newest))
	index.indexed = make(map[string]map[string]C.Proxy)
	for _, info := range newest {
		batch.Rows = append(batch.Rows, index.project(info))
	}
	return batch
}

func QueryConnections() *connectionSample {
	catalog.Lock()
	e := catalog.epoch
	if e == nil {
		catalog.Unlock()
		return nil
	}
	index := adapterIndex{local: M.Proxies(), providers: M.Providers(), since: e.since}
	index.versions = e.versions(index.providers, time.Now)
	catalog.Unlock()
	batch := sampleConnections(statistic.DefaultManager, index)
	catalog.Lock()
	defer catalog.Unlock()
	// A load overlapping the sample invalidates the entire sample, not the
	// connections. JSON null is a failed read, never a successful empty list.
	if catalog.epoch != e {
		return nil
	}
	return &batch
}
