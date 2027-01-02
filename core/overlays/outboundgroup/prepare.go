// Generate derived versions of the pinned sources outside the Mihomo checkout.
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

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0, LF checkout.
const (
	fallbackHash = "3e9861bdcce02cdc1bfa923c4a402dafce3401542c3d76071c3cfb54b725d7ee"
	groupHash    = "4f073f75e1deaff8468458adecaaf674e720200f5c056967e5ee7f9dee25fc38"
	providerHash = "69cb24313f68cc457c5f4e45ecab0d1355c1f5d22e3e2ec0559a7d753ee1672f"
	urltestHash  = "6d58af720ff6bcb368b2d43253a784865fd040d6871598cd2cc7eb8237083565"
	selectorHash = "db50ca838305e1fef4cad4b1d2a070b7043af6a61ef1192bf5516cb9553b6019"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func edit(code, start, end, replacement string) string {
	a := strings.Index(code, start)
	if a < 0 || strings.Count(code, start) != 1 {
		log.Fatalf("invalid anchor %q", start)
	}
	b := a + len(start)
	if end != "" {
		b = strings.Index(code, end)
		if b <= a || strings.Count(code, end) != 1 {
			log.Fatalf("invalid end anchor %q", end)
		}
	}
	return code[:a] + replacement + code[b:]
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go OUTBOUNDGROUP_DIR INPUT_OVERLAY OUTPUT_DIR")
	}
	src, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	here, err := os.Getwd()
	must(err)
	if src == out {
		log.Fatal("output must be outside Mihomo")
	}
	// URLTest skips Version only for the two immutable provider types.
	providers, err := os.ReadFile(filepath.Join(src, "..", "provider", "provider.go"))
	must(err)
	if fmt.Sprintf("%x", sha256.Sum256([]byte(strings.ReplaceAll(string(providers), "\r\n", "\n")))) != providerHash {
		log.Fatal("review provider membership before updating this pin")
	}
	data, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(data, &overlay))
	if len(overlay.Replace) == 0 {
		log.Fatal("missing input overlay")
	}
	reserve := func(name, dest string) string {
		path := filepath.Join(src, name)
		if _, exists := overlay.Replace[path]; exists {
			log.Fatalf("overlay collision for %s", name)
		}
		overlay.Replace[path] = dest
		return path
	}
	prepare := func(name, hash string, change func(string) string) {
		dest := filepath.Join(out, name)
		path := reserve(name, dest)
		data, err := os.ReadFile(path)
		must(err)
		code := strings.ReplaceAll(string(data), "\r\n", "\n")
		if fmt.Sprintf("%x", sha256.Sum256([]byte(code))) != hash {
			log.Fatalf("review changes to %s before updating this pin", name)
		}
		formatted, err := format.Source([]byte(change(code)))
		must(err)
		must(os.WriteFile(dest, formatted, 0644))
		fmt.Println("Prepared Android group cache for", name, "sha256", hash)
	}
	must(os.MkdirAll(out, 0755))
	prepare("groupbase.go", groupHash, func(code string) string {
		code = edit(code, "\"golang.org/x/exp/slices\"", "", "")
		code = edit(code, "\"time\"", "", "")
		code = edit(code, "\"github.com/metacubex/mihomo/log\"", "", "")
		code = edit(code, "failedTestMux     sync.Mutex", "testTimeout       int", "failures dialFailures\n")
		code = edit(code, "failedTesting:     atomic.NewBool(false),", "", "")
		// Keep the filters, refusal fast path and provider fan-out from the pin.
		code = edit(code, "gb.failedTestMux.Lock()", "wg := sync.WaitGroup{}", "gb.recordDialFailure(fn)\n}()\n}\n\nfunc (gb *GroupBase) checkProviders() {\n")
		var ok bool
		code, _, ok = strings.Cut(code, "\n\tgb.failedTesting.Store(false)")
		if !ok {
			log.Fatal("review pinned end of failure handling")
		}
		code += "\n}\n"
		code = edit(code, "providerVersions []uint32", "\n}\n\ntype GroupBaseOption", "snapshot atomic.Pointer[proxySnapshot]\nnextRevision uint64 // protected by getProxiesMutex")
		// Leave upstream filtering, ordering and exclusion logic intact.
		code = edit(code, "func (gb *GroupBase) GetProxies(", "var proxies []C.Proxy", "func (gb *GroupBase) collectProxies() []C.Proxy {\n")
		return edit(code, "if len(proxies) == 0 {", "\nfunc (gb *GroupBase) URLTest(", "return proxies\n}\n")
	})
	prepare("selector.go", selectorHash, func(code string) string {
		code = edit(code, "\"errors\"", "", "\"sync/atomic\"")
		code = edit(code, "selected   string", "", "selected string\nchoice atomic.Pointer[selection]")
		code = edit(code, "func (s *Selector) Set(", "// Unwrap implements", "")
		return edit(code, "func (s *Selector) selectedProxy(", "func (s *Selector) Providers(", "")
	})
	prepare("urltest.go", urltestHash, func(code string) string {
		code = edit(code, "\"time\"", "", "")
		code = edit(code, "\"github.com/metacubex/mihomo/common/singledo\"", "", "")
		code = edit(code, "selected       string", "", "choices urlChoices")
		code = edit(code, "fastNode       C.Proxy", "\n}\n\nfunc (u *URLTest) Now()", "")
		code = edit(code, "func (u *URLTest) ForceSet(", "// DialContext implements", "")
		code = edit(code, "func (u *URLTest) fast(", "// SupportUDP implements", "")
		code = edit(code, "fastSingle:     singledo.NewSingle[C.Proxy](time.Second * 10),", "", "")
		code = edit(code, "u.selected,", "", "u.fixedName(),")
		if strings.Count(code, "u.fastSingle.Reset()") != 2 {
			log.Fatal("expected two check invalidations")
		}
		return strings.ReplaceAll(code, "u.fastSingle.Reset()", "u.invalidatePick(nil)")
	})
	prepare("fallback.go", fallbackHash, func(code string) string {
		code = edit(code, "\"time\"", "", "\"sync/atomic\"\n\"time\"")
		code = edit(code, "selected       string", "", "selected atomic.Pointer[fallbackChoice]")
		code = edit(code, "return json.Marshal(", "", "now, fixed := f.pickFallback(false)\nreturn json.Marshal(")
		code = edit(code, "f.Now(),", "", "now.Name(),")
		code = edit(code, "f.selected,", "", "fixed,")
		code = edit(code, "func (f *Fallback) findAliveProxy(", "func (f *Fallback) Set(", "")
		code = edit(code, "func (f *Fallback) ForceSet(", "func (f *Fallback) Providers(", "")
		return edit(code, "f.selected = name", "", "f.ForceSet(name)")
	})
	for _, name := range []string{
		"dial_failures.go", "dial_failures_test.go",
		"selection.go", "selection_test.go", "url_choice.go", "url_choice_test.go",
		"fallback_choice.go", "fallback_choice_test.go",
	} {
		input := filepath.Join(here, "outboundgroup", name)
		path := reserve(name, input)
		if _, err := os.Stat(path); !os.IsNotExist(err) {
			log.Fatalf("unexpected file %s", path)
		}
		_, err := os.Stat(input)
		must(err)
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
}
