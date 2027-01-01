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
