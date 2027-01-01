// Generate derived adapter/inbound files outside Mihomo.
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
	utilSHA     = "87b4bab00af1b839f4d8b23432ea5be8278d92df557a779effda94e3bfc4324c"
	socketSHA   = "822a094e1c7ae395879f42113360e218a129201fe19b5b990c8eef6b2cbecc6c"
	packetSHA   = "5d80f8f79fc7648f777584848d8fa5e49de731421a933f8617a38f3a3750032e"
	additionSHA = "e83b136b98089f9ea5d3daf7591645bbec0603ce4e0e53b18819d86da30b1a81"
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
			log.Fatalf("%s changed (%s). Review inbound overlay before updating the pin.", rel, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s, got %d", label, strings.Count(code, from))
		}
		return strings.Replace(code, from, to, 1)
	}

	// 1. adapter/inbound/util.go
	utilPath, utilCode := loadVerified("adapter/inbound/util.go", utilSHA)
	utilCode = replaceOne(utilCode, "\t\"net/netip\"\n\t\"strings\"\n", "\t\"net/netip\"\n\t\"strconv\"\n\t\"strings\"\n", "inbound util imports")
	utilCode = replaceOne(
		utilCode,
		"\t\t// trim for FQDN\n\t\tmetadata.Host = strings.TrimRight(string(target[2:domainEnd]), \".\")\n\t\tmetadata.DstPort = uint16(target[domainEnd])<<8 | uint16(target[domainEnd+1])\n\tcase socks5.AtypIPv4:\n\t\tmetadata.DstIP, _ = netip.AddrFromSlice(target[1 : 1+net.IPv4len])",
		"\t\t// trim for FQDN before converting bytes to string\n\t\tdom := target[2:domainEnd]\n\t\tfor len(dom) > 0 && dom[len(dom)-1] == '.' {\n\t\t\tdom = dom[:len(dom)-1]\n\t\t}\n\t\tmetadata.Host = string(dom)\n\t\tmetadata.DstPort = uint16(target[domainEnd])<<8 | uint16(target[domainEnd+1])\n\tcase socks5.AtypIPv4:\n\t\tmetadata.DstIP = netip.AddrFrom4([4]byte{target[1], target[2], target[3], target[4]})",
		"parseSocksAddr fast path",
	)
	utilCode = replaceOne(
		utilCode,
		"\tmetadata := &C.Metadata{}\n\t_ = metadata.SetRemoteAddress(net.JoinHostPort(host, port))\n\treturn metadata",
		"\tmetadata := &C.Metadata{}\n\tif p, err := strconv.ParseUint(port, 10, 16); err == nil {\n\t\tmetadata.DstPort = uint16(p)\n\t}\n\tif ip, err := netip.ParseAddr(host); err != nil {\n\t\tmetadata.Host = host\n\t} else {\n\t\tmetadata.DstIP = ip.Unmap()\n\t}\n\treturn metadata",
		"parseHTTPAddr fast path",
	)

	// 2. adapter/inbound/addition.go
	addPath, addCode := loadVerified("adapter/inbound/addition.go", additionSHA)
	addCode = replaceOne(
		addCode,
		"func WithSrcAddr(addr net.Addr) Addition {\n\treturn func(metadata *C.Metadata) {\n\t\tm := C.Metadata{}\n\t\tif err := m.SetRemoteAddr(addr); err == nil {\n\t\t\tmetadata.SrcIP = m.DstIP\n\t\t\tmetadata.SrcPort = m.DstPort\n\t\t}\n\t}\n}",
		"func WithSrcAddr(addr net.Addr) Addition {\n\treturn func(metadata *C.Metadata) {\n\t\tsetSrcAddr(metadata, addr)\n\t}\n}",
		"WithSrcAddr",
	)
	addCode = replaceOne(
		addCode,
		"func WithInAddr(addr net.Addr) Addition {\n\treturn func(metadata *C.Metadata) {\n\t\tm := C.Metadata{}\n\t\tif err := m.SetRemoteAddr(addr); err == nil {\n\t\t\tmetadata.InIP = m.DstIP\n\t\t\tmetadata.InPort = m.DstPort\n\t\t}\n\t}\n}",
		"func WithInAddr(addr net.Addr) Addition {\n\treturn func(metadata *C.Metadata) {\n\t\tsetInAddr(metadata, addr)\n\t}\n}",
		"WithInAddr",
	)

	// 3. adapter/inbound/socket.go
	sockPath, sockCode := loadVerified("adapter/inbound/socket.go", socketSHA)
	sockCode = replaceOne(
		sockCode,
		"\tApplyAdditions(metadata, WithSrcAddr(conn.RemoteAddr()), WithInAddr(conn.LocalAddr()))\n",
		"\tsetSrcAddr(metadata, conn.RemoteAddr())\n\tsetInAddr(metadata, conn.LocalAddr())\n",
		"NewSocket direct addr setters",
	)

	// 4. adapter/inbound/packet.go
	pktPath, pktCode := loadVerified("adapter/inbound/packet.go", packetSHA)
	pktCode = replaceOne(
		pktCode,
		"\tApplyAdditions(metadata, WithSrcAddr(packet.LocalAddr()))\n\tif p, ok := packet.(C.UDPPacketInAddr); ok {\n\t\tApplyAdditions(metadata, WithInAddr(p.InAddr()))\n\t}\n",
		"\tsetSrcAddr(metadata, metadata.RawSrcAddr)\n\tif p, ok := packet.(C.UDPPacketInAddr); ok {\n\t\tsetInAddr(metadata, p.InAddr())\n\t}\n",
		"NewPacket direct addr setters",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{utilPath, addPath, sockPath, pktPath} {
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
	writeOut(utilPath, "util.go", utilCode)
	writeOut(addPath, "addition.go", addCode)
	writeOut(sockPath, "socket.go", sockCode)
	writeOut(pktPath, "packet.go", pktCode)

	for _, name := range []string{"fast_inbound.go", "fast_inbound_test.go"} {
		dest := filepath.Join(root, "adapter", "inbound", name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, name)
	}

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android inbound overlay (zero-closure NewSocket/NewPacket, stack addr extraction)")
}
