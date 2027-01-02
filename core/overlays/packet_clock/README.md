# Packet deadlines and TCP dial timers on Android

This local build overlay targets MetaCubeX/mihomo
`d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. Recheck the pinned files,
their hashes and the adapter contracts before updating the dependency.

The Android tunnel refreshes the packet read deadline for both directions of
an active UDP association. Some transports, including UDP over AnyTLS, need a
deadline wrapper. The deadline is still updated for **every** packet.

* A live timer is reused only if Stop succeeds and the new time is in the
  future. Otherwise the existing expiry path applies. When the callback has
  started the setter waits for the signal before reusing or replacing the
  channel. A blocked read observes the latest expiry. Clearing a deadline
  cannot arm a timer.
* Readers only test whether a deadline is present. Keep this bit in an
  atomic boolean and publish it under the timer's existing writer lock.
  A read already delegated to the socket continues using its native deadline.
  The ordinary stream and system UDP paths keep their previous behavior.
* In the packet wrappers, a nil result gives one reader permission to
  start a socket read. With a deadline, the reader passes that permission
  directly to one worker and goes back to the same select. Releasing and
  then reacquiring it used to let a competing reader mistake an actual
  datagram for permission to start another read. The worker can outlive a
  deadline. Its result stays queued for the next matching reader.
* When the socket handles reads directly, multiple readers may be blocked.
  Register them under the existing timer lock before returning permission.
  A later setter delegates to the socket while any reader is still waiting.
  No lock is held over the socket call. No background reader is started
  without demand. Normal one-reader operation still uses a goroutine for
  each packet with an active emulated deadline.
* In the Sing ReadPacket path the pinned source queues an address and an
  error but drops the buffer that the receiver then dereferences. Carry the
  buffer with the result and release it after consuming this datagram, even
  when the next destination buffer is smaller. WaitReadPacket still passes
  ownership to the caller.

The tests exercise the packet wrappers, including the thread-safe wrapper
used by outbound adapters. They require no network or secrets. With the
project Go 1.26 toolchain and the pinned submodule initialized, run from the
repository root.

```sh
core="$PWD/core/src/foss/golang/clash"
out="$(mktemp -d)"
printf '%s\n' '{"Replace":{}}' >"$out/base.json"
(cd core/overlays/packet_clock && go run prepare.go "$core" "$out/base.json" "$out")
cd "$core"
for mode in 0 1; do
  GODEBUG=asynctimerchan="$mode" go test -race -count=10 -overlay="$out/overlay.json" \
    -run '^TestAndroidPacket' ./common/net/deadline
done
go test -overlay="$out/overlay.json" -run '^$' -bench AndroidPacketDeadline \
  -benchmem -count=5 ./common/net/deadline
```

To compare packet ownership with an earlier build, generate its overlay
using the earlier prepare.go in a separate directory and point the test
entry at the new android_packet_clock_test.go. Run the reader tests with
the same number of processors in each build.

```sh
GOMAXPROCS=4 go test -race -count=10 -overlay="$out/overlay.json" \
  -run '^TestAndroidPacket(ReaderOwnership|OverlappingDirectReads)$' ./common/net/deadline
```

The reader fixture verifies unique IDs, destinations, socket read counts
and enhanced release callbacks across twelve concurrent callers. It also
combines all four reader APIs. The overlapping native read test uses a
virtual clock to finish one of two reads before setting a deadline.

The optional socket test binds only to IPv4 loopback. It sends 24
numbered datagrams to 24 waiting readers for each of two APIs. Buffers
are released before the next round. Use the same test file with the
previous generator to distinguish a contention failure from a host
without loopback support.

```sh
CMFA_PACKET_LOOPBACK=1 GOMAXPROCS=4 go test -count=30 \
  -overlay="$out/overlay.json" -run '^TestAndroidPacketLoopbackBurst$' \
  ./common/net/deadline
