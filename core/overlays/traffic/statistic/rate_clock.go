package statistic

import (
	"sync"
	"sync/atomic"
	"time"
)

// Only the clock, resets and the first writer after idle take mu. A busy
// writer adds to its existing lifetime counter and reads one atomic flag.
type rateClock struct {
	mu               sync.Mutex
	active           atomic.Bool
	origin           time.Time
	lastUp, lastDown int64
	sequence         uint64
	pending          map[uint64]func(bool)
}

func (m *Manager) PushUploaded(size int64) {
	m.uploadTotal.Add(size)
	if !m.rate.active.Load() && size != 0 {
		m.startRateClock()
	}
}

func (m *Manager) PushDownloaded(size int64) {
	m.downloadTotal.Add(size)
	if !m.rate.active.Load() && size != 0 {
		m.startRateClock()
	}
}

func (m *Manager) ResetStatistic() {
	c := &m.rate
	c.mu.Lock()
	defer c.mu.Unlock()
	// Reset both baselines with the totals, so the next sample cannot
	// subtract traffic from the previous session.
	c.lastUp, c.lastDown = 0, 0
	m.uploadBlip.Store(0)
	m.uploadTotal.Store(0)
	m.downloadBlip.Store(0)
	m.downloadTotal.Store(0)
	c.signalPending()
}

// Retain the same one-second boundaries across idle gaps. Never start a
// one-second rolling window at the time an observer reads the counters.
func (c *rateClock) next() time.Duration {
	return time.Second - time.Since(c.origin)%time.Second
}

func (m *Manager) startRateClock() {
	c := &m.rate
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.active.Load() || (m.uploadTotal.Load() == c.lastUp && m.downloadTotal.Load() == c.lastDown) {
		return
	}
	if c.origin.IsZero() {
		c.origin = time.Now()
	}
	c.active.Store(true)
	go m.runRateClock(time.NewTimer(c.next()))
}

func (m *Manager) runRateClock(timer *time.Timer) {
	defer timer.Stop()
	for {
		<-timer.C
		if !m.publishRate() {
			return
		}
		timer.Reset(m.rate.next())
	}
}

func (m *Manager) publishRate() bool {
	c := &m.rate
	c.mu.Lock()
	defer c.mu.Unlock()
	up, down := m.uploadTotal.Load(), m.downloadTotal.Load()
	u, d := up-c.lastUp, down-c.lastDown
	c.lastUp, c.lastDown = up, down
	m.uploadBlip.Store(u)
	m.downloadBlip.Store(d)
	c.signalPending()
	if u != 0 || d != 0 {
		return true
	}

	// Publish a full zero second before sleeping. A racing writer which
	// saw true already added its bytes, so recheck both totals. Writers
	// seeing false will enter startRateClock after the unlock.
	c.active.Store(false)
	if m.uploadTotal.Load() == up && m.downloadTotal.Load() == down {
		return false
	}
	c.active.Store(true)
	return true
}

// WatchIdleRate registers one notification for the next published second or
// reset. A busy clock returns 0 and never takes ownership of the callback.
// Delivery and cancellation each claim the callback under the same lock.
func (m *Manager) WatchIdleRate(notify func(bool)) uint64 {
	c := &m.rate
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.active.Load() || notify == nil {
		return 0
	}
	if c.pending == nil {
		c.pending = make(map[uint64]func(bool))
	}
	c.sequence++
	if c.sequence == 0 {
		c.sequence++
	}
	c.pending[c.sequence] = notify
	return c.sequence
}

func (m *Manager) CancelIdleRate(token uint64) {
	c := &m.rate
	c.mu.Lock()
	fn := c.pending[token]
	delete(c.pending, token)
	c.mu.Unlock()
	if fn != nil {
		fn(false)
	}
}

// Called with mu held. A potentially slow JNI call must never block the clock,
// a reset, or the first packet of a new burst.
func (c *rateClock) signalPending() {
	for token, fn := range c.pending {
		delete(c.pending, token)
		go fn(true)
	}
}
