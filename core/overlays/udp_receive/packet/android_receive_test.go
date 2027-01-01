//go:build !windows

package packet

import (
	"bytes"
	"errors"
	"fmt"
	"net"
	"os"
	"runtime"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/pool"
)

func udpPair(t testing.TB, network string) (EnhancePacketConn, *net.UDPConn, *net.UDPAddr) {
	t.Helper()
	ip := net.IPv4(127, 0, 0, 1)
	if network == "udp6" {
		ip = net.IPv6loopback
	}
	in, e := net.ListenUDP(network, &net.UDPAddr{IP: ip})
	if e != nil && network == "udp6" {
		t.Skipf("no IPv6 loopback: %v", e)
	}
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { in.Close() })
	out, e := net.DialUDP(network, nil, in.LocalAddr().(*net.UDPAddr))
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { out.Close() })
	if e = in.SetReadDeadline(time.Now().Add(5 * time.Second)); e != nil {
		t.Fatal(e)
	}
	return NewEnhancePacketConn(in), out, out.LocalAddr().(*net.UDPAddr)
}

func TestAndroidPacketOwnership(t *testing.T) {
	for _, network := range []string{"udp4", "udp6"} {
		t.Run(network, func(t *testing.T) {
			c, peer, source := udpPair(t, network)
			var kept []byte
			var old *net.UDPAddr
			for i, n := range []int{1472, 0, 1, 1200, pool.UDPBufferSize, pool.UDPBufferSize + 17, 0, 3} {
				v := bytes.Repeat([]byte{byte(30 + i)}, n)
				if m, e := peer.Write(v); e != nil || m != n {
					t.Fatalf("send %d: %v", n, e)
				}
				got, put, addr, e := c.WaitReadFrom()
				if e != nil {
					t.Fatal(e)
				}
				if n > pool.UDPBufferSize {
					v = v[:pool.UDPBufferSize]
				}
				if !bytes.Equal(got, v) {
					t.Fatalf("read %d, want %d", len(got), len(v))
				}
				from, ok := addr.(*net.UDPAddr)
				if !ok || from.AddrPort() != source.AddrPort() {
					t.Fatal("wrong datagram address")
				}
				if n == 0 {
					if got != nil || put != nil {
						t.Fatal("empty datagram owns a buffer")
					}
					continue
				}
				if put == nil {
					t.Fatal("missing buffer release")
				}
				if i == 0 {
					kept, old = got, from
					defer put()
				} else {
					put()
				}
			}
			runtime.GC()
			if !bytes.Equal(kept, bytes.Repeat([]byte{30}, 1472)) || old.AddrPort() != source.AddrPort() {
				t.Fatal("result aliased a later receive")
			}
		})
	}
}

func TestAndroidPacketReadDeadlineAndClose(t *testing.T) {
	c, peer, _ := udpPair(t, "udp4")
	if e := c.SetReadDeadline(time.Now().Add(-time.Second)); e != nil {
		t.Fatal(e)
	}
	data, put, addr, e := c.WaitReadFrom()
	if !errors.Is(e, os.ErrDeadlineExceeded) || data != nil || put != nil || addr != nil {
		t.Fatalf("deadline: %v", e)
	}
	if e := c.SetReadDeadline(time.Now().Add(5 * time.Second)); e != nil {
		t.Fatal(e)
	}
	if _, e := peer.Write([]byte("back")); e != nil {
		t.Fatal(e)
	}
	data, put, _, e = c.WaitReadFrom()
	if e != nil || put == nil || string(data) != "back" {
		t.Fatalf("after reset: %v", e)
	}
	put()
	if e := c.Close(); e != nil {
		t.Fatal(e)
	}
	data, put, addr, e = c.WaitReadFrom()
	if !errors.Is(e, net.ErrClosed) || data != nil || put != nil || addr != nil {
		t.Fatalf("closed: %v", e)
	}
}

