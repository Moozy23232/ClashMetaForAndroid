// Generate derived DNS files next to earlier overlays, never inside Mihomo.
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
	resolverSHA = "0c220bd20dd760abe2586ec79e9cc6d0af1949e263b0c5d205fafbd50ae24912"
	utilSHA     = "24831a2b5e10fe3b8d074d537a1512025adc298968b3afa6bdef0ac3e10bae6e"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go DNS_DIR INPUT_OVERLAY OUTPUT_DIR")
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
			log.Fatalf("dns/%s changed (%s). Review DNS debug guards before updating the pin.", name, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		return strings.Replace(code, from, to, 1)
	}

	resolverPath, resolverCode := loadVerified("resolver.go", resolverSHA)
	resolverCode = replaceOne(
		resolverCode,
		"\t\tlog.Debugln(\"[DNS] cache hit %s --> %s, expire at %s\", domain, msgToLogString(msg), expireTime.Format(\"2006-01-02 15:04:05\"))\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[DNS] cache hit %s --> %s, expire at %s\", domain, msgToLogString(msg), expireTime.Format(\"2006-01-02 15:04:05\"))\n\t\t}\n",
		"resolver.go cache-hit debug log",
	)

	utilPath, utilCode := loadVerified("util.go", utilSHA)
	utilCode = replaceOne(
		utilCode,
		"\t\t\tlog.Debugln(\"[DNS] resolve %s %s from %s\", domain, qTypeStr, client.Address())\n",
		"\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[DNS] resolve %s %s from %s\", domain, qTypeStr, client.Address())\n\t\t\t}\n",
		"util.go resolve debug log",
	)
	utilCode = replaceOne(
		utilCode,
		"\t\t\tlog.Debugln(\"[DNS] %s --> %s from %s\", domain, msgToLogString(m), client.Address())\n",
		"\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[DNS] %s --> %s from %s\", domain, msgToLogString(m), client.Address())\n\t\t\t}\n",
		"util.go response debug log",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[resolverPath] != "" || overlay.Replace[utilPath] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	resolverOut := filepath.Join(out, "resolver.go")
	utilOut := filepath.Join(out, "util.go")
	must(os.WriteFile(resolverOut, []byte(resolverCode), 0o644))
	must(os.WriteFile(utilOut, []byte(utilCode), 0o644))
	overlay.Replace[resolverPath] = resolverOut
	overlay.Replace[utilPath] = utilOut

	testDest := filepath.Join(src, "fast_log_test.go")
	if _, err := os.Stat(testDest); !os.IsNotExist(err) || overlay.Replace[testDest] != "" {
		log.Fatalf("unexpected file %s", testDest)
	}
	overlay.Replace[testDest] = filepath.Join(here, "dns", "fast_log_test.go")

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android DNS debug-log guard overlay for resolver.go and util.go")
}
