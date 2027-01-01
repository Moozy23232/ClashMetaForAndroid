package deadline

import (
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

var terminalCloseErr = errors.New("fixture underlying close result")

type terminalGate struct {
	net.PacketConn
	entered, finish     chan struct{}
	calls, puts, closes atomic.Int32
}

func newTerminalGate() *terminalGate {
	return &terminalGate{entered: make(chan struct{}), finish: make(chan struct{})}
}
func (g *terminalGate) WaitReadFrom() ([]byte, func(), net.Addr, error) {
	g.calls.Add(1)
	close(g.entered)
	<-g.finish
	return []byte{7}, func() { g.puts.Add(1) }, &net.UDPAddr{Port: 7}, nil
}
func (g *terminalGate) ReadFrom(p []byte) (int, net.Addr, error) {
	b, put, a, e := g.WaitReadFrom()
	if put != nil {
		defer put()
	}
	return copy(p, b), a, e
}
func (g *terminalGate) Close() error { g.closes.Add(1); return terminalCloseErr }
func TestAndroidTerminalLate(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	for _, scenario := range []string{"queued", "late", "inflight"} {
		t.Run(scenario, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				g := newTerminalGate()
				c := NewEnhancePacketConn(g)
				finished := false
				defer func() {
					if !finished {
						close(g.finish)
					}
				}()
				d := time.Now().Add(time.Millisecond)
				if scenario == "inflight" {
					d = time.Now().Add(time.Hour)
				}
				if e := c.SetReadDeadline(d); e != nil {
					t.Fatal(e)
				}
				done := make(chan error, 1)
				go func() {
					_, put, _, e := c.WaitReadFrom()
					if put != nil {
						put()
					}
					done <- e
				}()
				<-g.entered
				if scenario != "inflight" {
					if e := <-done; !errors.Is(e, os.ErrDeadlineExceeded) {
						t.Fatal(e)
					}
				}
				if scenario == "queued" {
					close(g.finish)
					finished = true
					synctest.Wait()
					if g.puts.Load() != 0 {
						t.Fatal("released before close")
					}
				}
				closeDone := make(chan error, 1)
				go func() { closeDone <- c.Close() }()
				synctest.Wait()
				select {
				case e := <-closeDone:
					if e != terminalCloseErr {
						t.Error(e)
					}
				default:
					t.Error("Close waited for blocked underlying read")
				}
				if scenario == "inflight" {
					select {
					case e := <-done:
						if !errors.Is(e, net.ErrClosed) {
							t.Error(e)
						}
					default:
						t.Error("reader remained blocked after terminal close")
					}
				}
				if !finished {
					close(g.finish)
					finished = true
					synctest.Wait()
				}
				if g.puts.Load() != 1 || g.calls.Load() != 1 || g.closes.Load() != 1 {
					t.Errorf("close ownership puts/calls/closes=%d/%d/%d", g.puts.Load(), g.calls.Load(), g.closes.Load())
				}
				if e := c.Close(); e != terminalCloseErr || g.closes.Load() != 2 || g.puts.Load() != 1 {
					t.Errorf("second explicit close not preserved: %v, close=%d put=%d", e, g.closes.Load(), g.puts.Load())
				}
			})
		})
	}
}
func TestAndroidTerminalClaimed(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		g := newTerminalGate()
		c := NewEnhancePacketConn(g)
		_ = c.SetReadDeadline(time.Now().Add(time.Hour))
		result := make(chan func(), 1)
		go func() {
			b, p, a, e := c.WaitReadFrom()
			if len(b) != 1 || b[0] != 7 || a == nil || e != nil {
				p = nil
			}
			result <- p
		}()
		<-g.entered
		close(g.finish)
		p := <-result
		if p == nil {
			t.Fatal("failed to claim result")
		}
		if e := c.Close(); e != terminalCloseErr || g.puts.Load() != 0 {
			t.Fatal("claimed caller-owned result was released by close", e)
		}
		p()
		if g.puts.Load() != 1 {
			t.Fatal(g.puts.Load())
		}
		_ = c.Close()
		if g.puts.Load() != 1 {
			t.Fatal("double put")
		}
	})
}
func TestAndroidTerminalTimers(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, func(t *testing.T) {
		const n = 128
		live, before, after, rearmed := 0, 0, 0, 0
		channels := make([]chan struct{}, 0, n)
		for i := 0; i < n; i++ {
			g := newTerminalGate()
			c := NewEnhancePacketConn(g).(*EnhancePacketConn)
			_ = c.SetReadDeadline(time.Now().Add(time.Minute))
			ch := c.pipeDeadline.Wait()
			channels = append(channels, ch)
			if e := c.Close(); e != terminalCloseErr {
				t.Fatal(e)
			}
			if c.pipeDeadline.timer != nil {
				live++
			}
			if isClosedChan(ch) {
				before++
			}
		}
		time.Sleep(time.Minute)
		synctest.Wait()
		for _, ch := range channels {
			if isClosedChan(ch) {
				after++
			}
		}
		for i := 0; i < n; i++ {
			c := NewEnhancePacketConn(newTerminalGate()).(*EnhancePacketConn)
			_ = c.Close()
			if e := c.SetReadDeadline(time.Now().Add(time.Minute)); e != nil {
				t.Fatal(e)
			}
			if c.pipeDeadline.timer != nil {
				rearmed++
			}
			_ = c.SetReadDeadline(time.Time{})
		}
		t.Logf("live=%d immediate=%d after=%d rearmed=%d", live, before, after, rearmed)
		if live != 0 || before != n || after != n || rearmed != 0 {
			t.Error("terminal timers not canceled")
		}
	})
}

