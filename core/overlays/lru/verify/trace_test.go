package verify

import (
	"crypto/sha256"
	"encoding/binary"
	"fmt"
	"math/rand"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/lru"
)

// Replay operations whose results do not depend on sharing a retired cache.
// The reference digest is from the unmodified d3dadabf common/lru package.
// Only observed values and the order of callbacks enter the digest. Do not
// include wall times or map iteration order.
func TestDeterministicTrace(t *testing.T) {
	dig := sha256.New()
	record := func(v int) { _ = binary.Write(dig, binary.LittleEndian, int64(v)) }
	seen := func(hit bool, v int) {
		if hit {
			record(1)
			record(v)
		} else {
			record(0)
		}
	}
	r := rand.New(rand.NewSource(872))
	n := 0
	for _, capacity := range []int{0, 1, 2, 5, 127} {
		for _, stale := range []bool{false, true} {
			for _, callback := range []bool{false, true} {
				opts := []lru.Option[int, int]{lru.WithSize[int, int](capacity), lru.WithAge[int, int](10000), lru.WithStale[int, int](stale)}
				if callback {
					opts = append(opts, lru.WithEvict[int, int](func(k, v int) { record(-37); record(k); record(v) }))
				}
				c := lru.New(opts...)
				for step := 0; step < 4000; step++ {
					n++
					k, v, op := r.Intn(160), r.Intn(100000), r.Intn(12)
					switch op {
					case 0, 1:
						c.Set(k, v)
					case 2:
						c.SetWithExpire(k, v, time.Unix(1, 0))
					case 3:
						c.SetWithExpire(k, v, time.Unix(4102444800, 0))
					case 4:
						c.Delete(k)
					case 5:
						x, ok := c.GetOrStore(k, func() int { return v })
						seen(ok, x)
						record(x)
					case 6, 7:
						x, ok := c.Get(k)
						seen(ok, x)
					case 8:
						x, ok := c.Compute(k, func(prev int, hit bool) (int, bool) { seen(hit, prev); return prev + v, hit && v%2 == 0 })
						seen(ok, x)
					case 9:
						if step%32 == 0 {
							c.Clear()
						}
					case 10:
						x, expiry, ok := c.GetWithExpire(k)
						seen(ok, x)
						if ok && expiry.Unix() > 4000000000 {
							record(-23)
						}
					case 11:
						d := lru.New(opts...)
						c.CloneTo(d)
						c = d
					}
					seen(c.Exist(k), k)
					seen(c.Exist(v%160), v%160)
				}
			}
		}
	}
	const original = "24e0f9d4df2fdf92060d700a9b2b392f0767001e4e063493489467c46bb574d6"
	if got := fmt.Sprintf("%x", dig.Sum(nil)); got != original || n != 80000 {
		t.Fatalf("%d operations, got %s", n, got)
	}
}
