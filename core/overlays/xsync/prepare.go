// Generate a derived common/xsync/map.go next to earlier overlays, never inside Mihomo.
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
const mapSHA = "ebe227af72f41bd2aa5eefb8e72b4bd01dd61cbdff9603e32fad8d256f249ec3"

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go XSYNC_DIR INPUT_OVERLAY OUTPUT_DIR")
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

	file := filepath.Join(src, "map.go")
	data, err := os.ReadFile(file)
	must(err)
	code := strings.ReplaceAll(string(data), "\r\n", "\n")
	if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != mapSHA {
		log.Fatalf("common/xsync/map.go changed (%s). Review xsync overlay before updating the pin.", hash)
	}

	replaceOne := func(from, to, label string) {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s (found %d)", label, strings.Count(code, from))
		}
		code = strings.Replace(code, from, to, 1)
	}

	// 1. Load: avoid allocating a 4KB+ hash table on an empty zero-value Map.
	replaceOne(
		"func (m *Map[K, V]) Load(key K) (value V, ok bool) {\n\tm.initOnce.Do(m.init)\n\ttable := m.table.Load()\n",
		"func (m *Map[K, V]) Load(key K) (value V, ok bool) {\n\ttable := m.table.Load()\n\tif table == nil {\n\t\treturn\n\t}\n",
		"Load",
	)

	// 2. LoadAndDelete: short-circuit uninitialized maps without calling init.
	replaceOne(
		"func (m *Map[K, V]) LoadAndDelete(key K) (value V, loaded bool) {\n\treturn m.doCompute(",
		"func (m *Map[K, V]) LoadAndDelete(key K) (value V, loaded bool) {\n\tif m.table.Load() == nil {\n\t\treturn\n\t}\n\treturn m.doCompute(",
		"LoadAndDelete",
	)

	// 3. Range: skip init on empty maps and back bentries with a 16-slot stack array.
	replaceOne(
		"func (m *Map[K, V]) Range(f func(key K, value V) bool) {\n\tm.initOnce.Do(m.init)\n\t// Pre-allocate array big enough to fit entries for most hash tables.\n\tbentries := make([]*entry[K, V], 0, 16*entriesPerMapBucket)\n\ttable := m.table.Load()\n",
		"func (m *Map[K, V]) Range(f func(key K, value V) bool) {\n\ttable := m.table.Load()\n\tif table == nil {\n\t\treturn\n\t}\n\tvar bbuf [16]*entry[K, V]\n\tbentries := bbuf[:0]\n",
		"Range",
	)

	// 4. RangeRelaxed: skip init on empty maps.
	replaceOne(
		"func (m *Map[K, V]) RangeRelaxed(f func(key K, value V) bool) {\n\tm.initOnce.Do(m.init)\n\ttable := m.table.Load()\n",
		"func (m *Map[K, V]) RangeRelaxed(f func(key K, value V) bool) {\n\ttable := m.table.Load()\n\tif table == nil {\n\t\treturn\n\t}\n",
		"RangeRelaxed",
	)

	// 5. DeleteMatching: short-circuit uninitialized maps.
	replaceOne(
		"func (m *Map[K, V]) DeleteMatching(f func(key K, value V) (delete, stop bool)) int {\n\tm.initOnce.Do(m.init)\n",
		"func (m *Map[K, V]) DeleteMatching(f func(key K, value V) (delete, stop bool)) int {\n\tif m.table.Load() == nil {\n\t\treturn 0\n\t}\n\tm.initOnce.Do(m.init)\n",
		"DeleteMatching",
	)

	// 6. Clear: short-circuit uninitialized maps.
	replaceOne(
		"func (m *Map[K, V]) Clear() {\n\tm.initOnce.Do(m.init)\n",
		"func (m *Map[K, V]) Clear() {\n\tif m.table.Load() == nil {\n\t\treturn\n\t}\n\tm.initOnce.Do(m.init)\n",
		"Clear",
	)

	// 7. Size: avoid init and return 0 on uninitialized maps.
	replaceOne(
		"func (m *Map[K, V]) Size() int {\n\tm.initOnce.Do(m.init)\n\treturn int(m.table.Load().sumSize())\n}",
		"func (m *Map[K, V]) Size() int {\n\ttable := m.table.Load()\n\tif table == nil {\n\t\treturn 0\n\t}\n\treturn int(table.sumSize())\n}",
		"Size",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	if len(overlay.Replace) == 0 || overlay.Replace[file] != "" {
		log.Fatal("invalid input overlay")
	}

	must(os.MkdirAll(out, 0o755))
	target := filepath.Join(out, "map.go")
	must(os.WriteFile(target, []byte(code), 0o644))
	overlay.Replace[file] = target

	for _, name := range []string{"fast_map_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "xsync", name)
	}

	data, err = json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android lazy zero-value xsync.Map overlay for map.go sha256", mapSHA)
}
