package log

import (
	"fmt"
	"sync"
	"sync/atomic"
	"testing"
)

func TestFastLogMirrorSubscriberAndLevel(t *testing.T) {
	origLevel := Level()
	defer SetLevel(origLevel)
	defer SetMirror(nil, nil)

	SetLevel(ERROR)
	var mirrorEvents []Event
	var mu sync.Mutex
	floor := WARNING
	SetMirror(func() LogLevel { return floor }, func(e Event) {
		mu.Lock()
		mirrorEvents = append(mirrorEvents, e)
		mu.Unlock()
	})

	Debugln("suppressed debug %d", 1)
	Infoln("suppressed info %d", 2)
	Infoln("[APP] kept app info %d", 3)
	Warnln("kept warn %d", 4)
	Errorln("kept error %d", 5)

	mu.Lock()
	gotMirror := append([]Event(nil), mirrorEvents...)
	mu.Unlock()
	if len(gotMirror) != 3 {
		t.Fatalf("mirror events = %+v, want 3 ([APP], warn, error)", gotMirror)
	}

	sub := Subscribe()
	if !Enabled(DEBUG) {
		t.Fatal("Enabled(DEBUG) should be true while a subscriber is attached")
	}
	Debugln("live subscriber debug %d", 6)
	ev := <-sub
	if ev.LogLevel != DEBUG || ev.Payload != "live subscriber debug 6" {
		t.Fatalf("subscriber got %+v", ev)
	}
	UnSubscribe(sub)
	UnSubscribe(sub) // idempotent double unsubscribe
	if subCount.Load() != 0 {
		t.Fatalf("subCount = %d, want 0", subCount.Load())
	}
	if Enabled(DEBUG) {
		t.Fatal("Enabled(DEBUG) should be false after unsubscribe with WARNING mirror floor")
	}
}

func TestFastLogConcurrentLevelAndMirror(t *testing.T) {
	origLevel := Level()
	defer SetLevel(origLevel)
	defer SetMirror(nil, nil)

	var seen atomic.Int64
	SetMirror(func() LogLevel { return ERROR }, func(Event) {
		seen.Add(1)
	})

	var wg sync.WaitGroup
	for g := 0; g < 4; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 1000; i++ {
				SetLevel(LogLevel(i % 4))
				Debugln("dbg %d %d", id, i)
				if i%50 == 0 {
					Errorln("err %d %d", id, i)
				}
			}
		}(g)
	}
	wg.Wait()
	if seen.Load() != 80 {
		t.Fatalf("seen errors = %d, want 80", seen.Load())
	}
}

func BenchmarkLogDebugSuppressed(b *testing.B) {
	origLevel := Level()
	defer SetLevel(origLevel)
	defer SetMirror(nil, nil)
	SetLevel(WARNING)
	SetMirror(func() LogLevel { return WARNING }, func(Event) {})

	b.Run("overlay-fast-log", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			Debugln("[Rule] use default rules for %s (%d)", "example.com", i)
		}
	})

	b.Run("upstream-sprintf-baseline", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			_ = fmt.Sprintf("[Rule] use default rules for %s (%d)", "example.com", i)
		}
	})
}

func BenchmarkLogInfoSuppressedAtWarning(b *testing.B) {
	origLevel := Level()
	defer SetLevel(origLevel)
	defer SetMirror(nil, nil)
	SetLevel(WARNING)
	SetMirror(func() LogLevel { return WARNING }, func(Event) {})

	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		Infoln("[TCP] 127.0.0.1:%d --> example.com:443 match MATCH", i)
	}
}
