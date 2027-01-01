package log

import (
	"sync"
	"sync/atomic"

	"github.com/metacubex/mihomo/common/observable"
)

// Keep the platform mirror on the original Observable. All other listeners
// (including /logs and interactive capture) can request the unfiltered stream.
type androidSink struct {
	sub    observable.Subscription[Event]
	accept func(Event) bool
}

var (
	mirror      atomic.Pointer[androidSink]
	subscribers sync.Map
	rawCount    atomic.Int32
)

// SubscribeLogcat registers the Android system mirror. accept receives an
// event with only its level set. Dynamic application prefixes bypass this test.
func SubscribeLogcat(accept func(Event) bool) observable.Subscription[Event] {
	// Reserve full delivery before publishing the channel. A second mirror
	// subscribes normally so one listener can never set another's threshold.
	rawCount.Add(1)
	sub, _ := source.Subscribe()
	if sub == nil || accept != nil && mirror.CompareAndSwap(nil, &androidSink{sub, accept}) {
		rawCount.Add(-1)
	} else {
		subscribers.Store(sub, struct{}{})
	}
	return sub
}

func Subscribe() observable.Subscription[Event] {
	return SubscribeLogcat(nil)
}

func UnSubscribe(sub observable.Subscription[Event]) {
	source.UnSubscribe(sub)
	if s := mirror.Load(); s != nil && s.sub == sub {
		mirror.CompareAndSwap(s, nil)
	}
	if _, registered := subscribers.LoadAndDelete(sub); registered {
		rawCount.Add(-1)
	}
}

func suppressed(severity LogLevel, format string) bool {
	if severity >= Level() || rawCount.Load() != 0 {
		return false
	}
	m := mirror.Load()
	if m == nil || m.accept(Event{LogLevel: severity}) {
		return false
	}
	// Android always forwards a formatted [APP] prefix. If a verb could
	// construct any part of it, defer to the existing post-format filter.
	const marker = "[APP]"
	for i := 0; i < len(marker); i++ {
		if i >= len(format) || format[i] == '%' {
			return false
		}
		if format[i] != marker[i] {
			return true
		}
	}
	return false
}
