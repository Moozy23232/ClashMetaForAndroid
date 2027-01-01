package vision

import (
	"encoding/binary"
	"testing"
)

func TestFilterTLSCipherRangeParity(t *testing.T) {
	makeServerHello := func(cipher uint16) []byte {
		buf := make([]byte, 90)
		buf[0] = 0x16
		buf[1] = 0x03
		buf[2] = 0x03
		binary.BigEndian.PutUint16(buf[3:5], uint16(len(buf)-5))
		buf[5] = tlsHandshakeTypeServerHello
		buf[43] = 0 // sessionIDLen
		binary.BigEndian.PutUint16(buf[44:46], cipher)
		copy(buf[79:], tls13SupportedVersions)
		return buf
	}

	for _, tc := range []struct {
		cipher uint16
		want   bool
	}{
		{0x1301, true},
		{0x1302, true},
		{0x1303, true},
		{0x1304, true},
		{0x1305, false}, // TLS_AES_128_CCM_8_SHA256
		{0x1300, false},
		{0xc02f, false},
	} {
		vc := &Conn{packetsToFilter: 8}
		vc.FilterTLS(makeServerHello(tc.cipher))
		if vc.enableXTLS != tc.want {
			t.Fatalf("cipher %#x: enableXTLS = %v, want %v", tc.cipher, vc.enableXTLS, tc.want)
		}
		if vc.packetsToFilter != 0 {
			t.Fatalf("cipher %#x: packetsToFilter = %d, want 0", tc.cipher, vc.packetsToFilter)
		}
	}
}
