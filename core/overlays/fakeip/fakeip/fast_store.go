package fakeip

import (
	"errors"
	"net/netip"
	"sync"
	"time"

	"github.com/metacubex/bbolt"
	"github.com/metacubex/mihomo/component/profile/cachefile"
	"github.com/metacubex/mihomo/log"
)

const (
	defaultFlushDelay = 200 * time.Millisecond
	maxHotEntries     = 8192
	maxDirtyEntries   = 2048
)

var (
	bucketFakeip  = []byte("fakeip")
	bucketFakeip6 = []byte("fakeip6")

	registryMu    sync.Mutex
	dirtyBackends = make(map[backendKey]*fastBackend)
)

// FlushPending commits all dirty FakeIP write-behind backends synchronously
// and stops their flush timers before entering screen-off standby.
func FlushPending() {
	registryMu.Lock()
	if len(dirtyBackends) == 0 {
		registryMu.Unlock()
		return
	}
	backends := make([]*fastBackend, 0, len(dirtyBackends))
	for _, b := range dirtyBackends {
		backends = append(backends, b)
	}
	registryMu.Unlock()
	for _, b := range backends {
		b.mu.Lock()
		_ = b.flushLocked()
		b.mu.Unlock()
	}
}

type backendKey struct {
	db  *bbolt.DB
	is6 bool
}

type fastBackend struct {
	db         *bbolt.DB
	bucketName []byte
	key        backendKey
	flushDelay time.Duration
	maxHot     int
	maxDirty   int

	mu        sync.Mutex
	hotByHost map[string]netip.Addr
	hotByIP   map[netip.Addr]string
	dirtyHost map[string]netip.Addr // invalid Addr => pending delete tombstone
	dirtyIP   map[netip.Addr]string // "" => pending delete tombstone
	timer     *time.Timer
	flushes   int
}

func acquireFastBackend(cache *cachefile.CacheFile, is6 bool) *fastBackend {
	bucketName := bucketFakeip
	if is6 {
		bucketName = bucketFakeip6
	}
	var db *bbolt.DB
	if cache != nil {
		db = cache.DB
	}
	if db == nil {
		return newFastBackend(nil, bucketName, backendKey{}, defaultFlushDelay, maxHotEntries, maxDirtyEntries)
	}
	key := backendKey{db: db, is6: is6}
	registryMu.Lock()
	existing := dirtyBackends[key]
	registryMu.Unlock()
	if existing != nil {
		return existing
	}
	return newFastBackend(db, bucketName, key, defaultFlushDelay, maxHotEntries, maxDirtyEntries)
}

func newFastBackend(
	db *bbolt.DB,
	bucketName []byte,
	key backendKey,
	flushDelay time.Duration,
	maxHot int,
	maxDirty int,
) *fastBackend {
	return &fastBackend{
		db:         db,
		bucketName: bucketName,
		key:        key,
		flushDelay: flushDelay,
		maxHot:     maxHot,
		maxDirty:   maxDirty,
		hotByHost:  make(map[string]netip.Addr),
		hotByIP:    make(map[netip.Addr]string),
		dirtyHost:  make(map[string]netip.Addr),
		dirtyIP:    make(map[netip.Addr]string),
	}
}

func isStateKey(host string) bool {
	return host == offsetKey || host == cycleKey
}

func (b *fastBackend) GetByHost(host string) (netip.Addr, bool) {
	b.mu.Lock()
	if ip, staged := b.dirtyHost[host]; staged {
		b.mu.Unlock()
		return ip, ip.IsValid()
	}
	if ip, ok := b.hotByHost[host]; ok {
		b.mu.Unlock()
		return ip, true
	}
	db := b.db
	b.mu.Unlock()

	if db == nil {
		return netip.Addr{}, false
	}

	var (
		ip    netip.Addr
		exist bool
	)
	_ = db.View(func(t *bbolt.Tx) error {
		if bucket := t.Bucket(b.bucketName); bucket != nil {
			if v := bucket.Get([]byte(host)); v != nil {
				ip, exist = netip.AddrFromSlice(v)
			}
		}
		return nil
	})
	if exist && !isStateKey(host) {
		b.mu.Lock()
		if _, staged := b.dirtyHost[host]; !staged {
			b.putHotHostLocked(host, ip)
		}
		b.mu.Unlock()
	}
	return ip, exist
}

