package lru

import "time"

func (c *LruCache[K, V]) set(key K, value V) {
	now := int64(0)
	expires := int64(0)
	if c.maxAge > 0 {
		now = time.Now().Unix()
		expires = now + c.maxAge
	}
	c.setWithExpireUnix(key, value, expires, now)
}

// SetWithExpire stores any representation of a response for a given key and given expires.
// The expires time will round to second.
func (c *LruCache[K, V]) SetWithExpire(key K, value V, expires time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()

	c.setWithExpireUnix(key, value, expires.Unix(), 0)
}

func (c *LruCache[K, V]) setWithExpireUnix(key K, value V, expires int64, now int64) {
	if le, ok := c.cache[key]; ok {
		c.lru.MoveToBack(le)
		e := le.Value
		e.value = value
		e.expires = expires
	} else if c.maxSize > 0 && c.onEvict == nil && c.lru.Len() >= c.maxSize {
		// Reuse the evicted front node and entry directly to avoid 2 heap
		// allocations per insert during steady-state cache churn.
		le := c.lru.Front()
		e := le.Value
		delete(c.cache, e.key)
		e.key = key
		e.value = value
		e.expires = expires
		c.lru.MoveToBack(le)
		c.cache[key] = le
	} else {
		e := &entry[K, V]{key: key, value: value, expires: expires}
		c.cache[key] = c.lru.PushBack(e)

		if c.maxSize > 0 && c.lru.Len() > c.maxSize {
			c.deleteElement(c.lru.Front())
		}
	}

	c.maybeDeleteOldest(now)
}

func (c *LruCache[K, V]) get(key K) *entry[K, V] {
	le, ok := c.cache[key]
	if !ok {
		return nil
	}

	var now int64
	if c.maxAge > 0 && (!c.staleReturn || c.updateAgeOnGet) {
		now = time.Now().Unix()
	}

	if !c.staleReturn && c.maxAge > 0 && le.Value.expires <= now {
		c.deleteElement(le)
		c.maybeDeleteOldest(now)

		return nil
	}

	c.lru.MoveToBack(le)
	el := le.Value
	if c.maxAge > 0 && c.updateAgeOnGet {
		el.expires = now + c.maxAge
	}
	return el
}

func (c *LruCache[K, V]) maybeDeleteOldest(now int64) {
	if !c.staleReturn && c.maxAge > 0 {
		if now == 0 {
			now = time.Now().Unix()
		}
		for le := c.lru.Front(); le != nil && le.Value.expires <= now; le = c.lru.Front() {
			c.deleteElement(le)
		}
	}
}
