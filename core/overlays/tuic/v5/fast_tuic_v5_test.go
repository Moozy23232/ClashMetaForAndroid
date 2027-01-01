package v5

import (
	"bytes"
	"net/netip"
	"testing"

	C "github.com/metacubex/mihomo/constant"
)

func TestTuicV5PacketAndDissociateRoundTrip(t *testing.T) {
	addr := NewAddressAddrPort(netip.MustParseAddrPort("198.51.100.3:443"))
	payload := []byte("hello-tuic-v5")
	pkt := NewPacket(0x1234, 0x5678, 1, 0, uint16(len(payload)), addr, payload)

	var buf bytes.Buffer
	if err := pkt.WriteTo(&buf); err != nil {
		t.Fatal(err)
	}
	raw := append([]byte(nil), buf.Bytes()...)
	got, err := ReadPacket(&buf)
	if err != nil {
		t.Fatal(err)
	}
	if got.ASSOC_ID != 0x1234 || got.PKT_ID != 0x5678 || got.FRAG_TOTAL != 1 || got.FRAG_ID != 0 ||
		got.SIZE != uint16(len(payload)) || !bytes.Equal(got.DATA, payload) {
		t.Fatalf("unexpected v5 packet: %+v", got)
	}

	assocID, end, ok := tuicV5NativePacketFrame(raw)
	if !ok || assocID != 0x1234 || end != len(raw) {
		t.Fatalf("v5 frame = (%#x, %d, %v), want (0x1234, %d, true)", assocID, end, ok, len(raw))
	}
	padded := append(append([]byte(nil), raw...), 0xaa, 0xbb)
	if assocID, end, ok = tuicV5NativePacketFrame(padded); !ok || assocID != 0x1234 || end != len(raw) {
		t.Fatalf("padded v5 frame = (%#x, %d, %v), want end=%d", assocID, end, ok, len(raw))
	}
	if _, _, ok = tuicV5NativePacketFrame(raw[:len(raw)-1]); ok {
		t.Fatal("truncated v5 frame unexpectedly accepted")
	}

	// IPv6, Domain, and AtypNone (non-first fragment) frame checks.
	for _, a := range []Address{
		NewAddressAddrPort(netip.MustParseAddrPort("[2001:db8::1]:443")),
		NewAddress(&C.Metadata{Host: "example.com", DstPort: 53}),
		{TYPE: AtypNone},
	} {
		buf.Reset()
		p := NewPacket(0x4321, 9, 2, 1, uint16(len(payload)), a, payload)
		if err := p.WriteTo(&buf); err != nil {
			t.Fatal(err)
		}
		b := buf.Bytes()
		if id, n, valid := tuicV5NativePacketFrame(b); !valid || id != 0x4321 || n != len(b) {
			t.Fatalf("addr type %d frame = (%#x, %d, %v), want len=%d", a.TYPE, id, n, valid, len(b))
		}
		if _, _, valid := tuicV5NativePacketFrame(b[:len(b)-1]); valid {
			t.Fatalf("truncated addr type %d frame accepted", a.TYPE)
		}
	}

	if allocs := testing.AllocsPerRun(100, func() {
		_, _, _ = tuicV5NativePacketFrame(raw)
	}); allocs != 0 {
		t.Fatalf("tuicV5NativePacketFrame allocs = %v, want 0", allocs)
	}

	buf.Reset()
	dis := NewDissociate(0xBEEF)
	if err := dis.WriteTo(&buf); err != nil {
		t.Fatal(err)
	}
	gotDis, err := ReadDissociate(&buf)
	if err != nil || gotDis.ASSOC_ID != 0xBEEF {
		t.Fatalf("unexpected v5 dissociate: %+v, %v", gotDis, err)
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
		t.Fatalf("v5 Packet.WriteTo allocs = %v, want 0", allocs)
	}
}

func BenchmarkTuicV5PacketWriteTo(b *testing.B) {
	addr := NewAddressAddrPort(netip.MustParseAddrPort("198.51.100.3:443"))
	payload := make([]byte, 128)
	pkt := NewPacket(42, 7, 1, 0, uint16(len(payload)), addr, payload)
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
