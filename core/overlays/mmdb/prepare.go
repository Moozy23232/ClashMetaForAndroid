// Generate a derived component/mmdb/reader.go next to earlier overlays, never inside Mihomo.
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
const readerSHA = "d76c0e64accbfb6c3923f57f00d797ba1d0e8fccaba85f434d95af77ca534676"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go MMDB_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	readerPath := filepath.Join(src, "reader.go")
	data, err := os.ReadFile(readerPath)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != readerSHA {
		log.Fatalf("component/mmdb/reader.go changed (%s). Review fast_mmdb.go before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		code = strings.Replace(code, from, to, 1)
	}

	replaceOne("\t\"strings\"\n", "\t\"strconv\"\n", "reader.go strings import")
	replaceOne(
		"\t\tif country.Country.IsoCode == \"\" {\n\t\t\treturn []string{}\n\t\t}\n\t\treturn []string{strings.ToLower(country.Country.IsoCode)}",
		"\t\treturn internLowerCountrySlice(country.Country.IsoCode)",
		"reader.go typeMaxmind",
	)
	replaceOne(
		"\t\tif code == \"\" {\n\t\t\treturn []string{}\n\t\t}\n\t\treturn []string{code}",
		"\t\treturn internExactCountrySlice(code)",
		"reader.go typeSing",
	)
	replaceOne(
		"\t\tcase string:\n\t\t\treturn []string{record}",
		"\t\tcase string:\n\t\t\treturn internExactCountrySlice(record)",
		"reader.go typeMetaV0 string",
	)
	replaceOne(
		"\t\treturn []string{}\n",
		"\t\treturn emptyGeoCodes[:0:0]\n",
		"reader.go typeMetaV0 empty",
	)
	replaceOne(
		"fmt.Sprint(result.AutonomousSystemNumber)",
		"strconv.FormatUint(uint64(result.AutonomousSystemNumber), 10)",
		"reader.go LookupASN",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[readerPath] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	dest := filepath.Join(out, "reader.go")
	must(os.WriteFile(dest, []byte(code), 0o644))
	overlay.Replace[readerPath] = dest

	for _, name := range []string{"fast_mmdb.go", "fast_mmdb_test.go"} {
		target := filepath.Join(src, name)
		if _, err := os.Stat(target); !os.IsNotExist(err) || overlay.Replace[target] != "" {
			log.Fatalf("unexpected file %s", target)
		}
		overlay.Replace[target] = filepath.Join(here, "mmdb", name)
	}

	outData, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), outData, 0o644))
	fmt.Println("Prepared Android zero-alloc MMDB country-slice interning overlay for reader.go sha256", readerSHA)
}
