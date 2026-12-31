// Generate a derived tunnel/tunnel.go next to earlier overlays, never inside Mihomo.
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
const tunnelSHA = "9248f1e12b2db0abd17babcaf82a0b8333d76f44021ecabc62a41bd3c0b87771"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go TUNNEL_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	tunnelFile := filepath.Join(src, "tunnel.go")
	data, err := os.ReadFile(tunnelFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != tunnelSHA {
		log.Fatalf("tunnel/tunnel.go changed (%s). Review fast_tunnel.go before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		code = strings.Replace(code, from, to, 1)
	}

	// 1. Skip netip.ParseAddr("") on already-IP metadata.
	replaceOne(
		"\t// handle IP string on host\n\tif ip, err := netip.ParseAddr(metadata.Host); err == nil {\n\t\tmetadata.DstIP = ip.Unmap()\n\t\tmetadata.Host = \"\"\n\t}\n",
		"\t// handle IP string on host\n\tif metadata.Host != \"\" {\n\t\tif ip, err := netip.ParseAddr(metadata.Host); err == nil {\n\t\t\tmetadata.DstIP = ip.Unmap()\n\t\t\tmetadata.Host = \"\"\n\t\t}\n\t}\n",
		"fixMetadata ParseAddr guard",
	)

	// 2. Eliminate per-UDP-packet metadata.Clone() allocation in preHandleMetadata precheck.
	replaceOne(
		"\tif err := preHandleMetadata(metadata.Clone()); err != nil { // precheck without modify metadata\n",
		"\tif err := preCheckMetadata(metadata); err != nil { // precheck without modify metadata\n",
		"handleUDPConn preCheckMetadata",
	)

	// 3. Guard logMetadata when INFO is suppressed and replace strings.ToUpper(NetWork.String()).
	replaceOne(
		"func logMetadata(metadata *C.Metadata, rule C.Rule, remoteConn C.Connection) {\n\tswitch {\n",
		"func logMetadata(metadata *C.Metadata, rule C.Rule, remoteConn C.Connection) {\n\tif !log.Enabled(log.INFO) {\n\t\treturn\n\t}\n\tswitch {\n",
		"logMetadata INFO guard",
	)
	if strings.Count(code, "strings.ToUpper(metadata.NetWork.String())") != 8 {
		log.Fatalf("expected 8 occurrences of strings.ToUpper(metadata.NetWork.String()), got %d", strings.Count(code, "strings.ToUpper(metadata.NetWork.String())"))
	}
	code = strings.ReplaceAll(code, "strings.ToUpper(metadata.NetWork.String())", "upperNetwork(metadata.NetWork)")
	// Remove now-unused strings import.
	replaceOne("\t\"strings\"\n", "", "unused strings import")

	// 4. Guard eager Debugln formatting across DNS/Process/PreHandle/Rule hot paths.
	replaceOne(
		"\t\t\t\t\tlog.Debugln(\"[DNS] resolve %s error: %s\", metadata.Host, err.Error())\n",
		"\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\tlog.Debugln(\"[DNS] resolve %s error: %s\", metadata.Host, err.Error())\n\t\t\t\t\t}\n",
		"DNS resolve error Debugln",
	)
	replaceOne(
		"\t\t\t\t\tlog.Debugln(\"[DNS] %s --> %s\", metadata.Host, ip.String())\n",
		"\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\tlog.Debugln(\"[DNS] %s --> %s\", metadata.Host, ip.String())\n\t\t\t\t\t}\n",
		"DNS resolve ok Debugln",
	)
	if strings.Count(code, "\t\t\t\t\t\tlog.Debugln(\"[Process] find process error for %s: %v\", metadata.String(), err)\n") != 2 {
		log.Fatal("expected two Process find error Debugln lines")
	}
	code = strings.ReplaceAll(
		code,
		"\t\t\t\t\t\tlog.Debugln(\"[Process] find process error for %s: %v\", metadata.String(), err)\n",
		"\t\t\t\t\t\tif log.Enabled(log.DEBUG) {\n\t\t\t\t\t\t\tlog.Debugln(\"[Process] find process error for %s: %v\", metadata.String(), err)\n\t\t\t\t\t\t}\n",
	)
	replaceOne(
		"\t\tlog.Debugln(\"[Metadata PreHandle] failed to sniff a domain for connection %s --> %s, give up\",\n\t\t\tmetadata.SourceDetail(), metadata.RemoteAddress())\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[Metadata PreHandle] failed to sniff a domain for connection %s --> %s, give up\",\n\t\t\t\tmetadata.SourceDetail(), metadata.RemoteAddress())\n\t\t}\n",
		"TCP PreHandle fail Debugln",
	)
	replaceOne(
		"\t\tlog.Debugln(\"[Rule] use %s rules\", metadata.SpecialRules)\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[Rule] use %s rules\", metadata.SpecialRules)\n\t\t}\n",
		"getRules subrule Debugln",
	)
	replaceOne(
		"\t\tlog.Debugln(\"[Rule] use default rules\")\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[Rule] use default rules\")\n\t\t}\n",
		"getRules default Debugln",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[tunnelFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "tunnel.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[tunnelFile] = target

	for _, name := range []string{"fast_tunnel.go", "fast_tunnel_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "tunnel", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc tunnel precheck & log guard overlay for tunnel.go sha256", tunnelSHA)
}
