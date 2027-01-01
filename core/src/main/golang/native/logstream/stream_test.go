package logstream

import (
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/log"
)

func init() { log.SetLevel(log.SILENT) }

func wait(t *testing.T, ch <-chan struct{}) {
	t.Helper()
	select {
	case <-ch:
	case <-time.After(3 * time.Second):
		t.Fatal("log stream stalled")
	}
}

func TestStopWithoutAnotherMessage(t *testing.T) {
	closed := make(chan struct{})
	id := Start(func(log.Event) bool { return true }, func() { close(closed) })
	var wg sync.WaitGroup
	for n := 0; n < 32; n++ {
		wg.Add(1)
		go func() { defer wg.Done(); Stop(id) }()
	}
	wg.Wait()
	wait(t, closed)
	if _, ok := active.Load(id); ok {
		t.Fatal("still registered")
	}
}

func TestStopDoesNotAffectAnotherObserver(t *testing.T) {
	const text = "[APP] live"
	start := func() (int64, <-chan struct{}, <-chan struct{}) {
		got, closed := make(chan struct{}, 2), make(chan struct{})
		id := Start(func(msg log.Event) bool {
			if msg.Payload != text {
				t.Errorf("unexpected event %q", msg.Payload)
				return true
			}
			got <- struct{}{}
			return true
		}, func() { close(closed) })
		t.Cleanup(func() { Stop(id) })
		return id, got, closed
	}
	id, a, closed := start()
	other, b, done := start()
	if id == 0 || other == 0 || id == other {
		t.Fatal("invalid handles")
	}
	log.Debugln("hidden")
	log.Infoln(text)
	wait(t, a)
	wait(t, b)
	Stop(id)
	wait(t, closed)
	Stop(id)
	log.Infoln(text)
	wait(t, b)
	Stop(other)
	wait(t, done)
}

// A rejected callback produces a final diagnostic after unregistering.
// Drain it before the next test fills a subscription of known capacity.
func expectFailureLog(t *testing.T) func() {
	sub := log.Subscribe()
	reported := make(chan struct{})
	go func() {
		var once sync.Once
		for msg := range sub {
			if msg.LogLevel == log.DEBUG && msg.Payload == "Logcat subscriber closed" {
				once.Do(func() { close(reported) })
			}
		}
	}()
	return func() { defer log.UnSubscribe(sub); wait(t, reported) }
}

func TestStopWhileDelivering(t *testing.T) {
	for _, failed := range []bool{false, true} {
		if failed {
			defer expectFailureLog(t)()
		}
		entered, hold, closed := make(chan struct{}), make(chan struct{}), make(chan struct{})
		var once sync.Once
		unblock := func() { once.Do(func() { close(hold) }) }
		defer unblock()
		var count atomic.Int32
		id := Start(func(log.Event) bool {
			if count.Add(1) == 1 {
				close(entered)
				<-hold
			}
			return !failed
		}, func() { close(closed) })
		defer Stop(id)
		log.Infoln("[APP] begin")
		wait(t, entered)

		// In the pinned Observable the 201st queued send holds its mutex.
		// Quitting without draining can stop the whole logging pipeline.
		full, finished := make(chan struct{}), make(chan struct{})
		go func() {
			for i := 0; i < 400; i++ {
				log.Infoln("[APP] queued")
				if i == 200 {
					close(full)
				}
			}
			close(finished)
		}()
		wait(t, full)
		Stop(id)
		select {
		case <-closed:
			t.Fatal("released in-flight callback")
		default:
		}
		unblock()
		wait(t, closed)
		wait(t, finished)
		log.Debugln("drain barrier")
		if count.Load() != 1 {
			t.Fatal("sent queued events after stop")
		}
	}
}

func TestReceiverRejectsEvent(t *testing.T) {
	defer expectFailureLog(t)()
	closed := make(chan struct{})
	id := Start(func(log.Event) bool { return false }, func() { close(closed) })
	log.Infoln("[APP] terminate")
	wait(t, closed)
	Stop(id)
	if _, ok := active.Load(id); ok {
		t.Fatal("stale failed callback")
	}
}
