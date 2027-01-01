// Generate a derived adapter/adapter.go next to earlier overlays, never inside Mihomo.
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

	file := filepath.Join(src, "adapter.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != adapterSHA {
		log.Fatalf("adapter/adapter.go changed (%s). Review adapter overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		code = strings.Replace(code, from, to, 1)
	}

	replaceOne(
		"func (p *Proxy) DelayHistory() []C.DelayHistory {\n\tqueueM := p.history.Copy()\n\thistories := []C.DelayHistory{}\n\tfor _, item := range queueM {\n\t\thistories = append(histories, item)\n\t}\n\treturn histories\n}",
		"func (p *Proxy) DelayHistory() []C.DelayHistory {\n\tqueueM := p.history.Copy()\n\tif queueM == nil {\n\t\treturn []C.DelayHistory{}\n\t}\n\treturn queueM\n}",
		"DelayHistory",
	)
	replaceOne(
		"func (p *Proxy) DelayHistoryForTestUrl(url string) []C.DelayHistory {\n\tvar queueM []C.DelayHistory\n\n\tif state, ok := p.extra.Load(url); ok {\n\t\tqueueM = state.history.Copy()\n\t}\n\thistories := []C.DelayHistory{}\n\tfor _, item := range queueM {\n\t\thistories = append(histories, item)\n\t}\n\treturn histories\n}",
		"func (p *Proxy) DelayHistoryForTestUrl(url string) []C.DelayHistory {\n\tif state, ok := p.extra.Load(url); ok {\n\t\tif queueM := state.history.Copy(); queueM != nil {\n\t\t\treturn queueM\n\t\t}\n\t}\n\treturn []C.DelayHistory{}\n}",
		"DelayHistoryForTestUrl",
	)
	replaceOne(
		"func (p *Proxy) ExtraDelayHistories() map[string]C.ProxyState {\n\thistories := map[string]C.ProxyState{}\n\n\tp.extra.Range(func(k string, v *internalProxyState) bool {\n\t\ttestUrl := k\n\t\tstate := v\n\n\t\tqueueM := state.history.Copy()\n\t\tvar history []C.DelayHistory\n\n\t\tfor _, item := range queueM {\n\t\t\thistory = append(history, item)\n\t\t}\n\n\t\thistories[testUrl] = C.ProxyState{\n\t\t\tAlive:   state.alive.Load(),\n\t\t\tHistory: history,\n\t\t}\n\t\treturn true\n\t})\n\treturn histories\n}",
		"func (p *Proxy) ExtraDelayHistories() map[string]C.ProxyState {\n\tvar histories map[string]C.ProxyState\n\n\tp.extra.Range(func(k string, v *internalProxyState) bool {\n\t\tif histories == nil {\n\t\t\thistories = make(map[string]C.ProxyState)\n\t\t}\n\t\thistories[k] = C.ProxyState{\n\t\t\tAlive:   v.alive.Load(),\n\t\t\tHistory: v.history.Copy(),\n\t\t}\n\t\treturn true\n\t})\n\treturn histories\n}",
		"ExtraDelayHistories",
	)
	replaceOne(
		"\tmapping[\"extra\"] = p.ExtraDelayHistories()\n",
		"\textra := p.ExtraDelayHistories()\n\tif extra == nil {\n\t\textra = map[string]C.ProxyState{}\n\t}\n\tmapping[\"extra\"] = extra\n",
		"MarshalJSON extra",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "adapter.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_adapter.go", "fast_adapter_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "adapter", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc SampleDelayForURL & lazy ExtraDelayHistories overlay for adapter.go sha256", adapterSHA)
}
