package log

import (
	"fmt"
	"os"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"

	"github.com/metacubex/mihomo/common/observable"

	log "github.com/sirupsen/logrus"
)

type mirrorHook struct {
	minLevel func() LogLevel
	sink     func(Event)
}

var (
	logCh      = make(chan Event)
	source     = observable.NewObservable[Event](logCh)
	level      atomic.Int32
	subMu      sync.Mutex
	activeSubs = make(map[observable.Subscription[Event]]struct{})
	subCount   atomic.Int32
	mirror     atomic.Pointer[mirrorHook]
)

func init() {
	level.Store(int32(INFO))
	log.SetOutput(os.Stdout)
	log.SetLevel(log.DebugLevel)
	log.SetFormatter(&log.TextFormatter{
		FullTimestamp:             true,
		TimestampFormat:           "2006-01-02T15:04:05.000000000Z07:00",
		EnvironmentOverrideColors: true,
	})
}

type Event struct {
	LogLevel LogLevel
	Payload  string
}

func (e *Event) Type() string {
	return e.LogLevel.String()
}

// SetMirror registers an optional platform log sink (e.g. Android logd).
// Calling SetMirror avoids keeping a permanent Observable subscriber alive
// just to drop suppressed DEBUG/INFO events after fmt.Sprintf and channel hops.
func SetMirror(minLevel func() LogLevel, sink func(Event)) {
	if minLevel == nil || sink == nil {
		mirror.Store(nil)
		return
	}
	mirror.Store(&mirrorHook{minLevel: minLevel, sink: sink})
}

// Enabled reports whether emitting an event at logLevel has any active consumer
// (live subscriber, platform mirror, or non-Android stdout logging).
func Enabled(logLevel LogLevel) bool {
	if subCount.Load() > 0 {
		return true
	}
	if runtime.GOOS != "android" && logLevel >= LogLevel(level.Load()) {
		return true
	}
	if hook := mirror.Load(); hook != nil && logLevel >= hook.minLevel() {
		return true
	}
	return false
}

func hasAppArgPrefix(arg any) bool {
	s, ok := arg.(string)
	return ok && strings.HasPrefix(s, "[APP]")
}

func emit(logLevel LogLevel, format string, v ...any) {
	isApp := strings.HasPrefix(format, "[APP]") || (len(v) > 0 && hasAppArgPrefix(v[0]))
	if !isApp && !Enabled(logLevel) {
		return
	}
	event := newLog(logLevel, format, v...)
	if hook := mirror.Load(); hook != nil && (logLevel >= hook.minLevel() || strings.HasPrefix(event.Payload, "[APP]")) {
		hook.sink(event)
	}
	if subCount.Load() > 0 {
		logCh <- event
	}
	if runtime.GOOS != "android" {
		print(event)
	}
}

func Infoln(format string, v ...any) {
	emit(INFO, format, v...)
}

func Warnln(format string, v ...any) {
	emit(WARNING, format, v...)
}

func Errorln(format string, v ...any) {
	emit(ERROR, format, v...)
}

func Debugln(format string, v ...any) {
	emit(DEBUG, format, v...)
}

func Fatalln(format string, v ...any) {
	log.Fatalf(format, v...)
}

func Subscribe() observable.Subscription[Event] {
	sub, err := source.Subscribe()
	if err == nil && sub != nil {
		subMu.Lock()
		activeSubs[sub] = struct{}{}
		subCount.Store(int32(len(activeSubs)))
		subMu.Unlock()
	}
	return sub
}

func UnSubscribe(sub observable.Subscription[Event]) {
	subMu.Lock()
	if _, ok := activeSubs[sub]; ok {
		delete(activeSubs, sub)
		subCount.Store(int32(len(activeSubs)))
	}
	subMu.Unlock()
	source.UnSubscribe(sub)
}

func Level() LogLevel {
	return LogLevel(level.Load())
}

func SetLevel(newLevel LogLevel) {
	level.Store(int32(newLevel))
}

func print(data Event) {
	if data.LogLevel < LogLevel(level.Load()) {
		return
	}

	switch data.LogLevel {
	case INFO:
		log.Infoln(data.Payload)
	case WARNING:
		log.Warnln(data.Payload)
	case ERROR:
		log.Errorln(data.Payload)
	case DEBUG:
		log.Debugln(data.Payload)
	}
}

func newLog(logLevel LogLevel, format string, v ...any) Event {
	return Event{
		LogLevel: logLevel,
		Payload:  fmt.Sprintf(format, v...),
	}
}
