package provider

import (
	"sync/atomic"
	"time"
)

// Only lazy providers have a clock. The time origin and interval are fixed at
// Initial(), so touching a group does not slide its checks into the future.
type lazyClock struct {
	start  time.Time
	period time.Duration

	// Monotonic nanoseconds since start + 1. Zero means no worker owns the clock.
	stamp atomic.Int64
}

func (hc *HealthCheck) process() {
	period := hc.interval
	if period <= 0 || hc.ctx.Err() != nil {
		return
	}
	if !hc.lazy {
		// Explicit periodic checks run even with no traffic or the screen off.
		ticker := time.NewTicker(period)
		defer ticker.Stop()
		go hc.check()
		for {
			select {
			case <-ticker.C:
				hc.check()
			case <-hc.ctx.Done():
				return
			}
		}
	}
	// Serialize startup with close(). Touching and arming the clock stay lock-free.
	hc.mu.Lock()
	defer hc.mu.Unlock()
	if hc.ctx.Err() != nil || hc.clock.Load() != nil {
		return
	}
	hc.clock.Store(&lazyClock{start: time.Now(), period: period})
	// Any touch before process() is already at least one full interval old
	// at the first deadline. The initial probe still runs unconditionally.
	go hc.check()
}

func (hc *HealthCheck) touch() {
	c := hc.clock.Load()
	if c == nil {
		return
	}
	elapsed := time.Since(c.start)
	stamp := int64(elapsed) + 1
	for {
		old := c.stamp.Load()
		if stamp <= old {
			return
		}
		if c.stamp.CompareAndSwap(old, stamp) {
			if old == 0 {
				go hc.runLazyClock(c, elapsed)
			}
			return
		}
	}
}

func (hc *HealthCheck) runLazyClock(c *lazyClock, first time.Duration) {
	due := first.Truncate(c.period) + c.period
	timer := time.NewTimer(due - time.Since(c.start))
	defer timer.Stop()
	for {
		select {
		case <-hc.ctx.Done():
			return
		case <-timer.C:
		}
		stamp := c.stamp.Load()
		last := time.Duration(stamp - 1)
		now := time.Since(c.start)
		if hc.ctx.Err() != nil {
			return
		}
		if now-last < c.period {
			hc.check()
		}

		// A late tick can observe a touch just after its deadline. That touch
		// may still be fresh at the next tick. Otherwise retire only if no
		// concurrent touch took place, including during the check itself.
		boundary := now.Truncate(c.period)
		if last <= boundary && c.stamp.CompareAndSwap(stamp, 0) {
			return
		}

		// Use the grid from BEFORE check(), keeping one pending tick if a
		// slow probe spanned a deadline. Only reset a fully drained timer.
		timer.Reset(boundary + c.period - time.Since(c.start))
	}
}
