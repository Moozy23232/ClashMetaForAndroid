// Build version-pinned DNS fixes for the Android core.
package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"go/format"
	"log"
	"os"
	"path/filepath"
	"strings"
)

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0.
func patch(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected DoQ source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	replaceSection := func(start, end, body string) {
		i, j := strings.Index(s, start), strings.Index(s, end)
		if i < 0 || j <= i {
			log.Fatal("unexpected DoQ section")
		}
		change(s[i:j], body)
	}
	replaceSection("// getConnection opens", "// hasConnection returns", `// failed identifies the exact connection whose stream could not be opened.
// A different connection means another exchange already replaced it.
func (doq *dnsOverQUIC) getConnection(ctx context.Context, failed *quic.Conn) (*quic.Conn, error) {
	doq.connMu.RLock()
	conn := doq.conn
	doq.connMu.RUnlock()
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if conn != nil && conn != failed {
		return conn, nil
	}

	doq.connMu.Lock()
	defer doq.connMu.Unlock()
	// Both a cold miss and a failed open can wait behind another dial.
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if current := doq.conn; current != nil {
		if current != failed {
			return current, nil
		}
		_ = current.CloseWithError(QUICCodeNoError, "")
		doq.conn = nil
	}
	next, err := doq.openConnection(ctx)
	if err != nil {
		return nil, err
	}
	doq.conn = next
	return next, nil
}

`)
	replaceSection("// openStream opens", "// openConnection opens", `// Return the actual owner so a late exchange error cannot retire its successor.
func (doq *dnsOverQUIC) openStream(ctx context.Context, conn *quic.Conn) (*quic.Stream, *quic.Conn, error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stream, err := conn.OpenStreamSync(ctx)
	if err == nil {
		return stream, conn, nil
	}
	if ctx.Err() != nil {
		return nil, nil, ctx.Err()
	}
	next, err := doq.getConnection(ctx, conn)
	if err != nil {
		return nil, nil, err
	}
	stream, err = next.OpenStreamSync(ctx)
	if err != nil && ctx.Err() != nil {
		return nil, nil, ctx.Err()
	}
	return stream, next, err
}

`)
	change(`		// Close the active connection to make sure we'll try to re-connect.
		doq.closeConnWithError(err)

`, "")
	change(`	if err != nil {
		// If we're unable to exchange messages, make sure the connection is
		// closed and signal about an internal error.
		doq.closeConnWithError(err)
	}

`, "")
	change("\t\"net\"\n", "\t\"net\"\n\t\"os\"\n")
	change("doq.closeConnWithError(nil)", "doq.closeConnWithError(nil, nil)")
	change("doq.getConnection(ctx, true)", "doq.getConnection(ctx, nil)")
	change(`var stream *quic.Stream
	stream, err = doq.openStream(ctx, conn)`, `stream, owner, err := doq.openStream(ctx, conn)
	defer func() {
		if err == nil || owner == nil {
			return
		}
		// AfterFunc below uses a deadline to wake this stream, not the
		// whole connection. Keep other in-flight queries alive (RFC 9250).
		if stream != nil && ctx.Err() != nil && errors.Is(err, os.ErrDeadlineExceeded) {
			const requestCancelled quic.StreamErrorCode = 0x3
			stream.CancelRead(requestCancelled)
			stream.CancelWrite(requestCancelled)
			err = ctx.Err()
			return
		}
		doq.closeConnWithError(err, owner)
	}()`)
	change("closeConnWithError(err error) {", "closeConnWithError(err error, owner *quic.Conn) {")
	change(`if doq.conn == nil {
		// Do nothing, there's no active conn anyways.`, `if doq.conn == nil || (owner != nil && owner != doq.conn) {
		// ResetConnection is unconditional. An exchange owns only its stream's connection.`)
	return s
}

