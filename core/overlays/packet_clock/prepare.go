// Apply Android packet deadlines, TCP dial timers and domain matching to the pinned core.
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
	"domain_suffix.go":  "8accbdb97833b0e7654026bc6d1f2f87efa0ddd2cdff92622a45b16f261abe54",
	"tunnel.go":         "9248f1e12b2db0abd17babcaf82a0b8333d76f44021ecabc62a41bd3c0b87771",
	"quic_sniffer.go":   "1b7cb7990ae0667885d2977d002c72422c5f36f61b5dca9616b71ece97e586a5",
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
	// The empty channel slot is permission for exactly one underlying
	// read. Keep it until the worker publishes a result. Returning it
	// and receiving again outside the select can throw away another
	// reader's packet, its error, and its buffer release callback.
	ownRead := func(conn string, readers ...[2]string) {
		subst := func(s string) string { return strings.ReplaceAll(s, "@", conn) }
		n := len(readers)
		change(n, subst(`} else {
				@.resultCh <- nil
				break FOR
			}`), "}")
		change(n, subst(`os.ErrDeadlineExceeded
		}
	}

	if @.disablePipe.Load() {`), subst(`os.ErrDeadlineExceeded
        }

        if @.disablePipe.Load() {
            @.resultCh <- nil`))
		change(n, subst(`@.deadline.Load().IsZero() {
		@.inRead.Store(true)
		defer @.inRead.Store(false)`), subst(`@.beginDirectRead() {
            @.resultCh <- nil
            defer @.endDirectRead()`))
		for _, r := range readers {
			// Continue the same deadline-aware loop instead of recursing.
			change(1, "<-"+conn+".resultCh\n\tgo c."+r[0]+"\n\n\treturn c."+r[1],
				"go c."+r[0]+"\n    }")
		}
	}
	switch name {
	case "domain_suffix.go":
		// Match the entire hostname or a literal dot immediately before
		// the suffix. Do not allocate "." + suffix for every long miss.
		change(1, `return strings.HasSuffix(domain, "."+ds.suffix) || domain == ds.suffix, ds.adapter`, `prefix, ok := strings.CutSuffix(domain, ds.suffix)
    return ok && (len(prefix) == 0 || prefix[len(prefix)-1] == '.'), ds.adapter`)
	case "tunnel.go":
		// Insert after retry returned a usable connection and any required first write.
		// The deferred cancellation still covers errors and all other transports.
		change(1, "logMetadata(metadata, rule, remoteConn)", `// CMFA's built-in DIRECT owns no deferred handshake. A successful TCP
	// dial to an IP is independent of its setup context. A hostname may
	// still have an AAAA lookup in progress even if DstIP was populated.
	if features.CMFA && metadata.Type == C.TUN && proxy.Type() == C.Direct && proxy.Name() == "DIRECT" &&
		dialMetadata.Host == "" && dialMetadata.DstIP.IsValid() {
		cancel()
	}
	logMetadata(metadata, rule, remoteConn)`)
	case "quic_sniffer.go":
		// Send often completes before DoSniff starts. If it is still pending,
		// the one-shot timer has one reader and is never reset or reused.
		change(1, "case <-q.done:\n\t\tq.lock.RLock()", `case <-q.done:
        default:
            timer := time.NewTimer(quicWaitConn)
            select {
            case <-q.done:
                timer.Stop()
            case <-timer.C:
                q.close()
                return q.PacketSender.DoSniff(metadata)
            }
        }
        q.lock.RLock()`)
		change(1, "\n\tcase <-time.After(quicWaitConn):\n\t\tq.close()\n\t}\n", "")
	case "packet.go":
		ownRead("c", [2]string{"pipeReadFrom(len(p))", "ReadFrom(p)"})
		change(1, "inRead       atomic.Bool", "directReaders int // guarded by pipeDeadline.mu")
		change(1, "deadline     atomic.TypedValue[time.Time]", "hasDeadline atomic.Bool")
		change(1, "c.deadline.Load().IsZero()", "!c.hasDeadline.Load()")
		// A setter must observe *all* blocked direct reads. Register and
		// select the delegate under the timer lock, never across socket I/O.
		change(1, `func (c *NetPacketConn) SetReadDeadline(t time.Time) error {
	if c.disablePipe.Load() {
		return c.PacketConn.SetReadDeadline(t)
	} else if c.inRead.Load() {
		c.disablePipe.Store(true)
		return c.PacketConn.SetReadDeadline(t)
	}
	c.deadline.Store(t)
	c.pipeDeadline.Set(t)`, `func (c *NetPacketConn) beginDirectRead() bool {
    if c.hasDeadline.Load() {return false}
    c.pipeDeadline.mu.Lock()
    defer c.pipeDeadline.mu.Unlock()
    if c.hasDeadline.Load() {return false}
    c.directReaders++
    return true
}

func (c *NetPacketConn) endDirectRead() {
    c.pipeDeadline.mu.Lock()
    c.directReaders--
    c.pipeDeadline.mu.Unlock()
}

func (c *NetPacketConn) SetReadDeadline(t time.Time) error {
    c.pipeDeadline.mu.Lock()
    if c.directReaders!=0 || c.disablePipe.Load() {
        c.disablePipe.Store(true)
        c.pipeDeadline.mu.Unlock()
        return c.PacketConn.SetReadDeadline(t)
    }
    c.hasDeadline.Store(!t.IsZero())
    c.pipeDeadline.setLocked(t, true)
    c.pipeDeadline.mu.Unlock()`)
	case "packet_enhance.go":
		ownRead("c.netPacketConn", [2]string{"pipeWaitReadFrom()", "WaitReadFrom()"})
	case "packet_sing.go":
		ownRead("c.netPacketConn", [2]string{"pipeReadPacket(buffer.FreeLen())", "ReadPacket(buffer)"}, [2]string{"pipeWaitReadPacket()", "WaitReadPacket()"})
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
	source := func(name string) string {
		switch name {
		case "domain_suffix.go", "android_domain_suffix_test.go":
			return filepath.Join(root, "rules", "common", name)
		case "tunnel.go", "android_direct_timer_test.go":
			return filepath.Join(root, "tunnel", name)
		case "quic_sniffer.go", "android_quic_clock_test.go":
			return filepath.Join(root, "component", "sniffer", name)
		default:
			return filepath.Join(root, "common", "net", "deadline", name)
		}
	}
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
		dest := source(name)
		if _, ok := o.Replace[dest]; ok {
			log.Fatal("conflicting overlay for ", name)
		}
		o.Replace[dest] = to
	}
	readPinned := func(path, want string) string {
		if _, exists := o.Replace[path]; exists {
			log.Fatal("conflicting overlay for ", path)
		}
		src, err := os.ReadFile(path)
		must(err)
		s := strings.ReplaceAll(string(src), "\r\n", "\n")
		if fmt.Sprintf("%x", sha256.Sum256([]byte(s))) != want {
			log.Fatal("review pinned deadline source: ", path)
		}
		return s
	}
	// The reserved DIRECT key must still construct outbound.NewDirect, and
	// its successful DialContext must still return an independent socket.
	readPinned(filepath.Join(root, "config", "config.go"), "2695ca786a26d939082d28b1aa96b287f90fc3172fb0060561ab7811452c722b")
	readPinned(filepath.Join(root, "adapter", "outbound", "direct.go"), "f91eaec0e507227a88bdab1de05dd4f2ef0b9f92d5c0f3949897c65dee912ea3")
	readPinned(filepath.Join(root, "constant", "metadata.go"), "5b32c2065bb9fe803bd90183c967f3e3796a6f582e543053233e8490a8c88734")
	readPinned(filepath.Join(root, "component", "resolver", "resolver.go"), "b3c418fa65fce62a71a73bad7544831d0ca6b7b470a7b809825124a84f8bc9f3")
	for name, want := range sources {
		s := readPinned(source(name), want)
		changed, err := format.Source([]byte(patch(name, s)))
		must(err)
		target := filepath.Join(out, name)
		add(name, target)
		must(os.WriteFile(target, changed, 0644))
	}
	for test, folder := range map[string]string{
		"android_domain_suffix_test.go": "rules",
		"android_packet_clock_test.go":  "deadline",
		"android_quic_clock_test.go":    "sniffer",
		"android_direct_timer_test.go":  "tunnel",
	} {
		if _, err := os.Lstat(source(test)); !os.IsNotExist(err) {
			log.Fatal("unexpected upstream test file")
		}
		file, err := filepath.Abs(filepath.Join(folder, test))
		must(err)
		_, err = os.Stat(file)
		must(err)
		add(test, file)
	}
	data, err = json.Marshal(o)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android packet deadline overlay")
}
