// Package logstream owns interactive Android log observers. The permanent
// logcat mirror and external controllers have separate subscriptions.
package logstream

import (
	"strings"
	"sync"
	"sync/atomic"

	"github.com/metacubex/mihomo/log"
)

var (
	next   atomic.Int64
	active sync.Map // int64 -> chan struct{}
)

// Start returns an opaque handle. Only the reader can access or release the
// callback. In particular Stop must not free a JNI reference in use.
func Start(receive func(log.Event) bool, release func()) int64 {
	sub := log.Subscribe()
	if sub == nil {
		release()
		return 0
	}
	id := next.Add(1)
	stop := make(chan struct{})
	active.Store(id, stop)
	go func() {
		failed := forward(sub, stop, receive)
		active.Delete(id)
		release()

		// Observable holds its mutex while sending. If our buffer is full,
		// waiting for UnSubscribe on this goroutine would block both ends.
		go log.UnSubscribe(sub)
		for range sub {
		}
		if failed {
			log.Debugln("Logcat subscriber closed")
		}
	}()
	return id
}

func Stop(id int64) {
	if stop, ok := active.LoadAndDelete(id); ok {
		close(stop.(chan struct{}))
	}
}

func forward(events <-chan log.Event, stop <-chan struct{}, receive func(log.Event) bool) (failed bool) {
	for {
		select {
		case <-stop:
			return false
		case msg, ok := <-events:
			if !ok {
				return false
			}
			if msg.LogLevel < log.Level() && !strings.HasPrefix(msg.Payload, "[APP]") {
				continue
			}
			// Stop can be ready together with a queued event.
			select {
			case <-stop:
				return false
			default:
			}
			if !receive(msg) {
				return true
			}
		}
	}
}