func TestAndroidPacketConcurrentFirstRead(t *testing.T) {
	const readers = 24
	c, peer, source := udpPair(t, "udp4")
	start := make(chan struct{})
	seen := make(chan int, readers)
	var ready, finished sync.WaitGroup
	ready.Add(readers)
	finished.Add(readers)
	defer finished.Wait()
	for i := 0; i < readers; i++ {
		go func() {
			defer finished.Done()
			ready.Done()
			<-start
			b, put, addr, err := c.WaitReadFrom()
			if put != nil {
				defer put()
			}
			if err != nil || put == nil || len(b) != 1 || addr == nil || addr.String() != source.String() {
				seen <- -1
				return
			}
			seen <- int(b[0])
		}()
	}
	ready.Wait()
	close(start)
	for i := 0; i < readers; i++ {
		if _, err := peer.Write([]byte{byte(i)}); err != nil {
			t.Fatal(err)
		}
	}
	mask := uint64(0)
	for i := 0; i < readers; i++ {
		n := <-seen
		if n < 0 || n >= readers || mask&(1<<n) != 0 {
			t.Fatalf("invalid concurrent result %d", n)
		}
		mask |= 1 << n
	}
}

type androidReadPool struct {
	pool.Allocator
	live     atomic.Int32
	returned chan struct{}
}

func (a *androidReadPool) Get(n int) []byte { a.live.Add(1); return a.Allocator.Get(n) }
func (a *androidReadPool) Put(b []byte) error {
	a.live.Add(-1)
	select {
	case a.returned <- struct{}{}:
	default:
	}
	return a.Allocator.Put(b)
}

func TestAndroidNoPayloadHeldAcrossPoll(t *testing.T) {
	c, _, _ := udpPair(t, "udp4")
	a := &androidReadPool{Allocator: pool.DefaultAllocator, returned: make(chan struct{}, 1)}
	pool.DefaultAllocator = a
	defer func() { pool.DefaultAllocator = a.Allocator }()
	end := make(chan error, 1)
	go func() {
		_, put, _, e := c.WaitReadFrom()
		if put != nil {
			put()
		}
		end <- e
	}()
	select {
	case <-a.returned:
		if n := a.live.Load(); n != 0 {
			t.Errorf("held %d buffers after EAGAIN", n)
		}
	case <-time.After(3 * time.Second):
		t.Error("no EAGAIN release before socket readiness")
	}
	if err := c.Close(); err != nil {
		t.Error(err)
	}
	if err := <-end; !errors.Is(err, net.ErrClosed) || a.live.Load() != 0 {
		t.Fatalf("close during wait: %v", err)
	}
}

func BenchmarkAndroidUDPReceive(b *testing.B) {
	for _, n := range []int{48, 1200, 4000} {
		b.Run(fmt.Sprint(n), func(b *testing.B) {
			c, peer, _ := udpPair(b, "udp4")
			payload := make([]byte, n)
			b.ReportAllocs()
			b.SetBytes(int64(n))
			b.ResetTimer()
			if e := c.SetReadDeadline(time.Now().Add(time.Minute)); e != nil {
				b.Fatal(e)
			}
			for i := 0; i < b.N; i++ {
				if _, e := peer.Write(payload); e != nil {
					b.Fatal(e)
				}
				dat, put, _, e := c.WaitReadFrom()
				if e != nil || put == nil || len(dat) != n {
					b.Fatal("read")
				}
				put()
			}
		})
	}
}

// A caller may retain the returned address after releasing the payload.
// Alternate senders so reusing address storage cannot pass unnoticed.
func TestAndroidPacketAddressOutlivesPayload(t *testing.T) {
	c, first, source := udpPair(t, "udp4")
	second, err := net.DialUDP("udp4", nil, c.LocalAddr().(*net.UDPAddr))
	if err != nil {
		t.Fatal(err)
	}
	defer second.Close()
	read := func(sender *net.UDPConn) *net.UDPAddr {
		t.Helper()
		if _, err := sender.Write([]byte{1}); err != nil {
			t.Fatal(err)
		}
		_, put, addr, err := c.WaitReadFrom()
		if err != nil || put == nil {
			t.Fatalf("read failed: %v", err)
		}
		put()
		return addr.(*net.UDPAddr)
	}
	saved := read(first)
	other := read(second)
	if saved.AddrPort() != source.AddrPort() || saved.Port == other.Port || other.AddrPort() != second.LocalAddr().(*net.UDPAddr).AddrPort() {
		t.Fatal("address or port was reused across senders")
	}
}
