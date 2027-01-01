// Generate derived DNS files next to earlier overlays, never inside Mihomo.
package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"
)

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0, LF checkout.
const (
	resolverSHA   = "0c220bd20dd760abe2586ec79e9cc6d0af1949e263b0c5d205fafbd50ae24912"
	utilSHA       = "24831a2b5e10fe3b8d074d537a1512025adc298968b3afa6bdef0ac3e10bae6e"
	middlewareSHA = "1a5441041b42f7298fe75267839d3979e85ebd9c418adfc75b4e83d29565afff"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go DNS_DIR INPUT_OVERLAY OUTPUT_DIR")
	}
	src, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if src == out {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)

	loadVerified := func(name, wantHash string) (string, string) {
		path := filepath.Join(src, name)
		data, err := os.ReadFile(path)
		must(err)
		code := strings.ReplaceAll(string(data), "\r\n", "\n")
		if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != wantHash {
			log.Fatalf("dns/%s changed (%s). Review DNS overlay before updating the pin.", name, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		return strings.Replace(code, from, to, 1)
	}

	// resolver.go: value-type D.Question cache key, sync cache-hit LookupIP fast path, compact singleflight key, debug-only msgToDomain.
	resolverPath, resolverCode := loadVerified("resolver.go", resolverSHA)
	resolverCode = replaceOne(
		resolverCode,
		"type dnsCache interface {\n\tGetWithExpire(key string) (*D.Msg, time.Time, bool)\n\tSetWithExpire(key string, value *D.Msg, expire time.Time)\n\tClear()\n}",
		"type dnsCache interface {\n\tGetWithExpire(key D.Question) (*D.Msg, time.Time, bool)\n\tSetWithExpire(key D.Question, value *D.Msg, expire time.Time)\n\tClear()\n}",
		"dnsCache interface",
	)
	resolverCode = replaceOne(
		resolverCode,
		"\t\treturn arc.New(arc.WithSize[string, *D.Msg](config.CacheMaxSize))\n",
		"\t\treturn arc.New(arc.WithSize[D.Question, *D.Msg](config.CacheMaxSize))\n",
		"newCache arc",
	)
	resolverCode = replaceOne(
		resolverCode,
		"\t\treturn lru.New(lru.WithSize[string, *D.Msg](config.CacheMaxSize), lru.WithStale[string, *D.Msg](true))\n",
		"\t\treturn lru.New(lru.WithSize[D.Question, *D.Msg](config.CacheMaxSize), lru.WithStale[D.Question, *D.Msg](true))\n",
		"newCache lru",
	)
	resolverCode = replaceOne(
		resolverCode,
		"func (r *Resolver) LookupIPPrimaryIPv4(ctx context.Context, host string) (ips []netip.Addr, err error) {\n\tch := make(chan []netip.Addr, 1)\n",
		"func (r *Resolver) LookupIPPrimaryIPv4(ctx context.Context, host string) (ips []netip.Addr, err error) {\n\tif ips, ok := r.tryLookupPrimaryIPv4Fast(host); ok {\n\t\treturn ips, nil\n\t}\n\tch := make(chan []netip.Addr, 1)\n",
		"resolver.go LookupIPPrimaryIPv4 fast path",
	)
	resolverCode = replaceOne(
		resolverCode,
		"func (r *Resolver) LookupIP(ctx context.Context, host string) (ips []netip.Addr, err error) {\n\tch := make(chan []netip.Addr, 1)\n",
		"func (r *Resolver) LookupIP(ctx context.Context, host string) (ips []netip.Addr, err error) {\n\tif ips, err, ok := r.tryLookupIPFast(host); ok {\n\t\treturn ips, err\n\t}\n\tch := make(chan []netip.Addr, 1)\n",
		"resolver.go LookupIP sync fast path",
	)
	resolverCode = replaceOne(
		resolverCode,
		"\tips, err = r.lookupIP(ctx, host, D.TypeA)\n\tvar waitIPv6 *time.Timer\n",
		"\tips, err = r.lookupIP(ctx, host, D.TypeA)\n\tselect {\n\tcase ipv6s, open := <-ch:\n\t\tif !open && err != nil {\n\t\t\treturn nil, resolver.ErrIPNotFound\n\t\t}\n\t\treturn append(ips, ipv6s...), nil\n\tdefault:\n\t}\n\tvar waitIPv6 *time.Timer\n",
		"resolver.go LookupIP ready fast path",
	)
	resolverCode = replaceOne(
		resolverCode,
		"\tdomain := msgToDomain(m)\n\tmsg, expireTime, hit := getMsgFromCache(r.cache, q)\n\tif hit {\n\t\tlog.Debugln(\"[DNS] cache hit %s --> %s, expire at %s\", domain, msgToLogString(msg), expireTime.Format(\"2006-01-02 15:04:05\"))\n\t\tnow := time.Now()\n\t\tif expireTime.Before(now) {\n\t\t\tsetMsgTTL(msg, uint32(1)) // Continue fetch\n\t\t\tcontinueFetch = true\n\t\t} else {\n\t\t\t// updating TTL by subtracting common delta time from each DNS record\n\t\t\tupdateMsgTTL(msg, uint32(time.Until(expireTime).Seconds()))\n\t\t}\n\t\treturn\n\t}",
		"\tmsg, expireTime, hit := getMsgFromCache(r.cache, q)\n\tif hit {\n\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[DNS] cache hit %s --> %s, expire at %s\", msgToDomain(m), msgToLogString(msg), expireTime.Format(\"2006-01-02 15:04:05\"))\n\t\t}\n\t\tnow := time.Now()\n\t\tif expireTime.Before(now) {\n\t\t\tsetMsgTTL(msg, uint32(1)) // Continue fetch\n\t\t\tcontinueFetch = true\n\t\t} else {\n\t\t\t// updating TTL by subtracting common delta time from each DNS record\n\t\t\tupdateMsgTTL(msg, uint32(expireTime.Sub(now).Seconds()))\n\t\t}\n\t\treturn\n\t}",
		"resolver.go cache-hit fast path",
	)
	resolverCode = replaceOne(
		resolverCode,
		"\tq := m.Question[0]\n\n\tretryNum := 0\n",
		"\tq := m.Question[0]\n\tsfKey := singleflightQuestionKey(q)\n\n\tretryNum := 0\n",
		"resolver.go sfKey init",
	)
	if strings.Count(resolverCode, "r.group.DoChan(q.String(), fn)") != 3 {
		log.Fatalf("expected 3 occurrences of r.group.DoChan(q.String(), fn), got %d", strings.Count(resolverCode, "r.group.DoChan(q.String(), fn)"))
	}
	resolverCode = strings.ReplaceAll(resolverCode, "r.group.DoChan(q.String(), fn)", "r.group.DoChan(sfKey, fn)")
	resolverCode = replaceOne(
		resolverCode,
		"func (r *Resolver) lookupIP(ctx context.Context, host string, dnsType uint16) (ips []netip.Addr, err error) {\n\tip, err := netip.ParseAddr(host)\n\tif err == nil {\n\t\tip = ip.Unmap()\n\t\tisIPv4 := ip.Is4()\n\t\tif dnsType == D.TypeAAAA && !isIPv4 {\n\t\t\treturn []netip.Addr{ip}, nil\n\t\t} else if dnsType == D.TypeA && isIPv4 {\n\t\t\treturn []netip.Addr{ip}, nil\n\t\t} else {\n\t\t\treturn []netip.Addr{}, resolver.ErrIPVersion\n\t\t}\n\t}\n",
		"func (r *Resolver) lookupIP(ctx context.Context, host string, dnsType uint16) (ips []netip.Addr, err error) {\n\tif ips, err, ok := r.tryLookupSingleFast(host, dnsType); ok {\n\t\treturn ips, err\n\t}\n",
		"resolver.go lookupIP single fast path",
	)

	// util.go: D.Question key, zero-alloc minRecordsTTL/minMsgTTL/filterOutOPT, debug guards.
	utilPath, utilCode := loadVerified("util.go", utilSHA)
	utilCode = replaceOne(
		utilCode,
		"func minimalTTL(records []D.RR) uint32 {\n\trr := lo.MinBy(records, func(r1 D.RR, r2 D.RR) bool {\n\t\treturn r1.Header().Ttl < r2.Header().Ttl\n\t})\n\tif rr == nil {\n\t\treturn 0\n\t}\n\treturn rr.Header().Ttl\n}",
		"func minimalTTL(records []D.RR) uint32 {\n\treturn minRecordsTTL(records)\n}",
		"util.go minimalTTL",
	)
	utilCode = replaceOne(
		utilCode,
		"\tmsg, expireTime, hit := c.GetWithExpire(q.String())\n",
		"\tmsg, expireTime, hit := c.GetWithExpire(q)\n",
		"util.go getMsgFromCache key",
	)
	utilCode = replaceOne(
		utilCode,
		"\tmsg.Extra = lo.Filter(msg.Extra, func(rr D.RR, index int) bool {\n\t\treturn rr.Header().Rrtype != D.TypeOPT\n\t})\n",
		"\tmsg.Extra = filterOutOPT(msg.Extra)\n",
		"util.go filterOutOPT",
	)
	utilCode = replaceOne(
		utilCode,
		"\t\tttl = minimalTTL(lo.Concat(msg.Answer, msg.Ns, msg.Extra))\n",
		"\t\tttl = minMsgTTL(msg.Answer, msg.Ns, msg.Extra)\n",
		"util.go minMsgTTL",
	)
	utilCode = replaceOne(
		utilCode,
		"\tc.SetWithExpire(q.String(), msg, time.Now().Add(time.Duration(ttl)*time.Second))\n",
		"\tc.SetWithExpire(q, msg, time.Now().Add(time.Duration(ttl)*time.Second))\n",
		"util.go putMsgToCache key",
	)
	utilCode = replaceOne(
		utilCode,
		"\t\t\tlog.Debugln(\"[DNS] resolve %s %s from %s\", domain, qTypeStr, client.Address())\n",
		"\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[DNS] resolve %s %s from %s\", domain, qTypeStr, client.Address())\n\t\t\t}\n",
		"util.go resolve debug log",
	)
	utilCode = replaceOne(
		utilCode,
		"\t\t\tlog.Debugln(\"[DNS] %s --> %s from %s\", domain, msgToLogString(m), client.Address())\n",
		"\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[DNS] %s --> %s from %s\", domain, msgToLogString(m), client.Address())\n\t\t\t}\n",
		"util.go response debug log",
	)

	// middleware.go: hoist time.Now() out of answer loop, guard q.String() on error.
	middlewarePath, middlewareCode := loadVerified("middleware.go", middlewareSHA)
	middlewareCode = replaceOne(
		middlewareCode,
		"\t\t\thost := strings.TrimRight(q.Name, \".\")\n\n\t\t\tfor _, ans := range msg.Answer {\n",
		"\t\t\thost := strings.TrimRight(q.Name, \".\")\n\t\t\tvar now time.Time\n\n\t\t\tfor _, ans := range msg.Answer {\n",
		"middleware.go now declaration",
	)
	middlewareCode = replaceOne(
		middlewareCode,
		"\t\t\t\tmapping.SetWithExpire(ip, host, time.Now().Add(time.Second*time.Duration(ttl)))\n",
		"\t\t\t\tif now.IsZero() {\n\t\t\t\t\tnow = time.Now()\n\t\t\t\t}\n\t\t\t\tmapping.SetWithExpire(ip, host, now.Add(time.Second*time.Duration(ttl)))\n",
		"middleware.go lazy now reuse",
	)
	middlewareCode = replaceOne(
		middlewareCode,
		"\t\t\tlog.Debugln(\"[DNS Server] Exchange %s failed: %v\", q.String(), err)\n",
		"\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[DNS Server] Exchange %s failed: %v\", q.String(), err)\n\t\t\t}\n",
		"middleware.go withResolver debug guard",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[resolverPath] != "" || overlay.Replace[utilPath] != "" || overlay.Replace[middlewarePath] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	writeOut := func(orig, name, content string) {
		dest := filepath.Join(out, name)
		must(os.WriteFile(dest, []byte(content), 0o644))
		overlay.Replace[orig] = dest
	}
	writeOut(resolverPath, "resolver.go", resolverCode)
	writeOut(utilPath, "util.go", utilCode)
	writeOut(middlewarePath, "middleware.go", middlewareCode)

	for _, name := range []string{"fast_dns.go", "fast_log_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "dns", name)
	}

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android DNS D.Question cache key, in-place TTL/OPT, and debug-guard overlay")
}
