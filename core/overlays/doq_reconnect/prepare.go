// Build Android-only DoQ reconnect handling on top of the existing overlays.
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
func patch(s string) string {
	change := func(old, next string) {
		if strings.Count(s, old) != 1 {
			log.Fatal("unexpected DoQ source segment")
		}
		s = strings.Replace(s, old, next, 1)
	}
	replaceSection := func(start, end, body string) {
		i, j := strings.Index(s, start), strings.Index(s, end)
		if i < 0 || j <= i {
			log.Fatal("unexpected DoQ section")
		}
		change(s[i:j], body)
	}
	replaceSection("// getConnection opens", "// hasConnection returns", `// failed identifies the exact connection whose stream could not be opened.
// A different connection means another exchange already replaced it.
func (doq *dnsOverQUIC) getConnection(ctx context.Context, failed *quic.Conn) (*quic.Conn, error) {
	doq.connMu.RLock()
	conn := doq.conn
	doq.connMu.RUnlock()
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if conn != nil && conn != failed {
		return conn, nil
	}

	doq.connMu.Lock()
	defer doq.connMu.Unlock()
	// Both a cold miss and a failed open can wait behind another dial.
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if current := doq.conn; current != nil {
		if current != failed {
			return current, nil
		}
		_ = current.CloseWithError(QUICCodeNoError, "")
		doq.conn = nil
	}
	next, err := doq.openConnection(ctx)
	if err != nil {
		return nil, err
	}
	doq.conn = next
	return next, nil
}

`)
	replaceSection("// openStream opens", "// openConnection opens", `// Return the actual owner so a late exchange error cannot retire its successor.
func (doq *dnsOverQUIC) openStream(ctx context.Context, conn *quic.Conn) (*quic.Stream, *quic.Conn, error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stream, err := conn.OpenStreamSync(ctx)
	if err == nil {
		return stream, conn, nil
	}
	if ctx.Err() != nil {
		return nil, nil, ctx.Err()
	}
	next, err := doq.getConnection(ctx, conn)
	if err != nil {
		return nil, nil, err
	}
	stream, err = next.OpenStreamSync(ctx)
	if err != nil && ctx.Err() != nil {
		return nil, nil, ctx.Err()
	}
	return stream, next, err
}

`)
	change(`		// Close the active connection to make sure we'll try to re-connect.
		doq.closeConnWithError(err)

`, "")
	change(`	if err != nil {
		// If we're unable to exchange messages, make sure the connection is
		// closed and signal about an internal error.
		doq.closeConnWithError(err)
	}

`, "")
	change("\t\"net\"\n", "\t\"net\"\n\t\"os\"\n")
	change("doq.closeConnWithError(nil)", "doq.closeConnWithError(nil, nil)")
	change("doq.getConnection(ctx, true)", "doq.getConnection(ctx, nil)")
	change(`var stream *quic.Stream
	stream, err = doq.openStream(ctx, conn)`, `stream, owner, err := doq.openStream(ctx, conn)
	defer func() {
		if err == nil || owner == nil {
			return
		}
		// AfterFunc below uses a deadline to wake this stream, not the
		// whole connection. Keep other in-flight queries alive (RFC 9250).
		if stream != nil && ctx.Err() != nil && errors.Is(err, os.ErrDeadlineExceeded) {
			const requestCancelled quic.StreamErrorCode = 0x3
			stream.CancelRead(requestCancelled)
			stream.CancelWrite(requestCancelled)
			err = ctx.Err()
			return
		}
		doq.closeConnWithError(err, owner)
	}()`)
	change("closeConnWithError(err error) {", "closeConnWithError(err error, owner *quic.Conn) {")
	change(`if doq.conn == nil {
		// Do nothing, there's no active conn anyways.`, `if doq.conn == nil || (owner != nil && owner != doq.conn) {
		// ResetConnection is unconditional. An exchange owns only its stream's connection.`)
	return s
}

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
	root = filepath.Join(root, "dns")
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
	const name = "doq.go"
	const pin = "e41e2799fc479df8f7506e0f45fc20d64d9f54a957ee5117588c64f86f4735df"
	src, err := os.ReadFile(filepath.Join(root, name))
	must(err)
	s := strings.ReplaceAll(string(src), "\r\n", "\n")
	if fmt.Sprintf("%x", sha256.Sum256([]byte(s))) != pin {
		log.Fatal("review pinned DoQ source")
	}
	changed, err := format.Source([]byte(patch(s)))
	must(err)
	target := filepath.Join(out, name)
	add(name, target)
	must(os.WriteFile(target, changed, 0644))
	const test = "android_doq_test.go"
	if _, err := os.Lstat(filepath.Join(root, test)); !os.IsNotExist(err) {
		log.Fatal("unexpected upstream test file")
	}
	file, err := filepath.Abs(filepath.Join("dns", test))
	must(err)
	_, err = os.Stat(file)
	must(err)
	add(test, file)
	data, err = json.Marshal(o)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0644))
	fmt.Println("Prepared Android DoQ reconnect overlay")
}
