package statistic

import (
	"math"
	"runtime"
	"sync"
	"testing"
	"testing/synctest"
	"time"
)

func testManager() *Manager {
	m := new(Manager)
	m.rate.origin = time.Now()
	return m
}

func TestBucketReadersAndReopen(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		m := testManager()
		check := func(u, d, x, y int64, active bool) {
			t.Helper()
			synctest.Wait()
			// Android's notification, dashboard and /traffic all read the
			// latest complete second. No consumer may drain another's sample.
			for reader := 0; reader < 3; reader++ {
				if a, b := m.Now(); a != u || b != d {
					t.Fatalf("Now %d/%d, want %d/%d", a, b, u, d)
				}
				if a, b := m.Total(); a != x || b != y {
					t.Fatalf("Total %d/%d, want %d/%d", a, b, x, y)
				}
			}
			if m.rate.active.Load() != active {
				t.Fatalf("expected clock active=%t", active)
			}
		}
		m.PushUploaded(0)
		m.PushDownloaded(0)
		check(0, 0, 0, 0, false)
		time.Sleep(990 * time.Millisecond)
		m.PushUploaded(100)
		check(0, 0, 100, 0, true)
		time.Sleep(10 * time.Millisecond)
		check(100, 0, 100, 0, true)
		time.Sleep(time.Millisecond)
		m.PushUploaded(40)
		m.PushDownloaded(55)
		check(100, 0, 140, 55, true)
		time.Sleep(time.Second)
		check(40, 55, 140, 55, true)
		time.Sleep(time.Second)
		check(0, 0, 140, 55, false)

		// No observers for an hour. Resume on the original second boundary.
		time.Sleep(time.Hour + 900*time.Millisecond)
		m.PushDownloaded(9)
		time.Sleep(99 * time.Millisecond)
		check(0, 9, 140, 64, true)
		m.ResetStatistic()
		check(0, 0, 0, 0, true)
		m.PushUploaded(3)
		time.Sleep(time.Second)
		check(3, 0, 3, 0, true)

		m.ResetStatistic()
		m.PushDownloaded(math.MaxInt64)
		time.Sleep(time.Second)
		check(0, math.MaxInt64, 0, math.MaxInt64, true)
		m.PushDownloaded(2)
		time.Sleep(time.Second)
		check(0, 2, 0, math.MinInt64+1, true)
		time.Sleep(time.Second)
		check(0, 0, 0, math.MinInt64+1, false)
	})
}

func TestWriterAtIdleBoundary(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		m := testManager()
		for round := 0; round < 100; round++ {
			m.PushDownloaded(30)
			time.Sleep(time.Second)
			synctest.Wait()
			var wg sync.WaitGroup
			for i := 0; i < 16; i++ {
				wg.Add(1)
				go func() {
					defer wg.Done()
					time.Sleep(time.Second)
					runtime.Gosched()
					m.PushUploaded(8)
					m.PushDownloaded(2)
					m.Now()
				}()
			}
			wg.Wait()
			synctest.Wait()
			// At an exact boundary either adjacent bucket can receive a byte.
			up, down := m.Now()
			time.Sleep(time.Second)
			synctest.Wait()
			u, d := m.Now()
			if up+u != 128 || down+d != 32 {
				t.Fatalf("lost or duplicated traffic %d/%d", up+u, down+d)
			}
			time.Sleep(time.Second)
			synctest.Wait()
			if m.rate.active.Load() {
				t.Fatal("clock did not stop")
			}
			m.ResetStatistic()
		}
	})
}

