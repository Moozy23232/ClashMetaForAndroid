package app

import (
	"net"
	"sync/atomic"
	"syscall"

	"cfa/native/platform"
)

// Hook lookup can race startTun / stopTun. Callbacks retain their original
// remoteTun, whose semaphore protects the JNI reference during invocation.
type tunCallbacks struct {
	mark  func(int)
	owner func(int, string, string) int
}

var activeTun atomic.Pointer[tunCallbacks]

func MarkSocket(fd int) {
	if c := activeTun.Load(); c != nil && c.mark != nil {
		c.mark(fd)
	}
}

func QuerySocketUid(source, target net.Addr) int {
	var protocol int
	switch source.Network() {
	case "udp", "udp4", "udp6":
		protocol = syscall.IPPROTO_UDP
	case "tcp", "tcp4", "tcp6":
		protocol = syscall.IPPROTO_TCP
	default:
		return -1
	}

	if PlatformVersion() < 29 {
		return platform.QuerySocketUidFromProcFs(source, target)
	}

	c := activeTun.Load()
	if c == nil || c.owner == nil {
		return -1
	}
	return c.owner(protocol, source.String(), target.String())
}

func ApplyTunContext(markSocket func(fd int), querySocketUid func(int, string, string) int) {
	if markSocket == nil && querySocketUid == nil {
		activeTun.Store(nil)
		return
	}
	activeTun.Store(&tunCallbacks{mark: markSocket, owner: querySocketUid})
}