// Leave the DNS owner reachable only from the resolver graph, not a
// transport callback. The dialer, host, selected address and TLS policy
// must remain the same as for a live upstream.
func patchDoH(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected DoH source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	change("\t// Quote from https://www.rfc-editor.org/rfc/rfc8484.html:", `	// The transport no longer keeps its owner alive. Do not let Close run
	// until the response body and any retries have completed.
	defer runtime.KeepAlive(doh)

	// Quote from https://www.rfc-editor.org/rfc/rfc8484.html:`)
	change("\ttransport := &http.Transport{", `	// Capturing the resolver here would keep the old server reachable
	// from its live connection after a profile reload.
	dialer := doh.dialer
	transport := &http.Transport{`)
	change("return doh.dialer.DialContext(ctx, network, addr)", "return dialer.DialContext(ctx, network, addr)")
	change("\trt := &http3.Transport{", `	// Capture only the immutable dial inputs, as in the TCP transport.
	dialer, serverHost := doh.dialer, doh.url.Host
	rt := &http3.Transport{`)
	change("return doh.dialQuic(ctx, addr, tlsCfg, cfg)", "return dialDoHQUIC(dialer, serverHost, ctx, addr, tlsCfg, cfg)")
	change("func (doh *dnsOverHTTPS) dialQuic(ctx context.Context,", "func dialDoHQUIC(dialer *dnsDialer, serverHost string, ctx context.Context,")
	change("packetConn, err := doh.dialer.ListenPacket(ctx, \"udp\", addr)", "packetConn, err := dialer.ListenPacket(ctx, \"udp\", addr)")
	change("if host, _, err := net.SplitHostPort(doh.url.Host); err == nil {", "if host, _, err := net.SplitHostPort(serverHost); err == nil {")
	change("tlsCfg.ServerName = doh.url.Host", "tlsCfg.ServerName = serverHost")
	change("conn, err := doh.dialQuic(ctx, addr, tlsConfig, doh.getQUICConfig())", "conn, err := dialDoHQUIC(doh.dialer, doh.url.Host, ctx, addr, tlsConfig, doh.getQUICConfig())")
	change("client, err = doh.resetClient(ctx, err)", "client, err = doh.resetClient(ctx, err, client)")
	change("_, resErr := doh.resetClient(ctx, err)", "_, resErr := doh.resetClient(ctx, err, client)")
	change("resetClient(ctx context.Context, resetErr error)", "resetClient(ctx context.Context, resetErr error, failed *http.Client)")
	change("if errors.Is(resetErr, quic.Err0RTTRejected) {", `// A peer may already have replaced the failed client while this
	// response was in flight. Leave its streams and token store intact.
	if current := doh.client; current != nil && current != failed {
		return current, nil
	}

	if errors.Is(resetErr, quic.Err0RTTRejected) {`)
	return s
}

// miekg/dns packs the extended RCODE into the OPT TTL even when it is
// already zero. Do not let simultaneous upstream workers edit the same
// record. A worker reuses its private copy across transport retries.
const queryWorker = `go func() {
		m := m
		if len(m.Extra) != 0 && m.IsEdns0() != nil {
			m = m.Copy()
		}`

// Honor the existing query deadline without closing healthy, late race losers.
func patchDoT(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected DoT source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	change("var msg *D.Msg", "var msg, query *D.Msg")
	change("var conn net.Conn", `// Check cancellation before reading the shared question. Reuse
			// the same private query if an old connection fails.
			if query == nil {
				query = m
				if len(m.Extra) != 0 && m.IsEdns0() != nil {
					query = m.Copy()
				}
			}

			var conn net.Conn`)
	change("\t\"context\"\n", "\t\"context\"\n\t\"errors\"\n\t\"os\"\n")
	change("msg, _, err = dClient.ExchangeWithConn(m, dConn)", "msg, _, err = dClient.ExchangeWithConnContext(ctx, query, dConn)")
	change("conn = nil\n\t\t\t\tif isOldConn", `conn = nil
				if budgetErr := expiredDoTBudget(ctx, err); budgetErr != nil {
					err = budgetErr
					return
				}
				if isOldConn`)
	change("func (t *dnsOverTLS) dialContext(", `// A socket deadline can fire before the context timer publishes ctx.Err().
	// Only translate a socket deadline failure when the query's own budget ended.
	func expiredDoTBudget(ctx context.Context, err error) error {
		if !errors.Is(err, os.ErrDeadlineExceeded) {
			return nil
		}
		if cause := ctx.Err(); cause != nil {
			return cause
		}
		if deadline, ok := ctx.Deadline(); ok && !time.Now().Before(deadline) {
			return context.DeadlineExceeded
		}
		return nil
	}

	func (t *dnsOverTLS) dialContext(`)
	return s
}

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

