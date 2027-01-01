package fakeip

import (
	"fmt"
	"net/netip"
	"path/filepath"
	"sync"
	"testing"

	"github.com/metacubex/bbolt"
	"github.com/metacubex/mihomo/component/profile/cachefile"
)

func pairedPool(t *testing.T, db *bbolt.DB, prefix string) *Pool {
	t.Helper()
	p, err := New(Options{IPNet: netip.MustParsePrefix(prefix), Size: 16})
	if err != nil {
		t.Fatal(err)
	}
	p.store = newCachefileStore(&cachefile.CacheFile{DB: db}, p.ipnet)
	p.restoreState()
	return p
}

func TestPairedPool(t *testing.T) {
	path := filepath.Join(t.TempDir(), "cache.db")
	open := func() *bbolt.DB {
		db, err := bbolt.Open(path, 0600, nil)
		if err != nil {
			t.Fatal(err)
		}
		db.MaxBatchDelay = 0
		t.Cleanup(func() { _ = db.Close() })
		return db
	}
	families := []string{"198.18.0.0/29", "fd00::/125"}
	type state struct {
		ip   netip.Addr
		name string
	}
	saved := [2]state{}
	db := open()
	for i, subnet := range families {
		p := pairedPool(t, db, subnet)
		// Three addresses, repeated wraparound and a case-insensitive hit.
		for n := 0; n < 32; n++ {
			name := fmt.Sprintf("%d.fixture.invalid", n)
			ip := p.Lookup(name)
			if !ip.IsValid() || !p.ipnet.Contains(ip) || p.Lookup(fmt.Sprintf("%d.Fixture.Invalid", n)) != ip {
				t.Fatalf("bad address at %d: %v", n, ip)
			}
			if want, ok := p.LookBack(ip); !ok || want != name {
				t.Fatalf("bad reverse %q", want)
			}
			if n >= 3 {
				if _, ok := p.store.GetByHost(fmt.Sprintf("%d.fixture.invalid", n-3)); ok {
					t.Fatal("reused address still points to old name")
				}
			}
			saved[i] = state{ip, name}
		}
		p.StoreState()
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	db = open()
	for i, subnet := range families {
		p := pairedPool(t, db, subnet)
		v := saved[i]
		if !p.cycle || p.offset != v.ip || p.Lookup(v.name) != v.ip {
			t.Fatal("reopen lost the pool or cursor")
		}
		if next := p.Lookup("after.invalid"); next != v.ip.Next() {
			t.Fatal("wrong next address after reopen", next)
		}
		if err := p.FlushFakeIP(); err != nil {
			t.Fatal(err)
		}
		if p.Lookup("fresh.invalid") != p.first {
			t.Fatal("wrong address after flush")
		}
	}
}

func TestPairedConcurrentReaders(t *testing.T) {
	db, err := bbolt.Open(filepath.Join(t.TempDir(), "cache.db"), 0600, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	db.MaxBatchDelay = 0
	a := pairedPool(t, db, "198.18.0.0/24")
	b := pairedPool(t, db, "fd00::/120")
	var wg sync.WaitGroup
	for _, p := range []*Pool{a, b} {
		for n := 0; n < 64; n++ {
			wg.Add(1)
			go func(pool *Pool, id int) {
				defer wg.Done()
				name := fmt.Sprintf("%d.fixture.invalid", id%16)
				addr := pool.Lookup(name)
				if got, ok := pool.LookBack(addr); !ok || got != name {
					t.Errorf("incomplete pair for %s", name)
				}
			}(p, n)
		}
	}
	wg.Wait()
}

// Read transaction IDs from the real database. There is no competing writer
// here, so the delta is exactly the number of committed write transactions.
func TestPairedWriteBudget(t *testing.T) {
	db, err := bbolt.Open(filepath.Join(t.TempDir(), "cache.db"), 0600, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	id := func() int {
		var generation int
		if err := db.View(func(tx *bbolt.Tx) error {
			generation = tx.ID()
			return nil
		}); err != nil {
			t.Fatal(err)
		}
		return generation
	}
	p := pairedPool(t, db, "198.18.0.0/29")
	start := id()
	for _, name := range []string{"one.invalid", "two.invalid", "three.invalid"} {
		if !p.Lookup(name).IsValid() {
			t.Fatal("miss failed")
		}
	}
	fresh := id()
	for i := 0; i < 100; i++ {
		if p.Lookup("ONE.INVALID") != p.first {
			t.Fatal("case-insensitive hit failed")
		}
	}
	hits := id()
	if p.Lookup("four.invalid") != p.first {
		t.Fatal("address not reused")
	}
	reuse := id()
	t.Logf("commits for 3 misses / 100 hits / 1 recycle: %d / %d / %d", fresh-start, hits-fresh, reuse-hits)
	if fresh-start != 3 || hits != fresh || reuse-hits != 1 {
		t.Fatal("unexpected commit count")
	}
}

func TestPairedCursorDuringMaintenance(t *testing.T) {
	db, err := bbolt.Open(filepath.Join(t.TempDir(), "cache.db"), 0600, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	db.MaxBatchDelay = 0
	p := pairedPool(t, db, "198.18.0.0/29")
	var wg sync.WaitGroup
	start := make(chan struct{})
	for action := 0; action < 3; action++ {
		wg.Add(1)
		go func(op int) {
			defer wg.Done()
			<-start
			for n := 0; n < 12; n++ {
				switch op {
				case 0:
					if !p.Lookup(fmt.Sprintf("%d.test.invalid", n)).IsValid() {
						t.Error("miss failed")
					}
				case 1:
					p.StoreState()
				case 2:
					if err := p.FlushFakeIP(); err != nil {
						t.Error(err)
					}
				}
			}
		}(action)
	}
	close(start)
	wg.Wait()
	if err := p.FlushFakeIP(); err != nil {
		t.Fatal(err)
	}
	addr := p.Lookup("last.invalid")
	if got, ok := p.LookBack(addr); !ok || got != "last.invalid" || addr != p.first {
		t.Fatal("inconsistent pool after maintenance")
	}
}

func TestRejectedWriteRetainsCursor(t *testing.T) {
	for _, subnet := range []string{"198.18.0.0/29", "fd00::/125"} {
		path := filepath.Join(t.TempDir(), "cache.db")
		db, err := bbolt.Open(path, 0600, nil)
		if err != nil {
			t.Fatal(err)
		}
		db.MaxBatchDelay = 0
		p := pairedPool(t, db, subnet)
		for i := 0; i < 3; i++ {
			if !p.Lookup(fmt.Sprintf("ok%d.fixture.invalid", i)).IsValid() {
				t.Fatal("initial allocation failed")
			}
		}
		last, wrapped := p.offset, p.cycle
		if err := db.Close(); err != nil {
			t.Fatal(err)
		}
		if p.Lookup("rejected.fixture.invalid").IsValid() || p.offset != last || p.cycle != wrapped {
			t.Fatal("failed write advanced allocator")
		}
		opened, err := bbolt.Open(path, 0600, nil)
		if err != nil {
			t.Fatal(err)
		}
		defer opened.Close()
		p.store = newCachefileStore(&cachefile.CacheFile{DB: opened}, p.ipnet)
		if got := p.Lookup("next.fixture.invalid"); got != p.first || !p.cycle {
			t.Fatal("incorrect address after retry", got)
		}
	}
}
