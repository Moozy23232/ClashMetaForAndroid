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

## Releasing DNS over HTTPS connections after a profile change

The Android build also patches the pinned doh.go. On a profile switch,
executor.updateDNS installs the replacement resolver. The subsequent
ResetConnection operates on that replacement. The retired resolver relies
on its existing finalizer to close its HTTP transport. A dial closure
capturing the entire resolver creates a reference back from the pooled
connection to its owner. The old endpoint can still receive keepalive
traffic after the switch.

Capture only the dialer for HTTP/1.1 and HTTP/2. For HTTP/3 also capture the
server host and use the same QUIC dial helper in the probe and transport.
Keep the resolver reachable through the entire exchange, including reading
the response body and retries. Collection timing is up to the Go runtime.
There is no new GC call, timer, poll or timeout change in the app. Connections
held by active resolvers keep their existing liveness checks.

After the preparation steps above, run from the Mihomo directory.

```sh
go test -race -count=10 -overlay="$out/overlay.json" -run '^TestAndroidDoH(Release|BodyInFlight)$' ./dns
```

The fixtures trust the local test certificate only inside the test process.
They exercise HTTP/2 and HTTP/3 over loopback, reuse after GC, a response
held between headers and body, and server-observed closure after the last
owner is dropped. Collection in these tests is explicit to bound the wait.

For a real-time comparison, remove only the DoH source replacement while
retaining the same tests. Set the interval in seconds. Each arm runs two
windows, one with a live resolver and one with the owner released. Both
windows start after three warm-up queries. The live arm must still reuse its
connection. Counts include both directions and teardown packets.

```sh
python3 - "$out" <<'PY'
from pathlib import Path
import json, sys
out = Path(sys.argv[1])
overlay = json.loads((out / 'overlay.json').read_text())
key, = [k for k in overlay['Replace'] if k.endswith('/dns/doh.go')]
del overlay['Replace'][key]
(out / 'prior-doh.json').write_text(json.dumps(overlay))
PY
for variant in prior-doh overlay; do
  CMFA_DOH_IDLE_SECONDS=180 go test -count=1 -timeout=10m -v \
    -overlay="$out/$variant.json" -run '^TestAndroidDoHIdleTraffic$' ./dns
done
```

HTTP/3 counts are UDP datagrams and payload bytes on a local test socket.
They can vary with packetization and path MTU discovery. They measure neither
radio wakeups nor phone battery use. This fix concerns obsolete resolvers.
A device that keeps one profile active will not get this benefit.

## DoT uses the existing DNS request deadline

The pinned DoT transport used `ExchangeWithConn`, which starts an independent
five-second read/write budget even if dialing and TLS setup have already spent
part of the original query deadline. Use the existing miekg/dns
`ExchangeWithConnContext` so the read/write deadlines are capped by the
caller's remaining budget. No new timers, cancellation callbacks, protocol
settings or background jobs. Ordinary successful-race cancellation still
allows the borrowed connection to finish a valid response and be reused.

The socket timer may fire before the context timer publishes its error.
On the failed read/write path only, `expiredDoTBudget` recognizes a wrapped
`os.ErrDeadlineExceeded`. It returns the context's already-published
cancellation, or `context.DeadlineExceeded` when its absolute deadline
has passed. There is then no remaining query budget for a pooled-connection
retry. A socket timeout before the context deadline and unrelated I/O errors
retain the existing retry/error behavior. Successful replies never pass
through this helper.

Run the local TLS regression tests from the Mihomo directory:

```sh
go test -race -count=50 -overlay="$out/overlay.json" -run '^TestAndroidDoT' ./dns
```

The loopback tests cover reuse after an expired previous caller deadline,
partial-response timeout on a borrowed connection, redial and reset,
late successful race losers, deadline after TLS handshake, and wrapped
socket timeout mapping when the context timer has not yet fired, with
negative checks for unrelated/early errors. This change
is about the failure tail, not about stopping every canceled race loser.
No Android phone battery measurement is implied.

## HTTP client ownership during DNS over HTTPS recovery

