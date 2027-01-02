// Add the Android dual-stack dialer change without editing the Mihomo checkout.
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

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0.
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
	dir, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if out == dir {
		log.Fatal("refusing to write into the submodule")
	}
	name := filepath.Join(dir, "dialer.go")
	data, err := os.ReadFile(name)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if fmt.Sprintf("%x", sha256.Sum256([]byte(code))) != dialerSHA {
		log.Fatal("review pinned component/dialer/dialer.go")
	}
	change := func(old, next string) {
		if strings.Count(code, old) != 1 {
			log.Fatal("unexpected dual-stack dialer source")
		}
		code = strings.Replace(code, old, next, 1)
	}
	change(`fallbackTicker := time.NewTicker(dualStackFallbackTimeout)
	defer fallbackTicker.Stop()`, `// Without an explicit preference, both racers are primary. No
	// result can be saved as a fallback, even during long timeouts.
	var fallbackTicker *time.Ticker
	var fallbackTick <-chan time.Time
	if preferIPVersion == 4 || preferIPVersion == 6 {
		fallbackTicker = time.NewTicker(dualStackFallbackTimeout)
		defer fallbackTicker.Stop()
		fallbackTick = fallbackTicker.C
	}`)
	change(`case <-fallbackTicker.C:`, `case <-fallbackTick:`)
	change(`errs = append(errs, fmt.Errorf("connect failed: %w", res.error))`, `// Only a preferred-family race has a non-primary result.
					// This is the final error for that entire family, so no
					// later tick can select a fallback. Keep waiting for the primary.
					fallbackTicker.Stop()
					fallbackTick = nil
					errs = append(errs, fmt.Errorf("connect failed: %w", res.error))`)
	modified, err := format.Source([]byte(code))
	must(err)

	data, err = os.ReadFile(os.Args[2])
	must(err)
	var prev struct{ Replace map[string]string }
	must(json.Unmarshal(data, &prev))
	if len(prev.Replace) == 0 {
		log.Fatal("empty input overlay")
	}
	const test = "android_fallback_test.go"
	target := filepath.Join(dir, test)
	src, err := filepath.Abs(filepath.Join("dialer", test))
	must(err)
	_, err = os.Stat(src)
	must(err)
	if _, err := os.Lstat(target); !os.IsNotExist(err) {
		log.Fatal("unexpected upstream test file")
	}
	for _, key := range []string{name, target} {
		if _, ok := prev.Replace[key]; ok {
			log.Fatal("conflicting overlay for ", key)
		}
	}
	prev.Replace[name] = filepath.Join(out, "dialer.go")
	prev.Replace[target] = src
	data, err = json.Marshal(prev)
	must(err)
	must(os.MkdirAll(out, 0755))
	must(os.WriteFile(prev.Replace[name], modified, 0644))
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android dual-stack dialer overlay")
}
