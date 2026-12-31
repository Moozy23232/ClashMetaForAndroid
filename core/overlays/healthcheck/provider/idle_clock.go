package provider

import (
	"sync"
	"sync/atomic"
	"time"
)

// idleClock suspends periodic lazy health-check timers while a group or
// provider has no recent traffic and avoids per-packet time.Time heap boxing.
type idleClock struct {
	mu       sync.Mutex
	base     time.Time
	start    int64
	interval time.Duration
	checked  int64
	closed   bool
	ready    atomic.Bool
	active   atomic.Bool
	touched  atomic.Int64
}

func newIdleClock() idleClock {
	return idleClock{base: time.Now()}
}

func (c *idleClock) nowNs() int64 {
	ns := int64(time.Since(c.base)) + 1
	if ns <= 0 {
		return 1
	}
	return ns
}

// Preserve the original interval grid anchored at process() startup.
func (c *idleClock) nextDelayLocked(now int64) time.Duration {
	period := int64(c.interval)
	if period <= 0 {
		return 0
	}
	elapsed := now - c.start
	if elapsed < 0 {
		return c.interval
	}
	return time.Duration(period - elapsed%period)
}

func (hc *HealthCheck) touch() {
	if !hc.lazy {
		return
	}
	c := &hc.clock
	ns := c.nowNs()
	for {
		prev := c.touched.Load()
		if ns <= prev || c.touched.CompareAndSwap(prev, ns) {
			break
		}
	}
	if c.ready.Load() && !c.active.Load() {
		hc.wakeClock()
	}
}

func (hc *HealthCheck) process() {
	hc.mu.Lock()
	interval := hc.interval
	hc.mu.Unlock()
	if interval <= 0 {
		return
	}
	if !hc.lazy {
		ticker := time.NewTicker(interval)
		go hc.check()
		for {
			select {
			case <-ticker.C:
				hc.check()
			case <-hc.ctx.Done():
				ticker.Stop()
				return
			}
		}
	}
	if hc.ctx.Err() != nil {
		return
	}

	c := &hc.clock
	c.mu.Lock()
	if c.closed {
		c.mu.Unlock()
		return
	}
	if c.base.IsZero() {
		c.base = time.Now()
	}
	c.interval = interval
	c.start = c.nowNs()
	c.ready.Store(true)
	hasTouch := c.touched.Load() > c.checked
	c.mu.Unlock()

	go hc.check()
	if hasTouch {
		hc.wakeClock()
	}
}

func (hc *HealthCheck) wakeClock() {
	c := &hc.clock
	c.mu.Lock()
	if c.closed || !c.ready.Load() || c.active.Load() || hc.ctx.Err() != nil {
		c.mu.Unlock()
		return
	}
	now := c.nowNs()
	last := c.touched.Load()
	if last <= c.checked || now-last > int64(c.interval) {
		c.mu.Unlock()
		return
	}
	delay := c.nextDelayLocked(now)
	c.active.Store(true)
	timer := time.NewTimer(delay)
	c.mu.Unlock()

	go hc.runLazyClock(timer)
}

func (hc *HealthCheck) runLazyClock(timer *time.Timer) {
	defer timer.Stop()
	for {
		select {
		case <-hc.ctx.Done():
			hc.stopClock()
			return
		case <-timer.C:
		}
		if !hc.stepLazyClock(timer) {
			return
		}
	}
}

func (hc *HealthCheck) stepLazyClock(timer *time.Timer) bool {
	c := &hc.clock
	c.mu.Lock()
	if c.closed || hc.ctx.Err() != nil {
		c.active.Store(false)
		c.mu.Unlock()
		return false
	}
	now := c.nowNs()
	last := c.touched.Load()
	period := int64(c.interval)
	if last <= c.checked || now-last > period {
		c.active.Store(false)
		raceTouch := c.touched.Load()
		raceNow := c.nowNs()
		if raceTouch <= c.checked || raceNow-raceTouch > period {
			c.mu.Unlock()
			return false
		}
		c.active.Store(true)
		timer.Reset(c.nextDelayLocked(raceNow))
		c.mu.Unlock()
		return true
	}
	c.checked = last
	c.mu.Unlock()

	hc.check()

	c.mu.Lock()
	if c.closed || hc.ctx.Err() != nil {
		c.active.Store(false)
		c.mu.Unlock()
		return false
	}
	// If no new touch arrived while check() ran, go idle immediately instead of
	// scheduling one more empty-interval wakeup.
	c.active.Store(false)
	afterTouch := c.touched.Load()
	afterNow := c.nowNs()
	if afterTouch <= c.checked || afterNow-afterTouch > period {
		c.mu.Unlock()
		return false
	}
	c.active.Store(true)
	timer.Reset(c.nextDelayLocked(afterNow))
	c.mu.Unlock()
	return true
}

func (hc *HealthCheck) stopClock() {
	c := &hc.clock
	c.mu.Lock()
	c.closed = true
	c.active.Store(false)
	c.mu.Unlock()
}
