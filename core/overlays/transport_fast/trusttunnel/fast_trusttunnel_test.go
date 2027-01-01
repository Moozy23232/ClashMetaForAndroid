package trusttunnel

import (
	"bytes"
	"io"
	"net/netip"
	"testing"
	"time"

	"github.com/metacubex/sing/common/buf"
	M "github.com/metacubex/sing/common/metadata"
)

func TestParse16BytesIPAndPacketRoundTrip(t *testing.T) {
	v4 := netip.MustParseAddr("1.2.3.4")
	v4Pad := buildPaddingIP(v4)
	if got := parse16BytesIP(v4Pad); got != v4 {
		t.Fatalf("parse16BytesIP(v4) = %v, want %v", got, v4)
	}
	v6Loop := netip.MustParseAddr("::1")
	if got := parse16BytesIP(buildPaddingIP(v6Loop)); got != v6Loop {
		t.Fatalf("parse16BytesIP(::1) = %v, want %v", got, v6Loop)
	}
	v6 := netip.MustParseAddr("2001:db8::42")
	if got := parse16BytesIP(buildPaddingIP(v6)); got != v6 {
		t.Fatalf("parse16BytesIP(v6) = %v, want %v", got, v6)
	}

	// Client -> Server (both in-place headroom and non-headroom paths).
	for _, withHeadroom := range []bool{true, false} {
		var wire bytes.Buffer
		c := &clientPacketConn{packetConn: packetConn{httpConn: httpConn{writer: &wire, created: make(chan struct{})}}}
		var b *buf.Buffer
		if withHeadroom {
			b = buf.NewPacket()
			b.Resize(c.FrontHeadroom(), 0)
			_, _ = b.Write([]byte("hello-udp"))
		} else {
			b = buf.As([]byte("hello-udp"))
		}
		dst := M.SocksaddrFrom(v4, 443)
		if err := c.writePacketToServer(b, dst); err != nil {
			t.Fatalf("writePacketToServer(%v): %v", withHeadroom, err)
		}
		s := &serverPacketConn{packetConn: packetConn{httpConn: httpConn{body: io.NopCloser(&wire), created: make(chan struct{})}}}
		out := buf.NewPacket()
		gotDst, err := s.readPacketFromClient(out)
		if err != nil {
			t.Fatalf("readPacketFromClient(%v): %v", withHeadroom, err)
		}
		if gotDst != dst || string(out.Bytes()) != "hello-udp" {
			t.Fatalf("roundtrip(%v) got (%v, %q), want (%v, hello-udp)", withHeadroom, gotDst, out.Bytes(), dst)
		}
		out.Release()
	}

	// Server -> Client (both in-place headroom and non-headroom paths).
	for _, withHeadroom := range []bool{true, false} {
		var wire bytes.Buffer
		s := &serverPacketConn{packetConn: packetConn{httpConn: httpConn{writer: &wire, created: make(chan struct{})}}}
		var b *buf.Buffer
		if withHeadroom {
			b = buf.NewPacket()
			b.Resize(s.FrontHeadroom(), 0)
			_, _ = b.Write([]byte("reply-udp"))
		} else {
			b = buf.As([]byte("reply-udp"))
		}
		src := M.SocksaddrFrom(v6, 53)
		if err := s.writePacketToClient(b, src); err != nil {
			t.Fatalf("writePacketToClient(%v): %v", withHeadroom, err)
		}
		c := &clientPacketConn{packetConn: packetConn{httpConn: httpConn{body: io.NopCloser(&wire), created: make(chan struct{})}}}
		out := buf.NewPacket()
		gotSrc, err := c.readPacketFromServer(out)
		if err != nil {
			t.Fatalf("readPacketFromServer(%v): %v", withHeadroom, err)
		}
		if gotSrc != src || string(out.Bytes()) != "reply-udp" {
			t.Fatalf("roundtrip(%v) got (%v, %q), want (%v, reply-udp)", withHeadroom, gotSrc, out.Bytes(), src)
		}
		out.Release()
	}
}

func TestHTTPConnCloseStopsDeadlineTimer(t *testing.T) {
	h := &httpConn{created: make(chan struct{})}
	if err := h.SetDeadline(time.Now().Add(time.Hour)); err != nil {
		t.Fatal(err)
	}
	h.deadlineMu.Lock()
	if h.deadline == nil {
		h.deadlineMu.Unlock()
		t.Fatal("expected armed deadline timer")
	}
	h.deadlineMu.Unlock()
	_ = h.Close()
	h.deadlineMu.Lock()
	stillSet := h.deadline != nil
	h.deadlineMu.Unlock()
	if stillSet {
		t.Fatal("expected Close() to stop and clear deadline timer")
	}
}

func BenchmarkTrustTunnelClientWriteReadPacket(b *testing.B) {
	var wire bytes.Buffer
	wire.Grow(1024)
	c := &clientPacketConn{packetConn: packetConn{httpConn: httpConn{writer: &wire, created: make(chan struct{})}}}
	s := &serverPacketConn{packetConn: packetConn{httpConn: httpConn{created: make(chan struct{})}}}
	dst := M.SocksaddrFrom(netip.MustParseAddr("1.1.1.1"), 53)
	payload := bytes.Repeat([]byte("a"), 64)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		wire.Reset()
		pkt := buf.NewPacket()
		pkt.Resize(c.FrontHeadroom(), 0)
		_, _ = pkt.Write(payload)
		if err := c.writePacketToServer(pkt, dst); err != nil {
			b.Fatal(err)
		}
		s.body = io.NopCloser(bytes.NewReader(wire.Bytes()))
		out := buf.NewPacket()
		if _, err := s.readPacketFromClient(out); err != nil {
			b.Fatal(err)
		}
		out.Release()
	}
}
