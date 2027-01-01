package fakeip

import (
	"fmt"
	"net/netip"
	"os"
	"path/filepath"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/bbolt"
	"github.com/metacubex/mihomo/component/profile/cachefile"
)

func openTestDB(tb testing.TB) (*bbolt.DB, string) {
	tb.Helper()
	path := filepath.Join(tb.TempDir(), "cache.db")
	db, err := bbolt.Open(path, 0o666, &bbolt.Options{Timeout: time.Second})
	if err != nil {
		tb.Fatalf("open bbolt: %v", err)
	}
	tb.Cleanup(func() { _ = db.Close() })
	return db, path
}

func flushCount(b *fastBackend) int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.flushes
}

func TestFastStoreCoalescesWritesAndRestoresState(t *testing.T) {
	db, path := openTestDB(t)
	prefix := netip.MustParsePrefix("198.18.0.0/16")
	pool, err := New(Options{IPNet: prefix})
	if err != nil {
		t.Fatalf("new pool: %v", err)
	}
	store := newCachefileStore(&cachefile.CacheFile{DB: db}, prefix)
	pool.store = store

	beforeStats := db.Stats()
	beforeWrite := beforeStats.TxStats.GetWrite()
	addrs := make([]netip.Addr, 100)
	for i := range addrs {
		addrs[i] = pool.Lookup(fmt.Sprintf("host-%d.example", i))
	}

	// Verify immediate read-after-write before background flush fires.
	beforeReads := db.Stats().TxN
	for i, ip := range addrs {
		host := fmt.Sprintf("host-%d.example", i)
		if got := pool.Lookup(host); got != ip {
			t.Fatalf("host %s got %s want %s", host, got, ip)
		}
		gotHost, ok := pool.LookBack(ip)
		if !ok || gotHost != host {
			t.Fatalf("ip %s got (%q, %v) want (%q, true)", ip, gotHost, ok, host)
		}
		if !pool.Exist(ip) {
			t.Fatalf("ip %s missing before flush", ip)
		}
	}

	// Verify hot lookups/read-after-write never opened a bbolt read transaction.
	if got := db.Stats().TxN - beforeReads; got != 0 {
		t.Fatalf("hot read transactions = %d, want 0", got)
	}

	// Flush state synchronously (as Mihomo does on shutdown/save) and verify 1 write tx.
	pool.StoreState()
	afterStats := db.Stats()
	if got := flushCount(store.backend); got != 1 {
		t.Fatalf("flushes = %d, want 1", got)
	}
	if writes := afterStats.TxStats.GetWrite() - beforeWrite; writes <= 0 || writes > 16 {
		t.Fatalf("coalesced page writes = %d, want 1..16", writes)
	}
	registryMu.Lock()
	_, stillRegistered := dirtyBackends[store.backend.key]
	registryMu.Unlock()
	if stillRegistered {
		t.Fatalf("clean backend stayed in dirtyBackends registry")
	}

	// Reopen DB from disk and verify all 100 entries and offset survived.
	_ = db.Close()
	db2, err := bbolt.Open(path, 0o666, &bbolt.Options{Timeout: time.Second, NoStatistics: true})
	if err != nil {
		t.Fatalf("reopen bbolt: %v", err)
	}
	defer db2.Close()
	pool2, err := New(Options{IPNet: prefix})
	if err != nil {
		t.Fatalf("new pool2: %v", err)
	}
	pool2.store = newCachefileStore(&cachefile.CacheFile{DB: db2}, prefix)
	pool2.restoreState()
	if pool2.offset != addrs[len(addrs)-1] {
		t.Fatalf("restored offset = %s want %s", pool2.offset, addrs[len(addrs)-1])
	}
	for i, ip := range addrs {
		host := fmt.Sprintf("host-%d.example", i)
		if gotHost, ok := pool2.LookBack(ip); !ok || gotHost != host {
			t.Fatalf("reopened ip %s got (%q, %v) want (%q, true)", ip, gotHost, ok, host)
		}
	}
}

