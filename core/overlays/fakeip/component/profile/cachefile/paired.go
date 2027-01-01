package cachefile

import (
	"bytes"
	"net/netip"

	"github.com/metacubex/bbolt"
	"github.com/metacubex/mihomo/log"
)

// PutPair retains DB.Batch's synchronous durability and cross-caller batching.
// Do not expose an address to DNS before both directions have committed.
func (s *FakeIpStore) PutPair(ip netip.Addr, host string) error {
	if s.DB == nil {
		return bbolt.ErrDatabaseNotOpen
	}
	err := s.DB.Batch(func(tx *bbolt.Tx) error {
		return s.replacePair(tx, ip, host)
	})
	if err != nil {
		log.Warnln("[CacheFile] write cache to %s failed: %s", s.DB.Path(), err.Error())
	}
	return err
}

func (s *FakeIpStore) replacePair(tx *bbolt.Tx, ip netip.Addr, host string) error {
	bucket, err := tx.CreateBucketIfNotExists(s.bucketName)
	if err != nil {
		return err
	}
	addr := ip.AsSlice()
	// Remove only the corresponding forward entry. A dangling reverse
	// entry from an interrupted older build may refer to a newer mapping.
	if old := bucket.Get(addr); len(old) != 0 && bytes.Equal(bucket.Get(old), addr) {
		if err := bucket.Delete(old); err != nil {
			return err
		}
	}
	name := []byte(host)
	if err := bucket.Put(addr, name); err != nil {
		return err
	}
	return bucket.Put(name, addr)
}
