package v4

import "encoding/binary"

// tuicV4NativePacketFrame validates a native-mode Packet datagram without allocations
// and returns (assocID, exactFrameEnd, ok) so truncated/padded datagrams never desync pipe1.
func tuicV4NativePacketFrame(msg []byte) (uint32, int, bool) {
	if len(msg) < 9 || CommandType(msg[1]) != PacketType {
		return 0, 0, false
	}
	assocID := binary.BigEndian.Uint32(msg[2:6])
	dataLen := int(binary.BigEndian.Uint16(msg[6:8]))
	var addrEnd int
	switch msg[8] {
	case AtypIPv4:
		addrEnd = 9 + 4 + 2
	case AtypIPv6:
		addrEnd = 9 + 16 + 2
	case AtypDomainName:
		if len(msg) < 10 {
			return 0, 0, false
		}
		addrEnd = 10 + int(msg[9]) + 2
	default:
		addrEnd = 9 + 2
	}
	end := addrEnd + dataLen
	if len(msg) < end {
		return 0, 0, false
	}
	return assocID, end, true
}
