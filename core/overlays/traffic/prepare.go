// Generate a derived manager next to the existing AnyTLS overlay, never inside Mihomo.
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
const managerSHA = "508daa254d05b6414e899e4eb154cb3b83572d6223e5662da9463728cb588886"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go STATISTIC_DIR INPUT_OVERLAY OUTPUT_DIR")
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
	manager := filepath.Join(src, "manager.go")
	data, err := os.ReadFile(manager)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != managerSHA {
		log.Fatalf("statistic/manager.go changed (%s). Review the rate clock before updating the pin.", hash)
	}

	// Keep the original manager, tracker handling and all reader methods.
	// The Android implementation supplies only rate writes, reset and the timer.
	replaceRange := func(start, end, replacement string) {
		a, b := strings.Index(code, start), strings.Index(code, end)
		if a < 0 || b <= a || strings.Count(code, start) != 1 || strings.Count(code, end) != 1 {
			log.Fatalf("unexpected manager.go anchors %q .. %q", start, end)
		}
		code = code[:a] + replacement + code[b:]
	}
	replaceRange("uploadTemp:", "uploadBlip:", "")
	replaceRange("go DefaultManager.handle()", "\n}\n\ntype Manager struct", "DefaultManager.rate.origin = time.Now()")
	replaceRange("uploadTemp    atomic.Int64", "uploadBlip    atomic.Int64", "rate rateClock\n\t")
	replaceRange("func (m *Manager) PushUploaded(", "func (m *Manager) Now(", "")
	replaceRange("func (m *Manager) ResetStatistic(", "type Snapshot struct", "")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[manager] != "" {
		log.Fatal("invalid input overlay")
	}
	must(os.MkdirAll(out, 0755))
	target := filepath.Join(out, "manager.go")
	must(os.WriteFile(target, []byte(code), 0644))
	overlay.Replace[manager] = target
	for _, name := range []string{"rate_clock.go", "rate_clock_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "statistic", name)
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android traffic clock for manager.go sha256", managerSHA)
}
