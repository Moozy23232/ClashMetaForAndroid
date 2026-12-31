// Generate a local Go overlay for the Android build. Never write to the submodule.
// Run from core/overlays/anytls with the upstream session directory and output directory.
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
	sourceSHA  = "36a5762bcd3359c7795afca06a777126d0bc5decde3f686f1ee62be404ed1b31"
	sessionSHA = "8ccb363bbce8f0a1d6411ee77b63e89b15eebca350835e3ec98de6392f1e842c"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 3 {
		log.Fatal("usage: go run prepare.go SESSION_DIR OUTPUT_DIR")
	}
	src, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[2])
	must(err)
	if src == out {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)
	client := filepath.Join(src, "client.go")
	data, err := os.ReadFile(client)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != sourceSHA {
		log.Fatalf("AnyTLS client.go changed (%s). Review the overlay before updating the pin.", hash)
	}
	replace := func(from, to string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %q", from)
		}
		code = strings.Replace(code, from, to, 1)
	}
	replace("idleSessionLock sync.Mutex", "idleSessionLock sync.Mutex\n\tidleClock cleanupClock")
	replace("util.StartRoutine(c.die, idleSessionCheckInterval, c.idleCleanup)", "c.setupCleanup(ctx, idleSessionCheckInterval)")
	replace("c.idleSession.Insert(math.MaxUint64-session.seq, session)", "c.idleSession.Insert(math.MaxUint64-session.seq, session)\n\t\t\t\tc.armCleanupLocked()")
	replace("c.idleSession.Remove(it.Key())", "c.idleSession.Remove(it.Key())\n\t\tc.stopIfEmptyLocked()")
	replace("c.idleSession.Remove(math.MaxUint64 - session.seq)", "c.idleSession.Remove(math.MaxUint64 - session.seq)\n\t\t\tc.stopIfEmptyLocked()")
	replace("c.dieCancel()", "c.dieCancel()\n\tc.stopCleanup()")

	sessionPath := filepath.Join(src, "session.go")
	sessionData, err := os.ReadFile(sessionPath)
	must(err)
	sessionCode := strings.ReplaceAll(string(sessionData), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(sessionCode))); hash != sessionSHA {
		log.Fatalf("AnyTLS session.go changed (%s). Review the overlay before updating the pin.", hash)
	}
	oldPaddingLog := "\t\t\t\t\t\tif padding.UpdatePaddingScheme(rawScheme, s.padding) {\n\t\t\t\t\t\t\tlog.Debugln(\"[Update padding succeed] %x\\n\", md5.Sum(rawScheme))\n\t\t\t\t\t\t} else {\n\t\t\t\t\t\t\tlog.Warnln(\"[Update padding failed] %x\\n\", md5.Sum(rawScheme))\n\t\t\t\t\t\t}"
	newPaddingLog := "\t\t\t\t\t\tif padding.UpdatePaddingScheme(rawScheme, s.padding) {\n\t\t\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\t\t\tlog.Debugln(\"[Update padding succeed] %x\\n\", md5.Sum(rawScheme))\n\t\t\t\t\t\t\t}\n\t\t\t\t\t\t} else {\n\t\t\t\t\t\t\tif log.Enabled(log.WARNING) {\n\t\t\t\t\t\t\t\tlog.Warnln(\"[Update padding failed] %x\\n\", md5.Sum(rawScheme))\n\t\t\t\t\t\t\t}\n\t\t\t\t\t\t}"
	if strings.Count(sessionCode, oldPaddingLog) != 1 {
		log.Fatalf("expected one occurrence of padding log block in session.go")
	}
	sessionCode = strings.Replace(sessionCode, oldPaddingLog, newPaddingLog, 1)

	must(os.MkdirAll(out, 0755))
	target := filepath.Join(out, "client.go")
	must(os.WriteFile(target, []byte(code), 0644))
	sessionTarget := filepath.Join(out, "session.go")
	must(os.WriteFile(sessionTarget, []byte(sessionCode), 0644))
	files := map[string]string{client: target, sessionPath: sessionTarget}
	for _, name := range []string{"idle_clock.go", "idle_clock_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) {
			log.Fatalf("unexpected upstream file %s", dest)
		}
		files[dest] = filepath.Join(here, "session", name)
	}
	overlay, err := json.Marshal(struct{ Replace map[string]string }{files})
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), overlay, 0644))
	fmt.Println("Prepared Android AnyTLS pool timer & session log guard overlay")
}
