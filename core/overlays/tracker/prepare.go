// Generate a derived tunnel/statistic/tracker.go next to earlier overlays, never inside Mihomo.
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
const trackerSHA = "80e8cc0df115c35a62baea5aec4c3ad4a28c1cf9c47c52a78e76523520c83a6f"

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

	trackerFile := filepath.Join(src, "tracker.go")
	data, err := os.ReadFile(trackerFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != trackerSHA {
		log.Fatalf("tunnel/statistic/tracker.go changed (%s). Review fast_tracker.go before updating the pin.", hash)
	}

	replace := func(from, to string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %q", from)
		}
		code = strings.Replace(code, from, to, 1)
	}

	replace("\tUUID          uuid.UUID    `json:\"id\"`\n", "\tUUID          uuid.UUID    `json:\"id\"`\n\tid            string\n")
	replace("func (tt *tcpTracker) ID() string {\n\treturn tt.UUID.String()\n}", "func (tt *tcpTracker) ID() string {\n\treturn tt.id\n}")
	replace("func (ut *udpTracker) ID() string {\n\treturn ut.UUID.String()\n}", "func (ut *udpTracker) ID() string {\n\treturn ut.id\n}")
	trackerInit := "\t\tTrackerInfo: &TrackerInfo{\n\t\t\tUUID:          utils.NewUUIDV4(),\n\t\t\tStart:         time.Now(),\n\t\t\tMetadata:      metadata,\n\t\t\tChain:         conn.Chains(),\n\t\t\tProviderChain: conn.ProviderChains(),\n\t\t\tRule:          \"\",\n\t\t\tUploadTotal:   atomic.NewInt64(uploadTotal),\n\t\t\tDownloadTotal: atomic.NewInt64(downloadTotal),\n\t\t},\n\t\tpushToManager: pushToManager,\n\t}\n"
	if strings.Count(code, trackerInit) != 2 {
		log.Fatalf("expected two TrackerInfo initializers, got %d", strings.Count(code, trackerInit))
	}
	code = strings.ReplaceAll(code, trackerInit, "\t\tTrackerInfo: newTrackerInfo(conn, metadata, uploadTotal, downloadTotal),\n\t\tpushToManager: pushToManager,\n\t}\n")
	// Remove now-unused utils import in tracker.go.
	replace("\t\"github.com/metacubex/mihomo/common/utils\"\n", "")
	// Guard zero-byte reads/writes against bouncing global Manager atomic counters.
	replace(
		"\tdownload := int64(n)\n\tif tt.pushToManager {\n\t\ttt.manager.PushDownloaded(download)\n\t}\n\ttt.DownloadTotal.Add(download)",
		"\tif download := int64(n); download > 0 {\n\t\tif tt.pushToManager {\n\t\t\ttt.manager.PushDownloaded(download)\n\t\t}\n\t\ttt.DownloadTotal.Add(download)\n\t}",
	)
	replace(
		"\tdownload := int64(buffer.Len())\n\tif tt.pushToManager {\n\t\ttt.manager.PushDownloaded(download)\n\t}\n\ttt.DownloadTotal.Add(download)",
		"\tif download := int64(buffer.Len()); download > 0 {\n\t\tif tt.pushToManager {\n\t\t\ttt.manager.PushDownloaded(download)\n\t\t}\n\t\ttt.DownloadTotal.Add(download)\n\t}",
	)
	replace(
		"\treturn tt.Conn, []N.CountFunc{func(download int64) {\n\t\tif tt.pushToManager {\n\t\t\ttt.manager.PushDownloaded(download)\n\t\t}\n\t\ttt.DownloadTotal.Add(download)\n\t}}",
		"\treturn tt.Conn, []N.CountFunc{func(download int64) {\n\t\tif download > 0 {\n\t\t\tif tt.pushToManager {\n\t\t\t\ttt.manager.PushDownloaded(download)\n\t\t\t}\n\t\t\ttt.DownloadTotal.Add(download)\n\t\t}\n\t}}",
	)
	replace(
		"\tupload := int64(n)\n\tif tt.pushToManager {\n\t\ttt.manager.PushUploaded(upload)\n\t}\n\ttt.UploadTotal.Add(upload)",
		"\tif upload := int64(n); upload > 0 {\n\t\tif tt.pushToManager {\n\t\t\ttt.manager.PushUploaded(upload)\n\t\t}\n\t\ttt.UploadTotal.Add(upload)\n\t}",
	)
	replace(
		"\tupload := int64(buffer.Len())\n\terr = tt.Conn.WriteBuffer(buffer)\n\tif tt.pushToManager {\n\t\ttt.manager.PushUploaded(upload)\n\t}\n\ttt.UploadTotal.Add(upload)",
		"\tupload := int64(buffer.Len())\n\terr = tt.Conn.WriteBuffer(buffer)\n\tif upload > 0 {\n\t\tif tt.pushToManager {\n\t\t\ttt.manager.PushUploaded(upload)\n\t\t}\n\t\ttt.UploadTotal.Add(upload)\n\t}",
	)
	replace(
		"\treturn tt.Conn, []N.CountFunc{func(upload int64) {\n\t\tif tt.pushToManager {\n\t\t\ttt.manager.PushUploaded(upload)\n\t\t}\n\t\ttt.UploadTotal.Add(upload)\n\t}}",
		"\treturn tt.Conn, []N.CountFunc{func(upload int64) {\n\t\tif upload > 0 {\n\t\t\tif tt.pushToManager {\n\t\t\t\ttt.manager.PushUploaded(upload)\n\t\t\t}\n\t\t\ttt.UploadTotal.Add(upload)\n\t\t}\n\t}}",
	)
	replace(
		"\tdownload := int64(n)\n\tif ut.pushToManager {\n\t\tut.manager.PushDownloaded(download)\n\t}\n\tut.DownloadTotal.Add(download)",
		"\tif download := int64(n); download > 0 {\n\t\tif ut.pushToManager {\n\t\t\tut.manager.PushDownloaded(download)\n\t\t}\n\t\tut.DownloadTotal.Add(download)\n\t}",
	)
	replace(
		"\tdownload := int64(len(data))\n\tif ut.pushToManager {\n\t\tut.manager.PushDownloaded(download)\n\t}\n\tut.DownloadTotal.Add(download)",
		"\tif download := int64(len(data)); download > 0 {\n\t\tif ut.pushToManager {\n\t\t\tut.manager.PushDownloaded(download)\n\t\t}\n\t\tut.DownloadTotal.Add(download)\n\t}",
	)
	replace(
		"\tupload := int64(n)\n\tif ut.pushToManager {\n\t\tut.manager.PushUploaded(upload)\n\t}\n\tut.UploadTotal.Add(upload)",
		"\tif upload := int64(n); upload > 0 {\n\t\tif ut.pushToManager {\n\t\t\tut.manager.PushUploaded(upload)\n\t\t}\n\t\tut.UploadTotal.Add(upload)\n\t}",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[trackerFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "tracker.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[trackerFile] = target

	for _, name := range []string{"fast_tracker.go", "fast_tracker_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "statistic", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android cached-ID & zero-read-skip tracker overlay for tracker.go sha256", trackerSHA)
}