type terminalSocketGate struct {
	packet.EnhancePacketConn
	entered, release chan struct{}
	puts             atomic.Int32
}

func (g *terminalSocketGate) WaitReadFrom() ([]byte, func(), net.Addr, error) {
	b, p, a, e := g.EnhancePacketConn.WaitReadFrom()
	if p == nil || e != nil {
		return b, p, a, e
	}
	close(g.entered)
	<-g.release
	return b, func() { g.puts.Add(1); p() }, a, e
}
func TestAndroidTerminalLoopback(t *testing.T) {
	if os.Getenv("CMFA_PACKET_LOOPBACK") != "1" {
		t.Skip("opt-in loopback test")
	}
	r, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if e != nil {
		t.Fatal(e)
	}
	defer r.Close()
	s, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if e != nil {
		t.Fatal(e)
	}
	defer s.Close()
	g := &terminalSocketGate{EnhancePacketConn: packet.NewEnhancePacketConn(r), entered: make(chan struct{}), release: make(chan struct{})}
	c := NewEnhancePacketConn(g)
	released := false
	defer func() {
		if !released {
			close(g.release)
		}
	}()
	_ = c.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
	done := make(chan error, 1)
	go func() {
		_, p, _, e := c.WaitReadFrom()
		if p != nil {
			p()
		}
		done <- e
	}()
	if _, e = s.WriteToUDP([]byte{7}, r.LocalAddr().(*net.UDPAddr)); e != nil {
		t.Fatal(e)
	}
	select {
	case <-g.entered:
	case <-time.After(3 * time.Second):
		t.Fatal("actual socket never delivered")
	}
	if e = <-done; !errors.Is(e, os.ErrDeadlineExceeded) {
		t.Fatal(e)
	}
	if e = c.Close(); e != nil {
		t.Fatal(e)
	}
	close(g.release)
	released = true
	limit := time.Now().Add(300 * time.Millisecond)
	for g.puts.Load() == 0 && time.Now().Before(limit) {
		time.Sleep(time.Millisecond)
	}
	if g.puts.Load() != 1 {
		t.Fatalf("real socket buffer releases=%d", g.puts.Load())
	}
}
func BenchmarkAndroidTerminalSingleRead(b *testing.B) {
	if os.Getenv("CMFA_PACKET_LOOPBACK") != "1" {
		b.Skip("opt-in loopback benchmark")
	}
	for _, kind := range []string{"plain", "enhanced"} {
		b.Run(kind, func(b *testing.B) {
			r, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
			if e != nil {
				b.Fatal(e)
			}
			defer r.Close()
			s, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
			if e != nil {
				b.Fatal(e)
			}
			defer s.Close()
			var pc net.PacketConn = r
			if kind == "enhanced" {
				pc = packet.NewEnhancePacketConn(r)
			}
			c := NewNetPacketConn(pc)
			defer c.Close()
			addr := r.LocalAddr().(*net.UDPAddr)
			payload := make([]byte, 1200)
			b.ReportAllocs()
			b.ResetTimer()
			for i := 0; i < b.N; i++ {
				if e = c.SetReadDeadline(time.Now().Add(time.Minute)); e != nil {
					b.Fatal(e)
				}
				payload[0] = byte(i)
				if _, e = s.WriteToUDP(payload, addr); e != nil {
					b.Fatal(e)
				}
				if kind == "enhanced" {
					data, put, _, e := c.(*EnhancePacketConn).WaitReadFrom()
					ok := e == nil && len(data) == 1200 && data[0] == byte(i)
					if put != nil {
						put()
					}
					if !ok {
						b.Fatal("invalid enhanced payload", e)
					}
				} else {
					var p [1200]byte
					n, _, e := c.ReadFrom(p[:])
					if e != nil || n != 1200 || p[0] != byte(i) {
						b.Fatal("invalid plain payload", e)
					}
				}
			}
			b.StopTimer()
		})
	}
}

