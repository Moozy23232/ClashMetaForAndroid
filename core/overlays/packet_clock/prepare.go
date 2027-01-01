// Build Android-only packet deadline changes on top of the existing overlays.
package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"go/format"
	"log"
	"os"
	"path/filepath"
	"strings"
)

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0.
var sources = map[string]string{
	"packet.go":         "fbc7e92659741162810364c19b05f9941e8b1bdc2ec478768f28082cdcdea677",
	"packet_enhance.go": "d761d9a93cfc144a1ad75ce5d47e621720f2f292c10f44e06c3801f50727cdbf",
	"packet_sing.go":    "4d22b133f8e401021d1e745b19e9dbdf6efc7c5d12b099e5b1b6a8ef4b0ee211",
	"pipe.go":           "996b94da3ef7ac69991340b384491a9f48266fbc8f6bd7271d4751901ce4c97a",
}

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func patch(name, s string) string {
	change := func(n int, old, next string) {
		if strings.Count(s, old) != n {
			log.Fatal("unexpected source in ", name, ": ", old)
		}
		s = strings.ReplaceAll(s, old, next)
	}
	switch name {
	case "packet.go":
		// Readers use only the presence of a deadline. Publish it inside the same
		// critical section as the timer, including when two writers overlap.
		change(1, "deadline     atomic.TypedValue[time.Time]", "hasDeadline atomic.Bool")
		change(2, "c.deadline.Load().IsZero()", "!c.hasDeadline.Load()")
		change(1, "c.deadline.Store(t)\n\tc.pipeDeadline.Set(t)", `c.pipeDeadline.mu.Lock()
    defer c.pipeDeadline.mu.Unlock()
    c.hasDeadline.Store(!t.IsZero())
    c.pipeDeadline.setLocked(t, true)`)
	case "packet_sing.go", "packet_enhance.go":
		n := 1
		if name == "packet_sing.go" {
			n = 2
			// The upstream pipe read loses its result buffer, then dereferences
			// nil on delivery. Pass ownership through the result channel. A UDP
			// datagram is consumed once even if a later reader supplies less space.
			change(1, "result := &singReadResult{}", "result := &singReadResult{buffer: buffer}")
			change(1, `n, _ := buffer.Write(result.buffer.Bytes())
					result.buffer.Advance(n)
					if result.buffer.IsEmpty() {
						result.buffer.Release()
					}`, `_, _ = buffer.Write(result.buffer.Bytes())
                    result.buffer.Release()`)
		}
		change(n, "c.netPacketConn.deadline.Load().IsZero()", "!c.netPacketConn.hasDeadline.Load()")
	case "pipe.go":
		// The wrapper for streams keeps using the upstream allocation path.
		change(1, `if d.timer != nil && !d.timer.Stop() {
		<-d.cancel // Wait for the timer callback to finish and close cancel
	}`, `d.setLocked(t, false)
}

// Caller holds d.mu. A packet read may refresh its timer on every packet.
// Only a successful Stop guarantees that the callback has not started.
func (d *PipeDeadline) setLocked(t time.Time, packet bool) {
    if d.timer != nil {
        if !d.timer.Stop() {
            <-d.cancel // Finish the callback before assigning a new cancel channel.
        } else if packet && !t.IsZero() {
            if dur:=time.Until(t);dur>0{
                d.timer.Reset(dur)
                return
            }
        }
    }`)
	default:
		log.Fatal("unknown deadline source: ", name)
	}
	return s
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: prepare.go <core root> <base overlay.json> <output directory>")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	root = filepath.Join(root, "common", "net", "deadline")
	out, err := filepath.Abs(os.Args[3])
	must(err)
	must(os.MkdirAll(out, 0755))
	data, err := os.ReadFile(os.Args[2])
	must(err)
	var o struct{ Replace map[string]string }
	must(json.Unmarshal(data, &o))
	if o.Replace == nil {
		log.Fatal("missing base overlay")
	}
	add := func(name, to string) {
		dest := filepath.Join(root, name)
		if _, ok := o.Replace[dest]; ok {
			log.Fatal("conflicting overlay for ", name)
		}
		o.Replace[dest] = to
	}
	for name, want := range sources {
		src, err := os.ReadFile(filepath.Join(root, name))
		must(err)
		s := strings.ReplaceAll(string(src), "\r\n", "\n")
		if fmt.Sprintf("%x", sha256.Sum256([]byte(s))) != want {
			log.Fatal("review pinned deadline source: ", name)
		}
		changed, err := format.Source([]byte(patch(name, s)))
		must(err)
		target := filepath.Join(out, name)
		add(name, target)
		must(os.WriteFile(target, changed, 0644))
	}
	const test = "android_packet_clock_test.go"
	if _, err := os.Lstat(filepath.Join(root, test)); !os.IsNotExist(err) {
		log.Fatal("unexpected upstream test file")
	}
	file, err := filepath.Abs(filepath.Join("deadline", test))
	must(err)
	_, err = os.Stat(file)
	must(err)
	add(test, file)
	data, err = json.Marshal(o)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android packet deadline overlay")
}
