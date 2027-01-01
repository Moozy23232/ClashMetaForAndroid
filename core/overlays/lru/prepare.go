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
const cacheSHA = "77a92762bf8f3076cfd49a5fb71188905342d9c07ae5dccaf4a5c6daaf211b46"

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
	srcFile := filepath.Join(src, "lrucache.go")
	data, err := os.ReadFile(srcFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != cacheSHA {
		log.Fatalf("common/lru/lrucache.go changed (%s). Review LRU semantics first.", hash)
	}
	replace := func(from, to string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %q", from)
		}
		code = strings.Replace(code, from, to, 1)
	}
	// Keep the key, value and expiry in the list node itself. CloneTo now
	// copies an entry by value into the destination node. No shared writable
	// *entry and no extra heap allocation per copied item.
	if strings.Count(code, "[*entry[K, V]]") != 7 {
		log.Fatal("unexpected LRU element types")
	}
	code = strings.ReplaceAll(code, "[*entry[K, V]]", "[entry[K, V]]")
	replace("n.cache = make(map[K]*list.Element[entry[K, V]])", "n.cache = make(map[K]*list.Element[entry[K, V]], c.lru.Len())")
	replace("e := le.Value\n\t\te.value =", "e := &le.Value\n\t\te.value =")
	replace("el := le.Value\n\tif c.maxAge", "el := &le.Value\n\tif c.maxAge")
	// Preserve upstream ordering and timestamps for expiry and callbacks.
	replace("} else {\n\t\te := &entry[K, V]", `} else if c.onEvict == nil && c.maxSize > 0 && c.lru.Len() >= c.maxSize {
 c.reuseOldest(key,value,expires.Unix())
 } else {
 e := entry[K, V]`)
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
	target := filepath.Join(out, "lrucache.go")
	must(os.WriteFile(target, updated, 0644))
	overlay.Replace[srcFile] = target
	for _, name := range []string{"reuse.go", "reuse_test.go"} {
		dest := filepath.Join(src, name)
		_, exists := overlay.Replace[dest]
		if _, err := os.Stat(dest); !os.IsNotExist(err) || exists {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "lru", name)
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android LRU snapshot for lrucache.go sha256", cacheSHA)
}
