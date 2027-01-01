package resource

import (
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/log"
)

type pullController interface {
	onScreenSuspended(suspended bool)
}

type pullState struct {
	mu     sync.Mutex
	signal chan struct{}
}

var (
	screenSuspended atomic.Bool
	pullRegistryMu  sync.Mutex
	pullRegistry    = make(map[pullController]struct{})
)

// SetScreenSuspended pauses all background provider pull and backoff retry
// timers while Android's screen is off. Pending due updates catch up once on
// screen-on, and non-due intervals preserve their remaining delay.
func SetScreenSuspended(suspended bool) {
	screenSuspended.Store(suspended)
	for _, ctrl := range snapshotPullControllers() {
		ctrl.onScreenSuspended(suspended)
	}
}

func snapshotPullControllers() []pullController {
	pullRegistryMu.Lock()
	defer pullRegistryMu.Unlock()
	if len(pullRegistry) == 0 {
		return nil
	}
	list := make([]pullController, 0, len(pullRegistry))
	for ctrl := range pullRegistry {
		list = append(list, ctrl)
	}
	return list
}

func registerPullController(ctrl pullController) {
	pullRegistryMu.Lock()
	pullRegistry[ctrl] = struct{}{}
	pullRegistryMu.Unlock()
}

func unregisterPullController(ctrl pullController) {
	pullRegistryMu.Lock()
	delete(pullRegistry, ctrl)
	pullRegistryMu.Unlock()
}

func (f *Fetcher[V]) onScreenSuspended(_ bool) {
	f.pull.mu.Lock()
	if f.pull.signal != nil {
		close(f.pull.signal)
		f.pull.signal = nil
	}
	f.pull.mu.Unlock()
}

func (f *Fetcher[V]) prepareSignal() <-chan struct{} {
	f.pull.mu.Lock()
	ch := make(chan struct{})
	f.pull.signal = ch
	f.pull.mu.Unlock()
	return ch
}

func (f *Fetcher[V]) clearSignal(ch <-chan struct{}) {
	f.pull.mu.Lock()
	if f.pull.signal == ch {
		f.pull.signal = nil
	}
	f.pull.mu.Unlock()
}

func (f *Fetcher[V]) stopPull() {
	unregisterPullController(f)
	f.onScreenSuspended(false)
}

func (f *Fetcher[V]) nextBackoffInterval(base time.Duration) time.Duration {
	if attempt := f.backoff.Attempt(); attempt > 0 {
		if duration := f.backoff.ForAttempt(attempt); duration < base {
			return duration
		}
	}
	return base
}

func (f *Fetcher[V]) pullLoop(forceUpdate bool) {
	registerPullController(f)
	defer unregisterPullController(f)

	initialInterval := f.interval - time.Since(f.updatedAt)
	if initialInterval > f.interval {
		initialInterval = f.interval
	}

	forcePending := forceUpdate
	if forcePending && !screenSuspended.Load() {
		forcePending = false
		log.Warnln("[Provider] %s not updated for a long time, force refresh", f.Name())
		f.updateWithLog()
	}

	var nextDue time.Time
	if forcePending {
		nextDue = time.Now()
	} else {
		nextDue = time.Now().Add(f.nextBackoffInterval(initialInterval))
	}

	for {
		if f.ctx.Err() != nil {
			return
		}
		if screenSuspended.Load() {
			ch := f.prepareSignal()
			if !screenSuspended.Load() || f.ctx.Err() != nil {
				f.clearSignal(ch)
				continue
			}
			select {
			case <-ch:
			case <-f.ctx.Done():
				f.clearSignal(ch)
				return
			}
			continue
		}

		wait := time.Until(nextDue)
		if wait <= 0 {
			if forcePending {
				forcePending = false
				log.Warnln("[Provider] %s not updated for a long time, force refresh", f.Name())
			}
			f.updateWithLog()
			nextDue = time.Now().Add(f.nextBackoffInterval(f.interval))
			continue
		}

		ch := f.prepareSignal()
		if screenSuspended.Load() || f.ctx.Err() != nil {
			f.clearSignal(ch)
			continue
		}
		timer := time.NewTimer(wait)
		select {
		case <-timer.C:
			timer.Stop()
			f.clearSignal(ch)
			if screenSuspended.Load() || f.ctx.Err() != nil {
				continue
			}
			if forcePending {
				forcePending = false
				log.Warnln("[Provider] %s not updated for a long time, force refresh", f.Name())
			}
			f.updateWithLog()
			nextDue = time.Now().Add(f.nextBackoffInterval(f.interval))
		case <-ch:
			timer.Stop()
		case <-f.ctx.Done():
			timer.Stop()
			f.clearSignal(ch)
			return
		}
	}
}
