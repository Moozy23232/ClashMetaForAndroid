package v4

import (
	"bytes"
	"net/netip"
	"testing"

	C "github.com/metacubex/mihomo/constant"
)

func TestTuicV4PacketAndDissociateRoundTrip(t *testing.T) {
	addr := NewAddressAddrPort(netip.MustParseAddrPort("198.51.100.2:5353"))
	payload := []byte("hello-tuic-v4")
	pkt := NewPacket(0x12345678, uint16(len(payload)), addr, payload)

	var buf bytes.Buffer
	if err := pkt.WriteTo(&buf); err != nil {
		t.Fatal(err)
	}
	raw := append([]byte(nil), buf.Bytes()...)
	got, err := ReadPacket(&buf)
	if err != nil {
		t.Fatal(err)
	}
	if got.ASSOC_ID != 0x12345678 || got.LEN != uint16(len(payload)) || !bytes.Equal(got.DATA, payload) {
		t.Fatalf("unexpected v4 packet: %+v", got)
	}

	assocID, end, ok := tuicV4NativePacketFrame(raw)
	if !ok || assocID != 0x12345678 || end != len(raw) {
		t.Fatalf("v4 frame = (%#x, %d, %v), want (0x12345678, %d, true)", assocID, end, ok, len(raw))
	}
	padded := append(append([]byte(nil), raw...), 0xaa, 0xbb)
	if assocID, end, ok = tuicV4NativePacketFrame(padded); !ok || assocID != 0x12345678 || end != len(raw) {
		t.Fatalf("padded v4 frame = (%#x, %d, %v), want end=%d", assocID, end, ok, len(raw))
	}
	if _, _, ok = tuicV4NativePacketFrame(raw[:len(raw)-1]); ok {
		t.Fatal("truncated v4 frame unexpectedly accepted")
	}

	// IPv6 and Domain frame checks.
	for _, a := range []Address{
		NewAddressAddrPort(netip.MustParseAddrPort("[2001:db8::1]:443")),
		NewAddress(&C.Metadata{Host: "example.com", DstPort: 53}),
	} {
		buf.Reset()
		p := NewPacket(0x01020304, uint16(len(payload)), a, payload)
		if err := p.WriteTo(&buf); err != nil {
			t.Fatal(err)
		}
		b := buf.Bytes()
		if id, n, valid := tuicV4NativePacketFrame(b); !valid || id != 0x01020304 || n != len(b) {
			t.Fatalf("addr type %d frame = (%#x, %d, %v), want len=%d", a.TYPE, id, n, valid, len(b))
		}
		if _, _, valid := tuicV4NativePacketFrame(b[:len(b)-1]); valid {
			t.Fatalf("truncated addr type %d frame accepted", a.TYPE)
		}
	}

	if allocs := testing.AllocsPerRun(100, func() {
		_, _, _ = tuicV4NativePacketFrame(raw)
	}); allocs != 0 {
		t.Fatalf("tuicV4NativePacketFrame allocs = %v, want 0", allocs)
	}

	buf.Reset()
	dis := NewDissociate(0xDEADBEEF)
	if err := dis.WriteTo(&buf); err != nil {
		t.Fatal(err)
	}
	gotDis, err := ReadDissociate(&buf)
	if err != nil || gotDis.ASSOC_ID != 0xDEADBEEF {
		t.Fatalf("unexpected v4 dissociate: %+v, %v", gotDis, err)
	}

	buf.Reset()
	if err := pkt.WriteTo(&buf); err != nil {
		t.Fatal(err)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		buf.Reset()
		if err := pkt.WriteTo(&buf); err != nil {
			t.Fatal(err)
		}
	}); allocs != 0 {
		t.Fatalf("v4 Packet.WriteTo allocs = %v, want 0", allocs)
	}
}

func BenchmarkTuicV4PacketWriteTo(b *testing.B) {
	addr := NewAddressAddrPort(netip.MustParseAddrPort("198.51.100.2:5353"))
	payload := make([]byte, 128)
	pkt := NewPacket(42, uint16(len(payload)), addr, payload)
	var buf bytes.Buffer
	buf.Grow(256)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		buf.Reset()
		if err := pkt.WriteTo(&buf); err != nil {
			b.Fatal(err)
		}
	}
}
