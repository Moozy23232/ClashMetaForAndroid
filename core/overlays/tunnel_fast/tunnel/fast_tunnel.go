package tunnel

import (
	"fmt"

	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
)

// preCheckMetadata checks only the error condition of preHandleMetadata without mutating
// or cloning metadata on every UDP packet.
func preCheckMetadata(metadata *C.Metadata) error {
	if needLookupIP(metadata) && resolver.IsFakeIP(metadata.DstIP) {
		if _, exist := resolver.FindHostByIP(metadata.DstIP); !exist {
			return fmt.Errorf("fake DNS record %s missing", metadata.DstIP)
		}
	}
	return nil
}

func upperNetwork(n C.NetWork) string {
	switch n {
	case C.TCP:
		return "TCP"
	case C.UDP:
		return "UDP"
	case C.ALLNet:
		return "ALL"
	default:
		return "INVALID"
	}
}
