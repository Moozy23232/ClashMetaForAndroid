# Android delay history

This build overlay applies to Mihomo `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`.
It uses the last-sample idea in #98. It confines synchronization changes to
the adapter, leaving the general queue implementation and checkout untouched.

- A completed transport and an accepted HTTP status have different meanings.
  Preserve each global observation and the independently evaluated URL result.
  Each window holds at most ten observations. Snapshot readers get a copy.
- The list may pick the newest observation only if its group has no specific URL.
  A timestamp tie picks the lexically first nonempty URL. An unknown URL returns
  zero. Failed observations return 65535. A successful 65535 ms transport is
  still alive, despite having the same displayed delay as a failure.
- Each new URL has one state object for the lifetime of this proxy. The first
  state's pointer is also used for frequent liveness reads. Never cache the
  liveness decision. A new proxy with the same name starts with fresh data.
- The fast projection is specific to concrete Mihomo proxies. A wrapper may
  override the public history even if it inherits the projection method.

## Reproduce on Linux

From the project root with the pinned submodule and Android Go toolchain,
the following commands create overlays in a temporary directory. Only the
host test copy omits the Android platform DNS hook. Tests use loopback and
synthetic inputs. The benchmark populates ten observations for each of three
test URLs on 174 nodes and measures one list conversion. Its setup uses
malformed URLs that fail before dialing. It does not measure mobile battery life.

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
cd core/src/main/golang
tags=foss,with_gvisor,cmfa
export GODEBUG=asynctimerchan=0
python3 - "$out" <<'PY'
from pathlib import Path
import json, sys
out = Path(sys.argv[1])
for name in ("logs", "delay"):
    overlay = json.loads((out / name / "overlay.json").read_text())
    overlay["Replace"][str(Path("native/app/dns.go").resolve())] = ""
    (out / (name + ".json")).write_text(json.dumps(overlay))
PY
(cd "$pin" && go test -mod=readonly -tags="$tags" -race -count=10 \
  -overlay="$out/delay.json" ./adapter ./adapter/outboundgroup)
go test -mod=readonly -tags="$tags" -race -count=10 -overlay="$out/delay.json" ./native/tunnel
for variant in logs delay; do
  go test -mod=readonly -tags="$tags" -overlay="$out/$variant.json" -run '^$' \
    -bench '^BenchmarkConvertTestedGroup$' -benchmem -count=5 ./native/tunnel
done
```
