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

// A RawConn may park before data is available. Keep the callback's
// arguments together, without reserving a UDP buffer for the entire wait.
type udpRead struct {
	receive func(uintptr) bool
	data    []byte
	from    syscall.Sockaddr
	err     error
}

var udpReads = sync.Pool{New: func() any {
	r := new(udpRead)
	// Keep a single method value. Passing a new closure to RawConn.Read
	// on every packet makes the captured return slots escape.
	r.receive = r.recv
	return r
}}

func (r *udpRead) recv(fd uintptr) bool {
	buf := pool.Get(pool.UDPBufferSize)
	n, _, _, from, err := syscall.Recvmsg(int(fd), buf, nil, 0)
	if n > 0 {
		r.data = buf[:n]
	} else {
		_ = pool.Put(buf)
	}
	if err == syscall.EAGAIN {
		return false
	}
	r.err, r.from = err, from
	return true
}

func (c *enhanceUDPConn) WaitReadFrom() (data []byte, put func(), addr net.Addr, err error) {
	c.initRaw.Do(func() { c.rawConn, c.rawErr = c.UDPConn.SyscallConn() })
	if c.rawErr != nil {
		return nil, nil, nil, c.rawErr
	}
	r := udpReads.Get().(*udpRead)
	err = c.rawConn.Read(r.receive)
	data = r.data
	from := r.from
	if err == nil {
		err = r.err
	}
	// Fully detach the result. Neither the application nor the buffer
	// release function borrows the pooled read state.
	r.err, r.from, r.data = nil, nil, nil
	udpReads.Put(r)
	if data != nil {
		// Match the original request size even for a short payload.
		buf := data[:pool.UDPBufferSize]
		put = func() { _ = pool.Put(buf) }
	}
	// Recvmsg returns an independent Sockaddr. Keep the original IP
	// width and the upstream numeric IPv6 scope identifier.
	switch a := from.(type) {
	case *syscall.SockaddrInet4:
		addr = &net.UDPAddr{IP: a.Addr[:], Port: a.Port}
	case *syscall.SockaddrInet6:
		zone := ""
		if a.ZoneId != 0 {
			zone = strconv.FormatInt(int64(a.ZoneId), 10)
		}
		addr = &net.UDPAddr{IP: a.Addr[:], Port: a.Port, Zone: zone}
	}
	return
}
