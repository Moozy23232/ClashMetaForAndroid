package singleflight

// ShareInFlight reports whether a DoChan call is already doing this work.
// Count the duplicate exactly like DoChan (the DNS retry policy uses Shared),
// but leave no result channel or waiter for a caller that discards the answer.
func (g *Group[T]) ShareInFlight(key string) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if c := g.m[key]; c != nil && !g.StoreResult && len(c.chans) != 0 {
		c.dups++
		return true
	}
	return false
}
