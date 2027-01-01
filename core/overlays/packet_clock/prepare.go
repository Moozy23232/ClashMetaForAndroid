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

// Apply terminal cleanup to the formatted output of patch. The exact anchors
// make either stage fail closed when a dependency change needs review.
func patchTerminal(name, s string) string {
	change := func(n int, old, next string) {
		if strings.Count(s, old) != n {
			log.Fatal("unexpected terminal source in ", name, ": ", old)
		}
		s = strings.ReplaceAll(s, old, next)
	}
	reader := func(conn, read, worker, closedResult string) {
		a := strings.Index(s, read)
		b := strings.Index(s, worker)
		if a < 0 || b <= a {
			log.Fatal("missing packet reader: ", read)
		}
		x := s[a:b]
		subst := func(old, next string) {
			if strings.Count(x, old) != 1 {
				log.Fatal("unexpected terminal reader: ", read, ": ", old)
			}
			x = strings.Replace(x, old, next, 1)
		}
		closed := "if " + conn + ".closed.Load() { return " + closedResult + " }"
		timeout := strings.Replace(closedResult, "net.ErrClosed", "os.ErrDeadlineExceeded", 1)
		subst("\nFOR:\n", "\n\t"+closed+"\nFOR:\n")
		subst("case <-"+conn+".pipeDeadline.Wait():\n\t\t\treturn "+timeout,
			"case <-"+conn+".pipeDeadline.Wait():\n\t\t\t"+closed+"\n\t\t\treturn "+timeout)
		subst("\t\tif "+conn+".disablePipe.Load() {", "\t\t"+closed+"\n\t\tif "+conn+".disablePipe.Load() {")
		s = s[:a] + x + s[b:]
		change(1, worker, worker+"\n\tif "+conn+".closed.Load() { return }")
	}
	switch name {
	case "packet.go":
		reader("c", "func (c *NetPacketConn) ReadFrom(p []byte)", "func (c *NetPacketConn) pipeReadFrom(size int) {", "0, nil, net.ErrClosed")
		change(3, "c.resultCh <- result", "c.publish(result)")
		change(1, "\tresultCh      chan any", "\tclosed atomic.Bool\n\tresultCh chan any")
		change(1, "func (c *NetPacketConn) beginDirectRead() bool {\n\tif c.hasDeadline.Load() {",
			"func (c *NetPacketConn) beginDirectRead() bool {\n\tif c.closed.Load() || c.hasDeadline.Load() {")
		change(1, "\tdefer c.pipeDeadline.mu.Unlock()\n\tif c.hasDeadline.Load() {",
			"\tdefer c.pipeDeadline.mu.Unlock()\n\tif c.closed.Load() || c.hasDeadline.Load() {")
		change(1, "func (c *NetPacketConn) SetReadDeadline(t time.Time) error {\n\tc.pipeDeadline.mu.Lock()",
			"func (c *NetPacketConn) SetReadDeadline(t time.Time) error {\n\tc.pipeDeadline.mu.Lock()\n\tif c.closed.Load() && c.directReaders == 0 && !c.disablePipe.Load() { c.pipeDeadline.mu.Unlock(); return nil }")
		change(1, "func (c *NetPacketConn) ReaderReplaceable() bool {",
			"func (c *NetPacketConn) ReaderReplaceable() bool {\n\tif c.closed.Load() { return false }")
		change(1, "return c.disablePipe.Load() || !c.hasDeadline.Load()",
			"return !c.closed.Load() && (c.disablePipe.Load() || !c.hasDeadline.Load())")
		s += `
// Only a result received from the channel (or never published) may be
// discarded. A result already claimed by a reader belongs to that reader.
func (c *NetPacketConn) discard(r any) {
	switch r:=r.(type) {
	case *enhanceReadResult: if r.put!=nil {r.put()}
	case *singReadResult: if r.buffer!=nil {r.buffer.Release()}
	case *singWaitReadResult: if r.buffer!=nil {r.buffer.Release()}
	}
}

func(c *NetPacketConn) drainClosed(){
	select{case r:=<-c.resultCh:c.discard(r);default:}
}

// The sole slot owner publishes into an empty channel. Close only consumes.
// If Close wins the race after the first check, drain the result after send.
func(c *NetPacketConn) publish(r any){
	if c.closed.Load(){c.discard(r);return}
	c.resultCh<-r
	if c.closed.Load(){c.drainClosed()}
}

// Mark terminal and cancel the emulated timer without waiting for socket I/O.
// The original Close result (including subsequent calls) is passed through.
func(c *NetPacketConn) Close() error {
	d:=&c.pipeDeadline
	d.mu.Lock()
	if !c.closed.Swap(true){
		if d.timer!=nil && !d.timer.Stop(){<-d.cancel}
		d.timer=nil
		if !isClosedChan(d.cancel){close(d.cancel)}
	}
	d.mu.Unlock()
	c.drainClosed()
	return c.PacketConn.Close()
}
`
	case "packet_enhance.go":
		reader("c.netPacketConn", "func (c *enhancePacketConn) WaitReadFrom()", "func (c *enhancePacketConn) pipeWaitReadFrom() {", "nil, nil, nil, net.ErrClosed")
		change(2, "c.netPacketConn.resultCh <- result", "c.netPacketConn.publish(result)")
	case "packet_sing.go":
		reader("c.netPacketConn", "func (c *singPacketConn) ReadPacket(buffer *buf.Buffer)", "func (c *singPacketConn) pipeReadPacket(pLen int) {", "M.Socksaddr{}, net.ErrClosed")
		reader("c.netPacketConn", "func (c *singPacketReadWaiter) WaitReadPacket()", "func (c *singPacketReadWaiter) pipeWaitReadPacket() {", "nil, M.Socksaddr{}, net.ErrClosed")
		change(4, "c.netPacketConn.resultCh <- result", "c.netPacketConn.publish(result)")
		change(1, "import (\n", "import (\n\t\"net\"\n")
	case "pipe.go":
		// No change to ordinary stream deadlines.
	default:
		log.Fatal("unknown deadline terminal source: ", name)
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
		changed, err = format.Source([]byte(patchTerminal(name, string(changed))))
		must(err)
		target := filepath.Join(out, name)
		add(name, target)
		must(os.WriteFile(target, changed, 0644))
	}
	for _, test := range []string{"android_packet_clock_test.go", "android_packet_terminal_test.go"} {
		if _, err := os.Lstat(filepath.Join(root, test)); !os.IsNotExist(err) {
			log.Fatal("unexpected upstream test file")
		}
		file, err := filepath.Abs(filepath.Join("deadline", test))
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
