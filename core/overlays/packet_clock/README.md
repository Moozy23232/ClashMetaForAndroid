# Packet read deadlines on Android

This local build overlay targets MetaCubeX/mihomo
`d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. Recheck all four upstream files,
their hashes, and the packet readers before updating the dependency.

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


## Terminal close and pending results

Close marks the wrapper terminal under the timer lock, cancels its emulated
read deadline, signals pending readers, and releases unclaimed data. It does
not wait for an underlying read that cannot be interrupted. If a worker
publishes after Close, it discards only the result it still owns; if a
reader has claimed the result, that reader retains ownership. In particular,
an enhanced release callback and Sing pooled buffer must be returned exactly
once. The channel slot has the same single-owner rule as above; no packet
mutex is added. A mixed-API reader encountering a mismatched pending result
while open is unchanged, but terminal Close now ends the wait and discards
unclaimed data. This is not a redesign of mixed-API reading.

Close remains terminal even if the underlying Close returns an error;
every explicit Close still delegates and returns the underlying result.
Emulated SetReadDeadline after closing is a no-op (including clearing the
deadline), whereas existing native delegation preserves the underlying
setter's result. A direct native read that began before closing still owns
the result or error from its native call.

Generate the overlay as above; run deterministic, virtual-clock ownership
and real-clock concurrent Close/read/setter tests in both timer modes:

```sh
for mode in 0 1; do
  GODEBUG=asynctimerchan="$mode" GOMAXPROCS=4 go test -race -count=10 \
    -overlay="$out/overlay.json" -run '^TestAndroid(Packet|Terminal)' ./common/net/deadline
done
CMFA_PACKET_LOOPBACK=1 GOMAXPROCS=4 go test -race -count=5 \
  -overlay="$out/overlay.json" -run '^TestAndroidTerminalLoopback$' ./common/net/deadline
```

The baseline uses the #126 generator and the additional test file mapped
to the same package with Go's -overlay. On the pinned source, the virtual
clock comparison observed 128 outstanding timers and 128 eventual deadline
signals after terminal close in the baseline, versus zero outstanding
timers and all 128 signals closed immediately in the candidate. Post-close
nonzero deadlines no longer rearm a timer. The late enhanced and Sing
fixtures also check buffer pool releases, and the opt-in loopback test
holds a real UDP receive result until after Close.

For negative-control single-reader CPU measurements, build one test binary
per baseline and candidate in separate temporary directories with the same
pinned Go toolchain and test mapping. Run fixed operation counts, alternating
baseline and candidate on the same CPU where possible, recording user+system
CPU time separately from wall time:

```sh
go test -c -overlay="$out/overlay.json" -o "$out/deadline.test" ./common/net/deadline
GOMAXPROCS=1 "$out/deadline.test" -test.run '^$' -test.bench '^BenchmarkAndroidTerminalInMemory$' -test.benchtime=500000x -test.benchmem
CMFA_PACKET_LOOPBACK=1 GOMAXPROCS=1 "$out/deadline.test" -test.run '^$' -test.bench '^BenchmarkAndroidTerminalSingleRead$' -test.benchtime=100000x -test.benchmem
```

The earlier verified prototype showed unchanged allocations and no stable
CPU regression in the longer single-core tests; short socket runs were
noisy. This is a correctness and unnecessary-timer-work fix, not a measured
Android battery saving or a claim about AnyTLS/TUN/QUIC throughput. No
external proxy or private subscription is used by these fixtures.
