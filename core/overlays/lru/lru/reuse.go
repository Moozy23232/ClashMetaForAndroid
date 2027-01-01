package lru

// Called with c.mu held, on a miss in a full, size-bounded cache with no
// eviction callback. Never reuse nodes across a snapshot boundary. CloneTo
// owns both the list node and its entry. Normal expiry still runs afterwards.
func (c *LruCache[K, V]) reuseOldest(key K, value V, expires int64) {
	oldest := c.lru.Front()
	entry := &oldest.Value
	delete(c.cache, entry.key)
	entry.key, entry.value, entry.expires = key, value, expires
	c.lru.MoveToBack(oldest)
	c.cache[key] = oldest
}
