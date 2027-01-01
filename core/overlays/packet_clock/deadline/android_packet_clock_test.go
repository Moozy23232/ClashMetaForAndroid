package deadline

import (
	"encoding/binary"
	"errors"
	"net"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/common/net/packet"
	"github.com/metacubex/sing/common/buf"
	M "github.com/metacubex/sing/common/metadata"
	N "github.com/metacubex/sing/common/network"
)

// Exercise the same wrapper reached by real routed packet reads.
type packetClock struct {
	*NetPacketConn
	*PipeDeadline
}

func newPacketClock() packetClock {
	c := NewNetPacketConn(nil).(*NetPacketConn)
	return packetClock{c, &c.pipeDeadline}
}

func (c packetClock) Set(t time.Time) {
	if err := c.SetReadDeadline(t); err != nil {
		panic(err)
	}
}

func assertWait(t *testing.T, d *packetClock, want bool) {
	t.Helper()
	select {
	case <-d.Wait():
		if !want {
			t.Fatal("premature deadline")
		}
	default:
		if want {
			t.Fatal("late deadline")
		}
	}
}

func TestAndroidPacketActivity(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		d := newPacketClock()
		original := d.Wait()
		d.Set(time.Now().Add(60 * time.Second))
		for i := 0; i < 9000; i++ {
			time.Sleep(10 * time.Millisecond)
			d.Set(time.Now().Add(60 * time.Second))
			if d.Wait() != original {
				t.Fatal("wait channel changed during transfer")
			}
			assertWait(t, &d, false)
		}
		time.Sleep(60*time.Second - time.Nanosecond)
		assertWait(t, &d, false)
		time.Sleep(time.Nanosecond)
		synctest.Wait()
		assertWait(t, &d, true)
		d.Set(time.Now().Add(2 * time.Second))
		if original == d.Wait() {
			t.Fatal("expired channel reused")
		}
		assertWait(t, &d, false)
		time.Sleep(2 * time.Second)
		synctest.Wait()
		assertWait(t, &d, true)
	})
}

func TestAndroidPacketShortenClearAndRearm(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		d := newPacketClock()
		first := d.Wait()
		d.Set(time.Now().Add(time.Hour))
		d.Set(time.Now().Add(time.Second))
		time.Sleep(time.Second)
		synctest.Wait()
		assertWait(t, &d, true)
		d.Set(time.Time{})
		if first == d.Wait() {
			t.Fatal("old waiters must remain completed")
		}
		d.Set(time.Now().Add(20 * time.Millisecond))
		d.Set(time.Time{})
		time.Sleep(2 * time.Hour)
		synctest.Wait()
		assertWait(t, &d, false)
		d.Set(time.Now().Add(time.Hour))
		d.Set(time.Now())
		assertWait(t, &d, true)
		d.Set(time.Now().Add(-time.Second))
		assertWait(t, &d, true)
		d.Set(time.Time{})
		time.Sleep(2 * time.Hour)
		synctest.Wait()
		assertWait(t, &d, false)
	})
}

func TestAndroidPacketTimerRenewal(t *testing.T) {
	d := newPacketClock()
	defer d.Set(time.Time{})
	d.Set(time.Now().Add(time.Hour))
	first := d.timer
	for i := 1; i <= 4096; i++ {
		d.Set(time.Now().Add(time.Duration(i) * time.Second))
		if d.timer != first || d.timer == nil {
			t.Fatal("active timer replaced")
		}
	}
}

func TestAndroidPacketConcurrentExpiry(t *testing.T) {
	d := newPacketClock()
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 256; j++ {
				d.Set(time.Now().Add(time.Microsecond))
				_ = d.Wait()
				d.Set(time.Now().Add(time.Millisecond))
				d.Set(time.Time{})
			}
		}()
	}
	wg.Wait()
	d.Set(time.Now().Add(-time.Millisecond))
	assertWait(t, &d, true)
	d.Set(time.Time{})
	assertWait(t, &d, false)
}

