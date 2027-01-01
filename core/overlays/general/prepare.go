// Keep parse rollback and group health checks scoped to installed profiles.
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
const executorSHA = "a5a19f24a2d163c2ac0887b13077eadfc0328c51427fa7f809c2301733326c7d"

const providerSHA = "69cb24313f68cc457c5f4e45ecab0d1355c1f5d22e3e2ec0559a7d753ee1672f"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go EXECUTOR_DIR INPUT_OVERLAY OUTPUT_DIR")
	}
	dir, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if dir == out {
		log.Fatal("refusing to modify the submodule")
	}

	name := filepath.Join(dir, "executor.go")
	data, err := os.ReadFile(name)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if fmt.Sprintf("%x", sha256.Sum256([]byte(code))) != executorSHA {
		log.Fatal("review pinned hub/executor/executor.go")
	}
	// CompatibleProvider.Close must keep its narrow ownership contract.
	pin := filepath.Join(dir, "..", "..", "adapter", "provider", "provider.go")
	data, err = os.ReadFile(pin)
	must(err)
	if fmt.Sprintf("%x", sha256.Sum256([]byte(strings.ReplaceAll(string(data), "\r\n", "\n")))) != providerSHA {
		log.Fatal("review pinned CompatibleProvider.Close")
	}
	const swap = "tunnel.UpdateProxies(proxies, providers)"
	if strings.Count(code, swap) != 1 {
		log.Fatal("unexpected proxy publication source")
	}
	code = strings.Replace(code, swap, "replaceGroupChecks(proxies, providers)", 1)
	const apply = "updateGeneral(cfg.General, true)"
	const old = `//go:linkname temporaryUpdateGeneral github.com/metacubex/mihomo/config.temporaryUpdateGeneral
func temporaryUpdateGeneral(general *config.General) func() {
	oldGeneral := GetGeneral()
	updateGeneral(general, false)
	return func() {
		updateGeneral(oldGeneral, false)
	}
}`
	if strings.Count(code, apply) != 1 || strings.Count(code, old) != 1 {
		log.Fatal("unexpected general settings source")
	}
	code = strings.Replace(code, apply, "commitGeneral(cfg.General)", 1)
	code = strings.Replace(code, old, replacement, 1)
	modified, err := format.Source([]byte(code))
	must(err)

	data, err = os.ReadFile(os.Args[2])
	must(err)
	var prev struct{ Replace map[string]string }
	must(json.Unmarshal(data, &prev))
	if len(prev.Replace) == 0 {
		log.Fatal("empty input overlay")
	}
	if _, ok := prev.Replace[name]; ok {
		log.Fatal("conflicting overlay for ", name)
	}
	prev.Replace[name] = filepath.Join(out, "executor.go")
	for _, source := range []string{"android_general_test.go", "android_retired.go", "android_retired_test.go"} {
		target := filepath.Join(dir, source)
		src, err := filepath.Abs(filepath.Join("executor", source))
		must(err)
		_, err = os.Stat(src)
		must(err)
		if _, err := os.Lstat(target); !os.IsNotExist(err) {
			log.Fatal("unexpected upstream file ", target)
		}
		if _, ok := prev.Replace[target]; ok {
			log.Fatal("conflicting overlay for ", target)
		}
		prev.Replace[target] = src
	}
	data, err = json.Marshal(prev)
	must(err)
	must(os.MkdirAll(out, 0755))
	must(os.WriteFile(prev.Replace[name], modified, 0644))
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android general settings and retired group checks overlay")
}

const replacement = `// Parsing borrows the general settings for geodata setup. A separate
// verification, load or reset can finish before that parse returns.
// Only guard the settings transition, never parsing or provider I/O.
type generalFrame struct{ before *config.General }

var pendingGeneral struct {
	sync.Mutex
	active []*generalFrame
}

func commitGeneral(general *config.General) {
	pendingGeneral.Lock()
	defer pendingGeneral.Unlock()
	pendingGeneral.active = nil
	updateGeneral(general, true)
}

//go:linkname temporaryUpdateGeneral github.com/metacubex/mihomo/config.temporaryUpdateGeneral
func temporaryUpdateGeneral(general *config.General) func() {
	pendingGeneral.Lock()
	defer pendingGeneral.Unlock()
	frame := &generalFrame{before: GetGeneral()}
	pendingGeneral.active = append(pendingGeneral.active, frame)
	updateGeneral(general, false)
	return frame.restore
}

func (frame *generalFrame) restore() {
	pendingGeneral.Lock()
	defer pendingGeneral.Unlock()
	active := pendingGeneral.active
	for i, f := range active {
		if f != frame {
			continue
		}
		if i+1 == len(active) {
			updateGeneral(f.before, false)
		} else {
			// Out-of-order completion. The next borrower now owns restoration.
			active[i+1].before = f.before
		}
		copy(active[i:], active[i+1:])
		active[len(active)-1] = nil
		pendingGeneral.active = active[:len(active)-1]
		return
	}
	// A newer commit already retired this frame.
}`
