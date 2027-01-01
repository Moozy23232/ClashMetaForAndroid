package app

import (
	"net"
	"runtime"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

type tunTestAddr struct {
	proto string
	value string
}

func (a tunTestAddr) Network() string { return a.proto }
func (a tunTestAddr) String() string  { return a.value }

func testTunContext(t *testing.T) {
	t.Helper()
	old := PlatformVersion()
	ApplyPlatformVersion(29)
	ApplyTunContext(nil, nil)
	t.Cleanup(func() { ApplyTunContext(nil, nil); ApplyPlatformVersion(old) })
}

func TestTunCallbackArguments(t *testing.T) {
	testTunContext(t)
	src := tunTestAddr{"udp6", "[2001:db8::1]:3210"}
	dst := tunTestAddr{"udp6", "[2001:db8::2]:443"}
	MarkSocket(5)
	if QuerySocketUid(src, dst) != -1 {
		t.Fatal("missing owner")
	}
	var fd, calls int
	ApplyTunContext(func(n int) { fd = n }, nil)
	MarkSocket(21)
	if fd != 21 || QuerySocketUid(src, dst) != -1 {
		t.Fatal("mark only")
	}
	var protocol int
	ApplyTunContext(nil, func(n int, s, d string) int {
		calls++
		if n != protocol || s != src.value || d != dst.value {
			t.Fatal("unexpected callback arguments")
		}
		return 10001
	})
	MarkSocket(44)
	if fd != 21 {
		t.Fatal("stale mark callback")
	}
	for _, p := range []string{"udp", "udp4", "udp6", "tcp", "tcp4", "tcp6"} {
		src.proto = p
		protocol = syscall.IPPROTO_TCP
		if p[0] == 'u' {
			protocol = syscall.IPPROTO_UDP
		}
		src.value, dst.value = "192.0.2.1:3210", "192.0.2.2:443"
		if p == "udp6" || p == "tcp6" {
			src.value, dst.value = "[2001:db8::1]:3210", "[2001:db8::2]:443"
		}
		if QuerySocketUid(src, dst) != 10001 {
			t.Fatal("missing callback for ", p)
		}
	}
	src.proto = "other"
	if QuerySocketUid(src, dst) != -1 {
		t.Fatal("invalid protocol")
	}
	ApplyPlatformVersion(28)
	src.proto = "tcp4"
	// The pre-Q procfs path rejects this synthetic address type.
	if QuerySocketUid(src, dst) != -1 || calls != 6 {
		t.Fatal("unexpected JNI owner lookup")
	}
}

func TestTunCallbacksReplaceWhileInFlight(t *testing.T) {
	testTunContext(t)
	a := &net.UDPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 1025}
	b := &net.UDPAddr{IP: net.IPv4(192, 0, 2, 2), Port: 443}
	entered, release := make(chan struct{}), make(chan struct{})
	completed := make(chan int, 1)
	ApplyTunContext(nil, func(int, string, string) int { close(entered); <-release; return 10001 })
	go func() { completed <- QuerySocketUid(a, b) }()
	select {
	case <-entered:
	case <-time.After(3 * time.Second):
		close(release)
		t.Fatal("missing callback")
	}
	switched := make(chan [2]int, 1)
	go func() {
		ApplyTunContext(nil, nil)
		missing := QuerySocketUid(a, b)
		ApplyTunContext(nil, func(int, string, string) int { return 10002 })
		switched <- [2]int{missing, QuerySocketUid(a, b)}
	}()
	select {
	case result := <-switched:
		close(release)
		if old := <-completed; old != 10001 || result != [2]int{-1, 10002} {
			t.Fatal(old, result)
		}
	case <-time.After(3 * time.Second):
		close(release)
		<-switched
		t.Fatal("publication blocked on a callback")
	}
}

// Mark and owner requests can arrive on different goroutines while the
// service is stopping and starting. The two calls need not see the same
// session. Each must use a complete callback from a published context.
func TestTunCallbacksConcurrent(t *testing.T) {
	testTunContext(t)
	src := &net.TCPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 1025}
	dst := &net.TCPAddr{IP: net.IPv4(192, 0, 2, 2), Port: 443}
	var ready sync.WaitGroup
	var calls atomic.Int64
	start := make(chan struct{})
	var group sync.WaitGroup
	for i := 0; i < 4; i++ {
		group.Add(1)
		ready.Add(1)
		go func() {
			defer group.Done()
			ready.Done()
			<-start
			for i := 0; i < 128; i++ {
				MarkSocket(22)
				switch uid := QuerySocketUid(src, dst); uid {
				case -1, 10001, 10002:
				default:
					t.Errorf("unexpected owner %d", uid)
					return
				}
			}
		}()
	}
	ready.Wait()
	close(start)
	for i := 0; i < 96; i++ {
		uid := 10001 + i%2
		ApplyTunContext(func(fd int) {
			if fd != 22 {
				t.Error("descriptor changed")
			}
			calls.Add(1)
		}, func(int, string, string) int { return uid })
		runtime.Gosched()
		ApplyTunContext(nil, nil)
	}
	group.Wait()
	if calls.Load() > 4*128 {
		t.Fatal("duplicate socket callbacks")
	}
}
