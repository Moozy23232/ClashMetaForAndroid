package lru

import "time"

// PeekWithExpire inspects a stored entry without changing its age or recency.
// The caller must check expiry. The returned value is read-only.
func (c *LruCache[K, V]) PeekWithExpire(key K) (value V, expiry time.Time, ok bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if le := c.cache[key]; le != nil {
		return le.Value.value, time.Unix(le.Value.expires, 0), true
	}
	return
}
