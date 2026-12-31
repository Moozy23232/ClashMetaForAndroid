package tunnel

import (
	"bytes"
	"net/netip"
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

var emptyConnectionRows = []connectionRow{}

type recentTrackers []*statistic.TrackerInfo

func trackerOlder(a, b *statistic.TrackerInfo) bool {
	if a.Start.Equal(b.Start) {
		return bytes.Compare(a.UUID[:], b.UUID[:]) < 0
	}
	return a.Start.Before(b.Start)
}

func (q recentTrackers) Len() int           { return len(q) }
func (q recentTrackers) Less(i, j int) bool { return trackerOlder(q[i], q[j]) }
func (q recentTrackers) Swap(i, j int)      { q[i], q[j] = q[j], q[i] }

type recentEntry struct {
	info *statistic.TrackerInfo
	id   string
}

func pushRecent(h []recentEntry, e recentEntry) []recentEntry {
	i := len(h)
	h = append(h, e)
	for i > 0 {
		p := (i - 1) / 2
		if !trackerOlder(h[i].info, h[p].info) {
			break
		}
		h[i], h[p] = h[p], h[i]
		i = p
	}
	return h
}

func siftDownRecent(h []recentEntry, i int) {
	n := len(h)
	for {
		left := 2*i + 1
		if left >= n {
			break
		}
		smallest := left
		if right := left + 1; right < n && trackerOlder(h[right].info, h[left].info) {
			smallest = right
		}
		if !trackerOlder(h[smallest].info, h[i].info) {
			break
		}
		h[i], h[smallest] = h[smallest], h[i]
		i = smallest
	}
}

func label(value string, limit int) string {
	// Single-pass ASCII fast path for typical hostnames, process names, and rule labels.
	asciiClean := true
	for i := 0; i < len(value); i++ {
		b := value[i]
		if b < 0x20 || b >= 0x7f || b == '@' || b == '?' || b == '\\' || b == '/' {
			asciiClean = false
			break
		}
	}
	if asciiClean {
		if len(value) <= limit {
			return value
		}
		return value[:limit] + "…"
	}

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

var catalog struct {
	sync.Mutex
	loading int
	epoch   *connectionEpoch
}

// Observe only the existing Android load boundary. The lock is never held
// during loading, tracker traversal, or provider network activity.
func ObserveConfigLoad(load func() error) error {
	catalog.Lock()
	catalog.loading++
	catalog.epoch = nil
	catalog.Unlock()
	err := load()
	catalog.Lock()
	defer catalog.Unlock()
	catalog.loading--
	if err == nil && catalog.loading == 0 {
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
		if a.indexed == nil {
			a.indexed = make(map[string]map[string]C.Proxy)
		}
		a.indexed[name] = byName
	}
	return a.indexed[name][node]
}

func (a *adapterIndex) project(info *statistic.TrackerInfo) connectionRow {
	return a.projectWithID(info, "")
}

func (a *adapterIndex) projectWithID(info *statistic.TrackerInfo, id string) connectionRow {
	if id == "" {
		id = info.UUID.String()
	}
	m := info.Metadata
	row := connectionRow{
		ID: id, Start: info.Start.UnixMilli(), Net: m.NetWork.String(),
		Host: label(m.RuleHost(), 253), Port: m.DstPort, UID: observedUID(m), Process: label(m.Process, 128),
		Rule: label(info.Rule, 48), Payload: label(info.RulePayload, 164),
		Up: info.UploadTotal.Load(), Down: info.DownloadTotal.Load(), Route: routeType(a.terminal(info)),
	}
	if info.Rule == C.InUser.String() || strings.HasPrefix(info.Rule, "Src") || strings.HasPrefix(info.Rule, "ProcessPath") {
		row.Payload = ""
	}
	if m.DstIP.IsValid() {
		if !m.DstIP.Is4In6() && m.DstIP.Zone() == "" {
			row.IP = m.DstIP.String()
		} else {
			row.IP = m.DstIP.Unmap().WithZone("").String()
		}
	}
	if n := len(info.Chain); n > 0 {
		if n > 9 {
			n = 9
		}
		row.Path = make([]string, 0, n)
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
	}
	return row
}

func sampleConnections(m *statistic.Manager, index adapterIndex) connectionSample {
	var newestBuf [maxLive]recentEntry
	newest := newestBuf[:0]
	total := 0
	m.Range(func(t statistic.Tracker) bool {
		info := t.Info()
		if info == nil || info.Metadata == nil || info.Metadata.Type == C.INNER {
			return true
		}
		total++
		if len(newest) < maxLive {
			newest = pushRecent(newest, recentEntry{info: info, id: t.ID()})
		} else if trackerOlder(newest[0].info, info) {
			newest[0] = recentEntry{info: info, id: t.ID()}
			siftDownRecent(newest, 0)
		}
		return true
	})
	if len(newest) == 0 {
		return connectionSample{Total: total, Rows: emptyConnectionRows}
	}
	rows := make([]connectionRow, len(newest))
	for idx := len(newest) - 1; idx >= 0; idx-- {
		top := newest[0]
		last := len(newest) - 1
		if last > 0 {
			newest[0] = newest[last]
			newest = newest[:last]
			siftDownRecent(newest, 0)
		} else {
			newest = newest[:0]
		}
		rows[idx] = index.projectWithID(top.info, top.id)
	}
	return connectionSample{Total: total, Rows: rows}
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