func BenchmarkAndroidPacketDeadline(b *testing.B) {
	d := newPacketClock()
	defer d.Set(time.Time{})
	d.Set(time.Now().Add(time.Minute))
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		d.Set(time.Now().Add(time.Minute))
	}
}

// Exercise the real runtime timer as well as the virtual clock. In Go's
// asynchronous timer compatibility mode synctest cannot start a bubble.
func TestAndroidPacketRealDeadline(t *testing.T) {
	d := newPacketClock()
	d.Set(time.Now().Add(100 * time.Millisecond))
	c := d.Wait()
	d.Set(time.Now().Add(time.Hour))
	select {
	case <-c:
		t.Fatal("renewing a live deadline fired the old callback")
	case <-time.After(150 * time.Millisecond):
	}
	d.Set(time.Now().Add(4 * time.Millisecond))
	select {
	case <-c:
	case <-time.After(3 * time.Second):
		t.Fatal("shorter deadline not observed")
	}
	d.Set(time.Time{})
	if d.Wait() == c {
		t.Fatal("expired channel reused")
	}
	d.Set(time.Now().Add(5 * time.Millisecond))
	d.Set(time.Time{})
	time.Sleep(15 * time.Millisecond)
	assertWait(t, &d, false)
}

// A single underlying packet can be outstanding past the wrapper deadline.
// Neither the timeout nor the subsequent renewal may lose or replay it.
type gateConn struct {
	net.PacketConn
	in       chan byte
	deadline chan time.Time
}

func newGate() *gateConn                              { return &gateConn{in: make(chan byte), deadline: make(chan time.Time, 4)} }
func (c *gateConn) SetReadDeadline(d time.Time) error { c.deadline <- d; return nil }
func (c *gateConn) ReadFrom(p []byte) (int, net.Addr, error) {
	x, ok := <-c.in
	if !ok {
		return 0, nil, net.ErrClosed
	}
	p[0] = x
	return 1, &net.UDPAddr{Port: int(x)}, nil
}
func (c *gateConn) Close() error { close(c.in); return nil }

type singGate struct{ *gateConn }

func (c *singGate) ReadPacket(b *buf.Buffer) (M.Socksaddr, error) {
	x, ok := <-c.in
	if !ok {
		return M.Socksaddr{}, net.ErrClosed
	}
	err := b.WriteByte(x)
	return M.Socksaddr{Port: uint16(x)}, err
}
func (c *singGate) WritePacket(*buf.Buffer, M.Socksaddr) error { panic("unexpected write") }

func (c *singGate) InitializeReadWaiter(N.ReadWaitOptions) bool { return false }
func (c *singGate) WaitReadPacket() (*buf.Buffer, M.Socksaddr, error) {
	b := buf.NewSize(32)
	addr, err := c.ReadPacket(b)
	if err != nil {
		b.Release()
		return nil, addr, err
	}
	return b, addr, nil
}

