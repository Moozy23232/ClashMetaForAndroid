// Generate the Android provider schedule adjustment against the checked pin.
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

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0
const fetcherSHA = "647fdd5906c41202974577ff96a00ebc6bda441ae3e9d7717037cedff4eee903"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go RESOURCE_DIR INPUT_OVERLAY OUTPUT_DIR")
	}
	dir, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if dir == out {
		log.Fatal("refusing to modify the submodule")
	}
	name := filepath.Join(dir, "fetcher.go")
	data, err := os.ReadFile(name)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != fetcherSHA {
		log.Fatalf("resource/fetcher.go changed (%s). Review the initial refresh schedule.", hash)
	}
	replace := func(old, next string) {
		if strings.Count(code, old) != 1 {
			log.Fatalf("expected one occurrence of %q", old)
		}
		code = strings.Replace(code, old, next, 1)
	}
	// The three existing bare returns propagate the result of f.Update().
	// Watcher and ordinary periodic callers can still ignore it.
	replace("func (f *Fetcher[V]) updateWithLog() {", "func (f *Fetcher[V]) updateWithLog() (err error) {")
	// Only a successful forced refresh supersedes the expired deadline.
	// Keep the original prompt retry and backoff for all failures.
	replace("f.updateWithLog()\n\t}\n\tif attempt :=", `if f.updateWithLog() == nil {
        initialInterval = f.interval
    }
    }
    if attempt :=`)
	replace("func (f *Fetcher[V]) updateCallback(path string) {", `func (f *Fetcher[V]) updateCallback(path string) {
	// A file event can already be waiting in fswatch's delayed callback.
	if f.ctx.Err() != nil {
		return
	}`)
	modified, err := format.Source([]byte(code))
	must(err)
	data, err = os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(data, &overlay))
	if len(overlay.Replace) == 0 {
		log.Fatal("empty input overlay")
	}
	test := filepath.Join(dir, "refresh_test.go")
	if _, err := os.Stat(test); !os.IsNotExist(err) {
		log.Fatal("unexpected upstream test file")
	}
	for _, p := range []string{name, test} {
		if _, exists := overlay.Replace[p]; exists {
			log.Fatal("unexpected prior replacement ", p)
		}
	}
	here, err := os.Getwd()
	must(err)
	must(os.MkdirAll(out, 0755))
	overlay.Replace[name] = filepath.Join(out, "fetcher.go")
	overlay.Replace[test] = filepath.Join(here, "resource", "refresh_test.go")
	must(os.WriteFile(overlay.Replace[name], modified, 0644))
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android overdue provider refresh for sha256", fetcherSHA)
}
