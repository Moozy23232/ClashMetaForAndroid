package dialer

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/component/resolver"
)

type dualAnswers struct{ resolver.Resolver }

func (dualAnswers) Invalid() bool { return true }
func (dualAnswers) LookupIP(context.Context, string) ([]netip.Addr, error) {
	return []netip.Addr{netip.MustParseAddr("127.0.0.1"), netip.IPv6Loopback()}, nil
}

type dialWinner struct {
	net.Conn
	closes atomic.Int32
}

func (c *dialWinner) Close() error { c.closes.Add(1); return nil }

// Exercise the caller's resolver, address sorting and both family racers.
// A slow first fallback must not bypass a later preferred result.
func TestAndroidDialPreference(t *testing.T) {
	timer := time.NewTimer(time.Hour)
	timer.Stop()
	if cap(timer.C) != 0 {
		t.Skip("synctest requires GODEBUG=asynctimerchan=0")
	}
	v6Disabled, parallel := resolver.DisableIPv6, GetTcpConcurrent()
	defer func() { resolver.DisableIPv6 = v6Disabled; SetTcpConcurrent(parallel) }()
	resolver.DisableIPv6 = false
	SetTcpConcurrent(false)
	// Times are in milliseconds. A negative v6 time simulates a failed dial.
	for _, tc := range []struct {
		name           string
		pref           Option
		v4, v6, wantMS int
		win6           bool
	}{
		{"equal priority v4", nil, 10, 30, 10, false},
		{"equal priority v6", nil, 40, 20, 20, true},
		{"slow first success", nil, 810, 710, 710, true},
		{"wait for preferred v4", WithPreferIPv4(), 210, 55, 210, false},
		{"v6 failed after v4", WithPreferIPv6(), 32, -50, 50, false},
		{"failed v6 first", nil, 440, -10, 440, false},
		{"fallback to v4", WithPreferIPv6(), 55, 510, 300, false},
		{"late fallback", WithPreferIPv4(), 810, 310, 600, true},
		{"late preferred v6", WithPreferIPv6(), 310, 450, 450, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				a, b := &dialWinner{}, &dialWinner{}
				var calls atomic.Int32
				fn := NetDialerFunc(func(_ context.Context, _, address string) (net.Conn, error) {
					calls.Add(1)
					switch address {
					case "127.0.0.1:443":
						time.Sleep(time.Duration(tc.v4) * time.Millisecond)
						return a, nil
					case "[::1]:443":
						if tc.v6 < 0 {
							time.Sleep(time.Duration(-tc.v6) * time.Millisecond)
							return nil, errors.New("no IPv6 route")
						}
						time.Sleep(time.Duration(tc.v6) * time.Millisecond)
						return b, nil
					}
					return nil, errors.New("unexpected address")
				})
				opts := []Option{WithResolver(dualAnswers{}), WithNetDialer(fn)}
				if tc.pref != nil {
					opts = append(opts, tc.pref)
				}
				start := time.Now()
				got, err := DialContext(t.Context(), "tcp", "dual.invalid:443", opts...)
				want := a
				if tc.win6 {
					want = b
				}
				if err != nil || got != want || time.Since(start) != time.Duration(tc.wantMS)*time.Millisecond {
					t.Fatalf("selected v4=%t after %s, err=%v", got == a, time.Since(start), err)
				}
				time.Sleep(time.Second)
				synctest.Wait()
				wantCloses := int32(1)
				if tc.v6 < 0 {
					wantCloses = 0
				}
				if calls.Load() != 2 || want.closes.Load() != 0 || a.closes.Load()+b.closes.Load() != wantCloses {
					t.Fatalf("attempts %d, closes %d and %d", calls.Load(), a.closes.Load(), b.closes.Load())
				}
				got.Close()
			})
		})
	}
	t.Run("caller deadline", func(t *testing.T) {
		synctest.Test(t, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(t.Context(), DefaultTCPTimeout)
			defer cancel()
			var calls atomic.Int32
			fn := NetDialerFunc(func(ctx context.Context, _, _ string) (net.Conn, error) {
				calls.Add(1)
				<-ctx.Done()
				return nil, ctx.Err()
			})
			start := time.Now()
			got, err := DialContext(ctx, "tcp", "dual.invalid:443", WithResolver(dualAnswers{}), WithNetDialer(fn))
			if got != nil || !errors.Is(err, context.DeadlineExceeded) || calls.Load() != 2 || time.Since(start) != DefaultTCPTimeout {
				t.Fatalf("attempts %d after %s: %v", calls.Load(), time.Since(start), err)
			}
		})
	})
}

// Exercise both clock modes even where Go's virtual clock is unavailable.
func TestAndroidDualCallerCancel(t *testing.T) {
	v6Disabled, parallel := resolver.DisableIPv6, GetTcpConcurrent()
	defer func() { resolver.DisableIPv6 = v6Disabled; SetTcpConcurrent(parallel) }()
	resolver.DisableIPv6 = false
	SetTcpConcurrent(false)
	for _, pref := range []Option{WithOptions(), WithPreferIPv4(), WithPreferIPv6()} {
		ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
		var attempts atomic.Int32
		fn := NetDialerFunc(func(ctx context.Context, _, _ string) (net.Conn, error) {
			if attempts.Add(1) == 2 {
				cancel()
			}
			<-ctx.Done()
			return nil, ctx.Err()
		})
		conn, err := DialContext(ctx, "tcp", "dual.invalid:443", pref, WithResolver(dualAnswers{}), WithNetDialer(fn))
		cancel()
		if conn != nil || !errors.Is(err, context.Canceled) || attempts.Load() != 2 {
			t.Fatalf("attempts %d: %v", attempts.Load(), err)
		}
	}
}