func TestAndroidPacketPendingRead(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	for _, kind := range []string{"plain", "enhanced", "sing", "waiter"} {
		t.Run(kind, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				g := newGate()
				c := NewNetPacketConn(g)
				read := func() (int, error) {
					var p [1]byte
					_, _, e := c.ReadFrom(p[:])
					return int(p[0]), e
				}
				switch kind {
				case "enhanced":
					pc := NewEnhancePacketConn(packet.NewEnhancePacketConn(g))
					c = pc
					read = func() (int, error) {
						p, put, _, e := pc.WaitReadFrom()
						if put != nil {
							defer put()
						}
						if e != nil {
							return 0, e
						}
						return int(p[0]), nil
					}
				case "waiter":
					pc := NewSingPacketConn(&singGate{g}).(*SingPacketConn)
					c = pc
					waiter, ok := pc.CreateReadWaiter()
					if !ok {
						t.Fatal("missing waiter")
					}
					waiter.InitializeReadWaiter(N.ReadWaitOptions{})
					read = func() (int, error) {
						b, a, e := waiter.WaitReadPacket()
						if b != nil {
							defer b.Release()
						}
						if e == nil && (b == nil || b.Len() != 1 || int(b.Bytes()[0]) != int(a.Port)) {
							return 0, errors.New("unexpected waiter payload")
						}
						return int(a.Port), e
					}
				case "sing":
					// Follow the same writer lock and deadline wrappers as outbound.NewPacketConn.
					pc := NewEnhancePacketConn(packet.NewThreadSafePacketConn(&singGate{g})).(packet.EnhanceSingPacketConn)
					c = pc
					read = func() (int, error) {
						b := buf.NewSize(32)
						defer b.Release()
						a, e := pc.ReadPacket(b)
						if e == nil && (b.Len() != 1 || int(b.Bytes()[0]) != int(a.Port)) {
							return 0, errors.New("unexpected sing payload")
						}
						return int(a.Port), e
					}
				}
				set := func(d time.Time) {
					t.Helper()
					if e := c.SetReadDeadline(d); e != nil {
						t.Fatal(e)
					}
				}
				done := make(chan error, 1)
				set(time.Now().Add(3 * time.Second))
				go func() { _, e := read(); done <- e }()
				synctest.Wait()
				set(time.Now().Add(8 * time.Second))
				time.Sleep(4 * time.Second)
				synctest.Wait()
				if len(done) != 0 {
					t.Fatal("original deadline fired during renewal")
				}
				set(time.Now().Add(100 * time.Millisecond))
				if err := <-done; !errors.Is(err, os.ErrDeadlineExceeded) {
					t.Fatal(err)
				}
				set(time.Time{})
				g.in <- 23
				synctest.Wait()
				if n, e := read(); n != 23 || e != nil {
					t.Fatal(n, e)
				}
				set(time.Now().Add(time.Hour))
				go func() { g.in <- 19 }()
				if n, e := read(); n != 19 || e != nil {
					t.Fatal(n, e)
				}
				go func() { _, e := read(); done <- e }()
				synctest.Wait()
				if e := c.Close(); e != nil {
					t.Fatal(e)
				}
				if e := <-done; !errors.Is(e, net.ErrClosed) {
					t.Fatal(e)
				}
				set(time.Time{})
				if len(g.deadline) != 0 {
					t.Fatal("wrapped deadline escaped to underlying reader")
				}
			})
		})
	}
}

func TestAndroidPacketInFlightDirectRead(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		g := newGate()
		c := NewNetPacketConn(g).(*NetPacketConn)
		if !c.ReaderReplaceable() {
			t.Fatal("reader should initially delegate")
		}
		d := time.Now().Add(time.Minute)
		_ = c.SetReadDeadline(d)
		if c.ReaderReplaceable() {
			t.Fatal("active timer must not be bypassed")
		}
		_ = c.SetReadDeadline(time.Time{})
		go func() { _, _, _ = c.ReadFrom(make([]byte, 1)) }()
		synctest.Wait()
		for _, want := range []time.Time{d, time.Time{}, time.Now()} {
			_ = c.SetReadDeadline(want)
			if got := <-g.deadline; !got.Equal(want) {
				t.Fatal(got, want)
			}
		}
		if c.pipeDeadline.timer != nil || !c.disablePipe.Load() {
			t.Fatal("unexpected local deadline during native read")
		}
		g.Close()
	})
}

func TestAndroidPacketStreamIsolation(t *testing.T) {
	d := MakePipeDeadline()
	defer d.Set(time.Time{})
	d.Set(time.Now().Add(time.Hour))
	first := d.timer
	d.Set(time.Now().Add(time.Minute))
	if d.timer == first {
		t.Fatal("ordinary streams should keep their original timer behavior")
	}
}

// Observe real buf.Buffer releases at the allocator boundary. Caller buffers
// below are unmanaged, so each Get/Put belongs to a single queued datagram.
type packetAllocator struct {
	gets, puts int
	owned      []byte
}

