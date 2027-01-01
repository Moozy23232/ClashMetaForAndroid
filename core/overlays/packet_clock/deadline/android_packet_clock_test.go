package deadline

import (
	"errors"
	"net"
	"os"
	"sync"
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
