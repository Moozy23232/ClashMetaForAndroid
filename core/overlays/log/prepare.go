// Add the Android log filter to the existing overlays. The upstream tree stays untouched.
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
const logSHA = "5ed821bf17536b7a012506baa1fe00550451c81b7f36e291799234ccdd7940df"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 5 {
		log.Fatal("usage: go run prepare.go LOG_DIR INPUT_OVERLAY OUTPUT_DIR ANDROID_CONFIG_FILE")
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
	srcFile := filepath.Join(src, "log.go")
	data, err := os.ReadFile(srcFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != logSHA {
		log.Fatalf("log/log.go changed (%s). Review the log filter before updating the pin.", hash)
	}

	replace := func(from, to string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %q", from)
		}
		code = strings.Replace(code, from, to, 1)
	}
	replace("\"os\"", "\"os\"\n\"sync/atomic\"")
	replace("level  = INFO", "level atomic.Int32")
	replace("func init() {", "func init() {\n SetLevel(INFO)")
	replace("return level\n", "return LogLevel(level.Load())\n")
	replace("level = newLevel", "level.Store(int32(newLevel))")
	replace("data.LogLevel < level", "data.LogLevel < Level()")
	for _, kind := range []string{"DEBUG", "INFO"} {
		anchor := "event := newLog(" + kind + ", format, v...)"
		replace(anchor, "if suppressed("+kind+",format) {return}\n"+anchor)
	}
	start, end := strings.Index(code, "func Subscribe()"), strings.Index(code, "func Level()")
	if start < 0 || end <= start {
		log.Fatal("invalid log function order")
	}
	code = code[:start] + code[end:]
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
	// Register the permanent Android subscriber explicitly. Standalone builds
	// still use Mihomo's public API and need no generated dependency.
	binding, err := filepath.Abs(os.Args[4])
	must(err)
	if out == filepath.Dir(binding) {
		log.Fatal("output must be outside native/config")
	}
	template, err := os.ReadFile(binding)
	must(err)
	android := strings.ReplaceAll(string(template), "\r\n", "\n")
	const bindingSHA = "59944d010200f5ed525484c1fa409b4a8d730708d1b40a4df6334bcc1049ed6b"
	hash := fmt.Sprintf("%x", sha256.Sum256([]byte(android)))
	if _, used := overlay.Replace[binding]; used || hash != bindingSHA || strings.Count(android, "return log.Subscribe()") != 1 {
		log.Fatal("review logcat.go and Android mirror semantics")
	}
	android = strings.Replace(android, "return log.Subscribe()", "return log.SubscribeLogcat(MirrorToLogcat)", 1)
	destination := filepath.Join(out, "logcat.go")
	must(os.WriteFile(destination, []byte(android), 0644))
	overlay.Replace[binding] = destination
	target := filepath.Join(out, "log.go")
	must(os.WriteFile(target, updated, 0644))
	overlay.Replace[srcFile] = target
	for _, name := range []string{"delivery.go", "delivery_test.go"} {
		dest := filepath.Join(src, name)
		_, exists := overlay.Replace[dest]
		if _, err := os.Stat(dest); !os.IsNotExist(err) || exists {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "log", name)
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android log filter for log.go sha256", logSHA)
}