func (a *packetAllocator) Get(n int) []byte {
	if a.owned != nil {
		panic("second read before releasing the previous packet")
	}
	a.gets++
	a.owned = make([]byte, n)
	return a.owned
}

func (a *packetAllocator) Put(b []byte) error {
	if len(b) == 0 || len(a.owned) != len(b) || &a.owned[0] != &b[0] {
		return errors.New("unexpected packet release")
	}
	for i := range b {
		b[i] = 0xee
	}
	a.puts++
	a.owned = nil
	return nil
}

type delayedResult struct {
	data string
	port uint16
	err  error
}
type delayedSing struct {
	*singGate
	frames chan delayedResult
}

func (c *delayedSing) ReadPacket(b *buf.Buffer) (M.Socksaddr, error) {
	f := <-c.frames
	if n, err := b.Write([]byte(f.data)); err != nil || n != len(f.data) {
		panic("fixture was truncated before delivery")
	}
	return M.Socksaddr{Port: f.port}, f.err
}

func TestAndroidPacketSmallerRetry(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	fault := errors.New("read after timeout")
	for _, tc := range []struct {
		name, data, want string
		err              error
	}{
		{"truncated", "abcdefgh", "abc", nil},
		{"data_with_error", "abcdef", "abc", fault},
		{"error_only", "", "", fault},
		{"empty", "", "", nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				tracker := new(packetAllocator)
				old := buf.DefaultAllocator
				buf.DefaultAllocator = tracker
				defer func() { buf.DefaultAllocator = old }()
				g := &delayedSing{&singGate{newGate()}, make(chan delayedResult, 1)}
				pc := NewEnhancePacketConn(packet.NewThreadSafePacketConn(g)).(packet.EnhanceSingPacketConn)
				defer pc.Close()
				set := func(d time.Time) {
					t.Helper()
					if e := pc.SetReadDeadline(d); e != nil {
						t.Fatal(e)
					}
				}
				defer set(time.Time{})
				set(time.Now().Add(time.Second))
				original := buf.With(make([]byte, 32))
				if _, err := pc.ReadPacket(original); !errors.Is(err, os.ErrDeadlineExceeded) {
					t.Fatal(err)
				}
				synctest.Wait()
				if original.Len() != 0 || len(tracker.owned) != 32 || tracker.puts != 0 {
					t.Fatal("incorrect pending read")
				}
				set(time.Time{})
				g.frames <- delayedResult{tc.data, 53, tc.err}
				synctest.Wait()
				if tracker.puts != 0 {
					t.Fatal("released before delivery")
				}
				// Three writable bytes remain. Preserve the caller's leading byte.
				retry := buf.With(make([]byte, 4))
				if err := retry.WriteByte('>'); err != nil {
					t.Fatal(err)
				}
				addr, err := pc.ReadPacket(retry)
				if addr.Port != 53 || err != tc.err || string(retry.Bytes()) != ">"+tc.want {
					t.Fatal(addr, err, retry.Bytes())
				}
				if tracker.gets != 1 || tracker.puts != 1 || tracker.owned != nil {
					t.Fatal("late result not released exactly once")
				}
				set(time.Now().Add(time.Second))
				g.frames <- delayedResult{"next", 443, nil}
				next := buf.With(make([]byte, 8))
				addr, err = pc.ReadPacket(next)
				if addr.Port != 443 || err != nil || string(next.Bytes()) != "next" {
					t.Fatal("old data replayed", addr, err, next.Bytes())
				}
				if tracker.gets != 2 || tracker.puts != 2 || tracker.owned != nil {
					t.Fatal("next result ownership mismatch")
				}
			})
		})
	}
}

// Every upstream read owns a separate datagram and (for enhanced reads)
// an explicit release. An unused read is observable even if callers all
// appeared to succeed and no race is reported by the Go runtime.
type readSequence struct {
	net.PacketConn
	calls, puts, duplicates atomic.Int32
}