// Publish a complete server list for both queries and asynchronous resets.
// Android + cmfa only. Keep all address parsing and fallback in upstream.
func patchSystem(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected Android DNS source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	change("import (", `import (
	"sync/atomic"
`)
	change("var systemResolver []dnsClient", `// Network changes, lookups, and asynchronous resets can overlap. Readers
// may finish with their old list, so never edit a published backing array.
var systemResolver atomic.Pointer[[]dnsClient]

func systemClientsSnapshot() []dnsClient {
	if list := systemResolver.Load(); list != nil {
		return *list
	}
	return nil
}`)
	change("\tif len(addr) == 0 {\n\t\tsystemResolver = nil\n\t}\n\n", "")
	change("\tsystemResolver = transform(ns, nil)", `	next := transform(ns, nil)
	systemResolver.Store(&next)`)
	change("return systemResolver, nil", "return systemClientsSnapshot(), nil")
	change("range systemResolver {", "range systemClientsSnapshot() {")
	return s
}

// ClearCache can race a delayed answer or a background refresh that outlives
// its caller. ResetConnection forgets singleflight entries, but the detached
// calls can still run to completion.
func patchResolver(s string) string {
	change := func(count int, old, next string) {
		if strings.Count(s, old) != count {
			log.Fatal("unexpected DNS resolver source segment")
		}
		s = strings.ReplaceAll(s, old, next)
	}
	change(1, "\t\"net/netip\"\n", "\t\"net/netip\"\n\t\"sync\"\n\t\"sync/atomic\"\n")
	change(1, `cache                 dnsCache`, `cache                 dnsCache
	// A lookup that predates a cache flush may finish for its original caller,
	// but must not repopulate this cache or schedule a retry after observing the flush.
	cacheEpoch  atomic.Uint64
	cacheWrites sync.RWMutex`)
	change(1, `msgToLogString(msg), expireTime.Format("2006-01-02 15:04:05")`, `(*logAnswer)(msg), logExpiry(expireTime)`)
	change(1, `continueFetch := false`, `epoch := r.cacheEpoch.Load()
	continueFetch := false`)
	change(1, `go func() {
				ctx, cancel := context.WithTimeout(context.Background(), resolver.DefaultDNSTimeout)`, `go func(staleAddress bool) {
				// This warm-up only exists to populate the cache.
				if r.cacheEpoch.Load() != epoch { return }
				q := m.Question[0]
				key := q.String()
				if staleAddress && (r.refreshCovered(key, q.Qtype) || r.cacheEpoch.Load() != epoch) { return }
				ctx, cancel := context.WithTimeout(context.Background(), resolver.DefaultDNSTimeout)`)
	change(1, `_, _ = r.exchangeWithoutCache(ctx, m) // ignore result, just for putMsgToCache
			}()`, `_, _ = r.exchangeWithoutCache(ctx, m, epoch, key)
			}(continueFetch && plainAddressQuestion(m))`)
	change(1, `return r.exchangeWithoutCache(ctx, m)`, `return r.exchangeWithoutCache(ctx, m, epoch, q.String())`)
	change(1, `func (r *Resolver) exchangeWithoutCache(ctx context.Context, m *D.Msg)`, `func (r *Resolver) exchangeWithoutCache(ctx context.Context, m *D.Msg, epoch uint64, key string)`)
	change(1, `ch := r.group.DoChan(q.String(), fn)`, `ch := r.group.DoChan(key, fn)`)
	change(1, `putMsgToCache(r.cache, q, result)`, `// Check and store as one operation with respect to ClearCache.
				// No resolver lock is held during network I/O or cache reads.
				r.cacheWrites.RLock()
				defer r.cacheWrites.RUnlock()
				if r.cacheEpoch.Load() == epoch {
					putMsgToCache(r.cache, q, result)
				}`)
	change(2, `!shared && ret.Opcode < retryMax { // retry`, `!shared && ret.Opcode < retryMax && r.cacheEpoch.Load() == epoch { // retry`)
	change(1, `r.cache.Clear()`, `r.cacheWrites.Lock()
		defer r.cacheWrites.Unlock()
		r.cache.Clear()
		r.cacheEpoch.Add(1)`)
	return s
}

