package tun

import (
	"encoding/json"
	"io"
	"net"
	"net/netip"
	"strings"
	"time"

	"github.com/metacubex/mihomo/component/proxydialer"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mipstack"
)

func Start(fd int, stack, gateway, portal, dns string) (io.Closer, error) {
	log.Debugln("TUN: fd = %d, stack = %s, gateway = %s, portal = %s, dns = %s", fd, stack, gateway, portal, dns)

	tunStack, ok := C.StackTypeMapping[strings.ToLower(stack)]
	if !ok {
		tunStack = C.TunSystem
	}

	var prefix4 []netip.Prefix
	var prefix6 []netip.Prefix
	for _, gatewayStr := range strings.Split(gateway, ",") { // "172.19.0.1/30" or "172.19.0.1/30,fdfe:dcba:9876::1/126"
		gatewayStr = strings.TrimSpace(gatewayStr)
		if len(gatewayStr) == 0 {
			continue
		}
		prefix, err := netip.ParsePrefix(gatewayStr)
		if err != nil {
			log.Errorln("TUN: %v", err)
			return nil, err
		}

		if prefix.Addr().Is4() {
			prefix4 = append(prefix4, prefix)
		} else {
			prefix6 = append(prefix6, prefix)
		}
	}

	var dnsHijack []string
	for _, dnsStr := range strings.Split(dns, ",") { // "172.19.0.2" or "0.0.0.0"
		dnsStr = strings.TrimSpace(dnsStr)
		if len(dnsStr) == 0 {
			continue
		}
		dnsHijack = append(dnsHijack, net.JoinHostPort(dnsStr, "53"))
	}

	options := LC.Tun{
		Enable:              true,
		Device:              sing_tun.InterfaceName,
		Stack:               tunStack,
		DNSHijack:           dnsHijack,
		AutoRoute:           false, // had set route in TunService.kt
		AutoDetectInterface: false, // implements by VpnService::protect
		Inet4Address:        prefix4,
		Inet6Address:        prefix6,
		MTU:                 9000, // private const val TUN_MTU = 9000 in TunService.kt
		FileDescriptor:      fd,
	}

	tunOptions, _ := json.Marshal(options)
	log.Debugln(string(tunOptions))

	listener, err := sing_tun.New(options, localInbound(tunStack, tunnel.Tunnel))
	if err != nil {
		log.Errorln("TUN: %v", err)
		return nil, err
	}

	return listener, nil
}

// sing_tun.New also requires access to the rule provider callbacks.
type inboundTunnel interface {
	proxydialer.Tunnel
	P.Tunnel
}

// Only the virtual TCP peer of an Android app. Do not change transport
// keepalives on the network side, DNS interception, or any other stack.
type localMipsTunnel struct{ inboundTunnel }

func localInbound(stack C.TUNStack, next inboundTunnel) inboundTunnel {
	if stack == C.TunMips {
		return localMipsTunnel{next}
	}
	return next
}

func (t localMipsTunnel) HandleTCPConn(conn net.Conn, metadata *C.Metadata) {
	if local, ok := conn.(*mipstack.TCPConn); ok && metadata != nil && metadata.Type == C.TUN && metadata.NetWork == C.TCP {
		// sing-tun 0.4.30 probes every 15s even for a responsive local peer.
		// Keep its nine missed probes and 150s nominal timeout from last
		// activity (15 + 9*15 = 60 + 9*10). An error must not reject a flow.
		_ = local.SetKeepAliveConfig(mipstack.KeepAliveConfig{
			Idle: 60 * time.Second, Interval: 10 * time.Second, Count: 9,
		})
	}
	t.inboundTunnel.HandleTCPConn(conn, metadata)
}
