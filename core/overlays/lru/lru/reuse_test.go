package lru

import (
	"fmt"
	"reflect"
	"testing"
	"time"
)

func TestCloneKeepsOriginalKeysValuesExpiryAndOrder(t *testing.T) {
	old := New[int, string](WithSize[int, string](2))
	next := New[int, string](WithSize[int, string](2))
	old.SetWithExpire(1, "a", time.Unix(123, 0))
	old.Set(2, "b")
	next.Set(3, "old")
	old.CloneTo(next)
	if next.Exist(3) {
		t.Fatal("retained previous destination")
	}
	old.SetWithExpire(1, "changed", time.Unix(321, 0))
	next.Set(4, "new") // only the clone should evict key 1
	if next.Exist(1) || !next.Exist(2) || !next.Exist(4) {
		t.Fatal("wrong order")
	}
	if v, exp, ok := old.GetWithExpire(1); !ok || v != "changed" || exp.Unix() != 321 {
		t.Fatal("clone changed original")
	}
	old.CloneTo(next)
	old.SetWithExpire(1, "later", time.Unix(555, 0))
	if v, exp, ok := next.GetWithExpire(1); !ok || v != "changed" || exp.Unix() != 321 {
		t.Fatal("late update changed clone")
	}
	next.Set(5, "new")
	if !old.Exist(2) || next.Exist(2) || !next.Exist(5) {
		t.Fatal("eviction crossed snapshot")
	}
}

func TestExpiryAndEvictionOrder(t *testing.T) {
	var seen []string
	old := time.Now().Add(-time.Hour)
	newer := time.Now().Add(time.Hour)
	cb := func(k int, v string) { seen = append(seen, fmt.Sprintf("%d=%s", k, v)) }
	c := New[int, string](WithSize[int, string](2), WithAge[int, string](60), WithEvict[int, string](cb))
	c.Set(1, "a")
	c.SetWithExpire(2, "expired", old)
	c.SetWithExpire(3, "b", newer)
	if !reflect.DeepEqual(seen, []string{"1=a", "2=expired"}) {
		t.Fatalf("order %v", seen)
	}
	if v, expiry, ok := c.GetWithExpire(3); !ok || v != "b" || expiry.Unix() != newer.Unix() {
		t.Fatal("newest")
	}
	for _, stale := range []bool{false, true} {
		s := New[int, string](WithSize[int, string](1), WithAge[int, string](60), WithStale[int, string](stale))
		s.Set(1, "old")
		s.SetWithExpire(2, "a", old)
		if s.Exist(1) || s.Exist(2) != stale {
			t.Fatal("size-one expiry")
		}
		if v, expiry, ok := s.GetWithExpire(2); ok != stale || (ok && (v != "a" || expiry.Unix() != old.Unix())) {
			t.Fatal("stale read")
		}
	}
}

func TestCloneIndependentTouchAndPointerReplacement(t *testing.T) {
	// A cache copy isolates metadata, not objects behind arbitrary pointer values.
	a := New[int, *int](WithAge[int, *int](3600), WithUpdateAgeOnGet[int, *int](), WithSize[int, *int](1))
	b := New[int, *int](WithAge[int, *int](3600), WithSize[int, *int](1))
	first, second := 17, 18
	deadline := time.Unix(time.Now().Unix()+240, 0)
	a.SetWithExpire(1, &first, deadline)
	a.CloneTo(b)
	if v, exp, ok := a.GetWithExpire(1); !ok || v != &first || !exp.After(deadline) {
		t.Fatal("source did not renew")
	}
	if v, exp, ok := b.GetWithExpire(1); !ok || v != &first || !exp.Equal(deadline) {
		t.Fatal("renewal crossed CloneTo")
	}
	b.Set(1, &second)
	if v, ok := a.Get(1); !ok || v != &first {
		t.Fatal("pointer replacement crossed CloneTo")
	}
	if v, ok := b.GetOrStore(2, func() *int { return nil }); ok || v != nil {
		t.Fatal("nullable miss")
	}
	if v, ok := b.Get(2); !ok || v != nil || b.Exist(1) {
		t.Fatal("nullable hit after reuse")
	}
	b.Clear()
	if !a.Exist(1) || b.Exist(2) {
		t.Fatal("clear crossed CloneTo")
	}
}
