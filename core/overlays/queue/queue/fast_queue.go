package queue

// LastWithOk returns the most recent item and whether the queue was non-empty.
func (q *Queue[T]) LastWithOk() (last T, ok bool) {
	q.lock.RLock()
	if len(q.items) > 0 {
		last = q.items[len(q.items)-1]
		ok = true
	}
	q.lock.RUnlock()
	return last, ok
}
