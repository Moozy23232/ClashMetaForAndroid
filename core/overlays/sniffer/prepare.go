// Generate a derived component/sniffer/dispatcher.go next to earlier overlays, never inside Mihomo.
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
const dispatcherSHA = "578d85345e733aa2863de588570f913cf63cba5e48ace54723e0640785b680b7"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go SNIFFER_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	dispFile := filepath.Join(src, "dispatcher.go")
	data, err := os.ReadFile(dispFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != dispatcherSHA {
		log.Fatalf("component/sniffer/dispatcher.go changed (%s). Review sniffer overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		code = strings.Replace(code, from, to, 1)
	}

	// Guard eager SourceDetail()/RemoteAddress()/String() formatting behind log.Enabled(log.DEBUG).
	replaceOne(
		"\t\tlog.Debugln(\"[Sniffer] Sniff %s [%s]-->[%s] success, replace domain [%s]-->[%s]\",\n\t\t\tmetadata.NetWork,\n\t\t\tmetadata.SourceDetail(),\n\t\t\tmetadata.RemoteAddress(),\n\t\t\tmetadata.Host, host)\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[Sniffer] Sniff %s [%s]-->[%s] success, replace domain [%s]-->[%s]\",\n\t\t\t\tmetadata.NetWork,\n\t\t\t\tmetadata.SourceDetail(),\n\t\t\t\tmetadata.RemoteAddress(),\n\t\t\t\tmetadata.Host, host)\n\t\t}\n",
		"replaceDomain Debugln",
	)
	replaceOne(
		"\t\t\tlog.Debugln(\"[Sniffer] All sniffing sniff failed with from [%s:%d] to [%s:%d]\", metadata.SrcIP, metadata.SrcPort, metadata.String(), metadata.DstPort)\n",
		"\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[Sniffer] All sniffing sniff failed with from [%s:%d] to [%s:%d]\", metadata.SrcIP, metadata.SrcPort, metadata.String(), metadata.DstPort)\n\t\t\t}\n",
		"TCPSniff failed Debugln",
	)
	replaceOne(
		"\t\t\t\tlog.Debugln(\"[Sniffer] Skip sniffing[%s] due to multiple failures\", dst)\n",
		"\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\tlog.Debugln(\"[Sniffer] Skip sniffing[%s] due to multiple failures\", dst)\n\t\t\t\t}\n",
		"TCPSniff skipList Debugln",
	)
	replaceOne(
		"\t\t\t\t\t\t\tlog.Debugln(\"[Sniffer] Skip sni[%s]\", host)\n",
		"\t\t\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\t\t\tlog.Debugln(\"[Sniffer] Skip sni[%s]\", host)\n\t\t\t\t\t\t\t}\n",
		"UDPSniff skip sni Debugln",
	)
	replaceOne(
		"\n\t\t\tlog.Debugln(\"[Sniffer] Skip sni[%s]\", host)\n",
		"\n\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\tlog.Debugln(\"[Sniffer] Skip sni[%s]\", host)\n\t\t\t}\n",
		"TCPSniff skip sni Debugln",
	)
	replaceOne(
		"\tcandidates := make([]candidate, 0, len(sd.sniffers))\n",
		"\tvar candidateBuf [4]candidate\n\tcandidates := candidateBuf[:0]\n",
		"sniffDomain candidates stack buffer",
	)
	if strings.Count(code, "\t\tlog.Debugln(\"[Sniffer] [%s] the data length not enough, error: %v\", metadata.DstIP, err)\n") != 2 {
		log.Fatal("expected two sniffDomain data length Debugln lines")
	}
	code = strings.ReplaceAll(
		code,
		"\t\tlog.Debugln(\"[Sniffer] [%s] the data length not enough, error: %v\", metadata.DstIP, err)\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[Sniffer] [%s] the data length not enough, error: %v\", metadata.DstIP, err)\n\t\t}\n",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[dispFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "dispatcher.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[dispFile] = target

	for _, name := range []string{"fast_sniffer_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "sniffer", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc Sniffer dispatcher overlay for dispatcher.go sha256", dispatcherSHA)
}
