package tunnel

import (
	"github.com/metacubex/mihomo/tunnel/statistic"
)

func ResetStatistic() {
	statistic.DefaultManager.ResetStatistic()
}

func Now() (up int64, down int64) {
	return statistic.DefaultManager.Now()
}

func Total() (up int64, down int64) {
	return statistic.DefaultManager.Total()
}

// Other builds can still link against an unmodified Mihomo checkout. In
// that case the notification keeps its existing one-second sampling path.
type idleRateNotifier interface {
	WatchIdleRate(func(bool)) uint64
	CancelIdleRate(uint64)
}

func WatchIdleRate(notify func(bool)) uint64 {
	if m, ok := any(statistic.DefaultManager).(idleRateNotifier); ok {
		return m.WatchIdleRate(notify)
	}
	return 0
}

func CancelIdleRate(id uint64) {
	if m, ok := any(statistic.DefaultManager).(idleRateNotifier); ok {
		m.CancelIdleRate(id)
	}
}
