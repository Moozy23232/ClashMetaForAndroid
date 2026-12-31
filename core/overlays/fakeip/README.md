# Android FakeIP Hot Cache & Coalesced Write-Behind Overlay

On Android, `core/src/main/golang/native/config/process.go` enables `StoreFakeIP = true`
(`Persistence: true` in `component/fakeip/pool.go`).

Upstream `component/fakeip/cachefile.go` forwards every operation directly to
`cachefile.FakeIpStore`, where `DelByIP`, `PutByIP`, and `PutByHost` each execute a
separate `bbolt.DB.Batch(...)` call. Because `fakeip.Pool.mux` serializes all callers,
`bbolt.DB.Batch` cannot coalesce concurrent DNS lookups:

- Every new domain pays 2–3 sequential `10ms` batch delays (`20–30ms` DNS stall) and
  2–3 individual `fdatasync()` flash writes.
- Every packet `LookBack(ip)` / `Exist(ip)` runs a `bbolt.DB.View` allocating `[]byte`
  and `string`.

This overlay leaves the pinned Mihomo submodule (`core/src/foss/golang/clash`) untouched
and replaces `component/fakeip/cachefile.go` (guarded by LF-normalized SHA-256
`8111a383c6ee2e8bc354953a53c61216bd0d1d1bdc740c6101d32b64bf304400`) with a
`cachefileStore` backed by:

- Bounded bidirectional hot RAM cache (`maxHotEntries = 8192`) for zero-alloc hot
  `GetByHost` / `GetByIP` / `Exist` lookups.
- Pending dirty staging maps with explicit delete tombstones for read-after-write
  consistency across `DelByIP` / `PutByIP` / `PutByHost`.
- A single `200ms` coalescing `time.AfterFunc` timer (0 timers when clean) that commits
  all staged updates in one `bbolt.DB.Update` transaction (`1 fdatasync()`), with
  immediate synchronous flush on `FlushFakeIP()`, `offsetKey`/`cycleKey` writes from
  `Pool.StoreState()`, or when staged entries reach `maxDirtyEntries = 2048`.

## Verification & Benchmarks

```bash
cd core/src/foss/golang/clash
CGO_ENABLED=1 GODEBUG=asynctimerchan=0 go test -tags=foss,with_gvisor,cmfa -race -count=5 \
  -overlay=/path/to/core/build/generated/fakeip/overlay.json ./component/fakeip
CGO_ENABLED=1 go test -tags=foss,with_gvisor,cmfa -bench=. -benchmem \
  -overlay=/path/to/core/build/generated/fakeip/overlay.json ./component/fakeip
```
