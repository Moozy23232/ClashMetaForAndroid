// Generate a derived HealthCheck next to the AnyTLS and traffic overlays, never inside Mihomo.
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
const healthCheckSHA = "b3108ef1530c2bb28ff75928c64dc7150e68e2bb38f4f82e110ebdaff1801c64"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go PROVIDER_DIR INPUT_OVERLAY OUTPUT_DIR")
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
	hcFile := filepath.Join(src, "healthcheck.go")
	data, err := os.ReadFile(hcFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != healthCheckSHA {
		log.Fatalf("adapter/provider/healthcheck.go changed (%s). Review the lazy clock before updating the pin.", hash)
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
			log.Fatalf("unexpected healthcheck.go anchors %q .. %q", start, end)
		}
		code = code[:a] + replacement + code[b:]
	}

	replace("\t\"github.com/metacubex/mihomo/common/atomic\"\n", "")
	replace("lastTouch      atomic.TypedValue[time.Time]", "clock          idleClock")
	replaceRange("func (hc *HealthCheck) process() {", "func (hc *HealthCheck) setProxies(", "")
	replaceRange("func (hc *HealthCheck) touch() {", "func (hc *HealthCheck) check() {", "")
	replace("hc.ctxCancel()", "hc.ctxCancel()\n\thc.stopClock()")
	replace("expectedStatus: expectedStatus,", "expectedStatus: expectedStatus,\n\t\tclock:          newIdleClock(),")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[hcFile] != "" {
		log.Fatal("invalid input overlay")
	}
	must(os.MkdirAll(out, 0755))
	target := filepath.Join(out, "healthcheck.go")
	must(os.WriteFile(target, []byte(code), 0644))
	overlay.Replace[hcFile] = target
	for _, name := range []string{"idle_clock.go", "idle_clock_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "provider", name)
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android HealthCheck lazy clock for healthcheck.go sha256", healthCheckSHA)
}