// The fallback family failing cannot end a dial while the preferred
// family is still in flight. Exercise both preferences and both dial modes.
func TestAndroidFailedFallback(t *testing.T) {
	timer := time.NewTimer(time.Hour)
	timer.Stop()
	if cap(timer.C) != 0 {
		t.Skip("synctest requires GODEBUG=asynctimerchan=0")
	}
	v6Disabled, parallel := resolver.DisableIPv6, GetTcpConcurrent()
	defer func() { resolver.DisableIPv6 = v6Disabled; SetTcpConcurrent(parallel) }()
	resolver.DisableIPv6 = false
	noFallback := errors.New("unreachable fallback")
	for _, concurrent := range []bool{false, true} {
		SetTcpConcurrent(concurrent)
		for _, tc := range []struct {
			prefer  Option
			primary string
		}{
			{WithPreferIPv4(), "127.0.0.1:443"},
			{WithPreferIPv6(), "[::1]:443"},
		} {
			for _, succeed := range []bool{false, true} {
				synctest.Test(t, func(t *testing.T) {
					winner := &dialWinner{}
					var calls atomic.Int32
					fn := NetDialerFunc(func(ctx context.Context, _, address string) (net.Conn, error) {
						calls.Add(1)
						if address != tc.primary {
							time.Sleep(10 * time.Millisecond)
							return nil, noFallback
						}
						if succeed {
							time.Sleep(1450 * time.Millisecond)
							return winner, nil
						}
						<-ctx.Done()
						return nil, ctx.Err()
					})
					ctx, cancel := context.WithTimeout(t.Context(), DefaultTCPTimeout)
					defer cancel()
					start := time.Now()
					got, err := DialContext(ctx, "tcp", "dual.invalid:443", tc.prefer, WithResolver(dualAnswers{}), WithNetDialer(fn))
					elapsed := time.Since(start)
					if calls.Load() != 2 {
						t.Fatalf("attempts %d", calls.Load())
					}
					if succeed {
						if got != winner || err != nil || elapsed != 1450*time.Millisecond || winner.closes.Load() != 0 {
							t.Fatalf("preferred result %v after %s, err=%v", got, elapsed, err)
						}
						got.Close()
					} else if got != nil || !errors.Is(err, noFallback) || !errors.Is(err, context.DeadlineExceeded) || elapsed != DefaultTCPTimeout {
						t.Fatalf("both failed after %s, err=%v", elapsed, err)
					}
				})
			}
		}
	}
}

type additionalFallback struct{ dualAnswers }

func (additionalFallback) LookupIP(context.Context, string) ([]netip.Addr, error) {
	return []netip.Addr{netip.MustParseAddr("127.0.0.1"), netip.MustParseAddr("127.0.0.2"), netip.IPv6Loopback()}, nil
}

// One failed address is not a failed family. Another IPv4 address
// can still win at the original 600ms tick after arriving at 310ms.
func TestAndroidSecondFallbackAddress(t *testing.T) {
	timer := time.NewTimer(time.Hour)
	timer.Stop()
	if cap(timer.C) != 0 {
		t.Skip("synctest requires GODEBUG=asynctimerchan=0")
	}
	old, parallel := resolver.DisableIPv6, GetTcpConcurrent()
	defer func() { resolver.DisableIPv6 = old; SetTcpConcurrent(parallel) }()
	resolver.DisableIPv6 = false
	for _, concurrent := range []bool{false, true} {
		SetTcpConcurrent(concurrent)
		synctest.Test(t, func(t *testing.T) {
			preferred, fallback := &dialWinner{}, &dialWinner{}
			var calls atomic.Int32
			fn := NetDialerFunc(func(ctx context.Context, _, address string) (net.Conn, error) {
				calls.Add(1)
				switch address {
				case "[::1]:443":
					time.Sleep(750 * time.Millisecond)
					return preferred, nil
				case "127.0.0.1:443":
					return nil, errors.New("first address failed")
				case "127.0.0.2:443":
					time.Sleep(310 * time.Millisecond)
					return fallback, nil
				}
				return nil, errors.New("unexpected address")
			})
			start := time.Now()
			conn, err := DialContext(t.Context(), "tcp", "dual.invalid:443", WithPreferIPv6(), WithResolver(additionalFallback{}), WithNetDialer(fn))
			if err != nil || conn != fallback || time.Since(start) != 600*time.Millisecond {
				t.Fatalf("unexpected winner %v at %s, err=%v", conn, time.Since(start), err)
			}
			time.Sleep(time.Second)
			synctest.Wait()
			if calls.Load() != 3 || preferred.closes.Load() != 1 || fallback.closes.Load() != 0 {
				t.Fatalf("attempts %d, closes %d and %d", calls.Load(), preferred.closes.Load(), fallback.closes.Load())
			}
			conn.Close()
		})
	}
}