func (s *readSequence) ReadFrom(b []byte) (int, net.Addr, error) {
	id := s.calls.Add(1)
	binary.BigEndian.PutUint32(b, uint32(id))
	return 4, &net.UDPAddr{Port: int(id)}, nil
}
func (s *readSequence) WaitReadFrom() ([]byte, func(), net.Addr, error) {
	var released atomic.Bool
	p := make([]byte, 4)
	_, a, e := s.ReadFrom(p)
	return p, func() {
		if released.Swap(true) {
			s.duplicates.Add(1)
		}
		s.puts.Add(1)
	}, a, e
}
func (s *readSequence) ReadPacket(b *buf.Buffer) (M.Socksaddr, error) {
	_, addr, err := s.ReadFrom(b.Extend(4))
	return M.Socksaddr{Port: uint16(addr.(*net.UDPAddr).Port)}, err
}
func (s *readSequence) WritePacket(*buf.Buffer, M.Socksaddr) error  { panic("unexpected write") }
func (s *readSequence) InitializeReadWaiter(N.ReadWaitOptions) bool { return false }
func (s *readSequence) WaitReadPacket() (*buf.Buffer, M.Socksaddr, error) {
	b := buf.NewSize(4)
	a, e := s.ReadPacket(b)
	return b, a, e
}

func TestAndroidPacketReaderOwnership(t *testing.T) {
	kinds := []string{"plain", "enhanced", "sing", "waiter"}
	for _, kind := range append(kinds, "mixed") {
		t.Run(kind, func(t *testing.T) {
			const readers, rounds = 12, 80
			raw := new(readSequence)
			c := NewNetPacketConn(raw).(*EnhanceSingPacketConn)
			waiter, ok := c.CreateReadWaiter()
			if !ok {
				t.Fatal("missing waiter")
			}
			waiter.InitializeReadWaiter(N.ReadWaitOptions{})
			if err := c.SetReadDeadline(time.Now().Add(3 * time.Second)); err != nil {
				t.Fatal(err)
			}
			defer c.SetReadDeadline(time.Time{})
			check := func(p []byte, id int) int {
				if len(p) != 4 || int(binary.BigEndian.Uint32(p)) != id {
					return 0
				}
				return id
			}
			read := func(kind string) int {
				switch kind {
				case "enhanced":
					p, release, a, e := c.WaitReadFrom()
					if release != nil {
						defer release()
					}
					if e != nil || release == nil {
						return 0
					}
					return check(p, a.(*net.UDPAddr).Port)
				case "sing":
					b := buf.NewSize(4)
					defer b.Release()
					a, e := c.ReadPacket(b)
					if e != nil {
						return 0
					}
					return check(b.Bytes(), int(a.Port))
				case "waiter":
					b, a, e := waiter.WaitReadPacket()
					if b != nil {
						defer b.Release()
					}
					if e != nil || b == nil {
						return 0
					}
					return check(b.Bytes(), int(a.Port))
				default:
					var p [4]byte
					n, a, e := c.ReadFrom(p[:])
					if e != nil {
						return 0
					}
					return check(p[:n], a.(*net.UDPAddr).Port)
				}
			}
			var group sync.WaitGroup
			start := make(chan struct{})
			ids := make(chan int, readers*rounds)
			for i := 0; i < readers; i++ {
				group.Add(1)
				method := kind
				if kind == "mixed" {
					method = kinds[i%len(kinds)]
				}
				go func() {
					defer group.Done()
					<-start
					for j := 0; j < rounds; j++ {
						ids <- read(method)
					}
				}()
			}
			close(start)
			group.Wait()
			close(ids)
			seen := make(map[int]bool)
			for id := range ids {
				if id > 0 && id <= readers*rounds {
					seen[id] = true
				}
			}
			var wantPuts int32
			switch kind {
			case "enhanced":
				wantPuts = readers * rounds
			case "mixed":
				wantPuts = int32(readers * rounds / len(kinds))
			}
			if len(seen) != readers*rounds || raw.calls.Load() != readers*rounds ||
				raw.duplicates.Load() != 0 || raw.puts.Load() != wantPuts {
				t.Fatalf("issued %d, delivered %d/%d, released %d/%d, duplicates %d",
					raw.calls.Load(), len(seen), readers*rounds, raw.puts.Load(), wantPuts, raw.duplicates.Load())
			}
		})
	}
}

