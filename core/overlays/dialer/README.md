# Android dual-stack fallback timer

The pinned `dualStackDialContext` runs two family racers. When neither
family is preferred, both results are primary. Only a successful
**non-primary** result can populate the saved fallback, so a tick can
never return a connection in this case. A nil channel disables just this
select case. The results channel is still active.

With an explicit preference, keep the 300 ms ticker anchored at dial
start. A fallback arriving at 310 ms can still lose to a preferred
result at 450 ms. Stop the ticker early only after the non-preferred
family has returned an error. Each family reports exactly once, after
its serial or parallel attempts. At that point there is no saved
fallback and none can arrive. The preferred family can still connect,
fail, or reach the caller's deadline. No socket is closed early.

For example, a periodic check with IPv4 preferred can get an immediate
IPv6 refusal while IPv4 takes five seconds to time out. The remaining
16 ticks cannot choose a connection. Stopping them changes neither
the number of probes nor the DNS answers, retries, or check interval.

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
        -overlay="$out/$arm.json" -run '^TestAndroid' ./component/dialer
done
```

The tests use a virtual clock, synthetic DNS answers and controlled
dialers. Without an explicit preference the existing optimization
still skips creating the ticker. An established video stream, a tunnel
with no dials, single-stack answers, and parallel dialing with equal
priority do not spend time in this wait. Timer events are not device wakeups or battery estimates.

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
        -overlay="$out/$arm-count.json" -run '^TestAndroidFailedFallback$' \
        ./component/dialer > "$out/$arm.log"
    awk '$0 == "tick" { n++ } END { print n+0 }' "$out/$arm.log"
done
```

Expect 80 and 0. There are four combinations of family preference and
serial or parallel dialing. Each sees one successful 1450 ms wait
(4 ticks upstream) and one five-second timeout (16 ticks upstream).
Both arms must produce the same result at the same virtual time.
For the equal-priority case, use
`-run '^TestAndroidDialPreference$/^caller_deadline$'`
instead and expect 16 and 0.
