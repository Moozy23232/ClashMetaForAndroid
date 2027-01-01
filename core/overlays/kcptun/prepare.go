// Generate a derived transport/kcptun/client.go next to earlier overlays, never inside Mihomo.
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
const kcptunClientSHA = "48f1a6abb29e0302077dbc82b3187662a8669ea33dc6e4a5fe20205c4ff4b5e2"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go KCPTUN_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "client.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != kcptunClientSHA {
		log.Fatalf("transport/kcptun/client.go changed (%s). Review kcptun overlay before updating the pin.", hash)
	}

	oldFn := "func scavenger(ctx context.Context, ch chan timedSession, config *Config) {\n\tticker := time.NewTicker(scavengePeriod * time.Second)\n\tdefer ticker.Stop()\n\tvar sessionList []timedSession\n\tfor {\n\t\tselect {\n\t\tcase item := <-ch:\n\t\t\tsessionList = append(sessionList, timedSession{\n\t\t\t\titem.session,\n\t\t\t\titem.expiryDate.Add(time.Duration(config.ScavengeTTL) * time.Second)})\n\t\tcase <-ticker.C:\n\t\t\tvar newList []timedSession\n\t\t\tfor k := range sessionList {\n\t\t\t\ts := sessionList[k]\n\t\t\t\tif s.session.IsClosed() {\n\t\t\t\t\tlog.Debugln(\"scavenger: session normally closed: %s\", s.session.LocalAddr())\n\t\t\t\t} else if time.Now().After(s.expiryDate) {\n\t\t\t\t\ts.session.Close()\n\t\t\t\t\tlog.Debugln(\"scavenger: session closed due to ttl: %s\", s.session.LocalAddr())\n\t\t\t\t} else {\n\t\t\t\t\tnewList = append(newList, sessionList[k])\n\t\t\t\t}\n\t\t\t}\n\t\t\tsessionList = newList\n\t\tcase <-ctx.Done():\n\t\t\treturn\n\t\t}\n\t}\n}"
	newFn := "func scavenger(ctx context.Context, ch chan timedSession, config *Config) {\n\tconst period = scavengePeriod * time.Second\n\tvar (\n\t\tsessionList []timedSession\n\t\ttimer       *time.Timer\n\t\ttimerCh     <-chan time.Time\n\t)\n\tdefer func() {\n\t\tif timer != nil {\n\t\t\ttimer.Stop()\n\t\t}\n\t}()\n\tarm := func() {\n\t\tif timer == nil {\n\t\t\ttimer = time.NewTimer(period)\n\t\t} else {\n\t\t\tif !timer.Stop() {\n\t\t\t\tselect {\n\t\t\t\tcase <-timer.C:\n\t\t\t\tdefault:\n\t\t\t\t}\n\t\t\t}\n\t\t\ttimer.Reset(period)\n\t\t}\n\t\ttimerCh = timer.C\n\t}\n\tfor {\n\t\tselect {\n\t\tcase item := <-ch:\n\t\t\twasEmpty := len(sessionList) == 0\n\t\t\tsessionList = append(sessionList, timedSession{\n\t\t\t\titem.session,\n\t\t\t\titem.expiryDate.Add(time.Duration(config.ScavengeTTL) * time.Second)})\n\t\t\tif wasEmpty {\n\t\t\t\tarm()\n\t\t\t}\n\t\tcase <-timerCh:\n\t\t\tnow := time.Now()\n\t\t\tn := 0\n\t\t\tfor _, s := range sessionList {\n\t\t\t\tif s.session.IsClosed() {\n\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\tlog.Debugln(\"scavenger: session normally closed: %s\", s.session.LocalAddr())\n\t\t\t\t\t}\n\t\t\t\t} else if now.After(s.expiryDate) {\n\t\t\t\t\ts.session.Close()\n\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\tlog.Debugln(\"scavenger: session closed due to ttl: %s\", s.session.LocalAddr())\n\t\t\t\t\t}\n\t\t\t\t} else {\n\t\t\t\t\tsessionList[n] = s\n\t\t\t\t\tn++\n\t\t\t\t}\n\t\t\t}\n\t\t\tfor i := n; i < len(sessionList); i++ {\n\t\t\t\tsessionList[i] = timedSession{}\n\t\t\t}\n\t\t\tsessionList = sessionList[:n]\n\t\t\tif len(sessionList) > 0 {\n\t\t\t\tarm()\n\t\t\t} else {\n\t\t\t\ttimerCh = nil\n\t\t\t}\n\t\tcase <-ctx.Done():\n\t\t\treturn\n\t\t}\n\t}\n}"
	if strings.Count(code, oldFn) != 1 {
		log.Fatalf("expected one occurrence of scavenger (found %d)", strings.Count(code, oldFn))
	}
	code = strings.Replace(code, oldFn, newFn, 1)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "client.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_kcptun_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "kcptun", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android demand-driven kcptun scavenger overlay for client.go sha256", kcptunClientSHA)
}