func TestAndroidPacketOverlappingDirectReads(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		g := newGate()
		defer g.Close()
		c := NewNetPacketConn(g).(*NetPacketConn)
		defer c.SetReadDeadline(time.Time{})
		done := make(chan struct{}, 2)
		for j := 0; j < 2; j++ {
			go func() {
				var p [1]byte
				_, _, _ = c.ReadFrom(p[:])
				done <- struct{}{}
			}()
		}
		synctest.Wait()
		g.in <- 9
		<-done
		synctest.Wait()
		d := time.Now().Add(time.Minute)
		if e := c.SetReadDeadline(d); e != nil {
			t.Fatal(e)
		}
		select {
		case got := <-g.deadline:
			if got != d {
				t.Fatal(got)
			}
		default:
			t.Fatal("the other native read is still blocked but the deadline was not delegated")
		}
	})
}

// Run on a host with a local IPv4 loopback device. No external address or
// network service is contacted. The deterministic fixture above also checks
// the number of socket reads, which a real UDP socket cannot expose.
func TestAndroidPacketLoopbackBurst(t *testing.T) {
	if os.Getenv("CMFA_PACKET_LOOPBACK") != "1" {
		t.Skip("opt-in loopback test")
	}
	for _, kind := range []string{"plain", "enhanced"} {
		t.Run(kind, func(t *testing.T) {
			const count = 24
			bind := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)}
			receiver, e := net.ListenUDP("udp4", bind)
			if e != nil {
				t.Fatal(e)
			}
			defer receiver.Close()
			sender, e := net.ListenUDP("udp4", bind)
			if e != nil {
				t.Fatal(e)
			}
			defer sender.Close()
			var pc net.PacketConn = receiver
			if kind == "enhanced" {
				pc = packet.NewEnhancePacketConn(receiver)
			}
			c := NewNetPacketConn(pc)
			if e = c.SetReadDeadline(time.Now().Add(300 * time.Millisecond)); e != nil {
				t.Fatal(e)
			}
			defer c.SetReadDeadline(time.Time{})
			var ready sync.WaitGroup
			ready.Add(count)
			start := make(chan struct{})
			ids := make(chan byte, count)
			for i := 0; i < count; i++ {
				go func() {
					ready.Done()
					<-start
					var id byte
					if kind == "plain" {
						var buf [1]byte
						if n, _, err := c.ReadFrom(buf[:]); n == 1 && err == nil {
							id = buf[0]
						}
					} else {
						buf, put, _, err := c.(*EnhancePacketConn).WaitReadFrom()
						if err == nil && len(buf) == 1 {
							id = buf[0]
						}
						if put != nil {
							put()
						}
					}
					ids <- id
				}()
			}
			ready.Wait()
			close(start)
			time.Sleep(10 * time.Millisecond)
			for id := byte(1); id <= count; id++ {
				if _, e := sender.WriteToUDP([]byte{id}, receiver.LocalAddr().(*net.UDPAddr)); e != nil {
					t.Fatal(e)
				}
			}
			// Bound the prior implementation's uninterruptible second receive too.
			stop := time.AfterFunc(450*time.Millisecond, func() { _ = receiver.Close() })
			defer stop.Stop()
			limit := time.After(time.Second * 3)
			seen := map[byte]bool{}
			for i := 0; i < count; i++ {
				select {
				case id := <-ids:
					if id > 0 && id <= count {
						seen[id] = true
					}
				case <-limit:
					t.Fatal("reader still pending after closing the socket")
				}
			}
			if len(seen) != count {
				t.Fatalf("delivered %d distinct datagrams out of %d", len(seen), count)
			}
		})
	}
}
