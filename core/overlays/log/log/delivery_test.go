package log

import (
	"fmt"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/observable"
)

type appMarker struct{}

func (appMarker) String() string { return "[APP]" }

type countStrings struct{ calls *atomic.Int64 }

func (c countStrings) String() string { c.calls.Add(1); return "hidden" }

func requireEvent(t *testing.T, sub observable.Subscription[Event], severity LogLevel, message string) {
	t.Helper()
	select {
	case e, ok := <-sub:
		if !ok || e.LogLevel != severity || e.Payload != message {
			t.Fatalf("unexpected event %v, want %v %q", e, severity, message)
		}
	case <-time.After(3 * time.Second):
		t.Fatalf("missing %v %q", severity, message)
	}
}
func TestAndroidDelivery(t *testing.T) {
	before := Level()
	defer SetLevel(before)
	SetLevel(SILENT)
	var floor atomic.Int32
	floor.Store(int32(WARNING))
	sub := SubscribeLogcat(func(e Event) bool { return e.LogLevel >= LogLevel(floor.Load()) })
	defer UnSubscribe(sub)
	var calls atomic.Int64
	Debugln("debug %v", countStrings{&calls})
	Infoln("info %s", countStrings{&calls})
	if calls.Load() != 0 {
		t.Fatal("formatted without a consumer")
	}

	Debugln("[APP] original")
	Infoln("%v dynamic", appMarker{})
	Debugln("[AP%s joined", "P]")
	Infoln("%[2]s indexed", "unused", "[APP]")
	requireEvent(t, sub, DEBUG, "[APP] original")
	requireEvent(t, sub, INFO, "[APP] dynamic")
	requireEvent(t, sub, DEBUG, "[APP] joined")
	requireEvent(t, sub, INFO, "[APP] indexed")
	floor.Store(int32(DEBUG))
	Debugln("controller")
	requireEvent(t, sub, DEBUG, "controller")
	floor.Store(int32(WARNING))
	if !suppressed(DEBUG, "hidden") || suppressed(ERROR, "test") {
		t.Fatal("threshold not restored")
	}
	SetLevel(INFO)
	if suppressed(INFO, "console") {
		t.Fatal("console logging lost")
	}
}

func TestAndroidRawSubscriptions(t *testing.T) {
	before := Level()
	defer SetLevel(before)
	SetLevel(SILENT)
	s := SubscribeLogcat(func(e Event) bool { return e.LogLevel >= WARNING })
	defer UnSubscribe(s)
	a, b := Subscribe(), Subscribe()
	defer UnSubscribe(a)
	defer UnSubscribe(b)
	Debugln("one")
	for _, sub := range []observable.Subscription[Event]{a, b, s} {
		requireEvent(t, sub, DEBUG, "one")
	}
	UnSubscribe(a)
	UnSubscribe(a)
	Infoln("two")
	requireEvent(t, b, INFO, "two")
	requireEvent(t, s, INFO, "two")
	UnSubscribe(b)
	if !suppressed(DEBUG, "hidden") {
		t.Fatal("subscription leaked")
	}
}

func TestAndroidSlowMirrorGetsEveryWarning(t *testing.T) {
	before := Level()
	defer SetLevel(before)
	SetLevel(SILENT)
	s := SubscribeLogcat(func(e Event) bool { return e.LogLevel >= WARNING })
	defer UnSubscribe(s)
	// Use more messages than either the Observable or a 256-record queue can hold.
	const n = 640
	started, done := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(done)
		for i := 0; i < n; i++ {
			if i == 180 {
				close(started)
			}
			if i%2 == 0 {
				Warnln("event %d", i)
			} else {
				Errorln("event %d", i)
			}
		}
	}()
	<-started
	for i := 0; i < n; i++ {
		requireEvent(t, s, WARNING+LogLevel(i%2), fmt.Sprintf("event %d", i))
	}
	<-done
}

func TestAndroidLiveLogLevel(t *testing.T) {
	before := Level()
	defer SetLevel(before)
	SetLevel(INFO)
	var wg sync.WaitGroup
	wg.Add(3)
	go func() {
		defer wg.Done()
		for i := 0; i < 600; i++ {
			SetLevel(INFO + LogLevel(i%4))
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 600; i++ {
			_ = Level()
			Debugln("probe %d", i)
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 100; i++ {
			sub := Subscribe()
			done := make(chan struct{})
			go func() {
				for range sub {
				}
				close(done)
			}()
			UnSubscribe(sub)
			<-done
		}
	}()
	wg.Wait()
	// A send can finish when Observable receives it, just before fan-out.
	// Acknowledge a later marker so the next test never receives a final probe.
	fence := Subscribe()
	defer UnSubscribe(fence)
	Debugln("[APP] done")
	timeout := time.After(3 * time.Second)
	for {
		select {
		case e := <-fence:
			if e.Payload == "[APP] done" {
				return
			}
		case <-timeout:
			t.Fatal("observable did not drain")
		}
	}
}