func TestConcurrentRateReset(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		m := testManager()
		var wg sync.WaitGroup
		for i := 0; i < 8; i++ {
			wg.Add(1)
			go func(id int) {
				defer wg.Done()
				for j := 0; j < 500; j++ {
					if id == 0 {
						m.ResetStatistic()
					} else {
						m.PushDownloaded(5)
						m.PushUploaded(4)
					}
					m.Total()
					if a, b := m.Now(); a < 0 || b < 0 {
						t.Error("reset crossed a sample boundary")
						return
					}
					time.Sleep(17 * time.Millisecond)
				}
			}(i)
		}
		wg.Wait()
		m.ResetStatistic()
		m.PushUploaded(9)
		time.Sleep(time.Second)
		synctest.Wait()
		if a, b := m.Now(); a != 9 || b != 0 {
			t.Fatalf("stale traffic %d/%d", a, b)
		}
		time.Sleep(time.Second)
		synctest.Wait()
		if m.rate.active.Load() {
			t.Fatal("stale clock")
		}
	})
}

func TestIdleWatchDoesNotStartAClockOrConsumeABucket(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		m := testManager()
		var deliveries, cancellations int
		var lock sync.Mutex
		onEvent := func(woke bool) {
			lock.Lock()
			defer lock.Unlock()
			if woke {
				deliveries++
			} else {
				cancellations++
			}
		}
		check := func(delivered, cancelled int) {
			t.Helper()
			synctest.Wait()
			lock.Lock()
			defer lock.Unlock()
			if deliveries != delivered || cancellations != cancelled {
				t.Fatalf("released %d/%d, expected %d/%d", deliveries, cancellations, delivered, cancelled)
			}
		}
		first := m.WatchIdleRate(onEvent)
		second := m.WatchIdleRate(onEvent)
		if first == 0 || second == 0 || first == second {
			t.Fatal("missing or duplicate token")
		}
		m.CancelIdleRate(first)
		m.CancelIdleRate(first)
		m.PushDownloaded(0)
		time.Sleep(10*time.Hour + 950*time.Millisecond)
		check(0, 1)
		if m.rate.active.Load() {
			t.Fatal("a waiter started the clock")
		}
		m.PushUploaded(33)
		if m.WatchIdleRate(onEvent) != 0 {
			t.Fatal("busy registrations must stay with the caller")
		}
		time.Sleep(49 * time.Millisecond)
		check(0, 1)
		time.Sleep(time.Millisecond)
		check(1, 1)
		m.CancelIdleRate(second)
		time.Sleep(500 * time.Millisecond)
		if u, d := m.Now(); u != 33 || d != 0 {
			t.Fatal(u, d)
		}
		time.Sleep(time.Second)
		check(1, 1)
		if m.WatchIdleRate(onEvent) == 0 {
			t.Fatal("did not return to idle")
		}
		m.ResetStatistic()
		check(2, 1)
		if u, d := m.Total(); u != 0 || d != 0 {
			t.Fatal(u, d)
		}
		if m.WatchIdleRate(onEvent) == 0 {
			t.Fatal("failed to rearm")
		}
		m.PushDownloaded(25)
		time.Sleep(time.Second)
		check(3, 1)
		time.Sleep(time.Second)
		if m.rate.active.Load() || len(m.rate.pending) != 0 {
			t.Fatal("retained idle work")
		}
	})
}

func TestIdleWatchOwnershipOnCancelAndReset(t *testing.T) {
	m := testManager()
	for i := 0; i < 256; i++ {
		var wg sync.WaitGroup
		var lock sync.Mutex
		var calls int
		fired := make(chan struct{}, 1)
		id := m.WatchIdleRate(func(bool) {
			// Re-entering the manager should not deadlock.
			m.CancelIdleRate(0)
			lock.Lock()
			calls++
			lock.Unlock()
			select {
			case fired <- struct{}{}:
			default:
			}
		})
		if id == 0 {
			t.Fatal("refused idle watch")
		}
		wg.Add(3)
		go func() { defer wg.Done(); m.ResetStatistic() }()
		go func() { defer wg.Done(); m.CancelIdleRate(id) }()
		go func() { defer wg.Done(); m.CancelIdleRate(id) }()
		wg.Wait()
		select {
		case <-fired:
		case <-time.After(2 * time.Second):
			t.Fatal("missing release")
		}
		lock.Lock()
		if calls != 1 || len(m.rate.pending) != 0 {
			t.Fatal("wrong completion count", calls)
		}
		lock.Unlock()
	}
}
