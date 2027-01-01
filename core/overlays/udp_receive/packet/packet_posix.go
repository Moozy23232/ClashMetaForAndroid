//go:build !windows

package packet

import (
	"net"
	"strconv"
	"sync"
	"syscall"

	"github.com/metacubex/mihomo/common/pool"
)

// Adapted from MetaCubeX/mihomo common/net/packet/packet_posix.go.
// A PacketConn permits concurrent reads, including on first use.
type enhanceUDPConn struct {
	*net.UDPConn
	initRaw sync.Once
	rawConn syscall.RawConn
	rawErr  error
}

func (c *enhanceUDPConn) WaitReadFrom() (data []byte, put func(), addr net.Addr, err error) {
	c.initRaw.Do(func() { c.rawConn, c.rawErr = c.UDPConn.SyscallConn() })
	if c.rawErr != nil {
		return nil, nil, nil, c.rawErr
	}
	var readErr error
	err = c.rawConn.Read(func(fd uintptr) (done bool) {
		readBuf := pool.Get(pool.UDPBufferSize)
		put = func() {
			_ = pool.Put(readBuf)
		}
		var readFrom syscall.Sockaddr
		var readN int
		readN, _, _, readFrom, readErr = syscall.Recvmsg(int(fd), readBuf, nil, 0)
		if readN > 0 {
			data = readBuf[:readN]
		} else {
			put()
			put = nil
			data = nil
		}
		if readErr == syscall.EAGAIN {
			return false
		}
		if readFrom != nil {
			switch from := readFrom.(type) {
			case *syscall.SockaddrInet4:
				ip := from.Addr // copy from.Addr; ip escapes, so this line allocates 4 bytes
				addr = &net.UDPAddr{IP: ip[:], Port: from.Port}
			case *syscall.SockaddrInet6:
				ip := from.Addr // copy from.Addr; ip escapes, so this line allocates 16 bytes
				zone := ""
				if from.ZoneId != 0 {
					zone = strconv.FormatInt(int64(from.ZoneId), 10)
				}
				addr = &net.UDPAddr{IP: ip[:], Port: from.Port, Zone: zone}
			}
		}
		// udp should not convert readN == 0 to io.EOF
		//if readN == 0 {
		//	readErr = io.EOF
		//}
		return true
	})
	if err != nil {
		return
	}
	if readErr != nil {
		err = readErr
		return
	}
	return
}
