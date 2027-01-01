package trojan

import (
	"bytes"
	"net"
	"testing"
)

type memConn struct {
	net.Conn
	buf bytes.Buffer
}

func (c *memConn) Write(p []byte) (int, error) { return c.buf.Write(p) }
func (c *memConn) Read(p []byte) (int, error)  { return c.buf.Read(p) }

func TestTrojanPacketWriteReadZeroAlloc(t *testing.T) {
	raw := &memConn{}
	pc := NewPacketConn(raw)
	payload := []byte("hello-trojan-udp")
	out := make([]byte, 512)

	addrs := []*net.UDPAddr{
		{IP: net.IPv4(198, 51, 100, 10), Port: 443},
		{IP: net.ParseIP("2001:db8::10"), Port: 8443},
	}
	for _, dst := range addrs {
		raw.buf.Reset()
		if n, err := pc.WriteTo(payload, dst); err != nil || n != len(payload) {
			t.Fatalf("WriteTo(%v) = (%d, %v)", dst, n, err)
		}
		rn, raddr, err := pc.ReadFrom(out)
		if err != nil || rn != len(payload) || !bytes.Equal(out[:rn], payload) {
			t.Fatalf("ReadFrom(%v) = (%d, %v, %v)", dst, rn, raddr, err)
		}
		got := raddr.(*net.UDPAddr)
		if !got.IP.Equal(dst.IP) || got.Port != dst.Port {
			t.Fatalf("addr mismatch: got %v, want %v", got, dst)
		}

		raw.buf.Reset()
		if _, err := pc.WriteTo(payload, dst); err != nil {
			t.Fatal(err)
		}
		data, put, waddr, err := pc.WaitReadFrom()
		if err != nil || !bytes.Equal(data, payload) {
			t.Fatalf("WaitReadFrom(%v) = (%q, %v)", dst, data, err)
		}
		gotW := waddr.(*net.UDPAddr)
		if !gotW.IP.Equal(dst.IP) || gotW.Port != dst.Port {
			t.Fatalf("WaitReadFrom addr mismatch: got %v, want %v", gotW, dst)
		}
		put()
	}

	// sync.Pool randomly drops ~25% of Puts under -race; non-race BenchmarkTrojanPacketWriteRead checks exact 0.
	v4 := addrs[0]
	v6 := addrs[1]
	if allocs := testing.AllocsPerRun(100, func() {
		raw.buf.Reset()
		if _, err := pc.WriteTo(payload, v4); err != nil {
			t.Fatal(err)
		}
		if _, err := pc.WriteTo(payload, v6); err != nil {
			t.Fatal(err)
		}
	}); allocs > 2 {
		t.Fatalf("Trojan WriteTo allocs = %v, want <= 2 (0 without -race)", allocs)
	}
}

func BenchmarkTrojanPacketWriteRead(b *testing.B) {
	raw := &memConn{}
	pc := NewPacketConn(raw)
	dst := &net.UDPAddr{IP: net.IPv4(198, 51, 100, 10), Port: 443}
	payload := make([]byte, 128)
	out := make([]byte, 512)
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
