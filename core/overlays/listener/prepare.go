// Generate derived listener files outside Mihomo.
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
	singTunDNSSHA = "0ed44fb9fc32ded9274f980270410b43d2b0a0145978ab170dd119da4f8c9984"
	httpProxySHA  = "789314ce46bfb11c8060e41cc179f489dad1622b53ddb2f6bc573cdd71a0b675"
	singSHA       = "1f13e9785cb7b1737e1baf2130bc4af1b5fd31b4b7f2a235b0a6f335b81e51d9"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go CLASH_ROOT INPUT_OVERLAY OUTPUT_DIR")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if strings.HasPrefix(out, root+string(filepath.Separator)) || out == root {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)

	loadVerified := func(rel, wantHash string) (string, string) {
		path := filepath.Join(root, filepath.FromSlash(rel))
		data, err := os.ReadFile(path)
		must(err)
		code := strings.ReplaceAll(string(data), "\r\n", "\n")
		if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != wantHash {
			log.Fatalf("%s changed (%s). Review listener overlay before updating the pin.", rel, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s, got %d", label, strings.Count(code, from))
		}
		return strings.Replace(code, from, to, 1)
	}

	// 1. listener/sing_tun/dns.go
	dnsPath, dnsCode := loadVerified("listener/sing_tun/dns.go", singTunDNSSHA)
	dnsCode = replaceOne(
		dnsCode,
		"\t\tlog.Debugln(\"[DNS] hijack tcp:%s\", metadata.Destination.String())\n",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[DNS] hijack tcp:%s\", metadata.Destination.String())\n\t\t}\n",
		"sing_tun dns tcp debug log",
	)
	dnsCode = replaceOne(
		dnsCode,
		"\t\tlog.Debugln(\"[DNS] hijack udp:%s from %s\", metadata.Destination.String(), metadata.Source.String())\n\t\twriter := init(nil)",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[DNS] hijack udp:%s from %s\", metadata.Destination.String(), metadata.Source.String())\n\t\t}\n\t\twriter := init(nil)",
		"sing_tun dns NewPacket debug log",
	)
	dnsCode = replaceOne(
		dnsCode,
		"\t\tlog.Debugln(\"[DNS] hijack udp:%s from %s\", metadata.Destination.String(), metadata.Source.String())\n\t\tdefer func() { _ = conn.Close() }()",
		"\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"[DNS] hijack udp:%s from %s\", metadata.Destination.String(), metadata.Source.String())\n\t\t}\n\t\tdefer func() { _ = conn.Close() }()",
		"sing_tun dns NewPacketConnection debug log",
	)

	// 2. listener/http/proxy.go
	httpPath, httpCode := loadVerified("listener/http/proxy.go", httpProxySHA)
	httpCode = replaceOne(httpCode, "\t\"fmt\"\n", "", "http proxy fmt import")
	httpCode = replaceOne(
		httpCode,
		"\t\tkeepAlive := strings.TrimSpace(strings.ToLower(request.Header.Get(\"Proxy-Connection\"))) == \"keep-alive\"\n",
		"\t\tkeepAlive := strings.EqualFold(strings.TrimSpace(request.Header.Get(\"Proxy-Connection\")), \"keep-alive\")\n",
		"http proxy keepAlive EqualFold",
	)
	httpCode = replaceOne(
		httpCode,
		"\t\t\t\tif _, err = fmt.Fprintf(conn, \"HTTP/%d.%d %03d %s\\r\\n\\r\\n\", request.ProtoMajor, request.ProtoMinor, http.StatusOK, \"Connection established\"); err != nil {\n",
		"\t\t\t\tif err = writeConnectOK(conn, request.ProtoMajor, request.ProtoMinor); err != nil {\n",
		"http proxy writeConnectOK",
	)
	httpCode = replaceOne(
		httpCode,
		"\tif credential == \"\" && authenticator != nil {\n\t\tresp = responseWith(request, http.StatusProxyAuthRequired)\n\t\tresp.Header.Set(\"Proxy-Authenticate\", \"Basic\")\n\t\treturn\n\t}\n\tuser, pass, err := decodeBasicProxyAuthorization(credential)\n\tauthed := authenticator == nil || (err == nil && authenticator.Verify(user, pass))\n\tif !authed {\n\t\tlog.Infoln(\"Auth failed from %s\", request.RemoteAddr)\n\t\treturn responseWith(request, http.StatusForbidden), user\n\t}\n\tlog.Debugln(\"Auth success from %s -> %s\", request.RemoteAddr, user)\n",
		"\tif credential == \"\" {\n\t\tif authenticator != nil {\n\t\t\tresp = responseWith(request, http.StatusProxyAuthRequired)\n\t\t\tresp.Header.Set(\"Proxy-Authenticate\", \"Basic\")\n\t\t\treturn\n\t\t}\n\t\tif log.Enabled(log.DEBUG) {\n\t\t\tlog.Debugln(\"Auth success from %s -> %s\", request.RemoteAddr, \"\")\n\t\t}\n\t\treturn\n\t}\n\tuser, pass, err := decodeBasicProxyAuthorization(credential)\n\tauthed := authenticator == nil || (err == nil && authenticator.Verify(user, pass))\n\tif !authed {\n\t\tlog.Infoln(\"Auth failed from %s\", request.RemoteAddr)\n\t\treturn responseWith(request, http.StatusForbidden), user\n\t}\n\tif log.Enabled(log.DEBUG) {\n\t\tlog.Debugln(\"Auth success from %s -> %s\", request.RemoteAddr, user)\n\t}\n",
		"http proxy authenticate fast path",
	)

	// 3. listener/sing/sing.go
	singPath, singCode := loadVerified("listener/sing/sing.go", singSHA)
	singCode = replaceOne(
		singCode,
		"\tinbound.ApplyAdditions(cMetadata, inbound.WithDstAddr(metadata.Destination), inbound.WithSrcAddr(metadata.Source), inbound.WithInAddr(conn.LocalAddr()))\n\tinbound.ApplyAdditions(cMetadata, h.Additions...)\n\tinbound.ApplyAdditions(cMetadata, getAdditions(ctx)...)\n",
		"\tapplySingDstAddr(cMetadata, metadata.Destination)\n\tapplySingSrcAddr(cMetadata, metadata.Source)\n\tapplySingInAddr(cMetadata, conn.LocalAddr())\n\tif len(h.Additions) > 0 {\n\t\tinbound.ApplyAdditions(cMetadata, h.Additions...)\n\t}\n\tif ctxAdditions := getAdditions(ctx); len(ctxAdditions) > 0 {\n\t\tinbound.ApplyAdditions(cMetadata, ctxAdditions...)\n\t}\n",
		"sing NewConnection direct addrs",
	)
	singCode = replaceOne(
		singCode,
		"\trwOptions := network.ReadWaitOptions{}\n",
		"\tctxInAddr := getInAddr(ctx)\n\trwOptions := network.ReadWaitOptions{}\n",
		"sing NewPacketConnection hoist getInAddr",
	)
	singCode = replaceOne(
		singCode,
		"\t\tif lAddr := getInAddr(ctx); lAddr != nil {\n\t\t\tcPacket.lAddr = lAddr\n\t\t}\n",
		"\t\tif ctxInAddr != nil {\n\t\t\tcPacket.lAddr = ctxInAddr\n\t\t}\n",
		"sing NewPacketConnection reuse ctxInAddr",
	)
	singCode = replaceOne(
		singCode,
		"\tinbound.ApplyAdditions(cMetadata, inbound.WithDstAddr(destination), inbound.WithSrcAddr(source), inbound.WithInAddr(cPacket.InAddr()))\n\tinbound.ApplyAdditions(cMetadata, h.Additions...)\n\tinbound.ApplyAdditions(cMetadata, getAdditions(ctx)...)\n",
		"\tapplySingDstAddr(cMetadata, destination)\n\tapplySingSrcAddr(cMetadata, source)\n\tapplySingInAddr(cMetadata, cPacket.InAddr())\n\tif len(h.Additions) > 0 {\n\t\tinbound.ApplyAdditions(cMetadata, h.Additions...)\n\t}\n\tif ctxAdditions := getAdditions(ctx); len(ctxAdditions) > 0 {\n\t\tinbound.ApplyAdditions(cMetadata, ctxAdditions...)\n\t}\n",
		"sing handlePacket direct addrs",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{dnsPath, httpPath, singPath} {
		if len(overlay.Replace) == 0 || overlay.Replace[p] != "" {
			log.Fatalf("invalid input overlay for %s", p)
		}
	}

	must(os.MkdirAll(out, 0o755))
	writeOut := func(orig, name, content string) {
		dest := filepath.Join(out, name)
		must(os.WriteFile(dest, []byte(content), 0o644))
		overlay.Replace[orig] = dest
	}
	writeOut(dnsPath, "sing_tun_dns.go", dnsCode)
	writeOut(httpPath, "http_proxy.go", httpCode)
	writeOut(singPath, "sing.go", singCode)

	addExtra := func(pkgRel, subDir, name string) {
		dest := filepath.Join(root, filepath.FromSlash(pkgRel), name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, subDir, name)
	}
	addExtra("listener/http", "http_fast", "fast_http.go")
	addExtra("listener/http", "http_fast", "fast_http_test.go")
	addExtra("listener/sing", "sing_fast", "fast_sing.go")
	addExtra("listener/sing", "sing_fast", "fast_sing_test.go")

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android listener overlay (sing_tun DNS debug guards, HTTP CONNECT/auth fast path, zero-closure sing addrs)")
}
