package trojan

import (
	"encoding/binary"
	"net"

	"github.com/metacubex/mihomo/transport/socks5"
)

func encodeTrojanSocksAddr(dst *[socks5.MaxAddrLen]byte, addr net.Addr) []byte {
	var ip net.IP
	var port int
	switch a := addr.(type) {
	case *net.UDPAddr:
		if a == nil {
			return nil
		}
		ip = a.IP
		port = a.Port
	case *net.TCPAddr:
		if a == nil {
			return nil
		}
		ip = a.IP
		port = a.Port
	case nil:
		return nil
	}
	if ip == nil {
		return socks5.ParseAddrToSocksAddr(addr)
	}
	if ip4 := ip.To4(); ip4.DefaultMask() != nil {
		dst[0] = socks5.AtypIPv4
		copy(dst[1:1+net.IPv4len], ip4)
		binary.BigEndian.PutUint16(dst[1+net.IPv4len:1+net.IPv4len+2], uint16(port))
		return dst[:1+net.IPv4len+2]
	}
	dst[0] = socks5.AtypIPv6
	copy(dst[1:1+net.IPv6len], ip)
	binary.BigEndian.PutUint16(dst[1+net.IPv6len:1+net.IPv6len+2], uint16(port))
	return dst[:1+net.IPv6len+2]
}
