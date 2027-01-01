# Android UDP receive ownership

This is an Android Go build overlay for the pinned MetaCubeX/mihomo revision
`d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. The build verifies the upstream
file before applying the local implementation. Review it on every core update.

A read may park while waiting on the network. The callback state belongs to a
single call, even if readers share a socket. It is separate from the payload.
No UDP receive buffer stays checked out while the socket is waiting on EAGAIN.
The positive-length payload is still owned by the caller until its release
function runs. The address can outlive that function. Empty packets still
carry their sender. Socket deadlines, the number of reads, and packet order
are unchanged. This removes repeated allocations in the receive loop. No
claim about battery drain follows from object counts.

## Reproduce

Run from the repository root after initializing the pinned submodule. Use
the project Go toolchain and a host with IPv4 and IPv6 loopback enabled.
This invokes no external DNS server or proxy.

```sh
root="$PWD/core/src/foss/golang/clash"
temp="$(mktemp -d)"
printf '%s\n' '{"Replace":{}}' >"$temp/base.json"
(cd core/overlays/udp_receive && go run prepare.go "$root" "$temp/base.json" "$temp")
(cd "$root" && go test -race -overlay="$temp/overlay.json" -count=20 -run '^TestAndroid' ./common/net/packet)
(cd "$root" && go test -overlay="$temp/overlay.json" -run '^$' -bench AndroidUDPReceive -benchmem -count=5 ./common/net/packet)
```

For the upstream comparison keep the test source and drop the production
replacement from a **temporary copy** of the overlay.

```sh
python3 - "$temp" <<'PY'
from pathlib import Path
import json, sys
out = Path(sys.argv[1])
mapping = json.loads((out / 'overlay.json').read_text())
mapping['Replace'] = {k: v for k, v in mapping['Replace'].items() if k.endswith('_test.go')}
(out / 'baseline.json').write_text(json.dumps(mapping))
PY
(cd "$root" && go test -overlay="$temp/baseline.json" -run '^$' -bench AndroidUDPReceive -benchmem -count=5 ./common/net/packet)
(cd "$root" && go test -race -overlay="$temp/baseline.json" -run AndroidPacketConcurrentFirstRead -count=20 ./common/net/packet)
```

The last command intentionally exercises an upstream data race during the
first concurrent read. It can fail on the unpatched source. Ordinary one-reader
relays do not need concurrent access to benefit from the allocation change.