type terminalWaiterSing struct{ *delayedSing }

func (g *terminalWaiterSing) WaitReadPacket() (*buf.Buffer, M.Socksaddr, error) {
	b := buf.NewSize(32)
	a, e := g.ReadPacket(b)
	return b, a, e
}
func TestAndroidTerminalSingBuffers(t *testing.T) {
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	for _, kind := range []string{"sing", "waiter"} {
		t.Run(kind, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				tracker := new(packetAllocator)
				old := buf.DefaultAllocator
				buf.DefaultAllocator = tracker
				defer func() { buf.DefaultAllocator = old }()
				g := &terminalWaiterSing{&delayedSing{&singGate{newGate()}, make(chan delayedResult, 1)}}
				pc := NewSingPacketConn(g).(*SingPacketConn)
				_ = pc.SetReadDeadline(time.Now().Add(time.Second))
				var e error
				if kind == "sing" {
					_, e = pc.ReadPacket(buf.With(make([]byte, 32)))
				} else {
					w, ok := pc.CreateReadWaiter()
					if !ok {
						t.Fatal("no waiter")
					}
					w.InitializeReadWaiter(N.ReadWaitOptions{})
					_, _, e = w.WaitReadPacket()
				}
				if !errors.Is(e, os.ErrDeadlineExceeded) {
					t.Fatal(e)
				}
				if err := pc.Close(); err != nil {
					t.Fatal(err)
				}
				g.frames <- delayedResult{data: "late", port: 53}
				synctest.Wait()
				if tracker.gets != 1 || tracker.puts != 1 || tracker.owned != nil {
					t.Fatalf("%s gets=%d puts=%d", kind, tracker.gets, tracker.puts)
				}
			})
		})
	}
}
func TestAndroidTerminalMixed(t *testing.T) {
	g := newTerminalGate()
	c := NewEnhancePacketConn(g)
	_ = c.SetReadDeadline(time.Now().Add(20 * time.Millisecond))
	done := make(chan error, 1)
	go func() {
		_, p, _, e := c.WaitReadFrom()
		if p != nil {
			p()
		}
		done <- e
	}()
	<-g.entered
	if e := <-done; !errors.Is(e, os.ErrDeadlineExceeded) {
		t.Fatal(e)
	}
	close(g.finish)
	limit := time.Now().Add(2 * time.Second)
	for len(c.(*EnhancePacketConn).resultCh) == 0 && time.Now().Before(limit) {
		time.Sleep(time.Millisecond)
	}
	if len(c.(*EnhancePacketConn).resultCh) != 1 {
		t.Fatal("result not queued")
	}
	_ = c.SetReadDeadline(time.Time{})
	other := make(chan error, 1)
	go func() { var b [1]byte; _, _, e := c.ReadFrom(b[:]); other <- e }()
	time.Sleep(10 * time.Millisecond)
	_ = c.Close()
	select {
	case e := <-other:
		if !errors.Is(e, net.ErrClosed) {
			t.Error(e)
		}
	case <-time.After(100 * time.Millisecond):
		t.Error("wrong-type reader still spinning after terminal close")
		_ = c.SetReadDeadline(time.Now().Add(time.Millisecond))
		select {
		case <-other:
		case <-time.After(time.Second):
			t.Fatal("old fixture failed to stop")
		}
	}
	if g.puts.Load() != 1 {
		t.Error("discarded enhanced result not put exactly once", g.puts.Load())
	}
}
func BenchmarkAndroidTerminalInMemory(b *testing.B) {
	for _, kind := range []string{"plain", "enhanced"} {
		b.Run(kind, func(b *testing.B) {
			raw := new(readSequence)
			c := NewNetPacketConn(raw)
			_ = c.SetReadDeadline(time.Now().Add(time.Hour))
			b.ReportAllocs()
			b.ResetTimer()
			for i := 0; i < b.N; i++ {
				if e := c.SetReadDeadline(time.Now().Add(time.Hour)); e != nil {
					b.Fatal(e)
				}
				if kind == "enhanced" {
					p, put, _, e := c.(*EnhanceSingPacketConn).WaitReadFrom()
					if e != nil || len(p) != 4 || put == nil {
						b.Fatal(e)
					}
					put()
				} else {
					var p [4]byte
					n, _, e := c.ReadFrom(p[:])
					if e != nil || n != 4 {
						b.Fatal(e)
					}
				}
			}
			b.StopTimer()
			_ = c.SetReadDeadline(time.Time{})
		})
	}
}

