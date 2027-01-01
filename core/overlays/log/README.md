# Android log delivery

The Android build checks the pinned Mihomo log implementation and the
Android logcat registration before generating the combined overlay. Standalone
Go builds continue to use the upstream public subscription API.

Only debug and informational events can skip formatting. Both the console
and Android logcat must reject their level, and there must be no other
subscriber. If a formatting verb could produce an `[APP]` prefix, the event
goes through the original path. Explicit capture and controller subscriptions
receive the unfiltered stream. Warnings, errors and fatal handling keep the
upstream path and backpressure. No queue or background worker is added.

This takes the early filtering idea from #98 (`c565d2b`). It keeps the
existing Observable, logrus and Android delivery semantics. It does not
change probe scheduling or the number of network requests.

## Offline comparison

Run from the repository root with the pinned submodule and Go toolchain.
The baseline uses the same group, health, traffic and AnyTLS overlays.
The benchmark drives two real provider queues of 174 synthetic endpoints
each. The test replaces network operations with a counter. At INFO the
Android mirror should receive 700 redundant debug messages before the change
and zero after, with 348 checks in both cases.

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
cd core/src/main/golang
tags=foss,with_gvisor,cmfa
go test -mod=readonly -tags="$tags" -race -count=20 -overlay="$out/logs/overlay.json" github.com/metacubex/mihomo/log
for variant in groups logs; do
    go test -mod=readonly -tags="$tags" -overlay="$out/$variant/overlay.json" \
      -bench '^BenchmarkAndroidCheckLogs$' -benchmem -benchtime=200x -count=5 \
      native/config/logcat.go native/config/logcat_test.go native/config/logcat_bench_test.go
done
```

The benchmark measures a synthetic batch on the host. It cannot establish
device battery life or end-to-end network performance.
