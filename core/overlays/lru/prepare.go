// Generate a derived lrucache next to earlier overlays, never inside Mihomo.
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
const lruSHA = "77a92762bf8f3076cfd49a5fb71188905342d9c07ae5dccaf4a5c6daaf211b46"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go LRU_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	lruFile := filepath.Join(src, "lrucache.go")
	data, err := os.ReadFile(lruFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != lruSHA {
		log.Fatalf("common/lru/lrucache.go changed (%s). Review fast_lru.go before updating the pin.", hash)
	}

	replaceRange := func(start, end, replacement string) {
		a, b := strings.Index(code, start), strings.Index(code, end)
		if a < 0 || b <= a || strings.Count(code, start) != 1 || strings.Count(code, end) != 1 {
			log.Fatalf("unexpected lrucache.go anchors %q .. %q", start, end)
		}
		code = code[:a] + replacement + code[b:]
	}

	replaceRange("func (c *LruCache[K, V]) set(key K, value V) {", "// CloneTo clone and overwrite", "")
	replaceRange("func (c *LruCache[K, V]) get(key K) *entry[K, V] {", "// Delete removes the value", "")
	replaceRange("func (c *LruCache[K, V]) maybeDeleteOldest() {", "func (c *LruCache[K, V]) deleteElement(", "")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[lruFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "lrucache.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[lruFile] = target

	for _, name := range []string{"fast_lru.go", "fast_lru_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "lru", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc steady-state LRU overlay for lrucache.go sha256", lruSHA)
}
