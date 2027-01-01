// Generate a derived common/queue/queue.go next to earlier overlays, never inside Mihomo.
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
const queueSHA = "dce56d5c8e57c4a5df35c2960ced52ee19b4441864e9908692c3321be84e71de"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go QUEUE_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "queue.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != queueSHA {
		log.Fatalf("common/queue/queue.go changed (%s). Review queue overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		code = strings.Replace(code, from, to, 1)
	}

	replaceOne(
		"func (q *Queue[T]) Pop() (head T) {\n\tif len(q.items) == 0 {\n\t\treturn\n\t}\n\n\tq.lock.Lock()\n\thead = q.items[0]\n\tq.items = q.items[1:]\n\tq.lock.Unlock()\n\treturn head\n}",
		"func (q *Queue[T]) Pop() (head T) {\n\tq.lock.Lock()\n\tif len(q.items) == 0 {\n\t\tq.lock.Unlock()\n\t\treturn\n\t}\n\thead = q.items[0]\n\tq.items = q.items[1:]\n\tq.lock.Unlock()\n\treturn head\n}",
		"Queue.Pop lock",
	)
	replaceOne(
		"func (q *Queue[T]) Last() (last T) {\n\tif len(q.items) == 0 {\n\t\treturn\n\t}\n\n\tq.lock.RLock()\n\tlast = q.items[len(q.items)-1]\n\tq.lock.RUnlock()\n\treturn last\n}",
		"func (q *Queue[T]) Last() (last T) {\n\tq.lock.RLock()\n\tif len(q.items) == 0 {\n\t\tq.lock.RUnlock()\n\t\treturn\n\t}\n\tlast = q.items[len(q.items)-1]\n\tq.lock.RUnlock()\n\treturn last\n}",
		"Queue.Last lock",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "queue.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_queue.go", "fast_queue_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "queue", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android race-free queue overlay for queue.go sha256", queueSHA)
}
