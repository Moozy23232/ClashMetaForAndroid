# Android configuration parse rollback

Both background subscription validation and a service profile load call
`config.ParseRawConfig` in the VPN process. The pinned parser borrows general
settings for geodata initialization. It used to restore a private copy of
the previous settings unconditionally, even if another load had applied
a new profile while it was parsing.

Each active parse has a frame. Returning the last frame restores its
predecessor. A frame finishing out of order hands its saved settings to
the next frame. A full apply retires all earlier frames. The mutex covers
only the settings transition. It is released before continuing the parser,
provider loads or geodata downloads.

This keeps Mihomo's temporary settings during parsing. It only guards
against stale rollback across a full apply or another parse. It does not
serialize arbitrary external controller updates, cancel outstanding I/O or
change the routing mode requested by any profile.

## Offline regression

Run from the repository root with Go 1.26, the pinned submodule and
dependencies in the module cache. This isolated check chains the first
overlay. Production builds include all previous overlays.

```sh
set -eu
export GOPROXY=off
pin="$PWD/core/src/foss/golang/clash"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/general && go run prepare.go "$pin/hub/executor" "$out/anytls/overlay.json" "$out")
(cd "$pin" && go test -mod=readonly -race -tags=foss,with_gvisor,cmfa \
    -overlay="$out/overlay.json" -run '^TestAndroidGeneral' -count=20 ./hub/executor)
```

## Retired group checks

A registered group with an explicit `proxies:` list gets a
`CompatibleProvider`. Previously its automatic checks stopped when its
finalizer ran. Parent groups can keep a removed child reachable across
multiple collection cycles. An idle process can therefore keep running
checks for a profile that is no longer installed.

After the existing proxy map swap, compare the old and installed
`CompatibleProvider` objects by identity. Close only removed group wrappers.
At this pin their `Close` cancels the health check and clears its finalizer.
It does not close member proxies, live transport connections, or arbitrary
providers. File, HTTP, inline and rule provider lifetimes are unchanged.
The existing executor still serializes publication. There is no new
timer or scan during traffic. Recheck the provider close contract if
the upstream pin changes.

The command above includes tests for a replacement using the same name,
a retained object under another key, an empty reset, and an unrelated
provider. These exercise real initial check contexts with a local test
double supplying the result. No packets are sent by those tests.
