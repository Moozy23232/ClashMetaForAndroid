package tunnel

import (
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"weak"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

// In CMFA the process resolver receives the actual UID but only the package
// string reaches Metadata.Process. Never populate Metadata.Uid for diagnostics:
// that field also participates in routing rules. Weak keys do not retain the
// metadata, connection addresses or authentication fields. A reused socket
// tuple cannot identify a different connection.
const ownerLimit = 256

type ObservedOwners struct {
	sync.Mutex
	entries map[weak.Pointer[C.Metadata]]uint32
	order   [ownerLimit]weak.Pointer[C.Metadata]
	next    int
}

var observedOwners atomic.Pointer[ObservedOwners]

func ObserveOwners(enable bool) {
	if enable {
		observedOwners.Store(&ObservedOwners{entries: make(map[weak.Pointer[C.Metadata]]uint32)})
	} else {
		observedOwners.Store(nil)
	}
}

func ActiveOwners() *ObservedOwners { return observedOwners.Load() }

// Called only for a lookup already requested by the core. Capturing the
// session before the call isolates a late completion from a new recording.
func (o *ObservedOwners) Remember(m *C.Metadata, uid int) {
	if o == nil || uid <= 0 || uid > 1<<31-1 || m == nil || (m.Type != C.TUN && m.Type != C.HTTP && m.Type != C.HTTPS) {
		return
	}
	key := weak.Make(m)
	o.Lock()
	defer o.Unlock()
	if _, ok := o.entries[key]; ok {
		return
	}
	delete(o.entries, o.order[o.next])
	o.order[o.next] = key
	o.next = (o.next + 1) % ownerLimit
	o.entries[key] = uint32(uid)
}

func observedUID(m *C.Metadata) uint32 {
	if m.Uid > 0 && m.Uid <= 1<<31-1 {
		return m.Uid
	}
	o := ActiveOwners()
	if o == nil {
		return 0
	}
	key := weak.Make(m)
	o.Lock()
	defer o.Unlock()
	return o.entries[key]
}

func socketAddress(raw net.Addr, ip netip.Addr, port uint16) netip.AddrPort {
	endpoint := netip.AddrPortFrom(ip, port)
	if raw != nil {
		switch a := raw.(type) {
		case *net.TCPAddr:
			if a == nil || a.Zone != "" || a.Port <= 0 || a.Port > 65535 {
				return netip.AddrPort{}
			}
			endpoint = a.AddrPort()
		case *net.UDPAddr:
			if a == nil || a.Zone != "" || a.Port <= 0 || a.Port > 65535 {
				return netip.AddrPort{}
			}
			endpoint = a.AddrPort()
		default:
			var err error
			endpoint, err = netip.ParseAddrPort(raw.String())
			if err != nil {
				return netip.AddrPort{}
			}
		}
	}
	addr := endpoint.Addr().Unmap()
	if !addr.IsValid() || addr.Zone() != "" || addr.IsUnspecified() || addr.IsMulticast() || endpoint.Port() == 0 {
		return netip.AddrPort{}
	}
	return netip.AddrPortFrom(addr, endpoint.Port())
}

// Return the socket as seen by the originating app. For a VPN HTTP CONNECT
// this ends at our existing loopback listener, never at the web destination.
func ownerSocket(m *C.Metadata, ownProxy func(string) bool) (netip.AddrPort, netip.AddrPort, bool) {
	var src, dst netip.AddrPort
	if m == nil || (m.NetWork != C.TCP && m.NetWork != C.UDP) {
		return src, dst, false
	}
	src = socketAddress(m.RawSrcAddr, m.SrcIP, m.SrcPort)
	if !src.IsValid() {
		return src, dst, false
	}
	switch m.Type {
	case C.TUN:
		// The core can replace DstIP after fake-IP lookup, hosts mapping or
		// sniffing. Only fall back to an untouched numeric destination.
		if m.RawDstAddr == nil && (m.DNSMode != C.DNSNormal || m.Host != "" || m.SniffHost != "") {
			return src, dst, false
		}
		dst = socketAddress(m.RawDstAddr, m.DstIP, m.DstPort)
	case C.HTTP, C.HTTPS:
		dst = socketAddress(m.RawDstAddr, m.InIP, m.InPort)
		if m.NetWork != C.TCP || !src.Addr().IsLoopback() || !dst.Addr().IsLoopback() ||
			ownProxy == nil || !ownProxy(dst.String()) {
			return src, dst, false
		}
	default:
		return src, dst, false
	}
	return src, dst, dst.IsValid() && src.Addr().Is4() == dst.Addr().Is4()
}

func ConnectionOwner(id string, ownProxy func(string) bool, lookup func(network, source, target string) int) int {
	tracker := statistic.DefaultManager.Get(id)
	if tracker == nil {
		return -1
	}
	info := tracker.Info()
	src, dst, ok := ownerSocket(info.Metadata, ownProxy)
	if !ok {
		return -1
	}
	uid := lookup(info.Metadata.NetWork.String(), src.String(), dst.String())
	// A close during the system query is not evidence about a later socket.
	if current := statistic.DefaultManager.Get(id); current == nil || current.Info() != info || uid <= 0 {
		return -1
	}
	return uid
}