func (b *fastBackend) GetByIP(ip netip.Addr) (string, bool) {
	if !ip.IsValid() {
		return "", false
	}
	b.mu.Lock()
	if host, staged := b.dirtyIP[ip]; staged {
		b.mu.Unlock()
		return host, host != ""
	}
	if host, ok := b.hotByIP[ip]; ok {
		b.mu.Unlock()
		return host, true
	}
	db := b.db
	b.mu.Unlock()

	if db == nil {
		return "", false
	}

	var (
		host  string
		exist bool
	)
	_ = db.View(func(t *bbolt.Tx) error {
		if bucket := t.Bucket(b.bucketName); bucket != nil {
			if v := bucket.Get(ip.AsSlice()); v != nil {
				host, exist = string(v), true
			}
		}
		return nil
	})
	if exist {
		b.mu.Lock()
		if _, staged := b.dirtyIP[ip]; !staged {
			b.putHotIPLocked(ip, host)
		}
		b.mu.Unlock()
	}
	return host, exist
}

func (b *fastBackend) Exist(ip netip.Addr) bool {
	_, exist := b.GetByIP(ip)
	return exist
}

func (b *fastBackend) PutByHost(host string, ip netip.Addr) {
	if b.db == nil {
		return
	}
	b.mu.Lock()
	b.dirtyHost[host] = ip
	if isStateKey(host) {
		_ = b.flushLocked()
		b.mu.Unlock()
		return
	}
	b.putHotHostLocked(host, ip)
	b.scheduleLocked()
	b.mu.Unlock()
}

func (b *fastBackend) PutByIP(ip netip.Addr, host string) {
	if b.db == nil {
		return
	}
	b.mu.Lock()
	b.dirtyIP[ip] = host
	b.putHotIPLocked(ip, host)
	b.scheduleLocked()
	b.mu.Unlock()
}

func (b *fastBackend) DelByIP(ip netip.Addr) {
	if b.db == nil || !ip.IsValid() {
		return
	}
	b.mu.Lock()
	oldHost, known := b.dirtyIP[ip]
	if !known {
		oldHost, known = b.hotByIP[ip]
	}
	if !known {
		db := b.db
		b.mu.Unlock()
		_ = db.View(func(t *bbolt.Tx) error {
			if bucket := t.Bucket(b.bucketName); bucket != nil {
				if v := bucket.Get(ip.AsSlice()); len(v) > 0 {
					oldHost = string(v)
				}
			}
			return nil
		})
		b.mu.Lock()
		// Re-check staging in case another writer updated ip while unlocked.
		if staged, ok := b.dirtyIP[ip]; ok {
			oldHost = staged
		} else if hot, ok := b.hotByIP[ip]; ok {
			oldHost = hot
		}
	}

	b.dirtyIP[ip] = ""
	delete(b.hotByIP, ip)
	if oldHost != "" {
		if cur, ok := b.dirtyHost[oldHost]; !ok || cur == ip {
			b.dirtyHost[oldHost] = netip.Addr{}
		}
		if b.hotByHost[oldHost] == ip {
			delete(b.hotByHost, oldHost)
		}
	}
	b.scheduleLocked()
	b.mu.Unlock()
}

