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
const (
	dispatcherSHA  = "578d85345e733aa2863de588570f913cf63cba5e48ace54723e0640785b680b7"
	quicSnifferSHA = "1b7cb7990ae0667885d2977d002c72422c5f36f61b5dca9616b71ece97e586a5"
)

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

	quicFile := filepath.Join(src, "quic_sniffer.go")
	quicData, err := os.ReadFile(quicFile)
	must(err)
	quicCode := strings.ReplaceAll(string(quicData), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(quicCode))); hash != quicSnifferSHA {
		log.Fatalf("component/sniffer/quic_sniffer.go changed (%s). Review sniffer overlay before updating the pin.", hash)
	}
	oldQuicDoSniff := "func (q *quicPacketSender) DoSniff(metadata *constant.Metadata) error {\n\tselect {\n\tcase <-q.done:\n\t\tq.lock.RLock()\n\t\tif r := q.result; r != \"\" {\n\t\t\tq.replaceDomain(metadata, r)\n\t\t}\n\t\tq.lock.RUnlock()\n\tcase <-time.After(quicWaitConn):\n\t\tq.close()\n\t}\n\n\treturn q.PacketSender.DoSniff(metadata)\n}"
	newQuicDoSniff := "func (q *quicPacketSender) DoSniff(metadata *constant.Metadata) error {\n\tselect {\n\tcase <-q.done:\n\t\tq.lock.RLock()\n\t\tr := q.result\n\t\tq.lock.RUnlock()\n\t\tif r != \"\" {\n\t\t\tq.replaceDomain(metadata, r)\n\t\t}\n\t\treturn q.PacketSender.DoSniff(metadata)\n\tdefault:\n\t}\n\n\ttimer := time.NewTimer(quicWaitConn)\n\tdefer timer.Stop()\n\tselect {\n\tcase <-q.done:\n\t\tq.lock.RLock()\n\t\tr := q.result\n\t\tq.lock.RUnlock()\n\t\tif r != \"\" {\n\t\t\tq.replaceDomain(metadata, r)\n\t\t}\n\tcase <-timer.C:\n\t\tq.close()\n\t}\n\n\treturn q.PacketSender.DoSniff(metadata)\n}"
	if strings.Count(quicCode, oldQuicDoSniff) != 1 {
		log.Fatalf("expected one occurrence of quicPacketSender.DoSniff (found %d)", strings.Count(quicCode, oldQuicDoSniff))
	}
	quicCode = strings.Replace(quicCode, oldQuicDoSniff, newQuicDoSniff, 1)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[dispFile] != "" || overlay.Replace[quicFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "dispatcher.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[dispFile] = target

	quicTarget := filepath.Join(out, "quic_sniffer.go")
	must(os.WriteFile(quicTarget, []byte(quicCode), 0o644))
	overlay.Replace[quicFile] = quicTarget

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
	fmt.Println("Prepared Android zero-alloc Sniffer overlay for dispatcher.go and quic_sniffer.go")
}