An HTTP/3 connection can become unreachable while idle, for example if
its previous network mapping disappears. Several concurrent requests can
then report failures from the same HTTP client. Without an identity check,
each one can close a replacement that a preceding request has already
created. This also affects the final cleanup of non-retryable HTTP errors.

Pass the client that made the attempt to both reset sites. Under the
existing lock, reuse a newer client without changing its transport or
QUIC token store. A rejection from the current client still replaces
its token store. The two-retry limit, deadlines, idle maintenance,
HTTP version selection and explicit network reset are unchanged.
This does not prevent a failure on the still-current client from
interrupting other streams on that client.

Run in the Mihomo directory with the prepared Android overlay. The first
test injects errors into an old transport and keeps a real response open on
the replacement. The early-data rejection is fault injection, not a claim
that the loopback origin negotiated 0-RTT.

```sh
go test -count=10 -race -overlay="$out/overlay.json" \
  -run '^TestAndroidDoHDelayedFailure$' ./dns
CMFA_DOH_HANDOVER=1 go test -count=3 -v -overlay="$out/overlay.json" \
  -run '^TestAndroidDoHIdleHandover$' ./dns
```

The second test needs a real clock. Its HTTP/3 loopback server advertises
a five-second idle timeout. After three warm-up queries, only traffic on
the already established path is dropped. Sixteen distinct questions use
the normal resolver after 4.1 seconds, followed by one more query. Check
that the server accepts exactly one replacement and all answers are
correct. Counts include UDP reads on the lost path and actual UDP writes.
Tests make no external connections and do not measure radio power.

## Consistent Android system DNS lists

On a real DNS list change, Android calls `NotifyDnsChanged`, which replaces
the list and asks existing resolvers to reset. The reset goroutine can still
be walking the list at the next change. A racing slice assignment could
expose mismatched header fields or a partially initialized client to a reset
or lookup. Publish the fully built list with one atomic pointer store. Each
reader loads one immutable list. A query already using the previous list
may finish there. Queries after publication see the new list, or the existing
fallback when the list is empty.

No changes to notification frequency, cache flushes, fallback servers,
IP scope, list order, duplicate entries, or DNS transport deadlines.
No extra background work. This fixes a race and does not measure phone power.

From the Mihomo directory, using the `out` generated above, select the
Android implementation instead of the host stub in a temporary test overlay.
The only source edit is dropping its Android build constraint. Linux with
the race detector runs actual UDP lookups against two loopback servers.
The fallback in the query test is also local.

```sh
python3 - "$out" <<'PY'
from pathlib import Path
import json,sys
out = Path(sys.argv[1])
for mode in ("original", "fixed"):
    overlay = json.loads((out/"overlay.json").read_text())
    mapping = overlay["Replace"]
    android, = (k for k in mapping if k.endswith("/dns/patch_android.go"))
    source = Path(mapping[android] if mode == "fixed" else android)
    directive, body = source.read_text().split("\n\n", 1)
    assert directive == "//go:build android && cmfa"
    host = out/(mode+"_system.go")
    host.write_text(body)
    mapping[str(Path(android).with_name("system_common.go"))] = str(host)
    (out/(mode+".json")).write_text(json.dumps(overlay))
PY
go test -race -count=20 -tags=cmfa_system_dns_fixture -overlay="$out/fixed.json" \
  -run '^TestAndroidSystem' ./dns
```

For a negative control, use `original.json` with the same flags. The
concurrent reader test should report a data race. The host overlay exercises
the pinned Android DNS code, not the phone's network callback timing.

## Replies that outlive a DNS cache flush

Android updates the system DNS list, then asks the resolver to clear caches
and reset connections asynchronously. Resetting a singleflight group leaves
older queries running. If an old reply arrived after a new lookup succeeded,
it could put the old address back into the cache for its full TTL. Late errors
and canceled callers could also schedule redundant requests.

Capture the cache generation before lookup. Check it when scheduling a
refresh or retry, and serialize the final check and store against a clear.
Cache hits take no new lock and no lock spans a DNS exchange. Callers already
waiting keep their result. This guard begins at the individual resolver's
cache flush. It does not cancel packets already sent or make the asynchronous
Android callbacks a single operation.

Using the host overlay above, exercise real loopback replies and deterministic
LRU/ARC interleavings, including expired hits, manual clear, cancellation,
same-network sharing and normal retries.

