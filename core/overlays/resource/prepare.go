// Generate a derived resource Fetcher next to the earlier overlays, never inside Mihomo.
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
	src, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if src == out {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)

	fetcherFile := filepath.Join(src, "fetcher.go")
	data, err := os.ReadFile(fetcherFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != fetcherSHA {
		log.Fatalf("component/resource/fetcher.go changed (%s). Review suspend_pull.go before updating the pin.", hash)
	}

	replace := func(from, to string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %q", from)
		}
		code = strings.Replace(code, from, to, 1)
	}
	replaceRange := func(start, end, replacement string) {
		a, b := strings.Index(code, start), strings.Index(code, end)
		if a < 0 || b <= a || strings.Count(code, start) != 1 || strings.Count(code, end) != 1 {
			log.Fatalf("unexpected fetcher.go anchors %q .. %q", start, end)
		}
		code = code[:a] + replacement + code[b:]
	}

	replace("\tbackoff      slowdown.Backoff\n", "\tbackoff      slowdown.Backoff\n\tpull         pullState\n")
	replace("\tf.ctxCancel()\n", "\tf.ctxCancel()\n\tf.stopPull()\n")
	replaceRange("func (f *Fetcher[V]) pullLoop(forceUpdate bool) {", "func (f *Fetcher[V]) startPullLoop(", "")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[fetcherFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "fetcher.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[fetcherFile] = target

	for _, name := range []string{"suspend_pull.go", "suspend_pull_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "resource", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android resource Fetcher screen-off suspension for fetcher.go sha256", fetcherSHA)
}
