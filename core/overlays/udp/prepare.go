// Generate a derived tunnel/connection.go next to earlier overlays, never inside Mihomo.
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
const connectionSHA = "1e48fbdff3551c8d0dcbe5265088c3b56db0b66eb9c7512af5aaa31e8e65af1b"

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

	connFile := filepath.Join(src, "connection.go")
	data, err := os.ReadFile(connFile)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != connectionSHA {
		log.Fatalf("tunnel/connection.go changed (%s). Review fast_udp.go before updating the pin.", hash)
	}

	replace := func(from, to string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %q", from)
		}
		code = strings.Replace(code, from, to, 1)
	}
	replaceRange := func(start, end, replacement string) {
		a, b := strings.Index(code, start), strings.Index(code, end)
		if a < 0 || b <= a || strings.Count(code, start) != 1 || strings.Count(code, end) != 1 {
			log.Fatalf("unexpected connection.go anchors %q .. %q", start, end)
		}
		code = code[:a] + replacement + code[b:]
	}

	replace("\t\"sync\"\n\t\"time\"\n", "\t\"sync\"\n\t\"sync/atomic\"\n\t\"time\"\n")
	replace("\toriginToTarget map[string]netip.Addr\n", "\toriginToTarget map[originKey]netip.Addr\n")
	replace("\tmappingMutex   sync.RWMutex\n", "\tmappingMutex   sync.RWMutex\n\thasNATRewrite  atomic.Bool\n\tlastDeadline   atomic.Int64\n")
	replace("\t\toriginToTarget: make(map[string]netip.Addr),\n", "\t\toriginToTarget: make(map[originKey]netip.Addr),\n")
	replaceRange("func (s *packetSender) AddMapping(", "func (s *packetSender) processPacket(", "")
	replace("\ts.mappingMutex.RLock()\n\ttargetAddr := s.originToTarget[metadata.String()]\n\ts.mappingMutex.RUnlock()\n",
		"\ts.mappingMutex.RLock()\n\ttargetAddr := s.originToTarget[makeOriginKey(metadata)]\n\ts.mappingMutex.RUnlock()\n")
	replace("\t_ = handleUDPToRemote(packet, pc, addr)\n", "\t_ = handleUDPToRemoteWithSender(s, packet, pc, addr)\n")
	replace("\t\t_ = pc.SetReadDeadline(time.Now().Add(udpTimeout))\n",
		"\t\tif dr, ok := sender.(udpDeadlineRefresher); ok {\n\t\t\tdr.RefreshReadDeadline(pc)\n\t\t} else {\n\t\t\t_ = pc.SetReadDeadline(time.Now().Add(udpTimeout))\n\t\t}\n")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[connFile] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "connection.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[connFile] = target

	for _, name := range []string{"fast_udp.go", "fast_udp_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "tunnel", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc UDP NAT & coalesced deadline overlay for connection.go sha256", connectionSHA)
}