```sh
go test -race -count=20 -tags=cmfa_system_dns_fixture -overlay="$out/fixed.json" \
  -run '^TestAndroid(DNSCacheHandoff|SystemHandoff)$' ./dns
```

For the failing control, remove only the mapping ending in `/dns/resolver.go`
from a copy of `fixed.json`, leaving the Android system DNS snapshot in place.

## Truncated UDP replies

A UDP reply with TC set still triggers a retry of the same question on a
fresh TCP connection. The original caller closes only the UDP socket.
Attach cancellation to the dedicated TCP retry so a competing resolver
winning the batch can release a blocked read or write. On normal completion
it first publishes the answer, then stops the callback and closes its
own connection. There is no
new timer, shared transport, or change to the five-second I/O budget.

Run the following from the pinned core directory with the test overlay
described above. It uses a loopback UDP/TCP server and in-memory pipes.

```sh
go test -race -count=20 -tags=cmfa_system_dns_fixture -overlay="$out/fixed.json" \
  -run '^TestAndroidTruncatedDNS' ./dns
```

## Batches with a fixed DNS response

A plain `rcode://` client wins its batch in list order, even if another
resolver precedes it. Check for that entry before creating the picker.
This avoids launching requests that cannot win and returning while a
worker still uses the query or picker. Only the concrete unwrapped type
has this priority. Subnet and query filters remain in the ordinary race.
This does not change which main, policy or fallback batches run, or how
the RCODE client creates its answer. In particular, separate batches can
still share a query.

Run from the pinned core directory with the test overlay above. The
scheduling test uses the Go 1.26 virtual clock.

```sh
GODEBUG=asynctimerchan=0 go test -race -count=30 -tags=cmfa_system_dns_fixture \
  -overlay="$out/fixed.json" -run '^TestAndroidDNSBatch' ./dns
```

## Concurrent EDNS queries

The pinned DNS encoder writes the extended RCODE bits in the OPT record,
even for a normal zero RCODE. A picker can start several clients with the
same question and return before the slower ones finish. Give each UDP,
TCP or DoT worker its own copy when an OPT is present. The UDP worker can
also use it for a truncated reply's TCP retry. This adds a copy on that
path, without serializing transport I/O or changing deadlines. DoH and DoQ
already make their own copies. The change does not address the separate
behavior of a fixed RCODE client sharing a query across batches.

Run from the pinned core directory with the test overlay above. The
tests check the actual UDP and TCP wire bytes, the caller's OPT and
concurrent queries over reused loopback TLS connections. A synthetic
worker delayed past cancellation must not inspect the caller’s question.
A query that retries stale TLS connections inspects it once.

```sh
go test -race -count=20 -tags=cmfa_system_dns_fixture -overlay="$out/fixed.json" \
  -run '^TestAndroidWireQuery' ./dns
```

### Concurrent refresh after serving an expired address

The resolver returns the stale answer with TTL 1 immediately. A late worker
can miss singleflight entirely if another one has already refreshed the key.
For an ordinary recursive IN A or AAAA query, skip the redundant background
lookup only when a DoChan call is active or the same key now has a fresh,
successful, non-truncated address answer. An active duplicate still counts
towards Shared so an upstream failure keeps its existing retry behavior.
Inspect LRU and ARC without changing recency, age or ghost membership.

Misses, canceled misses, EDNS, nonstandard flags and other question types
keep the original lookup path. There is no new timer or cache. This check
is best-effort. If concurrent work starts after it, normal singleflight still
applies. It does not promise one query per name, suppress necessary fallback
queries, or refresh FakeIP addresses that never reach this resolver.

Use the standalone overlay above and the pinned Go toolchain to run

`GOFLAGS=-mod=readonly go test -race -overlay="$out/overlay.json" -count=40 -run '^TestAndroidDNS(Refresh|CacheHandoff)' ./dns`

The delayed-reader test takes a stale snapshot before a second caller
completes a refresh. Both callers must still see the old TTL-1 answer,
and a later lookup must see the single refreshed address. It also checks
failure sharing, expiry, invalidation and the EDNS control.
