package outboundgroup

import (
	"sync"
	"time"

	"github.com/metacubex/mihomo/log"
)

// One state per group, never shared by groups with a common provider.
// pending includes the failure being processed. The first reporter owns
// the drain until pending reaches zero. It never holds mu over logging,
// provider calls or a URLTest pick invalidation.
type dialFailures struct {
	mu       sync.Mutex
	pending  uint64
	checking bool
	count    int
	first    time.Time
}

// Calls for a given GroupBase all have the same bound check method.
// Keep one credit per ordinary failure, including those that arrive during
// a slow check. As with the original mutex queue, the timeout is evaluated
// on processing each credit, not on its arrival.
func (gb *GroupBase) recordDialFailure(check func()) {
	f := &gb.failures
	f.mu.Lock()
	f.pending++
	if f.pending != 1 {
		f.mu.Unlock()
		return
	}
	for {
		f.count++
		if f.count == 1 {
			f.first = time.Now()
		} else if time.Since(f.first) > time.Duration(gb.testTimeout)*time.Millisecond {
			f.count = 0 // the first report after expiry only resets the window
		}
		count := f.count
		f.mu.Unlock()

		if count == 1 {
			log.Debugln("ProxyGroup: %s first failed", gb.Name())
		} else if count > 1 {
			log.Debugln("ProxyGroup: %s failed count: %d", gb.Name(), count)
			if count >= gb.maxFailedTimes {
				log.Warnln("because %s failed multiple times, activate health check", gb.Name())
				check()
			}
		}

		f.mu.Lock()
		f.pending--
		if f.pending == 0 {
			f.mu.Unlock()
			return
		}
	}
}

// A refusal still bypasses the counter and can race the ordinary trigger.
// Both must use the same claim. Explicit checks and provider schedules
// remain independent of this group-local gate.
func (gb *GroupBase) healthCheck() {
	f := &gb.failures
	f.mu.Lock()
	if f.checking {
		f.mu.Unlock()
		return
	}
	f.checking = true
	f.mu.Unlock()

	gb.checkProviders()

	f.mu.Lock()
	f.count = 0
	f.checking = false
	f.mu.Unlock()
}

func (gb *GroupBase) onDialSuccess() {
	f := &gb.failures
	f.mu.Lock()
	if !f.checking {
		f.count = 0
	}
	f.mu.Unlock()
}
