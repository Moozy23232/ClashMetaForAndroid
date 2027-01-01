// Prepare an Android-only change without editing the Mihomo checkout.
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

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0.
const upstream = "f6576a7766934b0c9131d9a76611f80660ca0a0442a000445d99e711a71f47b9"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: prepare.go <core root> <base overlay.json> <output directory>")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	data, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(data, &overlay))
	if overlay.Replace == nil {
		log.Fatal("base overlay missing Replace")
	}
	local, err := os.Getwd()
	must(err)
	for _, file := range []string{"packet_posix.go", "android_receive_test.go"} {
		dest := filepath.Join(root, "common", "net", "packet", file)
		if _, exists := overlay.Replace[dest]; exists {
			log.Fatal("conflicting packet overlay: ", dest)
		}
		if file == "packet_posix.go" {
			b, err := os.ReadFile(dest)
			must(err)
			hash := fmt.Sprintf("%x", sha256.Sum256([]byte(strings.ReplaceAll(string(b), "\r\n", "\n"))))
			if hash != upstream {
				log.Fatal("review packet_posix.go before updating core: ", hash)
			}
		} else if _, err := os.Lstat(dest); !os.IsNotExist(err) {
			log.Fatal("unexpected source: ", dest)
		}
		f := filepath.Join(local, "packet", file)
		_, err = os.Stat(f)
		must(err)
		overlay.Replace[dest] = f
	}
	data, err = json.Marshal(overlay)
	must(err)
	must(os.MkdirAll(os.Args[3], 0755))
	must(os.WriteFile(filepath.Join(os.Args[3], "overlay.json"), data, 0644))
	fmt.Println("Prepared Android UDP read callbacks for", upstream)
}
