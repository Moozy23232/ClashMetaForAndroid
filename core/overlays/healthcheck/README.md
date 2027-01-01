# Android lazy provider timers

The source guard targets `adapter/provider/healthcheck.go` in Mihomo
`d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. Gradle adds one overlay after the
AnyTLS and traffic overlays. The generated file belongs under `core/build`.
Review the scheduling contract and generated diff whenever the pin changes.
The overlay preparation and lazy scheduling idea are adapted from #98,
commit `6063529`. Screen state does not participate in scheduling.

* Every enabled checker keeps its initial check. Non-lazy checkers retain
  their original ticker, including when no connection is using the group.
* Lazy providers have no periodic worker until a touch. The first touch
  arms the next deadline on the original interval grid. Other touches update
  one atomic timestamp. The worker retires only when it can clear that same
  timestamp. Later touches rearm it, including touches racing a slow check.
* The pinned condition is strictly less than one interval since the last
  touch. The initial probe covers touches at or before startup.
* An open provider keeps the original URLs, filters, concurrency limit and
  error handling. Each URL obtains the current proxy slice under a short lock,
  paired with the existing provider swap. No check runs under that lock.
* Closing a provider still cancels checks in flight. Stop scheduling queued
  probes after cancellation, including a task that waited for a free slot.
  A request already racing cancellation still uses the original context.
  This avoids recording failed tests for nodes that were never dialed.
* Idle ticks no longer issue debug messages about skipping an unused check.

## Reproduce on a host with Go 1.26

Run from a checkout with submodules. Use the pinned module for its existing
test dependencies. The extra test proxy overrides URLTest. No external
probe, subscription or Android device is needed.

```sh
set -eu
root="$PWD"
pin="$root/core/src/foss/golang/clash"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/traffic && go run prepare.go "$pin/tunnel/statistic" "$out/anytls/overlay.json" "$out/traffic")
(cd core/overlays/healthcheck && go run prepare.go "$pin/adapter/provider" "$out/traffic/overlay.json" "$out/health")
cd "$pin"
overlay="$out/health/overlay.json"
GODEBUG=asynctimerchan=0 go test -mod=readonly -race -count=10 -overlay="$overlay" ./adapter/provider ./tunnel/statistic ./transport/anytls/session
GODEBUG=asynctimerchan=1 go test -mod=readonly -race -count=10 -overlay="$overlay" -run '^TestAndroidHealth(Close|Check)' ./adapter/provider
go test -mod=readonly -overlay="$overlay" -run '^$' -bench '^BenchmarkAndroidHealthTouch$' -benchmem -count=5 ./adapter/provider
```

The virtual clock needs synchronous timer channels. The Android build
uses the module's own runtime settings. Check for `(*HealthCheck).runLazyClock`
in the Go function table of each packaged `libclash.so`.
Timer events, heap allocations and host process CPU time do not establish
how much battery an Android device saves.
