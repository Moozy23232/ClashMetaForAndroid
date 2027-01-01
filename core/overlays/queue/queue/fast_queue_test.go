package queue

import (
	"sync"
	"testing"
)

func TestQueueLastWithOkAndConcurrentSafety(t *testing.T) {
	q := New[int](8)
	if v, ok := q.LastWithOk(); ok || v != 0 {
		t.Fatalf("empty LastWithOk = (%d, %v), want (0, false)", v, ok)
	}
	q.Put(10, 20)
	if v, ok := q.LastWithOk(); !ok || v != 20 {
		t.Fatalf("LastWithOk = (%d, %v), want (20, true)", v, ok)
	}
	if allocs := testing.AllocsPerRun(100, func() {
		_, _ = q.LastWithOk()
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs on LastWithOk, got %v", allocs)
	}

	var wg sync.WaitGroup
	for g := 0; g < 4; g++ {
		wg.Add(2)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				q.Put(id*1000 + i)
			}
		}(g)
		go func() {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				_, _ = q.LastWithOk()
				_ = q.Last()
				_ = q.Pop()
			}
		}()
	}
	wg.Wait()
}
