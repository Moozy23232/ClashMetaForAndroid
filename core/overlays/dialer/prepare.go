// Generate a derived component/dialer/dialer.go next to earlier overlays, never inside Mihomo.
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
const dialerSHA = "48c2967fb764218796ea3796c361d97304062270fff3f287717223021c16724d"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go DIALER_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "dialer.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != dialerSHA {
		log.Fatalf("component/dialer/dialer.go changed (%s). Review dialer overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s (found %d)", label, strings.Count(code, from))
		}
		code = strings.Replace(code, from, to, 1)
	}

	replaceOne(
		"\tfallbackTicker := time.NewTicker(dualStackFallbackTimeout)\n\tdefer fallbackTicker.Stop()\n",
		"\tfallbackTimer := time.NewTimer(dualStackFallbackTimeout)\n\tdefer fallbackTimer.Stop()\n\tvar fallbackExpired bool\n",
		"dualStackFallbackTimer",
	)
	replaceOne(
		"\t\tcase <-fallbackTicker.C:\n\t\t\tif fallback.error == nil && fallback.Conn != nil {\n\t\t\t\treturn fallback.Conn, nil\n\t\t\t}\n",
		"\t\tcase <-fallbackTimer.C:\n\t\t\tfallbackExpired = true\n\t\t\tif fallback.error == nil && fallback.Conn != nil {\n\t\t\t\treturn fallback.Conn, nil\n\t\t\t}\n",
		"fallbackTimer.C case",
	)
	replaceOne(
		"\t\t\t\tfallback = res\n",
		"\t\t\t\tif fallbackExpired {\n\t\t\t\t\treturn res.Conn, nil\n\t\t\t\t}\n\t\t\t\tfallback = res\n",
		"fallback immediate return",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "dialer.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_dialer_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "dialer", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android single-shot dual-stack timer overlay for dialer.go sha256", dialerSHA)
}
