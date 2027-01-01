# Android in-memory LRU caches

For Mihomo `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`, the overlay changes how
`common/lru` stores entries. The Android build checks the source hash first.

## Reload invariant

When an IP receives a new result after `ResolverEnhancer.PatchFrom`, the
previous and current caches have separate locks. A pointer to an entry shared
by both lists lets an update in either cache overwrite the other. Reusing the
pointed-to entry after eviction can even associate the old key with a different
host in the other pool. Both cases are covered by the offline tests.

Each list node now owns its key, value and expiration. `CloneTo` copies those
fields in recency order under the existing locks. Values retain ordinary Go
assignment semantics. A pointer stored as the value still points to the same
object until replaced. The two users of `CloneTo` here store strings and
`netip.Addr` values. This change does not affect the disk-backed FakeIP store.

The full-cache reuse idea comes from #98 (`194a7ec`). Only a miss in a full,
bounded cache without an eviction callback can repurpose the oldest node.
The existing age checks, stale mode, update-on-read and callback path remain.
The overlay also applies to non-DNS callers of the generic cache, such as
sticky selection, sniffer skip lists and TUIC fragments. It changes no
capacities, expiry settings or protocol handling.

## Reproduce locally

Run in the repository root on Linux with the pinned submodule initialized,
the project Go toolchain and modules available. The fixture uses local memory
pools, addresses reserved for tests and `.invalid` names. There are no DNS
lookups or remote endpoints in this test. The reference trace retires the old
cache after every copy. The separate regression cases keep both caches live.

```sh
set -eu
pin="$PWD/core/src/foss/golang/clash"
binding="$PWD/core/src/main/golang/native/config/logcat.go"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/traffic && go run prepare.go "$pin/tunnel/statistic" "$out/anytls/overlay.json" "$out/traffic")
(cd core/overlays/healthcheck && go run prepare.go "$pin/adapter/provider" "$out/traffic/overlay.json" "$out/health")
(cd core/overlays/outboundgroup && go run prepare.go "$pin/adapter/outboundgroup" "$out/health/overlay.json" "$out/groups")
(cd core/overlays/log && go run prepare.go "$pin/log" "$out/groups/overlay.json" "$out/logs" "$binding")
(cd core/overlays/delay && go run prepare.go "$pin/adapter" "$out/logs/overlay.json" "$out/delay")
(cd core/overlays/lru && go run prepare.go "$pin/common/lru" "$out/delay/overlay.json" "$out/lru")
tests="$PWD/core/overlays/lru/verify"
cd "$pin"
tags=foss,with_gvisor,cmfa
file="$out/lru/overlay.json"
go test -mod=readonly -tags="$tags" -overlay="$file" -race -count=10 ./common/lru
go test -mod=readonly -tags="$tags" -overlay="$file" -race -count=10 \
  -run '^Test(Skipper_|Pool_(Basic|Case_|MaxCacheSize|CycleUsed|DoubleMapping|Clone|Error|FlushMemoryCache))' ./component/fakeip
go test -mod=readonly -tags="$tags" -overlay="$file" -race -count=5 "$tests"/*.go
export GOMAXPROCS=2
for variant in delay lru; do
  go test -mod=readonly -tags="$tags" -overlay="$out/$variant/overlay.json" \
    -run '^TestDeterministicTrace$' -bench '^BenchmarkMapping$' -benchmem -count=5 "$tests"/*.go
done
```

The benchmark measures a full 4,096-entry mapping cache receiving new keys,
mapping hits, a configuration reload and an in-memory IPv6 FakeIP pool with
changing hosts. Results vary with the host and workload. This is a CPU and
allocation microbenchmark. Phone power and end-to-end latency need device
measurements.
