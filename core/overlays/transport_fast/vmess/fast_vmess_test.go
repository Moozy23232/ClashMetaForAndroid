package vmess

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"encoding/binary"
	"hash/fnv"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/pool"
)

func TestVMessChunkAndAEADReaderFixes(t *testing.T) {
	var buf bytes.Buffer
	if allocs := testing.AllocsPerRun(100, func() {
		if newChunkReader(&buf) == nil {
			t.Fatal("nil")
		}
	}); allocs > 1 {
		t.Fatalf("newChunkReader allocs = %v, want <= 1", allocs)
	}

	key := make([]byte, 16)
	block, err := aes.NewCipher(key)
	if err != nil {
		t.Fatal(err)
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		t.Fatal(err)
	}
	iv := make([]byte, 16)
	if allocs := testing.AllocsPerRun(100, func() {
		if newAEADReader(&buf, aead, iv) == nil {
			t.Fatal("nil")
		}
	}); allocs > 1 {
		t.Fatalf("newAEADReader allocs = %v, want <= 1", allocs)
	}

	// Reject size < Overhead() without panicking.
	var hdr [2]byte
	binary.BigEndian.PutUint16(hdr[:], uint16(aead.Overhead()-1))
	ar := newAEADReader(bytes.NewReader(hdr[:]), aead, iv)
	out := make([]byte, 64)
	if _, err := ar.Read(out); err == nil {
		t.Fatal("expected error for frame smaller than AEAD overhead")
	}

	// Verify tampered frames return pooled buffers instead of leaking them.
	// sync.Pool randomly drops ~25% of Puts under -race, so verify misses < 48/64.
	var tampered [2 + 64]byte
	binary.BigEndian.PutUint16(tampered[:2], 64)
	seed := pool.Get(64)
	_ = pool.Put(seed)
	var misses int
	for i := 0; i < 64; i++ {
		before := pool.Get(64)
		_ = pool.Put(before)
		r := newAEADReader(bytes.NewReader(tampered[:]), aead, iv)
		if _, err := r.Read(out); err == nil {
			t.Fatal("expected AEAD auth error")
		}
		after := pool.Get(64)
		if &after[0] != &before[0] {
			misses++
		}
		_ = pool.Put(after)
	}
	if misses >= 48 {
		t.Fatalf("tampered AEAD frame leaked pooled buffers: %d/64 misses", misses)
	}
}

func TestVMessAppendFNV1a32AndAEADHeader(t *testing.T) {
	payload := []byte("vmess-request-header-test-payload")
	h := fnv.New32a()
	_, _ = h.Write(payload)
	want := h.Sum(nil)
	got := appendFNV1a32(nil, payload)
	if !bytes.Equal(got, want) {
		t.Fatalf("appendFNV1a32 = %x, want %x", got, want)
	}

	var key [16]byte
	for i := range key {
		key[i] = byte(i + 1)
	}
	ts := time.Unix(1700000000, 0)
	sealed := sealVMessAEADHeader(key, payload, ts)
	wantLen := 16 + (2 + 16) + 8 + (len(payload) + 16)
	if len(sealed) != wantLen {
		t.Fatalf("sealVMessAEADHeader len = %d, want %d", len(sealed), wantLen)
	}
}

func BenchmarkVMessSealAEADHeader(b *testing.B) {
	var key [16]byte
	payload := make([]byte, 48)
	ts := time.Unix(1700000000, 0)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_ = sealVMessAEADHeader(key, payload, ts)
	}
}

func BenchmarkVMessHashTimestamp(b *testing.B) {
	ts := time.Unix(1700000000, 0)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_ = hashTimestamp(ts)
	}
}

