package udp

import (
	"net"
	"sync"
	"testing"
)

type failingPacketConn struct {
	net.PacketConn
}

func (failingPacketConn) ReadFrom([]byte) (int, net.Addr, error) {
	return 0, nil, net.ErrClosed
}

func TestRecvRoutineReturnsBufferOnReadError(t *testing.T) {
	const iters = 64
	misses := 0
	c := &ObfsUDPHopClientPacketConn{
		recvQueue: make(chan *udpPacket, 1),
		bufPool: sync.Pool{
			New: func() any {
				misses++
				return make([]byte, 2048)
			},
		},
	}
	c.bufPool.Put(make([]byte, 2048))
	for i := 0; i < iters; i++ {
		c.recvRoutine(failingPacketConn{})
	}
	// Under -race, Go's sync.Pool randomly drops ~25% of Put() calls; without Put(), misses == iters.
	if misses >= 48 {
		t.Fatalf("expected pooled buffer reuse on ReadFrom error, got %d/%d misses", misses, iters)
	}
}
