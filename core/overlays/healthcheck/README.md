# Android HealthCheck lazy-idle clock

Mihomo is pinned at `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. At that revision every `url-test`, `fallback`, `load-balance` group and `proxy-provider` with auto health-check keeps a permanent `time.NewTicker` goroutine alive even when `lazy: true` and no traffic uses that group or provider, and every `touch()` boxes a `time.Time` value onto the heap through `atomic.TypedValue[time.Time]`.

This overlay task consumes the traffic clock overlay and adds a checked derived copy of `adapter/provider/healthcheck.go`. The LF SHA-256 guard fails the build on upstream drift. The pinned submodule checkout stays clean.

- Non-lazy health checks (`lazy: false`) keep their original `time.NewTicker` loop unchanged.
- Lazy health checks (`lazy: true`) still launch their initial startup `go hc.check()`, then keep zero timers and zero background goroutines while untouched.
- `touch()` stores a monotonic nanosecond offset in an `atomic.Int64` (`0 B/op, 0 allocs/op`) and wakes a single timer aligned to the original `hc.interval` grid only when transitioning out of idle.
- Once a check completes with no newer `touch()`, the timer and goroutine exit immediately without an extra idle expiry wakeup. Any `touch()` racing the sleep transition either observes `active == false` and re-arms under `clock.mu` or is picked up by the post-store recheck.

## Check locally

Run from the Android project root with submodules initialized and the repository MetaCubeX Go 1.26 toolchain:

```sh
root="$PWD"
out="$(mktemp -d)"
pin="$root/core/src/foss/golang/clash"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/traffic && go run prepare.go "$pin/tunnel/statistic" "$out/anytls/overlay.json" "$out/traffic")
(cd core/overlays/healthcheck && go run prepare.go "$pin/adapter/provider" "$out/traffic/overlay.json" "$out/healthcheck")
(cd core/src/main/golang && CGO_ENABLED=1 GODEBUG=asynctimerchan=0 go test -tags=foss,with_gvisor,cmfa -race -count=5 -overlay="$out/healthcheck/overlay.json" github.com/metacubex/mihomo/adapter/provider github.com/metacubex/mihomo/tunnel/statistic github.com/metacubex/mihomo/transport/anytls/session)
```
