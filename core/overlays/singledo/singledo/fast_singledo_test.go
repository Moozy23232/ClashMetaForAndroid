package singledo

import (
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestSingleDoConcurrentHitAndReset(t *testing.T) {
	s := NewSingle[int](50 * time.Millisecond)
	var calls atomic.Int64
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				v, err, _ := s.Do(func() (int, error) {
					return int(calls.Add(1)), nil
				})
				if err != nil || v <= 0 {
					t.Errorf("unexpected result v=%d err=%v", v, err)
					return
				}
				if id == 0 && i%25 == 0 {
					s.Reset()
				}
			}
		}(g)
	}
	wg.Wait()
	if calls.Load() == 0 {
		t.Fatal("expected at least one fn execution")
	}
}

func BenchmarkSingleDoParallelHit(b *testing.B) {
	s := NewSingle[int](time.Hour)
	_, _, _ = s.Do(func() (int, error) { return 42, nil })
	b.ReportAllocs()
	b.RunParallel(func(pb *testing.PB) {
		for pb.Next() {
			v, err, shared := s.Do(func() (int, error) { return 0, nil })
			if err != nil || v != 42 || !shared {
				b.Fatalf("unexpected v=%d err=%v shared=%v", v, err, shared)
			}
		}
	})
}
