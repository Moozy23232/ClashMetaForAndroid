// Generate derived adapter/outboundgroup files next to earlier overlays, never inside Mihomo.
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
	groupBaseSHA   = "4f073f75e1deaff8468458adecaaf674e720200f5c056967e5ee7f9dee25fc38"
	selectorSHA    = "db50ca838305e1fef4cad4b1d2a070b7043af6a61ef1192bf5516cb9553b6019"
	loadBalanceSHA = "e870a3cc6bd851403f1b6a18dc106e35d1f8045d5a417d043c78fa4b4f69d95d"
	fallbackSHA    = "3e9861bdcce02cdc1bfa923c4a402dafce3401542c3d76071c3cfb54b725d7ee"
	urlTestSHA     = "6d58af720ff6bcb368b2d43253a784865fd040d6871598cd2cc7eb8237083565"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go OUTBOUNDGROUP_DIR INPUT_OVERLAY OUTPUT_DIR")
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
			log.Fatalf("adapter/outboundgroup/%s changed (%s). Review outboundgroup overlay before updating the pin.", name, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s (found %d)", label, strings.Count(code, from))
		}
		return strings.Replace(code, from, to, 1)
	}

	gbPath, gbCode := loadVerified("groupbase.go", groupBaseSHA)
	gbCode = replaceOne(gbCode, "\t\"sync\"\n\t\"time\"\n", "\t\"sync\"\n\tstdAtomic \"sync/atomic\"\n\t\"time\"\n", "groupbase imports")
	gbCode = replaceOne(gbCode, "\tproviderProxies  []C.Proxy\n", "\tproviderProxies  []C.Proxy\n\tproxiesSnap      stdAtomic.Pointer[proxiesSnapshot]\n", "GroupBase.proxiesSnap field")
	gbCode = replaceOne(
		gbCode,
		"func (gb *GroupBase) GetProxies(touch bool) []C.Proxy {\n\tproviderVersions := make([]uint32, len(gb.providers))\n\tfor i, pd := range gb.providers {\n\t\tif touch { // touch first\n\t\t\tpd.Touch()\n\t\t}\n\t\tproviderVersions[i] = pd.Version()\n\t}\n\n\t// thread safe\n\tgb.getProxiesMutex.Lock()\n\tdefer gb.getProxiesMutex.Unlock()\n\n\t// return the cached proxies if version not changed\n\tif slices.Equal(providerVersions, gb.providerVersions) {\n\t\treturn gb.providerProxies\n\t}\n",
		"func (gb *GroupBase) GetProxies(touch bool) []C.Proxy {\n\tvar verBuf [8]uint32\n\tvar providerVersions []uint32\n\tif len(gb.providers) <= len(verBuf) {\n\t\tproviderVersions = verBuf[:len(gb.providers)]\n\t} else {\n\t\tproviderVersions = make([]uint32, len(gb.providers))\n\t}\n\tfor i, pd := range gb.providers {\n\t\tif touch { // touch first\n\t\t\tpd.Touch()\n\t\t}\n\t\tproviderVersions[i] = pd.Version()\n\t}\n\n\t// Lock-free snapshot hit avoids mutex contention on every connection.\n\tif snap := gb.proxiesSnap.Load(); snap != nil && slices.Equal(providerVersions, snap.versions) {\n\t\treturn snap.proxies\n\t}\n\n\t// thread safe\n\tgb.getProxiesMutex.Lock()\n\tdefer gb.getProxiesMutex.Unlock()\n\n\t// return the cached proxies if version not changed\n\tif snap := gb.proxiesSnap.Load(); snap != nil && slices.Equal(providerVersions, snap.versions) {\n\t\treturn snap.proxies\n\t}\n",
		"GroupBase.GetProxies fast path",
	)
	gbCode = replaceOne(
		gbCode,
		"\tgb.providerVersions = providerVersions\n\tgb.providerProxies = proxies\n",
		"\tversionsCopy := slices.Clone(providerVersions)\n\tgb.providerVersions = versionsCopy\n\tgb.providerProxies = proxies\n\tgb.proxiesSnap.Store(&proxiesSnapshot{versions: versionsCopy, proxies: proxies})\n",
		"GroupBase.GetProxies store snapshot",
	)

	selPath, selCode := loadVerified("selector.go", selectorSHA)
	selCode = replaceOne(selCode, "\t\"errors\"\n", "\t\"errors\"\n\t\"sync/atomic\"\n", "selector imports")
	selCode = replaceOne(selCode, "\ttestUrl    string\n", "\ttestUrl    string\n\tselName    atomic.Pointer[string]\n\tselCache   atomic.Pointer[selectorCache]\n", "Selector atomic fields")
	selCode = replaceOne(selCode, "\t\t\ts.selected = name\n", "\t\t\ts.setSelected(name)\n", "Selector.Set")
	selCode = replaceOne(selCode, "func (s *Selector) ForceSet(name string) {\n\ts.selected = name\n}", "func (s *Selector) ForceSet(name string) {\n\ts.setSelected(name)\n}", "Selector.ForceSet")
	selCode = replaceOne(
		selCode,
		"func (s *Selector) selectedProxy(touch bool) C.Proxy {\n\tproxies := s.GetProxies(touch)\n\tfor _, proxy := range proxies {\n\t\tif proxy.Name() == s.selected {\n\t\t\treturn proxy\n\t\t}\n\t}\n\n\treturn proxies[0]\n}",
		"func (s *Selector) selectedProxy(touch bool) C.Proxy {\n\treturn s.fastSelectedProxy(touch)\n}",
		"Selector.selectedProxy",
	)
	selCode = replaceOne(
		selCode,
		"func NewSelector(option GroupCommonOption, selectorOption SelectorOption, emptyFallback C.Proxy, providers []P.ProxyProvider) (*Selector, error) {\n\treturn &Selector{",
		"func NewSelector(option GroupCommonOption, selectorOption SelectorOption, emptyFallback C.Proxy, providers []P.ProxyProvider) (*Selector, error) {\n\tsel := &Selector{",
		"NewSelector decl",
	)
	selCode = replaceOne(
		selCode,
		"\t\ttestUrl:    option.URL,\n\t}, nil\n}",
		"\t\ttestUrl:    option.URL,\n\t}\n\tsel.setSelected(selectorOption.DefaultSelected)\n\treturn sel, nil\n}",
		"NewSelector return",
	)

	lbPath, lbCode := loadVerified("loadbalance.go", loadBalanceSHA)
	lbCode = replaceOne(lbCode, "\t\"net\"\n\t\"sync\"\n", "\t\"net/netip\"\n\t\"sync/atomic\"\n", "loadbalance imports")
	lbCode = replaceOne(
		lbCode,
		"\t\tif ip := net.ParseIP(metadata.Host); ip != nil {\n\t\t\treturn metadata.Host\n\t\t}",
		"\t\tif !isLikelyDomainHost(metadata.Host) {\n\t\t\tif _, err := netip.ParseAddr(metadata.Host); err == nil {\n\t\t\t\treturn metadata.Host\n\t\t\t}\n\t\t}",
		"loadbalance.getKey ParseAddr",
	)
	lbCode = replaceOne(
		lbCode,
		"func getKeyWithSrcAndDst(metadata *C.Metadata) string {\n\tdst := getKey(metadata)\n\tsrc := \"\"\n\tif metadata != nil {\n\t\tsrc = metadata.SrcIP.String()\n\t}\n\n\treturn fmt.Sprintf(\"%s%s\", src, dst)\n}",
		"func getKeyWithSrcAndDst(metadata *C.Metadata) string {\n\tdst := getKey(metadata)\n\tif metadata != nil && metadata.SrcIP.IsValid() {\n\t\treturn metadata.SrcIP.String() + dst\n\t}\n\treturn dst\n}",
		"loadbalance.getKeyWithSrcAndDst",
	)
	lbCode = replaceOne(
		lbCode,
		"func strategyRoundRobin(url string) strategyFn {\n\tidx := 0\n\tidxMutex := sync.Mutex{}\n\treturn func(proxies []C.Proxy, metadata *C.Metadata, touch bool) C.Proxy {\n\t\tidxMutex.Lock()\n\t\tdefer idxMutex.Unlock()\n\n\t\ti := 0\n\t\tlength := len(proxies)\n\n\t\tif touch {\n\t\t\tdefer func() {\n\t\t\t\tidx = (idx + i) % length\n\t\t\t}()\n\t\t}\n\n\t\tfor ; i < length; i++ {\n\t\t\tid := (idx + i) % length\n\t\t\tproxy := proxies[id]\n\t\t\tif proxy.AliveForTestUrl(url) {\n\t\t\t\ti++\n\t\t\t\treturn proxy\n\t\t\t}\n\t\t}\n\n\t\treturn proxies[0]\n\t}\n}",
		"func strategyRoundRobin(url string) strategyFn {\n\tvar idx atomic.Uint64\n\treturn func(proxies []C.Proxy, metadata *C.Metadata, touch bool) C.Proxy {\n\t\tlength := len(proxies)\n\t\tif length == 0 {\n\t\t\treturn nil\n\t\t}\n\t\tstart := int(idx.Load() % uint64(length))\n\t\tfor i := 0; i < length; i++ {\n\t\t\tid := (start + i) % length\n\t\t\tproxy := proxies[id]\n\t\t\tif proxy.AliveForTestUrl(url) {\n\t\t\t\tif touch {\n\t\t\t\t\tidx.Add(uint64(i + 1))\n\t\t\t\t}\n\t\t\t\treturn proxy\n\t\t\t}\n\t\t}\n\t\treturn proxies[0]\n\t}\n}",
		"loadbalance.strategyRoundRobin",
	)

	fbPath, fbCode := loadVerified("fallback.go", fallbackSHA)
	fbCode = replaceOne(fbCode, "\tselected       string\n", "\tselName        atomicString\n", "Fallback.selName field")
	fbCode = replaceOne(fbCode, "\t\t\"fixed\":          f.selected,\n", "\t\t\"fixed\":          f.selName.Load(),\n", "Fallback.MarshalJSON fixed")
	fbCode = replaceOne(
		fbCode,
		"func (f *Fallback) findAliveProxy(touch bool) C.Proxy {\n\tproxies := f.GetProxies(touch)\n\tfor _, proxy := range proxies {\n\t\tif len(f.selected) == 0 {\n\t\t\tif proxy.AliveForTestUrl(f.testUrl) {\n\t\t\t\treturn proxy\n\t\t\t}\n\t\t} else {\n\t\t\tif proxy.Name() == f.selected {\n\t\t\t\tif proxy.AliveForTestUrl(f.testUrl) {\n\t\t\t\t\treturn proxy\n\t\t\t\t} else {\n\t\t\t\t\tf.selected = \"\"\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n\n\treturn proxies[0]\n}",
		"func (f *Fallback) findAliveProxy(touch bool) C.Proxy {\n\tproxies := f.GetProxies(touch)\n\tsel := f.selName.Load()\n\tfor _, proxy := range proxies {\n\t\tif len(sel) == 0 {\n\t\t\tif proxy.AliveForTestUrl(f.testUrl) {\n\t\t\t\treturn proxy\n\t\t\t}\n\t\t} else {\n\t\t\tif proxy.Name() == sel {\n\t\t\t\tif proxy.AliveForTestUrl(f.testUrl) {\n\t\t\t\t\treturn proxy\n\t\t\t\t} else {\n\t\t\t\t\tf.selName.ClearIfEqual(sel)\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n\n\treturn proxies[0]\n}",
		"Fallback.findAliveProxy",
	)
	fbCode = replaceOne(fbCode, "\tf.selected = name\n\tif !p.AliveForTestUrl", "\tf.selName.Store(name)\n\tif !p.AliveForTestUrl", "Fallback.Set")
	fbCode = replaceOne(fbCode, "func (f *Fallback) ForceSet(name string) {\n\tf.selected = name\n}", "func (f *Fallback) ForceSet(name string) {\n\tf.selName.Store(name)\n}", "Fallback.ForceSet")

	utPath, utCode := loadVerified("urltest.go", urlTestSHA)
	utCode = replaceOne(utCode, "\tselected       string\n", "\tselName        atomicString\n", "URLTest.selName field")
	utCode = replaceOne(utCode, "\tfastNode       C.Proxy\n", "\tfastNode       atomicProxy\n", "URLTest.fastNode field")
	utCode = replaceOne(utCode, "func (u *URLTest) ForceSet(name string) {\n\tu.selected = name\n", "func (u *URLTest) ForceSet(name string) {\n\tu.selName.Store(name)\n", "URLTest.ForceSet")
	utCode = replaceOne(
		utCode,
		"\t\tif u.selected != \"\" {\n\t\t\tfor _, proxy := range proxies {\n\t\t\t\tif !proxy.AliveForTestUrl(u.testUrl) {\n\t\t\t\t\tcontinue\n\t\t\t\t}\n\t\t\t\tif proxy.Name() == u.selected {\n\t\t\t\t\tu.fastNode = proxy\n\t\t\t\t\treturn proxy, nil\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\n\t\tfast := proxies[0]\n\t\tminDelay := fast.LastDelayForTestUrl(u.testUrl)\n\t\tfastNotExist := true\n\n\t\tfor _, proxy := range proxies[1:] {\n\t\t\tif u.fastNode != nil && proxy.Name() == u.fastNode.Name() {\n\t\t\t\tfastNotExist = false\n\t\t\t}\n\n\t\t\tif !proxy.AliveForTestUrl(u.testUrl) {\n\t\t\t\tcontinue\n\t\t\t}\n\n\t\t\tdelay := proxy.LastDelayForTestUrl(u.testUrl)\n\t\t\tif delay < minDelay {\n\t\t\t\tfast = proxy\n\t\t\t\tminDelay = delay\n\t\t\t}\n\n\t\t}\n\t\t// tolerance\n\t\tif u.fastNode == nil || fastNotExist || !u.fastNode.AliveForTestUrl(u.testUrl) || u.fastNode.LastDelayForTestUrl(u.testUrl) > fast.LastDelayForTestUrl(u.testUrl)+u.tolerance {\n\t\t\tu.fastNode = fast\n\t\t}\n\t\treturn u.fastNode, nil",
		"\t\tif sel := u.selName.Load(); sel != \"\" {\n\t\t\tfor _, proxy := range proxies {\n\t\t\t\tif !proxy.AliveForTestUrl(u.testUrl) {\n\t\t\t\t\tcontinue\n\t\t\t\t}\n\t\t\t\tif proxy.Name() == sel {\n\t\t\t\t\tu.fastNode.Store(proxy)\n\t\t\t\t\treturn proxy, nil\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\n\t\tcurFast := u.fastNode.Load()\n\t\tfast := proxies[0]\n\t\tminDelay := fast.LastDelayForTestUrl(u.testUrl)\n\t\tfastNotExist := true\n\n\t\tfor _, proxy := range proxies[1:] {\n\t\t\tif curFast != nil && proxy.Name() == curFast.Name() {\n\t\t\t\tfastNotExist = false\n\t\t\t}\n\n\t\t\tif !proxy.AliveForTestUrl(u.testUrl) {\n\t\t\t\tcontinue\n\t\t\t}\n\n\t\t\tdelay := proxy.LastDelayForTestUrl(u.testUrl)\n\t\t\tif delay < minDelay {\n\t\t\t\tfast = proxy\n\t\t\t\tminDelay = delay\n\t\t\t}\n\n\t\t}\n\t\t// tolerance\n\t\tif curFast == nil || fastNotExist || !curFast.AliveForTestUrl(u.testUrl) || curFast.LastDelayForTestUrl(u.testUrl) > fast.LastDelayForTestUrl(u.testUrl)+u.tolerance {\n\t\t\tcurFast = fast\n\t\t\tu.fastNode.Store(fast)\n\t\t}\n\t\treturn curFast, nil",
		"URLTest.fast atomic selName and fastNode",
	)
	utCode = replaceOne(utCode, "\t\t\"fixed\":          u.selected,\n", "\t\t\"fixed\":          u.selName.Load(),\n", "URLTest.MarshalJSON fixed")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 ||
		overlay.Replace[gbPath] != "" ||
		overlay.Replace[selPath] != "" ||
		overlay.Replace[lbPath] != "" ||
		overlay.Replace[fbPath] != "" ||
		overlay.Replace[utPath] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	writeOut := func(orig, name, content string) {
		dest := filepath.Join(out, name)
		must(os.WriteFile(dest, []byte(content), 0o644))
		overlay.Replace[orig] = dest
	}
	writeOut(gbPath, "groupbase.go", gbCode)
	writeOut(selPath, "selector.go", selCode)
	writeOut(lbPath, "loadbalance.go", lbCode)
	writeOut(fbPath, "fallback.go", fbCode)
	writeOut(utPath, "urltest.go", utCode)

	for _, name := range []string{"fast_group.go", "fast_group_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "outboundgroup", name)
	}

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android lock-free/race-free outboundgroup overlay (groupbase, selector, loadbalance, fallback, urltest)")
}
