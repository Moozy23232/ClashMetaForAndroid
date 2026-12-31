package provider

import (
	"sync"
	"sync/atomic"
	"time"
)

var (
	screenSuspended atomic.Bool
	hcRegistryMu    sync.Mutex
	hcRegistry      = make(map[*HealthCheck]struct{})
)

// SetScreenSuspended pauses all periodic HealthCheck timers while Android's
// screen is off. Direct check() calls (e.g. URLTest/Fallback onDialFailed)
// continue to run so active background traffic keeps automatic failover.
func SetScreenSuspended(suspended bool) {
	if suspended {
		screenSuspended.Store(true)
		for _, hc := range snapshotHealthChecks() {
			hc.suspendClock()
		}
		return
	}
	screenSuspended.Store(false)
	for _, hc := range snapshotHealthChecks() {
		hc.resumeClock()
	}
}

func snapshotHealthChecks() []*HealthCheck {
	hcRegistryMu.Lock()
	defer hcRegistryMu.Unlock()
	if len(hcRegistry) == 0 {
		return nil
	}
	list := make([]*HealthCheck, 0, len(hcRegistry))
	for hc := range hcRegistry {
		list = append(list, hc)
	}
	return list
}

func registerHealthCheck(hc *HealthCheck) {
	hcRegistryMu.Lock()
	hcRegistry[hc] = struct{}{}
	hcRegistryMu.Unlock()
}

func unregisterHealthCheck(hc *HealthCheck) {
	hcRegistryMu.Lock()
	delete(hcRegistry, hc)
	hcRegistryMu.Unlock()
}

