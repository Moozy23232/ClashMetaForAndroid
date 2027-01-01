package v5

import "encoding/binary"

// tuicV5NativePacketFrame validates a native-mode Packet datagram without allocations
// and returns (assocID, exactFrameEnd, ok) so truncated/padded datagrams never desync pipe1.
func tuicV5NativePacketFrame(msg []byte) (uint16, int, bool) {
	if len(msg) < 11 || CommandType(msg[1]) != PacketType {
		return 0, 0, false
	}
	assocID := binary.BigEndian.Uint16(msg[2:4])
	dataLen := int(binary.BigEndian.Uint16(msg[8:10]))
	var addrEnd int
	switch msg[10] {
	case AtypNone:
		addrEnd = 11
	case AtypIPv4:
		addrEnd = 11 + 4 + 2
	case AtypIPv6:
		addrEnd = 11 + 16 + 2
	case AtypDomainName:
		if len(msg) < 12 {
			return 0, 0, false
		}
		addrEnd = 12 + int(msg[11]) + 2
	default:
		addrEnd = 11 + 2
	}
	end := addrEnd + dataLen
	if len(msg) < end {
		return 0, 0, false
	}
	return assocID, end, true
}
