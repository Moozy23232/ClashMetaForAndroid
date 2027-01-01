package tunnel

import (
	"errors"
	"net"
	"net/netip"
	"time"

	C "github.com/metacubex/mihomo/constant"
)

const udpDeadlineRefreshInterval = 2 * time.Second

type originKey struct {
	host  string
	dstIP netip.Addr
}

func makeOriginKey(m *C.Metadata) originKey {
	if m.Host != "" {
		return originKey{host: m.Host}
	}
	if m.DstIP.IsValid() {
		return originKey{dstIP: m.DstIP}
	}
	return originKey{}
}

type udpDeadlineRefresher interface {
	RefreshReadDeadline(pc C.PacketConn)
}

func (s *packetSender) AddMapping(originMetadata *C.Metadata, metadata *C.Metadata) {
	s.mappingMutex.Lock()
	defer s.mappingMutex.Unlock()
	key := makeOriginKey(originMetadata)
	originAddr := originMetadata.DstIP
	targetAddr := metadata.DstIP
	if addr := s.originToTarget[key]; !addr.IsValid() {
		s.originToTarget[key] = targetAddr
	}
	if addr := s.targetToOrigin[targetAddr]; !addr.IsValid() {
		s.targetToOrigin[targetAddr] = originAddr
		if originAddr.IsValid() && originAddr != targetAddr {
			s.hasNATRewrite.Store(true)
		}
	}
}

func (s *packetSender) RestoreReadFrom(addr netip.Addr) netip.Addr {
	if !s.hasNATRewrite.Load() {
		return addr
	}
	s.mappingMutex.RLock()
	defer s.mappingMutex.RUnlock()
	if originAddr := s.targetToOrigin[addr]; originAddr.IsValid() {
		return originAddr
	}
	return addr
}

// RefreshReadDeadline coalesces per-packet SetReadDeadline calls so high-rate
// QUIC/VoIP/game UDP flows update Go's netpoll timer heap at most once every 2s.
func (s *packetSender) RefreshReadDeadline(pc C.PacketConn) {
	now := time.Now()
	nowNs := now.UnixNano()
	prev := s.lastDeadline.Load()
	if prev != 0 && nowNs-prev < int64(udpDeadlineRefreshInterval) {
		return
	}
	if s.lastDeadline.CompareAndSwap(prev, nowNs) {
		_ = pc.SetReadDeadline(now.Add(udpTimeout))
	}
}

func handleUDPToRemoteWithSender(s *packetSender, packet C.UDPPacket, pc C.PacketConn, addr *net.UDPAddr) error {
	if addr == nil {
		return errors.New("udp addr invalid")
	}
	if _, err := pc.WriteTo(packet.Data(), addr); err != nil {
		return err
	}
	s.RefreshReadDeadline(pc)
	return nil
}
