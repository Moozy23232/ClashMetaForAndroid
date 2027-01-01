# Synchronous persistent FakeIP pairs on Android

The Android configuration sets `Profile.StoreFakeIP`. On a DNS miss the pinned
pool calls separate, synchronous bbolt batches for the two directions. It
calls another batch to discard an old address on reuse. Each waits for the
batch deadline and commits independently when there is no other writer.

This change only applies to persistent FakeIP assignments. A quiet VPN or a
cache hit does not need a new assignment.

The overlay uses a single `DB.Batch` callback for each assignment. It removes
a previous hostname only if it still points to this address, then writes both
directions in the existing family-specific bucket. A failed write restores the allocator's
previous cursor and returns an invalid address internally. The DNS middleware returns an error in this
case, which the original DNS server and TUN relay translate to SERVFAIL.
Returning the address despite a failed replacement could route a connection
to the former hostname. No query is sent to another resolver on this path.

The pool lock now covers flush and saving the allocation cursor too. The
cursor still uses the original shutdown/reload policy. The process-exit test
checks **committed database pairs**. It does not guarantee that the pool will
reuse every record after an unclean shutdown with missing cursor metadata.
The build verifies four source hashes for Mihomo
`d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. Existing in-memory cache
semantics, the bucket format, batch delay, sync flags, DNS filters, TTL and
address ranges are unchanged.

## Reproduce the commit count

Use the repository Go toolchain and initialized submodules on a host with
the Go race detector. These tests only need temporary files. The **three
misses / 100 hits / one recycled address** test uses transaction IDs from
bbolt with no competing writers. The baseline test is expected to fail its
new budget assertion after printing 6 / 0 / 3. The overlay should print
3 / 0 / 1 and pass the suite.

```sh
set -eu
root="$PWD"
src="$root/core/src/foss/golang/clash"
tools="$root/core/overlays/fakeip"
out="$(mktemp -d)"
python3 - "$src" "$tools" "$out" <<'PY'
import json, pathlib, sys
src, tools, out = map(pathlib.Path, sys.argv[1:])
test = 'component/fakeip/persistent_pair_test.go'
(out/'baseline.json').write_text(json.dumps({'Replace': {str(src/test): str(tools/test)}}))
# A harmless separate empty test file stands in for prior Android overlays.
(out/'fixture_test.go').write_text('package fakeip\n')
(out/'input.json').write_text(json.dumps({'Replace': {
    str(src/'component/fakeip/fixture_test.go'): str(out/'fixture_test.go')}}))
PY
(cd "$tools" && go run prepare.go "$src" "$out/input.json" "$out/paired")
cd "$src"
if go test -count=1 -v -overlay="$out/baseline.json" -run '^TestPairedWriteBudget$' \
    ./component/fakeip > "$out/baseline.log" 2>&1
then
    echo 'Unexpected baseline behavior'
    exit 1
fi
grep -F 'commits for 3 misses / 100 hits / 1 recycle: 6 / 0 / 3' "$out/baseline.log"
go test -race -count=1 -v -overlay="$out/paired/overlay.json" \
    ./component/fakeip ./component/profile/cachefile ./dns
```

With concurrent writers, bbolt can combine independent calls in one batch.
Transaction counts and successful Linux sync calls are distinct from
physical flash writes and device energy. Tests also cover legacy data,
rollback, process exit on either side of a commit, IPv4 and IPv6 wraparound,
reopen, allocator maintenance races and a closed database in DNS middleware.
