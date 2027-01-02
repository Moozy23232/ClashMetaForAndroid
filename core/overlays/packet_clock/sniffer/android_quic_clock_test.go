package sniffer

import (
	"errors"
	"testing"
	"testing/synctest"
	"time"

	C "github.com/metacubex/mihomo/constant"
)

type sniffNext struct {
	C.PacketSender
	received *C.Metadata
	calls    int
	closed   int
}

var errSniffNext = errors.New("downstream sniff result")

func (s *sniffNext) DoSniff(m *C.Metadata) error {
	s.calls++
	s.received = m
	return errSniffNext
}
func (s *sniffNext) Close() { s.closed++ }

func TestAndroidQUICWait(t *testing.T) {
	for _, tc := range []struct {
		name         string
		result       string
		receiveAfter time.Duration
		closePeer    bool
	}{
		{"ready", "cdn.example", 0, false},
		{"invalid", "", 0, false},
		{"waiting", "cdn.example", quicWaitConn - time.Millisecond, false},
		{"aborted", "", time.Millisecond, true},
		{"deadline", "", quicWaitConn, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				next := new(sniffNext)
				meta := &C.Metadata{Host: "origin.example"}
				replacements := 0
				q := &quicPacketSender{
					done: make(chan struct{}), PacketSender: next,
					replaceDomain: func(m *C.Metadata, host string) {
						replacements++
						m.SniffHost = host
					},
				}
				resolve := func() {
					if tc.closePeer {
						q.Close()
						return
					}
					q.lock.Lock()
					q.result = tc.result
					q.lock.Unlock()
					q.close()
				}
				if tc.receiveAfter == 0 {
					resolve()
				}
				start := time.Now()
				done := make(chan error, 1)
				go func() { done <- q.DoSniff(meta) }()
				synctest.Wait()
				if tc.receiveAfter != 0 {
					if len(done) != 0 {
						t.Fatal("returned before result or timeout")
					}
					time.Sleep(tc.receiveAfter)
					if tc.receiveAfter < quicWaitConn {
						resolve()
					}
				}
				if err := <-done; err != errSniffNext {
					t.Fatalf("downstream error: %v", err)
				}
				if elapsed := time.Since(start); elapsed != tc.receiveAfter {
					t.Fatalf("elapsed %v, want %v", elapsed, tc.receiveAfter)
				}
				closed := 0
				if tc.closePeer {
					closed = 1
				}
				if !q.closed || next.calls != 1 || next.received != meta || next.closed != closed {
					t.Fatalf("sender state: closed %t, calls %d, closes %d", q.closed, next.calls, next.closed)
				}
				expected := 0
				if tc.result != "" {
					expected = 1
				}
				if replacements != expected || meta.SniffHost != tc.result || meta.Host != "origin.example" {
					t.Fatal("changed domain replacement")
				}
			})
		})
	}
}

// Calling DoSniff after Send has resolved or rejected the first datagram
// should not allocate a timer. No timing or GC thresholds in this check.
func TestAndroidQUICReadyAllocations(t *testing.T) {
	next := new(sniffNext)
	q := &quicPacketSender{done: make(chan struct{}), PacketSender: next}
	q.close()
	m := new(C.Metadata)
	if n := testing.AllocsPerRun(50, func() {
		if q.DoSniff(m) != errSniffNext {
			t.Fatal("unexpected result")
		}
	}); n != 0 {
		t.Fatalf("already resolved wait allocated %g objects", n)
	}
}
