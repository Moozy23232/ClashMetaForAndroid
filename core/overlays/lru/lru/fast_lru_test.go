package lru

import (
	"fmt"
	"testing"
	"time"
)

func TestFastLRUEvictionReuseAndExpiry(t *testing.T) {
	c := New[int, int](WithSize[int, int](2), WithAge[int, int](60))
	c.Set(1, 10)
	c.Set(2, 20)
	frontPtr := c.lru.Front()
	c.Set(3, 30)
	if c.lru.Len() != 2 {
		t.Fatalf("len = %d, want 2", c.lru.Len())
	}
	if c.lru.Back() != frontPtr {
		t.Fatal("expected evicted front node to be reused when onEvict is nil")
	}
	if _, ok := c.Get(1); ok {
		t.Fatal("key 1 should have been evicted")
	}
	if v, ok := c.Get(3); !ok || v != 30 {
		t.Fatalf("key 3 got (%d, %v), want (30, true)", v, ok)
	}
}

func BenchmarkLruSteadyStateChurn(b *testing.B) {
	c := New[string, int](WithSize[string, int](256), WithAge[string, int](300))
	keys := make([]string, 512)
	for i := range keys {
		keys[i] = fmt.Sprintf("domain-%d.example.com", i)
	}
	for i := 0; i < 256; i++ {
		c.Set(keys[i], i)
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		c.Set(keys[i&511], i)
	}
}

func BenchmarkLruGetHitWithAge(b *testing.B) {
	c := New[string, int](WithSize[string, int](256), WithAge[string, int](300), WithUpdateAgeOnGet[string, int]())
	c.SetWithExpire("hot.example.com", 42, time.Now().Add(time.Hour))
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if v, ok := c.Get("hot.example.com"); !ok || v != 42 {
			b.Fatal("unexpected miss")
		}
	}
}
