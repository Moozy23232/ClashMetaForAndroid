// Generate derived constant/metadata.go outside Mihomo.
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
const metadataSHA = "5b32c2065bb9fe803bd90183c967f3e3796a6f582e543053233e8490a8c88734"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go CLASH_ROOT INPUT_OVERLAY OUTPUT_DIR")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if strings.HasPrefix(out, root+string(filepath.Separator)) || out == root {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)

	srcPath := filepath.Join(root, "constant", "metadata.go")
	data, err := os.ReadFile(srcPath)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != metadataSHA {
		log.Fatalf("constant/metadata.go changed (%s). Review metadata overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s, got %d", label, strings.Count(code, from))
		}
		code = strings.Replace(code, from, to, 1)
	}

	replaceOne(
		"func (m *Metadata) RemoteAddress() string {\n\treturn net.JoinHostPort(m.String(), strconv.FormatUint(uint64(m.DstPort), 10))\n}",
		"func (m *Metadata) RemoteAddress() string {\n\treturn m.formatRemoteAddress()\n}",
		"Metadata.RemoteAddress",
	)
	replaceOne(
		"func (m *Metadata) SourceAddress() string {\n\treturn net.JoinHostPort(m.SrcIP.String(), strconv.FormatUint(uint64(m.SrcPort), 10))\n}",
		"func (m *Metadata) SourceAddress() string {\n\treturn m.formatSourceAddress()\n}",
		"Metadata.SourceAddress",
	)
	replaceOne(
		"func (m *Metadata) SourceDetail() string {\n\tif m.Type == INNER {\n\t\treturn fmt.Sprintf(\"%s\", MihomoName)\n\t}\n\n\tswitch {\n\tcase m.Process != \"\" && m.Uid != 0:\n\t\treturn fmt.Sprintf(\"%s(%s, uid=%d)\", m.SourceAddress(), m.Process, m.Uid)\n\tcase m.Uid != 0:\n\t\treturn fmt.Sprintf(\"%s(uid=%d)\", m.SourceAddress(), m.Uid)\n\tcase m.Process != \"\":\n\t\treturn fmt.Sprintf(\"%s(%s)\", m.SourceAddress(), m.Process)\n\tdefault:\n\t\treturn fmt.Sprintf(\"%s\", m.SourceAddress())\n\t}\n}",
		"func (m *Metadata) SourceDetail() string {\n\treturn m.formatSourceDetail()\n}",
		"Metadata.SourceDetail",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[srcPath] != "" {
		log.Fatalf("invalid input overlay for %s", srcPath)
	}

	must(os.MkdirAll(out, 0o755))
	dest := filepath.Join(out, "metadata.go")
	must(os.WriteFile(dest, []byte(code), 0o644))
	overlay.Replace[srcPath] = dest

	for _, name := range []string{"fast_metadata.go", "fast_metadata_test.go"} {
		target := filepath.Join(root, "constant", name)
		if _, err := os.Stat(target); !os.IsNotExist(err) || overlay.Replace[target] != "" {
			log.Fatalf("unexpected file %s", target)
		}
		overlay.Replace[target] = filepath.Join(here, name)
	}

	encoded, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), encoded, 0o644))
	fmt.Println("Prepared Android metadata overlay (stack RemoteAddress/SourceAddress/SourceDetail)")
}