func TestFastStoreTimerCoalescingAndZeroIdleTimers(t *testing.T) {
	db, _ := openTestDB(t)
	synctest.Test(t, func(t *testing.T) {
		b := newFastBackend(db, bucketFakeip, backendKey{db: db, is6: false}, defaultFlushDelay, maxHotEntries, maxDirtyEntries)
		for i := 0; i < 50; i++ {
			ip := netip.AddrFrom4([4]byte{198, 18, 0, byte(4 + i)})
			host := fmt.Sprintf("timer-%d.example", i)
			b.PutByIP(ip, host)
			b.PutByHost(host, ip)
		}
		if got := flushCount(b); got != 0 {
			t.Fatalf("flushed too early: %d", got)
		}
		time.Sleep(defaultFlushDelay - time.Millisecond)
		synctest.Wait()
		if got := flushCount(b); got != 0 {
			t.Fatalf("flushed before delay elapsed: %d", got)
		}
		time.Sleep(time.Millisecond)
		synctest.Wait()
		if got := flushCount(b); got != 1 {
			t.Fatalf("flushes after delay = %d, want 1", got)
		}
		b.mu.Lock()
		timerActive := b.timer != nil
		b.mu.Unlock()
		if timerActive {
			t.Fatalf("timer remained armed after clean flush")
		}
		// Staying idle must not trigger any additional flushes.
		time.Sleep(5 * time.Second)
		synctest.Wait()
		if got := flushCount(b); got != 1 {
			t.Fatalf("idle flush count = %d, want 1", got)
		}
	})
}

func TestFastStoreDelByIPTombstoneAfterHotEviction(t *testing.T) {
	db, _ := openTestDB(t)
	b := newFastBackend(db, bucketFakeip, backendKey{db: db, is6: false}, time.Hour, 2, maxDirtyEntries)
	ip1 := netip.MustParseAddr("198.18.0.4")
	b.PutByIP(ip1, "one.example")
	b.PutByHost("one.example", ip1)
	b.mu.Lock()
	if err := b.flushLocked(); err != nil {
		t.Fatalf("flush: %v", err)
	}
	clearHostMap(b.hotByHost)
	clearIPMap(b.hotByIP)
	b.mu.Unlock()

	// Delete cold persisted entry and confirm both reverse and forward lookups miss immediately.
	b.DelByIP(ip1)
	if _, ok := b.GetByIP(ip1); ok {
		t.Fatalf("GetByIP hit deleted tombstone")
	}
	if _, ok := b.GetByHost("one.example"); ok {
		t.Fatalf("GetByHost hit deleted tombstone")
	}

	b.mu.Lock()
	if err := b.flushLocked(); err != nil {
		t.Fatalf("flush delete: %v", err)
	}
	b.mu.Unlock()
	if _, ok := b.GetByIP(ip1); ok {
		t.Fatalf("GetByIP hit deleted entry after flush")
	}
	if _, ok := b.GetByHost("one.example"); ok {
		t.Fatalf("GetByHost hit deleted entry after flush")
	}
}

func TestFastStoreFlushCancelsPendingWrites(t *testing.T) {
	db, _ := openTestDB(t)
	synctest.Test(t, func(t *testing.T) {
		b := newFastBackend(db, bucketFakeip, backendKey{db: db, is6: false}, defaultFlushDelay, maxHotEntries, maxDirtyEntries)
		ip := netip.MustParseAddr("198.18.0.4")
		b.PutByIP(ip, "gone.example")
		b.PutByHost("gone.example", ip)
		if err := b.FlushFakeIP(); err != nil {
			t.Fatalf("FlushFakeIP: %v", err)
		}
		time.Sleep(defaultFlushDelay * 2)
		synctest.Wait()
		if _, ok := b.GetByIP(ip); ok {
			t.Fatalf("entry reappeared after FlushFakeIP")
		}
		if _, ok := b.GetByHost("gone.example"); ok {
			t.Fatalf("host reappeared after FlushFakeIP")
		}
	})
}

