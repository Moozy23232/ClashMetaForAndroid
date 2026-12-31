# Android AnyTLS idle-session maintenance

Mihomo is pinned at [d3dadabf](https://github.com/MetaCubeX/mihomo/blob/d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0/transport/anytls/session/client.go). At that revision every reusable client starts a periodic task on construction. A profile with many unused clients therefore keeps many empty-pool checks alive.

The Android Go build uses a local `-overlay`. The generator checks the SHA-256 of the LF-normalized upstream file, checks each edit has one match and writes a derived file under the Gradle build directory. A source mismatch fails the build. When updating Mihomo, review the upstream behavior before updating or retiring this overlay. The submodule stays clean.

One timer is allocated on first return to the idle pool. Taking or closing the last idle session stops that timer. If an expiry callback has already started, it owns the next scheduling decision under the pool lock. The next deadline stays aligned to the original client interval. The original cleanup, minimum idle count, timeout, reuse, protocol and connection handling remain in Mihomo.

## Check locally

Use the repository Go toolchain with submodules initialized. Run from the Android project root on a supported race-detector host. The test connections use in-memory pipes.

```sh
root="$PWD"
out="$(mktemp -d)"
(cd core/overlays/anytls && go run prepare.go "$root/core/src/foss/golang/clash/transport/anytls/session" "$out")
(cd core/src/main/golang && go test -race -count=5 -overlay="$out/overlay.json" github.com/metacubex/mihomo/transport/anytls/session)
```

For an Android build, look for `uses the Android AnyTLS idle timer overlay` in each Go task's output. The compiled session package contains `(*Client).runCleanup`. To verify a release APK independently, inspect each `lib/*/libclash.so` for `github.com/metacubex/mihomo/transport/anytls/session.(*Client).runCleanup` in the Go function table.

The Go tests exercise the stream return path and expiry clock. Timer counts, host CPU and allocation measurements alone do not establish phone battery savings.
