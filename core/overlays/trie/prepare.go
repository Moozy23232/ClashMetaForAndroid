// Generate derived component/trie files next to earlier overlays, never inside Mihomo.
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
	domainSHA    = "b175ccc81cc2350f32a49d8b8df37ea3df8e6c93e25163f531ddaa6dbc913607"
	domainSetSHA = "49a6b05d1c8a3ed0e210e62adea2fb274c24af754a7ee0406a3c55a5191de334"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go TRIE_DIR INPUT_OVERLAY OUTPUT_DIR")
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
			log.Fatalf("component/trie/%s changed (%s). Review fast_trie.go before updating the pin.", name, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		return strings.Replace(code, from, to, 1)
	}

	domainPath, domainCode := loadVerified("domain.go", domainSHA)
	domainCode = replaceOne(
		domainCode,
		"func (t *DomainTrie[T]) Search(domain string) *Node[T] {\n\tparts, err := ValidAndSplitDomain(domain)\n\tif err != nil || parts[0] == \"\" {\n\t\treturn nil\n\t}\n\n\tn := t.search(t.root, parts)\n\n\tif n.isEmpty() {\n\t\treturn nil\n\t}\n\n\treturn n\n}",
		"func (t *DomainTrie[T]) Search(domain string) *Node[T] {\n\treturn t.fastSearch(domain)\n}",
		"DomainTrie.Search",
	)

	domainSetPath, domainSetCode := loadVerified("domain_set.go", domainSetSHA)
	domainSetCode = replaceOne(
		domainSetCode,
		"\tstack := make([]wildcardCursor, 0)\n",
		"\tvar stackBuf [8]wildcardCursor\n\tstack := stackBuf[:0]\n",
		"DomainSet.Has wildcardCursor stack",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{domainPath, domainSetPath} {
		if len(overlay.Replace) == 0 || overlay.Replace[p] != "" {
			log.Fatalf("invalid input overlay for %s", p)
		}
	}

	must(os.MkdirAll(out, 0o755))
	writeOut := func(orig, name, content string) {
		dest := filepath.Join(out, name)
		must(os.WriteFile(dest, []byte(content), 0o644))
		overlay.Replace[orig] = dest
	}
	writeOut(domainPath, "domain.go", domainCode)
	writeOut(domainSetPath, "domain_set.go", domainSetCode)

	for _, name := range []string{"fast_trie.go", "fast_trie_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "trie", name)
	}

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc DomainTrie & DomainSet overlay")
}
