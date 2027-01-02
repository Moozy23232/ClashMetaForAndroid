package arc

import "time"

// PeekWithExpire skips ghost entries and leaves both ARC lists and target
// unchanged. The caller must check expiry. The returned value is read-only.
func (a *ARC[K, V]) PeekWithExpire(key K) (value V, expiry time.Time, ok bool) {
	a.mutex.Lock()
	defer a.mutex.Unlock()
	if e := a.cache[key]; e != nil && !e.ghost {
		return e.value, time.Unix(e.expires, 0), true
	}
	return
}
