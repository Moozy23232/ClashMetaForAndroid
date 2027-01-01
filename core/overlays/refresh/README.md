# Expired provider refresh on Android

An HTTP proxy or rule provider can start with a previously downloaded
file or a bundled copy. If that copy has expired, the pinned fetcher
calculates a non-positive delay, refreshes once, then starts a timer
with the same expired delay. This schedules a second GET immediately.

The overlay propagates the existing update result to the initial
scheduler. Only success, including unchanged data and HTTP 304, starts
the next full interval from completion. Failed reads, parse errors and
failed writes retain the immediate recovery attempt and later backoff.
Manual updates, ordinary periodic pulls, file watchers, health checks
and traffic keep their original paths. No screen-state dependency.

## Reproduce with Go 1.26

Run in a checkout with initialized submodules and the pinned Go modules
available locally. The timer test uses a virtual clock. The second test
uses the real HTTP vehicle, a loopback server and real timers.

```sh
set -eu
pin="$PWD/core/src/foss/golang/clash"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/traffic && go run prepare.go "$pin/tunnel/statistic" "$out/anytls/overlay.json" "$out/traffic")
(cd core/overlays/healthcheck && go run prepare.go "$pin/adapter/provider" "$out/traffic/overlay.json" "$out/health")
(cd core/overlays/refresh && go run prepare.go "$pin/component/resource" "$out/health/overlay.json" "$out/refresh")
cd "$pin"
overlay="$out/refresh/overlay.json"
GODEBUG=asynctimerchan=0 go test -mod=readonly -race -count=20 -overlay="$overlay" ./component/resource ./adapter/provider ./rules/provider
GODEBUG=asynctimerchan=1 go test -mod=readonly -race -count=20 -overlay="$overlay" -run '^TestOverdueHTTP$' ./component/resource
```

With the same tests applied to the unmodified fetcher from
`d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`, the HTTP fixture gets two
requests. The patched fixture should see one. This count only applies
to initialization with an expired cache and a successful refresh.
It does not measure Android battery drain.

## File change callbacks

The pinned fswatch dependency delays an update for 100 ms after a write.
Closing the underlying file watcher does not retract an already scheduled
callback. The callback now checks the fetcher's own cancellation signal
before starting work. This avoids reopening and parsing an obsolete file.
An update already in progress can finish. This does not cancel the timer
inside fswatch or change periodic network requests. The regression test
delivers the delayed callback directly to avoid depending on host timing.
