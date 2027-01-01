# Android traffic statistics

Mihomo is pinned at `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`. The traffic build task consumes the AnyTLS overlay and adds a checked copy of `tunnel/statistic/manager.go`. The LF SHA-256 guard fails the build on drift. Review the upstream manager, its callers and these tests before updating the guard. The original checkout remains clean.

A packet adds its byte count once to the existing total. Each completed second publishes the difference from the previous totals. The clock publishes a zero bucket before going idle. The next nonzero write restarts it on the original second boundaries. A writer racing the transition either sees the inactive flag or has its bytes picked up by the final totals check. Clock transitions, resets, the once-per-second publisher and idle notification registration or cancellation take the lock. Concurrent reads still use the original Now, Total and Snapshot methods and do not consume each other’s samples. Accounting is independent of the screen, activity and external controller.

## Dynamic foreground notification

When the phone is interactive and the channel is visible, the service can register a one-shot callback on an idle clock. It then re-reads the counters to close the registration race. A complete rate bucket or a reset wakes the service. While the clock is busy the service uses its usual one-second ticker. On screen off, loss of visibility, a title change or shutdown, the service cancels its old registration. No timer, waiting Go routine or network request is needed for that registration. The screen-off path already stopped consuming ticks before this change.

The callback owns one global JNI reference. Delivery and cancellation remove the same entry under the clock lock. Only the winner releases the reference, with completion outside the lock. A zero token leaves ownership with the caller and preserves polling on builds without this overlay.

## Check locally

Run from the Android project root with submodules initialized, the repository Go toolchain and a host that supports the race detector. The virtual-clock tests need synchronous timer channels because the parent module still declares Go 1.20. This setting applies to the test process only.

```sh
root="$PWD"
out="$(mktemp -d)"
pin="$root/core/src/foss/golang/clash"
(cd core/overlays/anytls && go run prepare.go "$pin/transport/anytls/session" "$out/anytls")
(cd core/overlays/traffic && go run prepare.go "$pin/tunnel/statistic" "$out/anytls/overlay.json" "$out/clock")
(cd core/src/main/golang && GODEBUG=asynctimerchan=0 go test -race -count=5 -overlay="$out/clock/overlay.json" github.com/metacubex/mihomo/tunnel/statistic github.com/metacubex/mihomo/transport/anytls/session)
```

Check the Go build tasks for `uses the Android AnyTLS idle timer overlay and traffic clock`. The generated `libclash.so` includes `github.com/metacubex/mihomo/tunnel/statistic.(*Manager).runRateClock` and the existing AnyTLS `(*Client).runCleanup`. The host tests validate accounting and scheduling only. A device discharge comparison requires the same traffic, network, configuration and screen state.