```

The virtual time tests set synchronous timer mode for synctest. Real-clock
tests also run in compatibility mode. For a baseline, use only the test
mapping in a separate temporary overlay. The last test below is expected
to expose the nil buffer in the unmodified dependency.

```sh
python3 - "$out" <<'PY'
import json, pathlib, sys
out = pathlib.Path(sys.argv[1])
entries = json.loads((out/'overlay.json').read_text())['Replace']
tests = {k:v for k,v in entries.items() if k.endswith('android_packet_clock_test.go')}
(out/'before.json').write_text(json.dumps({'Replace':tests}))
PY
go test -overlay="$out/before.json" -run '^$' -bench AndroidPacketDeadline \
  -benchmem -count=5 ./common/net/deadline
go test -overlay="$out/before.json" -run '^TestAndroidPacketPendingRead$/^sing$' \
  ./common/net/deadline
```

Measure CPU and delivery separately under load. Timers stopped before expiry
do not represent device wakeups. Reducing allocations alone provides no
measurement of battery life.

## QUIC inspection wait

This also covers the pinned QUIC sniffer when a profile enables it for
a matching UDP port. Send may have already completed or rejected the
datagram before DoSniff starts. In that case no timer is needed. Otherwise
stop the one-shot timer if the result arrives first. There is no timer
reuse and no second reader. The three-second timeout still closes an
incomplete inspection and hands control to the next sender.

This affects a new association, not every datagram on a video stream.
The Go 1.20 timer mode used by these builds keeps an abandoned time.After
alive until it expires. Counting such expirations does not measure phone
wakeups, network traffic or battery use. No counters ship in the app.

From the pinned core directory with the same overlay as above, run

```sh
GODEBUG=asynctimerchan=0 go test -race -count=10 -overlay="$out/overlay.json" ./component/sniffer
GODEBUG=asynctimerchan=1 go test -race -count=10 -overlay="$out/overlay.json" -run '^TestAndroidQUICReadyAllocations$' ./component/sniffer
```

## Built-in DIRECT TCP through the VPN

The pinned core starts a five-second dial context before retrying. On a
successful connection it used to defer cancellation until the entire relay
ended. Each stream still open at five seconds would run an obsolete timeout
callback, even while there was no application traffic.

For CMFA TUN inbounds using the reserved DIRECT adapter and dialing a
numeric IP, release the dial context after the successful retry and handshake. This
adapter returns a connected system TCP socket. The Go dial context can
stop incomplete attempts but cannot close that connected socket. The
configuration reserves DIRECT and rejects duplicate names. Both it and
the direct adapter are checked against the pinned source at build time.

Check the actual dial metadata after any static hosts substitution. The
hostname must be empty and DstIP valid. A hostname still wins when both
are present. In that case IPv4 may connect while a slower AAAA lookup
still uses the dial context, so leave the lifetime unchanged. A numeric
address can resolve locally even with the DNS resolver enabled.

This rule deliberately excludes groups (even those selecting DIRECT), named
direct adapters, other protocols and local HTTP or SOCKS inbounds. Pending
attempts keep their shared budget. Relay deadlines, keepalive, UID lookup
and rule matching are unchanged. This removes at most one late callback per
eligible TCP setup. It does not eliminate periodic work on an established
stream or apply to a tunnel with no new connections.

Run from the pinned core directory with the generated overlay. The tests use
loopback TCP, a failed first attempt, a blocked dial with the actual timeout
and a local DNS server that releases its AAAA answer after IPv4 succeeds.

```sh
GODEBUG=asynctimerchan=0 go test -tags=foss,with_gvisor,cmfa -race -overlay="$out/overlay.json" ./tunnel
```

## Domain suffix comparisons

The same pinned overlay also covers `rules/common/domain_suffix.go`. A rule
can run on every new connection until another rule wins. `strings.CutSuffix`
removes a matching suffix by slicing the original string. Its remaining
prefix must be empty or end in a literal dot. This preserves the exact and
subdomain cases without building a dotted copy of every suffix. Go can
heap-allocate that copy when the result is longer than 32 bytes.

Case conversion, sniffed host priority, rule order and per-rule statistics
are unchanged. There is no rule index or cached hostname. To compare, run
`go test -overlay="$overlay" -run '^TestAndroidSuffix' -bench '^BenchmarkAndroidSuffix' -benchmem ./rules/common`
in the pinned core with the generated overlay. For the baseline, remove
only the `domain_suffix.go` mapping from a temporary copy, retaining the
test mapping. Compare natural collections separately under sustained traffic.
Short suffixes and early matches need not show an allocation reduction.
