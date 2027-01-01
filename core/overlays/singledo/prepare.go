// Generate a derived common/singledo/singledo.go next to earlier overlays, never inside Mihomo.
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
const singledoSHA = "12c404561750803e4cedd0766444c720a48078c59c611232f8b01d34c1c3d88a"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go SINGLEDO_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "singledo.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != singledoSHA {
		log.Fatalf("common/singledo/singledo.go changed (%s). Review singledo overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		code = strings.Replace(code, from, to, 1)
	}

	replaceOne("\t\"sync\"\n\t\"time\"\n", "\t\"sync\"\n\t\"sync/atomic\"\n\t\"time\"\n", "imports")
	replaceOne("\tresult *Result[T]\n", "\tresult atomic.Pointer[Result[T]]\n", "Single.result field")
	replaceOne(
		"func (s *Single[T]) Do(fn func() (T, error)) (v T, err error, shared bool) {\n\ts.mux.Lock()\n\tresult := s.result\n\tif result != nil && time.Since(result.Time) < s.wait {\n\t\ts.mux.Unlock()\n\t\treturn result.Val, result.Err, true\n\t}\n\ts.result = nil // The result has expired, clear it\n",
		"func (s *Single[T]) Do(fn func() (T, error)) (v T, err error, shared bool) {\n\tif result := s.result.Load(); result != nil && time.Since(result.Time) < s.wait {\n\t\treturn result.Val, result.Err, true\n\t}\n\ts.mux.Lock()\n\tif result := s.result.Load(); result != nil && time.Since(result.Time) < s.wait {\n\t\ts.mux.Unlock()\n\t\treturn result.Val, result.Err, true\n\t}\n\ts.result.Store(nil) // The result has expired, clear it\n",
		"Do fast path",
	)
	replaceOne("\t\ts.result = &Result[T]{callM.val, callM.err, time.Now()}\n", "\t\ts.result.Store(&Result[T]{callM.val, callM.err, time.Now()})\n", "Do store result")
	replaceOne("\ts.result = nil\n", "\ts.result.Store(nil)\n", "Reset store nil")

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "singledo.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	dest := filepath.Join(src, "fast_singledo_test.go")
	if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
		log.Fatalf("unexpected file %s", dest)
	}
	overlay.Replace[dest] = filepath.Join(here, "singledo", "fast_singledo_test.go")

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android lock-free singledo overlay for singledo.go sha256", singledoSHA)
}