// Real-clock stress intentionally does not override asynctimerchan. After
// registering one emulated reader, race timer replacement/expiry, publication
// and multiple Close calls. Regardless of which reader owns the result, the
// buffer must be returned once; a terminal timer must never be revived.
func TestAndroidTerminalCloseRace(t *testing.T) {
	for trial := 0; trial < 64; trial++ {
		g := newTerminalGate()
		c := NewEnhancePacketConn(g).(*EnhancePacketConn)
		if e := c.SetReadDeadline(time.Now().Add(time.Hour)); e != nil {
			t.Fatal(e)
		}
		readDone := make(chan error, 1)
		go func() {
			b, put, a, e := c.WaitReadFrom()
			if e == nil && (len(b) != 1 || a == nil || b[0] != 7) {
				e = errors.New("invalid data after close race")
			}
			if put != nil {
				put()
			}
			readDone <- e
		}()
		<-g.entered
		var group sync.WaitGroup
		start := make(chan struct{})
		errs := make(chan error, 4)
		group.Add(4)
		for j := 0; j < 2; j++ {
			go func() {
				defer group.Done()
				<-start
				for k := 0; k < 32; k++ {
					d := time.Now().Add(time.Hour)
					if k%3 == 0 {
						d = time.Now().Add(-time.Second)
					}
					if e := c.SetReadDeadline(d); e != nil {
						errs <- e
						return
					}
				}
			}()
		}
		go func() {
			defer group.Done()
			<-start
			close(g.finish)
		}()
		go func() {
			defer group.Done()
			<-start
			for k := 0; k < 2; k++ {
				if e := c.Close(); e != terminalCloseErr {
					errs <- errors.New("lost raw close result")
					return
				}
			}
		}()
		close(start)
		group.Wait()
		close(errs)
		for e := range errs {
			t.Fatal(e)
		}
		select {
		case e := <-readDone:
			if e != nil && !errors.Is(e, net.ErrClosed) && !errors.Is(e, os.ErrDeadlineExceeded) {
				t.Fatal(e)
			}
		case <-time.After(3 * time.Second):
			t.Fatal("reader stuck after close")
		}
		limit := time.Now().Add(3 * time.Second)
		for g.puts.Load() == 0 && time.Now().Before(limit) {
			time.Sleep(time.Millisecond)
		}
		if g.puts.Load() != 1 || g.calls.Load() != 1 || g.closes.Load() != 2 {
			t.Fatalf("trial %d: puts/calls/closes=%d/%d/%d", trial, g.puts.Load(), g.calls.Load(), g.closes.Load())
		}
		if e := c.SetReadDeadline(time.Now().Add(time.Hour)); e != nil {
			t.Fatal(e)
		}
		if c.pipeDeadline.timer != nil || !isClosedChan(c.pipeDeadline.Wait()) {
			t.Fatal("terminal timer revived")
		}
	}
}

var terminalDeadlineErr = errors.New("fixture native deadline result")

type terminalNativeGate struct {
	*terminalGate
	setters atomic.Int32
}

func (g *terminalNativeGate) SetReadDeadline(time.Time) error {
	g.setters.Add(1)
	return terminalDeadlineErr
}

// Direct native reads own their own result and retain the underlying setter
// error contract, including a deadline setter after terminal Close.
func TestAndroidTerminalNative(t *testing.T) {
	g := &terminalNativeGate{terminalGate: newTerminalGate()}
	c := NewEnhancePacketConn(g)
	done := make(chan func(), 1)
	go func() {
		b, put, a, e := c.WaitReadFrom()
		if e != nil || len(b) != 1 || a == nil {
			put = nil
		}
		done <- put
	}()
	<-g.entered
	defer closeIfOpen(g.finish)
	if e := c.SetReadDeadline(time.Now().Add(time.Hour)); e != terminalDeadlineErr {
		t.Fatal("did not delegate native setter", e)
	}
	if e := c.Close(); e != terminalCloseErr {
		t.Fatal(e)
	}
	if e := c.SetReadDeadline(time.Now().Add(time.Hour)); e != terminalDeadlineErr {
		t.Fatal("post-close native setter lost raw error", e)
	}
	if g.setters.Load() != 2 {
		t.Fatal(g.setters.Load())
	}
	close(g.finish)
	select {
	case put := <-done:
		if put == nil || g.puts.Load() != 0 {
			t.Fatal("native reader lost owned datagram")
		}
		put()
	case <-time.After(2 * time.Second):
		t.Fatal("native reader stuck")
	}
	if g.puts.Load() != 1 || g.calls.Load() != 1 {
		t.Fatal(g.puts.Load(), g.calls.Load())
	}
	if e := c.Close(); e != terminalCloseErr || g.closes.Load() != 2 {
		t.Fatal("repeated raw close lost", e)
	}
}

// Avoid leaving the intentionally uninterruptible fake read blocked on failure.
func closeIfOpen(ch chan struct{}) {
	select {
	case <-ch:
	default:
		close(ch)
	}
}
