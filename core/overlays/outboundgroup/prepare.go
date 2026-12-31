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
	groupBaseSHA = "4f073f75e1deaff8468458adecaaf674e720200f5c056967e5ee7f9dee25fc38"
	selectorSHA  = "db50ca838305e1fef4cad4b1d2a070b7043af6a61ef1192bf5516cb9553b6019"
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
			log.Fatalf("expected one occurrence of %s", label)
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

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[gbPath] != "" || overlay.Replace[selPath] != "" {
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
	fmt.Println("Prepared Android lock-free GroupBase.GetProxies & O(1) Selector cache overlay")
}
