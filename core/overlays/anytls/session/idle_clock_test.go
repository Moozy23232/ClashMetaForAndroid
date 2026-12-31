package session

import (
	"context"
	"io"
	"net"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/transport/anytls/padding"
)

// The Android module targets older Go timer-channel semantics. synctest
// needs synchronous timer channels in the test process only.
func onClock(t *testing.T, run func(*testing.T)) {
	t.Helper()
	t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",asynctimerchan=0")
	synctest.Test(t, run)
}

// Exercise the real stream and session lifecycle without dialing a network.
func poolFixture(ctx context.Context, minimum int, disable bool, interval time.Duration) *Client {
	var pad atomic.Pointer[padding.PaddingFactory]
	padding.UpdatePaddingScheme(padding.DefaultPaddingScheme, &pad)
	return NewClient(ctx, func(context.Context) (net.Conn, error) {
		a, b := net.Pipe()
		go func() { defer b.Close(); _, _ = io.Copy(io.Discard, b) }()
		return a, nil
	}, &pad, "test", interval, 0, minimum, disable)
}

func openFixture(t *testing.T, c *Client) net.Conn {
	t.Helper()
	s, err := c.CreateStream(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if _, err = s.Write([]byte("test")); err != nil {
		t.Fatal(err)
	}
	return s
}

func checkPool(t *testing.T, c *Client, n int, pending bool) {
	t.Helper()
	synctest.Wait()
	c.idleSessionLock.Lock()
	defer c.idleSessionLock.Unlock()
	if c.idleSession.Len() != n || c.idleClock.pending != pending {
		t.Fatalf("idle=%d pending=%v, want %d/%v", c.idleSession.Len(), c.idleClock.pending, n, pending)
	}
}

func TestDormantAndReused(t *testing.T) {
	onClock(t, func(t *testing.T) {
		c := poolFixture(context.Background(), 0, false, 0)
		defer c.Close()
		time.Sleep(time.Hour)
		checkPool(t, c, 0, false)
		if c.idleClock.timer != nil {
			t.Fatal("unused client has timer")
		}
		time.Sleep(time.Second)
		openFixture(t, c).Close()
		checkPool(t, c, 1, true)
		timer := c.idleClock.timer
		if timer == nil {
			t.Fatal("first return did not schedule cleanup")
		}
		time.Sleep(time.Second * 28)
		held := openFixture(t, c)
		checkPool(t, c, 0, false)
		time.Sleep(time.Hour)
		if _, err := held.Write([]byte("still active")); err != nil {
			t.Fatal(err)
		}
		held.Close()
		checkPool(t, c, 1, true)
		if c.idleClock.timer != timer || c.sessionCounter.Load() != 1 {
			t.Fatal("timer or session was not reused")
		}
		// Returned at second 29. Check at 30 must retain it, at 60 expire it.
		time.Sleep(time.Second * 30)
		checkPool(t, c, 1, true)
		time.Sleep(time.Second * 2)
		checkPool(t, c, 0, false)
		openFixture(t, c).Close()
		checkPool(t, c, 1, true)
		if c.sessionCounter.Load() != 2 {
			t.Fatal("expired connection reused")
		}
	})
}

func TestMinimumAndNoReuse(t *testing.T) {
	onClock(t, func(t *testing.T) {
		c := poolFixture(context.Background(), 1, false, 10*time.Second)
		defer c.Close()
		a, b := openFixture(t, c), openFixture(t, c)
		time.Sleep(time.Second)
		a.Close()
		b.Close()
		time.Sleep(time.Second * 30)
		checkPool(t, c, 2, true)
		time.Sleep(time.Second * 10)
		checkPool(t, c, 1, true)
		time.Sleep(time.Hour)
		checkPool(t, c, 1, true)
		held := openFixture(t, c)
		checkPool(t, c, 0, false)
		held.Close()
		checkPool(t, c, 1, true)

		fresh := poolFixture(context.Background(), 0, true, 0)
		defer fresh.Close()
		for i := 0; i < 3; i++ {
			openFixture(t, fresh).Close()
		}
		checkPool(t, fresh, 0, false)
		if fresh.idleClock.timer != nil || fresh.sessionCounter.Load() != 3 {
			t.Fatal("disable-reuse changed")
		}
	})
}

func TestConcurrentReturnAndExpiry(t *testing.T) {
	onClock(t, func(t *testing.T) {
		c := poolFixture(context.Background(), 0, false, 0)
		defer c.Close()
		var group sync.WaitGroup
		for i := 0; i < 12; i++ {
			group.Add(1)
			go func() {
				defer group.Done()
				for j := 0; j < 62; j++ {
					s, err := c.CreateStream(context.Background())
					if err != nil {
						t.Error(err)
						return
					}
					time.Sleep(time.Second)
					s.Close()
				}
			}()
		}
		group.Wait()
		synctest.Wait()
		if c.sessionCounter.Load() > 12 {
			t.Fatal("unexpected extra dial")
		}
		checkPool(t, c, 12, true)
		time.Sleep(time.Minute + time.Second)
		checkPool(t, c, 0, false)
	})
}

func TestShutdown(t *testing.T) {
	onClock(t, func(t *testing.T) {
		ctx, cancel := context.WithCancel(context.Background())
		c := poolFixture(ctx, 0, false, time.Hour)
		openFixture(t, c).Close()
		checkPool(t, c, 1, true)
		cancel()
		checkPool(t, c, 1, false)
		if _, err := c.CreateStream(context.Background()); err != io.ErrClosedPipe {
			t.Fatal("accepted after cancellation")
		}
		c.Close()
		checkPool(t, c, 0, false)

		c = poolFixture(context.Background(), 0, false, time.Hour)
		a, b := openFixture(t, c), openFixture(t, c)
		a.Close()
		checkPool(t, c, 1, true)
		c.Close()
		b.Close()
		checkPool(t, c, 0, false)
		if _, err := c.CreateStream(context.Background()); err != io.ErrClosedPipe {
			t.Fatal("accepted after close")
		}
	})
}

// Block the last expired connection's Close outside the idle pool lock. A fresh
// return in that window must be scheduled by the callback already in flight.
type slowClose struct {
	net.Conn
	entered, resume chan struct{}
}

func (s *slowClose) Close() error {
	close(s.entered)
	<-s.resume
	return s.Conn.Close()
}

func TestRearmDuringCleanup(t *testing.T) {
	onClock(t, func(t *testing.T) {
		c := poolFixture(context.Background(), 0, false, 0)
		defer c.Close()
		dial := c.dialOut
		entered, resume := make(chan struct{}), make(chan struct{})
		c.dialOut = func(ctx context.Context) (net.Conn, error) {
			conn, err := dial(ctx)
			if c.sessionCounter.Load() == 0 {
				return &slowClose{conn, entered, resume}, err
			}
			return conn, err
		}
		time.Sleep(time.Second)
		openFixture(t, c).Close()
		<-entered
		openFixture(t, c).Close()
		checkPool(t, c, 1, true)
		close(resume)
		checkPool(t, c, 1, true)
		time.Sleep(time.Minute + time.Second)
		checkPool(t, c, 0, false)
	})
}
