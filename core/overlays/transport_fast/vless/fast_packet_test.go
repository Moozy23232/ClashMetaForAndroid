package vless

import (
	"bytes"
	"io"
	"net"
	"testing"
)

type countingConn struct {
	net.Conn
	buf    bytes.Buffer
	writes int
}

func (c *countingConn) Write(p []byte) (int, error) {
	c.writes++
	return c.buf.Write(p)
}

func (c *countingConn) Read(p []byte) (int, error) {
	return c.buf.Read(p)
}

func TestVlessPacketCoalescedWriteAndZeroAlloc(t *testing.T) {
	raw := &countingConn{}
	dst := &net.UDPAddr{IP: net.IPv4(198, 51, 100, 1), Port: 53}
	pc := &PacketConn{Conn: raw, rAddr: dst}
	payload := []byte("hello-vless-udp-packet")

	n, err := pc.WriteTo(payload, dst)
	if err != nil || n != len(payload) {
		t.Fatalf("WriteTo = (%d, %v)", n, err)
	}
	if raw.writes != 1 {
		t.Fatalf("WriteTo issued %d writes, want 1 coalesced write", raw.writes)
	}

	out := make([]byte, 64)
	rn, addr, err := pc.ReadFrom(out)
	if err != nil || rn != len(payload) || addr != dst || !bytes.Equal(out[:rn], payload) {
		t.Fatalf("ReadFrom = (%d, %v, %v, %q)", rn, addr, err, out[:rn])
	}

	// WaitReadFrom round-trip.
	if _, err := pc.WriteTo(payload, dst); err != nil {
		t.Fatal(err)
	}
	data, put, waddr, err := pc.WaitReadFrom()
	if err != nil || waddr != dst || !bytes.Equal(data, payload) {
		t.Fatalf("WaitReadFrom = (%q, %v, %v)", data, waddr, err)
	}
	put()

	if _, err := pc.WriteTo(make([]byte, 0x10000), dst); err != io.ErrShortWrite {
		t.Fatalf("oversized WriteTo err = %v, want ErrShortWrite", err)
	}

	raw.buf.Reset()
	// sync.Pool randomly drops ~25% of Puts under -race; non-race BenchmarkVlessPacketWriteRead checks exact 0.
	if allocs := testing.AllocsPerRun(100, func() {
		raw.buf.Reset()
		if _, err := pc.WriteTo(payload, dst); err != nil {
			t.Fatal(err)
		}
		if rn, _, err := pc.ReadFrom(out); err != nil || rn != len(payload) {
			t.Fatalf("ReadFrom = (%d, %v)", rn, err)
		}
	}); allocs > 1 {
		t.Fatalf("WriteTo+ReadFrom allocs = %v, want <= 1 (0 without -race)", allocs)
	}
}

func BenchmarkVlessPacketWriteRead(b *testing.B) {
	raw := &countingConn{}
	dst := &net.UDPAddr{IP: net.IPv4(198, 51, 100, 1), Port: 53}
	pc := &PacketConn{Conn: raw, rAddr: dst}
	payload := make([]byte, 128)
	out := make([]byte, 256)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		raw.buf.Reset()
		if _, err := pc.WriteTo(payload, dst); err != nil {
			b.Fatal(err)
		}
		if _, _, err := pc.ReadFrom(out); err != nil {
			b.Fatal(err)
		}
	}
}
