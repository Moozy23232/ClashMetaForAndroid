# Concurrent DNS over QUIC reconnects on Android

A response can fail after another request has replaced the shared connection.
Upstream used the *current* pointer for error cleanup, so a late failure could
close the next query's live stream. Also, concurrent cold misses could take
turns dialing under the write lock even after an earlier waiter had succeeded.

Recheck the connection under the writer lock. Only replace a failed pointer
if it is still current. Associate stream errors with the connection that
actually opened the stream, including after a redial. Explicit network resets
still invalidate the current connection. Keep the original TLS checks, DNS
framing, retry limit, transport settings and resolver selection.

The Android build composes this with the packet deadline overlay. The
preparation step rejects an unreviewed upstream hash or a conflicting mapping.
To test the resolver alone, use the project's Go toolchain and initialized
Mihomo submodule. Run from the repository root on a loopback-capable host.

```sh
core="$PWD/core/src/foss/golang/clash"
out="$(mktemp -d)"
printf '%s\n' '{"Replace":{}}' >"$out/base.json"
(cd core/overlays/doq_reconnect && go run prepare.go "$core" "$out/base.json" "$out")
cd "$core"
go test -race -count=40 -overlay="$out/overlay.json" -run '^TestAndroidDoQ' ./dns
```

A local QUIC server answers synthetic names. No public DNS or subscription
is needed. The tests count real accepted connections and queries, hold an
in-flight response across a stale stream open and late token rejection,
and check cancellation, corrupt responses, peer closure, explicit reset and
warm reuse. Only the test process trusts the fixture certificate.

For an optional before/after stress check, keep only the black-box test in
a separate overlay. On the unmodified source the exact failure count depends
on scheduling. A duplicate dial also fails the test even if all replies arrive.

```sh
python3 - "$out" <<'PY'
from pathlib import Path
import json, sys
out = Path(sys.argv[1])
mapping = json.loads((out/'overlay.json').read_text())['Replace']
[(key, src)] = [(k, Path(v)) for k,v in mapping.items() if k.endswith('/android_doq_test.go')]
probe = out/'before_test.go'
probe.write_text(src.read_text().split('func TestAndroidDoQLateFailures')[0])
(out/'before.json').write_text(json.dumps({'Replace': {key: str(probe)}}))
PY
go test -count=40 -overlay="$out/before.json" -run '^TestAndroidDoQReconnect' ./dns
```

Handshake and completion counts describe these loopback queries. Phone radio
time and battery drain require separate device measurements.

### Request cancellation and early data

The two-stream regression holds two answers on one authenticated connection.
Canceling one context sets a deadline on that stream. If the read or write
then returns the wrapped deadline error, cancel both directions of that stream
with DOQ_REQUEST_CANCELLED (0x3) and return the context error. Do not close the
pool. A malformed reply still takes the existing connection-error path.

Mihomo uses Transport.Dial for DoQ. In the pinned metacubex/quic-go revision
[2548683b76f4](https://github.com/MetaCubeX/quic-go/tree/2548683b76f4):

* transport.go lines 237–244, 311 and 338–371 pass use0RTT=false, leave the
  early channel nil and wait for HandshakeComplete. Only DialEarly enables it.
* connection.go lines 490–494 and internal/handshake/crypto_setup.go lines
  336–349 disable early data even when a stored ticket permits it. Lines
  441–450 require actual early keys to emit the rejection event.
* streams_map.go lines 111–119 and 338–349 report Err0RTTRejected for reset
  stream maps, not for a normal full handshake. A token store by itself does
  not enable early data.

Thus a peer rejecting an early DoQ stream is not a path offered by this pin.
The real-stream test also checks handshake completion and Used0RTT. The
separate token-reset test injects errors at cleanup only. Revisit ownership
and token handling if upstream switches this path to early dialing. HTTP/3
uses a separate transport.
