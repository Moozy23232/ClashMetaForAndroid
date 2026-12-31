package inbound

import (
	"net"
	"net/netip"
	"strconv"

	C "github.com/metacubex/mihomo/constant"
)

func extractIPPort(addr net.Addr) (netip.Addr, uint16, bool) {
	if addr == nil {
		return netip.Addr{}, 0, false
	}
	if rawAddr, ok := addr.(interface{ RawAddr() net.Addr }); ok {
		if inner := rawAddr.RawAddr(); inner != nil {
			if ip, port, ok := extractIPPort(inner); ok {
				return ip, port, true
			}
		}
	}
	if apAddr, ok := addr.(interface{ AddrPort() netip.AddrPort }); ok {
		if ap := apAddr.AddrPort(); ap.Port() != 0 && ap.IsValid() {
			return ap.Addr().Unmap(), ap.Port(), true
		}
	}
	host, portStr, err := net.SplitHostPort(addr.String())
	if err != nil {
		return netip.Addr{}, 0, false
	}
	var port uint16
	if parsed, err := strconv.ParseUint(portStr, 10, 16); err == nil {
		port = uint16(parsed)
	}
	ip, err := netip.ParseAddr(host)
	if err != nil {
		return netip.Addr{}, port, true
	}
	return ip.Unmap(), port, true
}

func setSrcAddr(metadata *C.Metadata, addr net.Addr) {
	if ip, port, ok := extractIPPort(addr); ok {
		metadata.SrcIP = ip
		metadata.SrcPort = port
	}
}

func setInAddr(metadata *C.Metadata, addr net.Addr) {
	if ip, port, ok := extractIPPort(addr); ok {
		metadata.InIP = ip
		metadata.InPort = port
	}
}
