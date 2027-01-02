// Patch only the checked Android sources. The submodule remains unchanged.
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
const (
	adapterSHA  = "8111a383c6ee2e8bc354953a53c61216bd0d1d1bdc740c6101d32b64bf304400"
	poolSHA     = "b602b2809f1c8d372572e632c0393f3d7b600933de27ab3e536b61e256375c9e"
	storeSHA    = "1f98752ff24228483d6a52bc9902d5607762a6a0990d203a9e7bf35acf70ebbc"
	enhancerSHA = "98c694b037a8d62605f79a417e406b55d372aa7cf331a68892298df1a8fdfb79"
	dnsSHA      = "1a5441041b42f7298fe75267839d3979e85ebd9c418adfc75b4e83d29565afff"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func once(code, from, to string) string {
	if strings.Count(code, from) != 1 {
		log.Fatalf("expected one occurrence of %q", from)
	}
	return strings.Replace(code, from, to, 1)
}

func patchPool(code string) string {
	// A same-prefix Android reload can give PatchFrom the same live allocator.
	const clone = "func (p *Pool) CloneFrom(o *Pool) {"
	code = once(code, clone, clone+"\n    if p == o { return }")
	code += `

// A pool backed by a different store must never replace the requested one.
func (p *Pool) PersistentFor(prefix netip.Prefix) bool {
    if p == nil || p.ipnet.Masked() != prefix.Masked() { return false }
    s, ok := p.store.(*cachefileStore)
    return ok && s.cache.CacheFile == cachefile.Cache() && s.cache.DB != nil
}
`
	// Flush and shutdown save the same cursor that Lookup increments.
	for _, fn := range []string{"func (p *Pool) FlushFakeIP() error {", "func (p *Pool) StoreState() {"} {
		code = once(code, fn, fn+"\n\tp.mux.Lock()\n\tdefer p.mux.Unlock()")
	}
	code = once(code, "ip := p.get(host)\n\tp.store.PutByHost(host, ip)\n\treturn ip", "return p.get(host)")
	code = once(code, "p.offset = p.offset.Next()", `oldOffset, oldCycle := p.offset, p.cycle
    p.offset = p.offset.Next()`)
	code = once(code, "if p.cycle || p.store.Exist(p.offset) {", `if s, ok := p.store.(*cachefileStore); ok {
        if err := s.cache.PutPair(p.offset, host); err != nil {
            p.offset, p.cycle = oldOffset, oldCycle
            return netip.Addr{}
        }
        return p.offset
    }
    if p.cycle || p.store.Exist(p.offset) {`)
	return once(code, "p.store.PutByIP(p.offset, host)", "p.store.PutByIP(p.offset, host)\n\tp.store.PutByHost(host, p.offset)")
}

func patchDNS(code string) string {
	code = once(code, "import (", "import (\n\t\"errors\"")
	for _, pool := range []string{"fakePool", "fakePool6"} {
		lookup := "ip := " + pool + ".Lookup(host)"
		code = once(code, lookup, lookup+`
            if !ip.IsValid() {
                return nil, errors.New("fake-IP mapping unavailable")
            }`)
	}
	return code + `

// Called under the Android publisher lock. Share just the allocator. The
// resolver, TTL, filters, mapping and DNS configuration still come from the new profile.
func (h *ResolverEnhancer) PersistentFakeIPPool(prefix netip.Prefix) *fakeip.Pool {
    p := h.fakeIPPool
    if prefix.Addr().Is6() {
        p = h.fakeIPPool6
    }
    if p.PersistentFor(prefix) { return p }
    return nil
}
`
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go MIHOMO_DIR INPUT_OVERLAY OUTPUT_DIR")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if out == root || strings.HasPrefix(out, root+string(os.PathSeparator)) {
		log.Fatal("output must be outside Mihomo")
	}
	src, err := os.Getwd()
	must(err)
	data, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(data, &overlay))
	if len(overlay.Replace) == 0 {
		log.Fatal("empty input overlay")
	}
	must(os.MkdirAll(out, 0755))
	for _, file := range []struct {
		path, hash string
		patch      func(string) string
	}{
		{"component/fakeip/pool.go", poolSHA, patchPool},
		{"component/fakeip/cachefile.go", adapterSHA, nil},
		{"component/profile/cachefile/fakeip.go", storeSHA, nil},
		{"dns/middleware.go", dnsSHA, patchDNS},
		{"dns/enhancer.go", enhancerSHA, nil},
	} {
		name := filepath.Join(root, file.path)
		if _, exists := overlay.Replace[name]; exists {
			log.Fatal("unexpected prior replacement for ", name)
		}
		b, err := os.ReadFile(name)
		must(err)
		code := strings.ReplaceAll(string(b), "\r\n", "\n")
		if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != file.hash {
			log.Fatalf("%s changed (%s). Review fake-IP persistence first.", file.path, hash)
		}
		if file.patch == nil {
			continue
		}
		modified, err := format.Source([]byte(file.patch(code)))
		must(err)
		target := filepath.Join(out, filepath.Base(name))
		must(os.WriteFile(target, modified, 0644))
		overlay.Replace[name] = target
	}
	for _, rel := range []string{
		"component/profile/cachefile/paired.go",
		"component/profile/cachefile/paired_test.go",
		"component/fakeip/persistent_pair_test.go",
		"dns/fakeip_error_test.go",
	} {
		name := filepath.Join(root, rel)
		if _, exists := overlay.Replace[name]; exists {
			log.Fatal("duplicate overlay target ", name)
		}
		if _, err := os.Stat(name); !os.IsNotExist(err) {
			log.Fatal("unexpected file ", name)
		}
		local := filepath.Join(src, rel)
		_, err := os.Stat(local)
		must(err)
		overlay.Replace[name] = local
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android paired fake-IP transactions for", poolSHA, adapterSHA, storeSHA, dnsSHA, enhancerSHA)
}
