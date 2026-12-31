package xsync

import (
	"sync"
	"testing"
)

func TestEmptyMapOperationsStayUninitializedAndZeroAlloc(t *testing.T) {
	var m Map[string, int]

	allocs := testing.AllocsPerRun(100, func() {
		if v, ok := m.Load("missing"); ok || v != 0 {
			t.Fatalf("unexpected Load: %v %v", v, ok)
		}
		m.Range(func(string, int) bool {
			t.Fatal("Range visited entry on empty map")
			return true
		})
		m.RangeRelaxed(func(string, int) bool {
			t.Fatal("RangeRelaxed visited entry on empty map")
			return true
		})
		if m.Size() != 0 {
			t.Fatalf("expected Size 0, got %d", m.Size())
		}
		m.Delete("missing")
		if v, loaded := m.LoadAndDelete("missing"); loaded || v != 0 {
			t.Fatalf("unexpected LoadAndDelete: %v %v", v, loaded)
		}
		if n := m.DeleteMatching(func(string, int) (bool, bool) {
			t.Fatal("DeleteMatching visited entry on empty map")
			return true, true
		}); n != 0 {
			t.Fatalf("expected 0 deleted, got %d", n)
		}
		m.Clear()
	})
	if allocs != 0 {
		t.Fatalf("expected 0 allocs on empty Map ops, got %v", allocs)
	}
	if m.table.Load() != nil {
		t.Fatal("expected zero-value Map table to remain nil after empty ops")
	}
}

func TestSmallMapRangeZeroAllocAndConcurrentSafety(t *testing.T) {
	var m Map[string, int]
	m.Store("a", 1)
	m.Store("b", 2)
	m.Store("c", 3)

	allocs := testing.AllocsPerRun(100, func() {
		sum := 0
		m.Range(func(_ string, v int) bool {
			sum += v
			return true
		})
		if sum != 6 {
			t.Fatalf("unexpected sum %d", sum)
		}
	})
	if allocs != 0 {
		t.Fatalf("expected 0 allocs on small Map Range, got %v", allocs)
	}

	var raceMap Map[int, int]
	var wg sync.WaitGroup
	for g := 0; g < 4; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				raceMap.Load(i)
				raceMap.Range(func(int, int) bool { return false })
				raceMap.RangeRelaxed(func(int, int) bool { return false })
				_ = raceMap.Size()
				if (i+id)%3 == 0 {
					raceMap.Store(i%32, i)
				} else if (i+id)%5 == 0 {
					raceMap.Delete(i % 32)
				}
			}
		}(g)
	}
	wg.Wait()
}

func BenchmarkEmptyMapLoadAndRange(b *testing.B) {
	var m Map[string, int]
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_, _ = m.Load("https://www.gstatic.com/generate_204")
		m.Range(func(string, int) bool { return true })
	}
}

func BenchmarkSmallMapRange(b *testing.B) {
	var m Map[string, int]
	m.Store("a", 1)
	m.Store("b", 2)
	m.Store("c", 3)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		sum := 0
		m.Range(func(_ string, v int) bool {
			sum += v
			return true
		})
		if sum != 6 {
			b.Fatal(sum)
		}
	}
}
