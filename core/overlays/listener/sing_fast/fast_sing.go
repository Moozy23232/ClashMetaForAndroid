package sing

import (
	"net"
	"net/netip"

	"github.com/metacubex/mihomo/adapter/inbound"
	C "github.com/metacubex/mihomo/constant"
	M "github.com/metacubex/sing/common/metadata"
)

func applySingDstAddr(metadata *C.Metadata, addr M.Socksaddr) {
	if addr.Port != 0 {
		metadata.DstPort = addr.Port
		if addr.Addr.IsValid() {
			metadata.DstIP = addr.Addr.Unmap()
			return
		}
		metadata.Host = addr.AddrString()
		return
	}
	_ = metadata.SetRemoteAddress(addr.String())
}

func applySingSrcAddr(metadata *C.Metadata, addr M.Socksaddr) {
	if addr.Port != 0 {
		metadata.SrcPort = addr.Port
		if addr.Addr.IsValid() {
			metadata.SrcIP = addr.Addr.Unmap()
			return
		}
		metadata.SrcIP = netip.Addr{}
		return
	}
	inbound.WithSrcAddr(addr)(metadata)
}

func extractSingInAddr(addr net.Addr) (netip.Addr, uint16, bool) {
	if rawAddr, ok := addr.(interface{ RawAddr() net.Addr }); ok {
		if inner := rawAddr.RawAddr(); inner != nil {
			if ip, port, ok := extractSingInAddr(inner); ok {
				return ip, port, true
			}
		}
	}
	switch a := addr.(type) {
	case *net.TCPAddr:
		if a != nil && a.Port != 0 {
			if ap := a.AddrPort(); ap.IsValid() {
				return ap.Addr().Unmap(), ap.Port(), true
			}
		}
	case *net.UDPAddr:
		if a != nil && a.Port != 0 {
			if ap := a.AddrPort(); ap.IsValid() {
				return ap.Addr().Unmap(), ap.Port(), true
			}
		}
	default:
		if apAddr, ok := addr.(interface{ AddrPort() netip.AddrPort }); ok {
			if ap := apAddr.AddrPort(); ap.Port() != 0 && ap.IsValid() {
				return ap.Addr().Unmap(), ap.Port(), true
			}
		}
	}
	return netip.Addr{}, 0, false
}

// applySingInAddr expects a freshly initialized metadata when addr is nil.
func applySingInAddr(metadata *C.Metadata, addr net.Addr) {
	if addr == nil {
		return
	}
	if ip, port, ok := extractSingInAddr(addr); ok {
		metadata.InIP = ip
		metadata.InPort = port
		return
	}
	inbound.WithInAddr(addr)(metadata)
}
