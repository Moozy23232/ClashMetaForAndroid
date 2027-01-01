package snell

import (
	"bytes"
	"encoding/binary"
	"net"
	"testing"
	"time"
)

type stubConn struct{ buf bytes.Buffer }

func (c *stubConn) Read([]byte) (int, error)       { return 0, nil }
func (c *stubConn) Write(p []byte) (int, error)    { return c.buf.Write(p) }
func (c *stubConn) Close() error                   { return nil }
func (c *stubConn) LocalAddr() net.Addr            { return nil }
func (c *stubConn) RemoteAddr() net.Addr           { return nil }
func (c *stubConn) SetDeadline(time.Time) error    { return nil }
func (c *stubConn) SetReadDeadline(time.Time) error  { return nil }
func (c *stubConn) SetWriteDeadline(time.Time) error { return nil }

func TestSnellStackHeaders(t *testing.T) {
	c := &stubConn{}
	if err := WriteHeader(c, "example.com", 443, Version6, true, []byte("cid")); err != nil {
		t.Fatal(err)
	}
	got := c.buf.Bytes()
	want := []byte{Version, CommandConnectV2, 3, 'c', 'i', 'd', byte(len("example.com"))}
	want = append(want, "example.com"...)
	var port [2]byte
	binary.BigEndian.PutUint16(port[:], 443)
	want = append(want, port[:]...)
	if !bytes.Equal(got, want) {
		t.Fatalf("WriteHeader got %x, want %x", got, want)
	}

	c.buf.Reset()
	if err := WriteUDPHeader(c, Version6, []byte("user")); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(c.buf.Bytes(), []byte{Version, CommandUDP, 4, 'u', 's', 'e', 'r'}) {
		t.Fatalf("WriteUDPHeader got %x", c.buf.Bytes())
	}
}