func TestFlushPendingStopsTimersAndPersists(t *testing.T) {
	db, path := openTestDB(t)
	synctest.Test(t, func(t *testing.T) {
		b := newFastBackend(db, bucketFakeip, backendKey{db: db, is6: false}, defaultFlushDelay, maxHotEntries, maxDirtyEntries)
		ip := netip.MustParseAddr("198.18.0.7")
		b.PutByIP(ip, "sleep.example")
		b.PutByHost("sleep.example", ip)
		b.mu.Lock()
		armedBefore := b.timer != nil
		b.mu.Unlock()
		if !armedBefore {
			t.Fatal("expected write-behind timer armed before FlushPending")
		}

		FlushPending()

		b.mu.Lock()
		armedAfter := b.timer != nil
		flushes := b.flushes
		b.mu.Unlock()
		if armedAfter {
			t.Fatal("timer remained armed after FlushPending")
		}
		if flushes != 1 {
			t.Fatalf("flushes = %d, want 1", flushes)
		}
		registryMu.Lock()
		remaining := len(dirtyBackends)
		registryMu.Unlock()
		if remaining != 0 {
			t.Fatalf("dirtyBackends = %d, want 0", remaining)
		}

		// Verify persisted on disk without waiting for the timer.
		_ = db.Close()
		db2, err := bbolt.Open(path, 0o666, &bbolt.Options{Timeout: time.Second, NoStatistics: true})
		if err != nil {
			t.Fatalf("reopen bbolt: %v", err)
		}
		defer db2.Close()
		var got string
		_ = db2.View(func(tx *bbolt.Tx) error {
			if bucket := tx.Bucket(bucketFakeip); bucket != nil {
				if v := bucket.Get(ip.AsSlice()); v != nil {
					got = string(v)
				}
			}
			return nil
		})
		if got != "sleep.example" {
			t.Fatalf("persisted host = %q, want %q", got, "sleep.example")
		}
	})
}

func BenchmarkFakeIPPersistentLookup(b *testing.B) {
	b.Run("upstream-bbolt-batch", func(b *testing.B) {
		path := filepath.Join(b.TempDir(), "upstream.db")
		db, err := bbolt.Open(path, 0o666, &bbolt.Options{Timeout: time.Second, NoStatistics: true})
		if err != nil {
			b.Fatal(err)
		}
		defer func() { _ = db.Close(); _ = os.Remove(path) }()
		raw := (&cachefile.CacheFile{DB: db}).FakeIpStore()
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			ip := netip.AddrFrom4([4]byte{198, 18, byte(i >> 8), byte(i)})
			host := fmt.Sprintf("h%d.example", i)
			raw.DelByIP(ip)
			raw.PutByIP(ip, host)
			raw.PutByHost(host, ip)
		}
	})

	b.Run("overlay-coalesced", func(b *testing.B) {
		db, _ := openTestDB(b)
		store := newCachefileStore(&cachefile.CacheFile{DB: db}, netip.MustParsePrefix("198.18.0.0/16"))
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			ip := netip.AddrFrom4([4]byte{198, 18, byte(i >> 8), byte(i)})
			host := fmt.Sprintf("h%d.example", i)
			store.DelByIP(ip)
			store.PutByIP(ip, host)
			store.PutByHost(host, ip)
		}
		store.backend.mu.Lock()
		_ = store.backend.flushLocked()
		store.backend.mu.Unlock()
	})
}

func BenchmarkFakeIPLookBackHot(b *testing.B) {
	db, _ := openTestDB(b)
	ip := netip.MustParseAddr("198.18.0.4")
	raw := (&cachefile.CacheFile{DB: db}).FakeIpStore()
	raw.PutByIP(ip, "hot.example")
	raw.PutByHost("hot.example", ip)

	b.Run("upstream-bbolt-view", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if _, ok := raw.GetByIP(ip); !ok {
				b.Fatal("miss")
			}
		}
	})

	store := newCachefileStore(&cachefile.CacheFile{DB: db}, netip.MustParsePrefix("198.18.0.0/16"))
	if _, ok := store.GetByIP(ip); !ok {
		b.Fatal("warmup miss")
	}
	b.Run("overlay-hot-ram", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if _, ok := store.GetByIP(ip); !ok {
				b.Fatal("miss")
			}
		}
	})
}
