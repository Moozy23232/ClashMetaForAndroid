// Generate a derived transport/hysteria/conns/udp/hop.go next to earlier overlays, never inside Mihomo.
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
const hopSHA = "d83bc90c4a44319fe6a7da771642c4863f82c72fe7d04fa49a2cb9181c163261"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go HYSTERIA_UDP_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "hop.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != hopSHA {
		log.Fatalf("transport/hysteria/conns/udp/hop.go changed (%s). Review hysteria_udp overlay before updating the pin.", hash)
	}

	oldRecv := "\t\tn, addr, err := conn.ReadFrom(buf)\n\t\tif err != nil {\n\t\t\treturn\n\t\t}\n"
	newRecv := "\t\tn, addr, err := conn.ReadFrom(buf)\n\t\tif err != nil {\n\t\t\tc.bufPool.Put(buf)\n\t\t\treturn\n\t\t}\n"
	if strings.Count(code, oldRecv) != 1 {
		log.Fatalf("expected one occurrence of recvRoutine ReadFrom error return (found %d)", strings.Count(code, oldRecv))
	}
	code = strings.Replace(code, oldRecv, newRecv, 1)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "hop.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_hop_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "udp", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android hysteria_udp buffer-pool leak fix overlay for hop.go sha256", hopSHA)
}