func patchDNSUtil(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected DNS utility source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	change(`domain, msgToLogString(m), client.Address()`, `domain, (*logAnswer)(m), client.Address()`)
	const format = "func msgToLogString(msg *D.Msg) string {"
	change(format, `// Keep DNS answer formatting inside log's existing delivery decision.
type logAnswer D.Msg
func (m *logAnswer) String() string { return msgToLogString((*D.Msg)(m)) }
type logExpiry time.Time
func (expiry logExpiry) String() string { return time.Time(expiry).Format("2006-01-02 15:04:05") }

`+format)
	// Only the bare, synchronous RCODE client has unconditional priority.
	const fixed = `		if _, isRCodeClient := client.(rcodeClient); isRCodeClient {
			msg, err = client.ExchangeContext(ctx, m)
			return msg, false, err
		}
`
	const picker = `	cache = true
	fast, ctx := picker.WithTimeout[*D.Msg](ctx, resolver.DefaultDNSTimeout)`
	change(fixed, "")
	change(picker, `	// A plain RCODE wins unconditionally, including over any earlier
	// clients. Do not start work the picker would never join. Wrapped
	// clients still go through the normal selection and cache path.
	for _, client := range clients {
`+fixed+`	}
`+picker)
	return s
}

func patchTruncatedTCP(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected DNS TCP fallback source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	change("go func() {", queryWorker)
	change(`"github.com/metacubex/mihomo/component/resolver"`, `"github.com/metacubex/mihomo/common/contextutils"
	"github.com/metacubex/mihomo/component/resolver"`)
	change(`defer tcpConn.Close()
			dConn.Conn = tcpConn
			msg, _, err = dClient.ExchangeWithConn(m, dConn)`, `dConn.Conn = tcpConn
			exchangeTruncatedTCP(ctx, dClient, m, dConn, func(answer *D.Msg, fail error) {
				ch <- result{answer, fail}
			})
			return`)
	return s + `
// The outer select closes the original UDP socket, not this dedicated
// TCP fallback. A faster resolver can cancel the batch while TCP is reading.
func exchangeTruncatedTCP(ctx context.Context, client *D.Client, m *D.Msg, conn *D.Conn, reply func(*D.Msg, error)) {
	stop := contextutils.AfterFunc(ctx, func() { _ = conn.Close() })
	defer func() {
		if stop() {
			_ = conn.Close()
		}
	}()
	if err := ctx.Err(); err != nil {
		reply(nil, err)
		return
	}
	msg, _, err := client.ExchangeWithConn(m, conn)
	if err != nil && ctx.Err() != nil {
		reply(nil, ctx.Err())
		return
	}
	// As in the original exchange, publish before a potentially blocking close.
	reply(msg, err)
}
`
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: prepare.go <core root> <base overlay.json> <output directory>")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	root = filepath.Join(root, "dns")
	out, err := filepath.Abs(os.Args[3])
	must(err)
	must(os.MkdirAll(out, 0755))
	data, err := os.ReadFile(os.Args[2])
	must(err)
	var o struct{ Replace map[string]string }
	must(json.Unmarshal(data, &o))
	if o.Replace == nil {
		log.Fatal("missing base overlay")
	}
	add := func(name, to string) {
		dest := filepath.Join(root, name)
		if _, ok := o.Replace[dest]; ok {
			log.Fatal("conflicting overlay for ", name)
		}
		o.Replace[dest] = to
	}
	addFile := func(name string) {
		if _, err := os.Lstat(filepath.Join(root, name)); !os.IsNotExist(err) {
			log.Fatal("unexpected upstream file ", name)
		}
		file, err := filepath.Abs(filepath.Join("dns", name))
		must(err)
		_, err = os.Stat(file)
		must(err)
		add(name, file)
	}
	checked := func(name, pin string) string {
		src, err := os.ReadFile(name)
		must(err)
		s := strings.ReplaceAll(string(src), "\r\n", "\n")
		if fmt.Sprintf("%x", sha256.Sum256([]byte(s))) != pin {
			log.Fatal("review pinned DNS source ", name)
		}
		return s
	}
	pinned := func(name, pin string) string {
		if _, ok := o.Replace[filepath.Join(root, name)]; ok {
			log.Fatal("conflicting overlay for ", name)
		}
		return checked(filepath.Join(root, name), pin)
	}
	apply := func(name, pin, test string, patch func(string) string) {
		s := pinned(name, pin)
		changed, err := format.Source([]byte(patch(s)))
		must(err)
		target := filepath.Join(out, name)
		add(name, target)
		must(os.WriteFile(target, changed, 0644))
		addFile(test)
	}
	// Moving the fixed answer before picker creation relies on it ignoring the picker context.
	pinned("rcode.go", "332a26c9dbbd67b725e67d6b8e06b00680cf5e5e6e97e49d6b241a7e66cf8578")
	apply("doq.go", "e41e2799fc479df8f7506e0f45fc20d64d9f54a957ee5117588c64f86f4735df", "android_doq_test.go", patch)
	apply("doh.go", "50d6a2f979433768e0a8edddd6e37fd3e37b921c71326924501a27fe6cea6897", "android_doh_test.go", patchDoH)
	apply("dot.go", "0c018bc055d511c0e87dfdc36c64cc4a1dcd88b6f07251a37864820749a62049", "android_dot_test.go", patchDoT)
	apply("patch_android.go", "415e4721fa87e6066e302777ce95def3df04aad3e45fb072291b0327b614a6ba", "android_system_test.go", patchSystem)
	apply("resolver.go", "0c220bd20dd760abe2586ec79e9cc6d0af1949e263b0c5d205fafbd50ae24912", "android_cache_test.go", patchResolver)
	apply("client.go", "b11cea570b82d782aa222a1fa994a91534aa845e340ffac0cc55b3fce7fad9c6", "android_client_test.go", patchTruncatedTCP)
	apply("util.go", "24831a2b5e10fe3b8d074d537a1512025adc298968b3afa6bdef0ac3e10bae6e", "android_dnslog_test.go", patchDNSUtil)
	addFile("android_batch_test.go")

	// The read-only accessors depend on the effective cache and flight layouts.
	// A standalone DNS test uses the pinned upstream LRU. The Android build
	// uses the earlier snapshot overlay instead.
	lru := filepath.Join(root, "../common/lru/lrucache.go")
	if mapped, ok := o.Replace[lru]; ok {
		checked(mapped, "be05c1f10b3159a5d2f00a0dfd779e800dba00cca88ee4ea0d34ca49fa2999ab")
	} else {
		checked(lru, "77a92762bf8f3076cfd49a5fb71188905342d9c07ae5dccaf4a5c6daaf211b46")
	}
	pinned("../common/arc/arc.go", "d8c94dba27199b9bc043308a324d96d57cb964864458fd368b1be2c0d56d9b60")
	pinned("../common/arc/entry.go", "773309500f42c6126224ee3028a816ae8d434f6e267bf7cd64a7d4aa3973d091")
	pinned("../common/singleflight/singleflight.go", "cf643b378a75d3cf9c104682f735e8d9cb4104c57979964ca20b0716aad81069")
	addFile("../common/lru/android_refresh.go")
	addFile("../common/arc/android_refresh.go")
	addFile("../common/singleflight/android_refresh.go")
	addFile("android_refresh.go")
	addFile("android_refresh_test.go")
	addFile("android_wire_test.go")
	data, err = json.Marshal(o)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android DNS reconnect, lifetime and DoT deadline overlay")
}
