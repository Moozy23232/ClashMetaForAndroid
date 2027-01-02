# Android group lookup

For Mihomo `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. The three overlaid files and provider implementation
are checked before building. This follows the immutable group snapshot and
constant-time selector lookup idea from #98, commits `4f728a0` and `348f894`.

- Group membership and filters are fixed when a group is constructed. An
  Android lookup still touches every provider when requested, including
  cache hits. A provider version change triggers the upstream collection,
  filtering and ordering code under the group lock. Lists returned by
  `Proxies()` must be treated as read-only, as in the pinned core.
- The selector remembers the requested name and the first matching index
  within a single list revision. Replacement nodes with identical names
  get a new revision. No reference from a selection retains a retired list.
  Empty results release the last list and retry on the next lookup.
- Failed `Set` calls preserve the prior selection. A missing forced choice
  falls back to the first entry and is retried when membership changes.
  Readers cannot publish a stale hint over a concurrent user choice. Existing
  connections keep their original adapter.

URLTest keeps its 10-second decision window while the provider list stays
unchanged. A list replacement invalidates the cached index. Tolerance uses
the currently matching adapter's delay and health, including when every
name and position stayed the same. A concurrent explicit choice or health
reset supersedes an in-flight calculation.

## Concurrent dial failures

A slow provider check used to hold the failure counter lock until all its
probes returned. Later failures each left a goroutine waiting for that
lock. First-write successes and the end of a check could also reset the
counter concurrently with an increment.

The failure classifier still runs asynchronously. Ordinary failures within
one group now leave one count each. The first reporter processes them in
turn and releases the lock before logging or invoking that group's check.
All call sites on a group use the same callback. A check in one group
cannot block the failure counter of another group sharing its provider.
The timeout is still evaluated when processing each failure. The first
failure starts the window, equality is inside it and the first late
failure clears the count.

A refusal still requests an immediate check. The gate excludes overlapping
group checks. If a refusal finishes between a threshold decision and the
call to the gate, the decided callback still runs. Provider result sharing
and scheduled checks are unchanged. This bounds the number of reporters
waiting for I/O. It does not bound the number of attempts or promise fewer
probes.

## Reproduce

From the project root with the pinned submodule checked out, use the same
Go toolchain as the Android build. These host tests use synthetic endpoints.
The timing covers lookup up to a stub dial, with no network I/O or encryption.

```sh
set -eu
pin="$PWD/core/src/foss/golang/clash"
bench="$PWD/core/overlays/outboundgroup/benchmark/selector_test.go"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/traffic && go run prepare.go "$pin/tunnel/statistic" "$out/anytls/overlay.json" "$out/traffic")
(cd core/overlays/healthcheck && go run prepare.go "$pin/adapter/provider" "$out/traffic/overlay.json" "$out/health")
(cd core/overlays/outboundgroup && go run prepare.go "$pin/adapter/outboundgroup" "$out/health/overlay.json" "$out/groups")
cd "$pin"
export GODEBUG=asynctimerchan=0
tags=foss,with_gvisor,cmfa
go test -tags="$tags" -mod=readonly -race -count=10 -overlay="$out/groups/overlay.json" \
  ./adapter/outboundgroup ./adapter/provider ./tunnel/statistic ./transport/anytls/session
for version in health groups; do
  go test -tags="$tags" -mod=readonly -overlay="$out/$version/overlay.json" \
    -run '^$' -bench BenchmarkSelectorDial -benchmem -count=5 "$bench"
done
```

The first benchmark uses the earlier three overlays. The second also
applies group lookup. Compare per-operation allocations and the same group
size across builds. These measurements cannot establish device battery life.
