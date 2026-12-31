package resource

import (
	"context"
	"errors"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/metacubex/mihomo/common/utils"
	P "github.com/metacubex/mihomo/constant/provider"
)

type fakeVehicle struct {
	reads atomic.Int64
	fail  atomic.Bool
}

func (v *fakeVehicle) Read(_ context.Context, _ utils.HashType) ([]byte, utils.HashType, error) {
	v.reads.Add(1)
	if v.fail.Load() {
		return nil, utils.HashType{}, errors.New("network unreachable")
	}
	payload := []byte("ok")
	return payload, utils.MakeHash(payload), nil
}

func (v *fakeVehicle) Write(_ []byte) error { return nil }
func (v *fakeVehicle) Url() string          { return "https://example.com/provider.yaml" }
func (v *fakeVehicle) Path() string         { return "" }
func (v *fakeVehicle) Type() P.VehicleType  { return P.HTTP }
func (v *fakeVehicle) Proxy() string        { return "" }

func newTestFetcher(v P.Vehicle, interval time.Duration) *Fetcher[int] {
	return NewFetcher("test-provider", interval, v, nil, func(b []byte) (int, error) {
		return len(b), nil
	}, nil)
}

func TestPullLoopSuspendsBackoffRetriesAndCatchesUp(t *testing.T) {
	defer SetScreenSuspended(false)
	synctest.Test(t, func(t *testing.T) {
		SetScreenSuspended(false)
		v := &fakeVehicle{}
		v.fail.Store(true)

		f := newTestFetcher(v, time.Hour)
		f.updatedAt = time.Now()
		f.backoff.AddAttempt() // simulate prior failure -> 10s fast retry backoff
		defer f.Close()

		go f.pullLoop(false)
		synctest.Wait()

		// Suspend immediately before the 10s retry fires.
		SetScreenSuspended(true)
		synctest.Wait()

		// Even after 2 hours of screen-off time, zero retries or polls fire.
		time.Sleep(2 * time.Hour)
		synctest.Wait()
		if got := v.reads.Load(); got != 0 {
			t.Fatalf("suspended reads = %d, want 0", got)
		}

		// Resume: elapsed due retry runs exactly once, then backs off cleanly.
		v.fail.Store(false)
		SetScreenSuspended(false)
		synctest.Wait()
		if got := v.reads.Load(); got != 1 {
			t.Fatalf("catch-up reads after resume = %d, want 1", got)
		}

		// Remaining 1h interval stays quiet while unlocked for 59m.
		time.Sleep(59 * time.Minute)
		synctest.Wait()
		if got := v.reads.Load(); got != 1 {
			t.Fatalf("premature read before interval = %d, want 1", got)
		}

		// Lock and unlock before the 1h interval completes: must NOT trigger an extra read.
		SetScreenSuspended(true)
		time.Sleep(30 * time.Second)
		SetScreenSuspended(false)
		synctest.Wait()
		if got := v.reads.Load(); got != 1 {
			t.Fatalf("early resume triggered extra read: %d", got)
		}

		// Wait the remaining 30s to hit the preserved 1h schedule.
		time.Sleep(30 * time.Second)
		synctest.Wait()
		if got := v.reads.Load(); got != 2 {
			t.Fatalf("scheduled read after preserved interval = %d, want 2", got)
		}
	})
}

func TestPullLoopDefersForceUpdateWhileSuspended(t *testing.T) {
	defer SetScreenSuspended(false)
	synctest.Test(t, func(t *testing.T) {
		SetScreenSuspended(true)
		v := &fakeVehicle{}
		f := newTestFetcher(v, time.Hour)
		f.updatedAt = time.Now().Add(-2 * time.Hour)
		defer f.Close()

		go f.pullLoop(true)
		time.Sleep(30 * time.Minute)
		synctest.Wait()
		if got := v.reads.Load(); got != 0 {
			t.Fatalf("deferred forceUpdate reads while suspended = %d, want 0", got)
		}

		SetScreenSuspended(false)
		synctest.Wait()
		if got := v.reads.Load(); got != 1 {
			t.Fatalf("deferred forceUpdate reads after resume = %d, want 1", got)
		}
	})
}
