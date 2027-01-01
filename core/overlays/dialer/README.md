# Android dual-stack fallback timer

The pinned `dualStackDialContext` runs two family racers. When neither
family is preferred, both results are primary. Only a successful
**non-primary** result can populate the saved fallback, so a tick can
never return a connection in this case. A nil channel disables just this
select case. The results channel is still active.

With an explicit preference, keep the existing 300 ms ticker anchored
at dial start. For example, a fallback arriving at 310 ms can still
lose to a preferred result at 450 ms. No deadline, DNS answer, socket
attempt, parallel or single-family dial path is changed.

## Verify offline

Use Go 1.26 with the pinned modules already available. From the repo root,
these commands run the overlay in isolation on both the unmodified and
patched dialer. The test chains only the first Android overlay. The APK build
includes the full chain through the DNS overlay.

```sh
set -eu
pin="$PWD/core/src/foss/golang/clash"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/dialer && go run prepare.go "$pin/component/dialer" "$out/anytls/overlay.json" "$out")
python3 - "$out" "$pin" <<'PY'
import json, pathlib, sys
out, pin = map(pathlib.Path, sys.argv[1:])
plan = json.loads((out/'overlay.json').read_text())
del plan["Replace"][str(pin/'component/dialer/dialer.go')]
(out/'baseline.json').write_text(json.dumps(plan))
PY
cd "$pin"
for arm in baseline overlay; do
    GODEBUG=asynctimerchan=0 go test -mod=readonly -race -count=50 \
        -overlay="$out/$arm.json" -run '^TestAndroidDialPreference$' ./component/dialer
done
```

The tests use a virtual clock, synthetic DNS answers and controlled
dialers. Only dials with both families and no preference passing through
this function benefit. An established video stream, a fully idle tunnel,
single-stack answers and parallel dialing with equal priority do not spend time
in this wait. Timer events are not device wakeups or battery estimates.

To count actual receives for the five-second timeout case, keep the same
shell in the pinned module. These temporary diagnostic overlays do not
go into the APK.

```sh
python3 - "$out" <<'PY'
from pathlib import Path
import json, sys
out = Path(sys.argv[1])
key = str(Path.cwd()/'component/dialer/dialer.go')
for arm, channel in [('baseline', 'fallbackTicker.C'), ('overlay', 'fallbackTick')]:
    plan = json.loads((out/(arm+'.json')).read_text())
    code = Path(plan['Replace'].get(key, key)).read_text()
    case = 'case <-'+channel+':'
    assert code.count(case) == 1
    patch = out/(arm+'-count.go')
    patch.write_text(code.replace(case, case+' println("tick")'))
    plan['Replace'][key] = str(patch)
    (out/(arm+'-count.json')).write_text(json.dumps(plan))
PY
for arm in baseline overlay; do
    GODEBUG=asynctimerchan=0 go test -mod=readonly -count=1 -v \
        -overlay="$out/$arm-count.json" -run '^TestAndroidDialPreference$/^caller_deadline$' \
        ./component/dialer > "$out/$arm.log"
    awk '$0 == "tick" { n++ } END { print n+0 }' "$out/$arm.log"
done
```

Expect 16 and 0. Both must still attempt both addresses and return
the caller's deadline error after exactly five seconds of virtual time.
