package shadowaead

import (
	"bytes"
	"errors"
	"io"
	"net"
	"testing"
)

type memStreamConn struct {
	net.Conn
	r bytes.Buffer
	w bytes.Buffer
}

func (m *memStreamConn) Read(p []byte) (int, error)  { return m.r.Read(p) }
func (m *memStreamConn) Write(p []byte) (int, error) { return m.w.Write(p) }

func TestShadowaeadReaderReturnsBufferToPoolAndRoundTrips(t *testing.T) {
	psk := bytes.Repeat([]byte{0x42}, 32)
	ciph, err := AESGCM(psk)
	if err != nil {
		t.Fatal(err)
	}

	// Round-trip via Conn (exercises stack salt in initWriter/initReader).
	raw := &memStreamConn{}
	wc := NewConn(raw, ciph)
	payload := bytes.Repeat([]byte("shadowaead-fast-stream-"), 16)
	if _, err := wc.Write(payload); err != nil {
		t.Fatal(err)
	}
	raw.r = raw.w
	rc := NewConn(raw, ciph)
	out := make([]byte, 128)
	var got bytes.Buffer
	for {
		n, rerr := rc.Read(out)
		if n > 0 {
			got.Write(out[:n])
		}
		if rerr != nil {
			if !errors.Is(rerr, io.EOF) {
				t.Fatalf("unexpected Read err: %v", rerr)
			}
			break
		}
	}
	if !bytes.Equal(got.Bytes(), payload) {
		t.Fatalf("round-trip mismatch: got %d bytes, want %d", got.Len(), len(payload))
	}

	// Reader.Read EOF pool return (must not leak bufSize=17KB buffers).
	aead, err := ciph.Decrypter(bytes.Repeat([]byte{0x11}, ciph.SaltSize()))
	if err != nil {
		t.Fatal(err)
	}
	small := make([]byte, 64)
	misses := 0
	for i := 0; i < 64; i++ {
		r := NewReader(bytes.NewReader(nil), aead)
		_, rerr := r.Read(small)
		if !errors.Is(rerr, io.EOF) {
			t.Fatalf("expected EOF, got %v", rerr)
		}
		if r.buf != nil {
			t.Fatal("Reader.Read left non-nil r.buf on EOF")
		}
		// WriteTo EOF must also return r.buf to pool and nil it out.
		rw := NewReader(bytes.NewReader(nil), aead)
		var dst bytes.Buffer
		if _, werr := rw.WriteTo(&dst); werr != nil {
			t.Fatalf("WriteTo EOF err = %v", werr)
		}
		if rw.buf != nil || rw.off != 0 {
			t.Fatalf("Reader.WriteTo leaked buf on EOF: buf=%v off=%d", rw.buf != nil, rw.off)
		}
		if allocs := testing.AllocsPerRun(1, func() {
			r2 := NewReader(bytes.NewReader(nil), aead)
			_, _ = r2.Read(small)
		}); allocs > 2 {
			misses++
		}
	}
	if misses >= 48 {
		t.Fatalf("too many pool misses on Reader.Read EOF: %d/64 (buffer leak?)", misses)
	}
}
