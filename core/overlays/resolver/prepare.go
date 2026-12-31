// Generate a derived component/resolver/resolver.go next to earlier overlays, never inside Mihomo.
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
const resolverSHA = "b3c418fa65fce62a71a73bad7544831d0ca6b7b470a7b809825124a84f8bc9f3"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go RESOLVER_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "resolver.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != resolverSHA {
		log.Fatalf("component/resolver/resolver.go changed (%s). Review resolver overlay before updating the pin.", hash)
	}

	oldFn := "func SortationAddr(ips []netip.Addr) (ipv4s, ipv6s []netip.Addr) {\n\tfor _, v := range ips {\n\t\tif v.Unmap().Is4() {\n\t\t\tipv4s = append(ipv4s, v)\n\t\t} else {\n\t\t\tipv6s = append(ipv6s, v)\n\t\t}\n\t}\n\treturn\n}"
	newFn := "func SortationAddr(ips []netip.Addr) (ipv4s, ipv6s []netip.Addr) {\n\tn := len(ips)\n\tif n == 0 {\n\t\treturn nil, nil\n\t}\n\tv4 := 0\n\tfor _, v := range ips {\n\t\tif v.Unmap().Is4() {\n\t\t\tv4++\n\t\t}\n\t}\n\tif v4 == n {\n\t\treturn ips[:n:n], nil\n\t}\n\tif v4 == 0 {\n\t\treturn nil, ips[:n:n]\n\t}\n\tbuf := make([]netip.Addr, n)\n\ti4, i6 := 0, v4\n\tfor _, v := range ips {\n\t\tif v.Unmap().Is4() {\n\t\t\tbuf[i4] = v\n\t\t\ti4++\n\t\t} else {\n\t\t\tbuf[i6] = v\n\t\t\ti6++\n\t\t}\n\t}\n\treturn buf[:v4:v4], buf[v4:n:n]\n}"
	if strings.Count(code, oldFn) != 1 {
		log.Fatalf("expected one occurrence of SortationAddr (found %d)", strings.Count(code, oldFn))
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
	target := filepath.Join(out, "resolver.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_resolver_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "resolver", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc SortationAddr overlay for resolver.go sha256", resolverSHA)
}
