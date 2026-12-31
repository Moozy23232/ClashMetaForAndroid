package core

import (
	"bytes"
	"testing"
)

func TestHysteriaProtocolZeroReflectRoundTrip(t *testing.T) {
	// ReadClientRequest / WriteClientRequest round-trip.
	var reqBuf bytes.Buffer
	wantReq := ClientRequest{UDP: true, Host: "dns.google", Port: 443}
	if err := WriteClientRequest(&reqBuf, wantReq); err != nil {
		t.Fatal(err)
	}
	gotReq, err := ReadClientRequest(&reqBuf)
	if err != nil {
		t.Fatal(err)
	}
	if *gotReq != wantReq {
		t.Fatalf("ReadClientRequest = %+v, want %+v", *gotReq, wantReq)
	}
	if _, err := ReadClientRequest(bytes.NewReader([]byte{1, 0})); err == nil {
		t.Fatal("expected error for truncated ClientRequest header")
	}
	if _, err := ReadClientRequest(bytes.NewReader([]byte{1, 0, 5, 'a', 'b'})); err == nil {
		t.Fatal("expected error for truncated ClientRequest host/port")
	}

	// udpMessage Pack / Unpack round-trip.
	payload := []byte("hello-hysteria2-udp")
	msg := udpMessage{
		SessionID: 0x11223344,
		Host:      "example.com",
		Port:      5353,
		MsgID:     0x5566,
		FragID:    1,
		FragCount: 2,
		Data:      payload,
	}
	packed := msg.Pack()
	var unpacked udpMessage
	if err := unpacked.Unpack(packed); err != nil {
		t.Fatal(err)
	}
	if unpacked.SessionID != msg.SessionID || unpacked.Host != msg.Host || unpacked.Port != msg.Port ||
		unpacked.MsgID != msg.MsgID || unpacked.FragID != msg.FragID || unpacked.FragCount != msg.FragCount ||
		!bytes.Equal(unpacked.Data, payload) {
		t.Fatalf("Unpack = %+v, want %+v", unpacked, msg)
	}

	// Truncated and bad length checks.
	if err := unpacked.Unpack(packed[:4]); err == nil {
		t.Fatal("expected error for short udpMessage")
	}
	if err := unpacked.Unpack(packed[:10]); err == nil {
		t.Fatal("expected error for truncated udpMessage header")
	}
	if err := unpacked.Unpack(append(append([]byte(nil), packed...), 0)); err == nil {
		t.Fatal("expected error for invalid data length")
	}

	// Empty host Unpack is 0 allocs.
	emptyHost := udpMessage{SessionID: 7, Port: 53, FragCount: 1, Data: payload}
	emptyPacked := emptyHost.Pack()
	var out udpMessage
	if allocs := testing.AllocsPerRun(100, func() {
		if err := out.Unpack(emptyPacked); err != nil {
			t.Fatal(err)
		}
	}); allocs != 0 {
		t.Fatalf("Unpack(empty host) allocs = %v, want 0", allocs)
	}
}

func BenchmarkHysteriaUDPPackUnpack(b *testing.B) {
	msg := udpMessage{
		SessionID: 42,
		Host:      "1.1.1.1",
		Port:      53,
		MsgID:     1,
		FragID:    0,
		FragCount: 1,
		Data:      make([]byte, 128),
	}
	var out udpMessage
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		packed := msg.Pack()
		if err := out.Unpack(packed); err != nil {
			b.Fatal(err)
		}
	}
}
