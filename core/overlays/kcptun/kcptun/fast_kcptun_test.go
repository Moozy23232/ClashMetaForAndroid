package kcptun

import (
	"context"
	"net"
	"testing"
	"time"

	"github.com/metacubex/smux"
)

func TestScavengerDemandDrivenTimerAndCompaction(t *testing.T) {
	// 1. Cancelling with empty sessionList exits promptly with no armed timer.
	ctx, cancel := context.WithCancel(context.Background())
	ch := make(chan timedSession, 4)
	done := make(chan struct{})
	go func() {
		defer close(done)
		scavenger(ctx, ch, &Config{ScavengeTTL: 0})
	}()
	cancel()
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("scavenger did not exit on cancel")
	}

	// 2. Expired session is closed and compacted away on timer firing.
	ctx2, cancel2 := context.WithCancel(context.Background())
	defer cancel2()
	ch2 := make(chan timedSession, 4)
	done2 := make(chan struct{})
	go func() {
		defer close(done2)
		scavenger(ctx2, ch2, &Config{ScavengeTTL: 0})
	}()

	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	sessCfg := smux.DefaultConfig()
	sessCfg.KeepAliveDisabled = true
	clientSess, err := smux.Client(a, sessCfg)
	if err != nil {
		t.Fatal(err)
	}
	serverSess, err := smux.Server(b, sessCfg)
	if err != nil {
		t.Fatal(err)
	}
	defer serverSess.Close()

	// Already expired; scavenger fires after scavengePeriod (5s) and closes it.
	ch2 <- timedSession{session: clientSess, expiryDate: time.Now().Add(-time.Second)}

	deadline := time.Now().Add(time.Duration(scavengePeriod+2) * time.Second)
	for !clientSess.IsClosed() {
		if time.Now().After(deadline) {
			t.Fatal("expired session was not closed by scavenger")
		}
		time.Sleep(50 * time.Millisecond)
	}
	cancel2()
	select {
	case <-done2:
	case <-time.After(time.Second):
		t.Fatal("scavenger did not exit after expiry")
	}
}