// idleClock suspends periodic lazy health-check timers while a group or
// provider has no recent traffic, pauses both lazy and non-lazy periodic
// timers during screen-off standby, and avoids per-packet time.Time heap boxing.
type idleClock struct {
	mu               sync.Mutex
	base             time.Time
	start            int64
	interval         time.Duration
	checked          int64
	lastNonLazyCheck int64
	timer            *time.Timer
	stopCh           chan struct{}
	dueOnResume      bool
	closed           bool
	ready            atomic.Bool
	active           atomic.Bool
	touched          atomic.Int64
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

func (c *idleClock) stopTimerLocked() {
	if c.timer != nil {
		c.timer.Stop()
		c.timer = nil
	}
	if c.stopCh != nil {
		close(c.stopCh)
		c.stopCh = nil
	}
	c.active.Store(false)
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
	if !screenSuspended.Load() && c.ready.Load() && !c.active.Load() {
		hc.wakeClock()
	}
}

func (hc *HealthCheck) process() {
	hc.mu.Lock()
	interval := hc.interval
	hc.mu.Unlock()
	if interval <= 0 || hc.ctx.Err() != nil {
		return
	}

	c := &hc.clock
	c.mu.Lock()
	if c.closed || hc.ctx.Err() != nil {
		c.mu.Unlock()
		return
	}
	if c.base.IsZero() {
		c.base = time.Now()
	}
	c.interval = interval
	now := c.nowNs()
	c.start = now
	c.ready.Store(true)
	suspended := screenSuspended.Load()
	if suspended {
		c.dueOnResume = true
		c.mu.Unlock()
		registerHealthCheck(hc)
		// Re-check in case close() or resume raced with registration.
		c.mu.Lock()
		if c.closed {
			c.mu.Unlock()
			unregisterHealthCheck(hc)
			return
		}
		c.mu.Unlock()
		if !screenSuspended.Load() {
			hc.resumeClock()
		}
		return
	}
	if !hc.lazy {
		c.lastNonLazyCheck = now
	}
	hasTouch := !hc.lazy || c.touched.Load() > c.checked
	c.mu.Unlock()

	registerHealthCheck(hc)
	c.mu.Lock()
	closed := c.closed
	c.mu.Unlock()
	if closed {
		unregisterHealthCheck(hc)
		return
	}

	go hc.check()
	if screenSuspended.Load() {
		hc.suspendClock()
		return
	}
	if hasTouch {
		hc.wakeClock()
	}
}

func (hc *HealthCheck) suspendClock() {
	c := &hc.clock
	c.mu.Lock()
	c.stopTimerLocked()
	c.mu.Unlock()
}

func (hc *HealthCheck) resumeClock() {
	c := &hc.clock
	c.mu.Lock()
	if c.closed || !c.ready.Load() || screenSuspended.Load() || hc.ctx.Err() != nil {
		c.mu.Unlock()
		return
	}
	now := c.nowNs()
	period := int64(c.interval)
	runNow := false
	if c.dueOnResume {
		c.dueOnResume = false
		runNow = true
		if hc.lazy {
			if last := c.touched.Load(); last > c.checked {
				c.checked = last
			}
		} else {
			c.lastNonLazyCheck = now
		}
	} else if hc.lazy {
		if last := c.touched.Load(); last > c.checked {
			anchor := c.checked
			if anchor == 0 {
				anchor = c.start
			}
			if now-anchor >= period {
				c.checked = last
				runNow = true
			}
		}
	} else if c.lastNonLazyCheck == 0 || now-c.lastNonLazyCheck >= period {
		c.lastNonLazyCheck = now
		runNow = true
	}
	c.mu.Unlock()

	if runNow {
		go hc.check()
	}
	hc.wakeClock()
}

func (hc *HealthCheck) wakeClock() {
	c := &hc.clock
	c.mu.Lock()
	if c.closed || !c.ready.Load() || c.active.Load() || screenSuspended.Load() || hc.ctx.Err() != nil {
		c.mu.Unlock()
		return
	}
	now := c.nowNs()
	if hc.lazy {
		last := c.touched.Load()
		if last <= c.checked || now-last > int64(c.interval) {
			c.mu.Unlock()
			return
		}
	}
	delay := c.nextDelayLocked(now)
	stopCh := make(chan struct{})
	timer := time.NewTimer(delay)
	c.stopCh = stopCh
	c.timer = timer
	c.active.Store(true)
	c.mu.Unlock()

	go hc.runClock(timer, stopCh)
}

func (hc *HealthCheck) runClock(timer *time.Timer, stopCh chan struct{}) {
	defer timer.Stop()
	for {
		select {
		case <-hc.ctx.Done():
			hc.stopClock()
			return
		case <-stopCh:
			return
		case <-timer.C:
		}
		if !hc.stepClock(timer, stopCh) {
			return
		}
	}
}

func (hc *HealthCheck) stepClock(timer *time.Timer, stopCh chan struct{}) bool {
	c := &hc.clock
	c.mu.Lock()
	if c.closed || c.stopCh != stopCh || screenSuspended.Load() || hc.ctx.Err() != nil {
		if c.stopCh == stopCh {
			c.stopTimerLocked()
		}
		c.mu.Unlock()
		return false
	}
	now := c.nowNs()
	period := int64(c.interval)
	if hc.lazy {
		last := c.touched.Load()
		if last <= c.checked || now-last > period {
			raceTouch := c.touched.Load()
			raceNow := c.nowNs()
			if raceTouch <= c.checked || raceNow-raceTouch > period {
				c.stopTimerLocked()
				c.mu.Unlock()
				return false
			}
			timer.Reset(c.nextDelayLocked(raceNow))
			c.mu.Unlock()
			return true
		}
		c.checked = last
	} else {
		c.lastNonLazyCheck = now
	}
	c.mu.Unlock()

	hc.check()

	c.mu.Lock()
	if c.closed || c.stopCh != stopCh || screenSuspended.Load() || hc.ctx.Err() != nil {
		if c.stopCh == stopCh {
			c.stopTimerLocked()
		}
		c.mu.Unlock()
		return false
	}
	afterNow := c.nowNs()
	if hc.lazy {
		// If no new touch arrived while check() ran, go idle immediately instead of
		// scheduling one more empty-interval wakeup.
		afterTouch := c.touched.Load()
		if afterTouch <= c.checked || afterNow-afterTouch > period {
			c.stopTimerLocked()
			c.mu.Unlock()
			return false
		}
	}
	timer.Reset(c.nextDelayLocked(afterNow))
	c.mu.Unlock()
	return true
}

func (hc *HealthCheck) stopClock() {
	unregisterHealthCheck(hc)
	c := &hc.clock
	c.mu.Lock()
	c.closed = true
	c.stopTimerLocked()
	c.mu.Unlock()
}
