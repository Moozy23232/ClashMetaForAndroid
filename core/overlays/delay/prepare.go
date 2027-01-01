// Apply only to the Android build of the pinned module. Leave the checkout intact.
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
const adapterSHA = "fcd940ca12b7167705b79ebac10dc6027fd259b0a49caf95ce76eb9d56c2d338"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go ADAPTER_DIR INPUT_OVERLAY OUTPUT_DIR")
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
	srcFile := filepath.Join(src, "adapter.go")
	data, err := os.ReadFile(srcFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != adapterSHA {
		log.Fatalf("adapter/adapter.go changed (%s). Review delay history first.", hash)
	}
	replaceBlock := func(start, end, replacement string) {
		left, right := strings.Index(code, start), strings.Index(code, end)
		if left < 0 || right <= left || strings.Count(code, start) != 1 || strings.Count(code, end) != 1 {
			log.Fatalf("unexpected block %q to %q", start, end)
		}
		code = code[:left] + replacement + code[right:]
	}
	code = strings.Replace(code, "\"github.com/metacubex/mihomo/common/queue\"", "", 1)
	code = strings.Replace(code, "\"github.com/metacubex/mihomo/common/xsync\"", "", 1)
	replaceBlock("type internalProxyState struct", "// Adapter implements C.Proxy", "type Proxy struct {\nC.ProxyAdapter\ninternalProxyState\nextra delayIndex\n}\n")
	replaceBlock("// AliveForTestUrl implements", "// DialContext implements", "")
	code = strings.Replace(code, "p.alive.Load()", "p.alive()", 1)
	replaceBlock("// DelayHistory implements", "// MarshalJSON implements", "")
	replaceBlock("p.alive.Store(alive)", "}()\n\n\tunifiedDelay", "p.recordDelay(url, record, alive, satisfied)\n")
	replaceBlock("history:      queue.New", "}\n}\n\nfunc urlToMetadata", "")
	updated, err := format.Source([]byte(code))
	must(err)
	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if _, exists := overlay.Replace[srcFile]; len(overlay.Replace) == 0 || exists {
		log.Fatal("invalid input overlay")
	}
	must(os.MkdirAll(out, 0755))
	target := filepath.Join(out, "adapter.go")
	must(os.WriteFile(target, updated, 0644))
	overlay.Replace[srcFile] = target
	for _, name := range []string{"delay_window.go", "delay_window_test.go"} {
		dest := filepath.Join(src, name)
		_, exists := overlay.Replace[dest]
		if _, err := os.Stat(dest); !os.IsNotExist(err) || exists {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "adapter", name)
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android delay window for adapter.go sha256", adapterSHA)
}
