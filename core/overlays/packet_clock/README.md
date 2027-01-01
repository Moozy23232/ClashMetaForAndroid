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