func (b *fastBackend) FlushFakeIP() error {
	b.mu.Lock()
	b.stopTimerLocked()
	clearHostMap(b.dirtyHost)
	clearIPMap(b.dirtyIP)
	clearHostMap(b.hotByHost)
	clearIPMap(b.hotByIP)
	b.unregisterLocked()
	db := b.db
	b.mu.Unlock()

	if db == nil {
		return nil
	}
	return db.Update(func(t *bbolt.Tx) error {
		if t.Bucket(b.bucketName) == nil {
			return nil
		}
		return t.DeleteBucket(b.bucketName)
	})
}

func (b *fastBackend) putHotHostLocked(host string, ip netip.Addr) {
	if _, exists := b.hotByHost[host]; !exists && b.maxHot > 0 && len(b.hotByHost) >= b.maxHot {
		for k, v := range b.hotByHost {
			delete(b.hotByHost, k)
			if b.hotByIP[v] == k {
				delete(b.hotByIP, v)
			}
			break
		}
	}
	b.hotByHost[host] = ip
}

func (b *fastBackend) putHotIPLocked(ip netip.Addr, host string) {
	if _, exists := b.hotByIP[ip]; !exists && b.maxHot > 0 && len(b.hotByIP) >= b.maxHot {
		for k, v := range b.hotByIP {
			delete(b.hotByIP, k)
			if b.hotByHost[v] == k {
				delete(b.hotByHost, v)
			}
			break
		}
	}
	b.hotByIP[ip] = host
}

func (b *fastBackend) scheduleLocked() {
	if len(b.dirtyHost)+len(b.dirtyIP) >= b.maxDirty {
		_ = b.flushLocked()
		return
	}
	if b.db != nil {
		registryMu.Lock()
		dirtyBackends[b.key] = b
		registryMu.Unlock()
	}
	if b.timer != nil {
		return
	}
	var t *time.Timer
	t = time.AfterFunc(b.flushDelay, func() {
		b.mu.Lock()
		defer b.mu.Unlock()
		if b.timer != t {
			return
		}
		b.timer = nil
		_ = b.flushLocked()
	})
	b.timer = t
}

func (b *fastBackend) stopTimerLocked() {
	if b.timer != nil {
		b.timer.Stop()
		b.timer = nil
	}
}

func (b *fastBackend) unregisterLocked() {
	if b.db == nil {
		return
	}
	registryMu.Lock()
	if dirtyBackends[b.key] == b {
		delete(dirtyBackends, b.key)
	}
	registryMu.Unlock()
}

func clearHostMap(m map[string]netip.Addr) {
	for k := range m {
		delete(m, k)
	}
}

func clearIPMap(m map[netip.Addr]string) {
	for k := range m {
		delete(m, k)
	}
}

func (b *fastBackend) flushLocked() error {
	b.stopTimerLocked()
	if b.db == nil || (len(b.dirtyHost) == 0 && len(b.dirtyIP) == 0) {
		clearHostMap(b.dirtyHost)
		clearIPMap(b.dirtyIP)
		b.unregisterLocked()
		return nil
	}

	err := b.db.Update(func(t *bbolt.Tx) error {
		bucket, err := t.CreateBucketIfNotExists(b.bucketName)
		if err != nil {
			return err
		}
		for ip, host := range b.dirtyIP {
			key := ip.AsSlice()
			if host == "" {
				if err := bucket.Delete(key); err != nil {
					return err
				}
			} else if err := bucket.Put(key, []byte(host)); err != nil {
				return err
			}
		}
		for host, ip := range b.dirtyHost {
			key := []byte(host)
			if !ip.IsValid() {
				if err := bucket.Delete(key); err != nil {
					return err
				}
			} else if err := bucket.Put(key, ip.AsSlice()); err != nil {
				return err
			}
		}
		return nil
	})
	clearHostMap(b.dirtyHost)
	clearIPMap(b.dirtyIP)
	b.unregisterLocked()
	b.flushes++
	if err != nil && !errors.Is(err, bbolt.ErrDatabaseNotOpen) {
		log.Warnln("[CacheFile] write cache to %s failed: %s", b.db.Path(), err.Error())
	}
	return err
}
