package session

import (
	"context"
	"runtime/debug"
	"time"

	"github.com/metacubex/mihomo/log"
)

// Accessed under idleSessionLock. Keep at most one reusable timer per client,
// allocated lazily when the first stream returns a session to the pool.
type cleanupClock struct {
	start   time.Time
	period  time.Duration
	timer   *time.Timer
	pending bool
}

func (c *Client) setupCleanup(parent context.Context, period time.Duration) {
	c.idleClock = cleanupClock{start: time.Now(), period: period}
	// The standard adapter passes context.TODO. Close handles it synchronously.
	if parent.Done() != nil {
		context.AfterFunc(c.die, c.stopCleanup)
	}
}

func (c *Client) armCleanupLocked() {
	clock := &c.idleClock
	if clock.pending || c.idleSession.IsEmpty() || c.die.Err() != nil {
		return
	}
	// Keep the original check grid. Returning a stream cannot postpone another
	// session's expiry. The upstream timeout/minimum/reuse policy stays in charge.
	next := clock.period - time.Since(clock.start)%clock.period
	clock.pending = true
	if clock.timer == nil {
		clock.timer = time.AfterFunc(next, c.runCleanup)
	} else {
		clock.timer.Reset(next)
	}
}

func (c *Client) stopIfEmptyLocked() {
	clock := &c.idleClock
	if clock.pending && c.idleSession.IsEmpty() && clock.timer.Stop() {
		clock.pending = false
	}
	// Stop returning false means runCleanup already owns the next scheduling
	// decision. A stream can return while that callback is closing a session.
}

func (c *Client) stopCleanup() {
	c.idleSessionLock.Lock()
	if clock := &c.idleClock; clock.timer != nil {
		clock.timer.Stop()
		clock.pending = false
	}
	c.idleSessionLock.Unlock()
}

func (c *Client) runCleanup() {
	defer func() {
		if r := recover(); r != nil {
			log.Errorln("[BUG] %v %s", r, string(debug.Stack()))
		}
	}()
	if c.die.Err() == nil {
		c.idleCleanup()
	}
	c.idleSessionLock.Lock()
	c.idleClock.pending = false
	c.armCleanupLocked()
	c.idleSessionLock.Unlock()
}
