package dns

import (
	"context"
	"crypto/tls"
	"errors"
	"io"
	"net"
	"net/http/httptest"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/ca"
	D "github.com/miekg/dns"
)

type androidDoTPeer struct {
	ln                      net.Listener
	opened, closed, queries atomic.Int32
	arrivals                chan string
	release                 chan struct{}
	wg                      sync.WaitGroup
	conns                   sync.Map
}

func newAndroidDoTPeer(t *testing.T, handshakeDelay time.Duration) *androidDoTPeer {
	t.Helper()
	fixture := httptest.NewTLSServer(nil)
	cert := fixture.TLS.Certificates[0]
	fixture.Close()
	if err := ca.AddCertificate(string(cert.Certificate[0])); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(ca.ResetCertificate)
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	p := &androidDoTPeer{ln: ln, arrivals: make(chan string, 16), release: make(chan struct{})}
	p.wg.Add(1)
	go func() {
		defer p.wg.Done()
		for {
			raw, err := ln.Accept()
			if err != nil {
				return
			}
			p.conns.Store(raw, struct{}{})
			p.opened.Add(1)
			p.wg.Add(1)
			go func(raw net.Conn) {
				defer p.wg.Done()
				defer p.conns.Delete(raw)
				defer p.closed.Add(1)
				defer raw.Close()
				if handshakeDelay > 0 {
					select {
					case <-time.After(handshakeDelay):
					case <-p.release:
						return
					}
				}
				tc := tls.Server(raw, &tls.Config{Certificates: []tls.Certificate{cert}})
				if tc.Handshake() != nil {
					return
				}
				dc := &D.Conn{Conn: tc}
				for {
					q, err := dc.ReadMsg()
					if err != nil {
						return
					}
					p.queries.Add(1)
					select {
					case p.arrivals <- q.Question[0].Name:
					case <-p.release:
						return
					}
					switch q.Question[0].Name {
					case "blocked.invalid.":
						// Send only part of a framed DNS response, then await EOF.
						_, _ = tc.Write([]byte{0, 50, 0})
						_, _ = io.Copy(io.Discard, tc)
						return
					case "late.invalid.":
						select {
						case <-time.After(20 * time.Millisecond):
						case <-p.release:
							return
						}
					}
					r := new(D.Msg).SetReply(q)
					r.Answer = []D.RR{&D.A{Hdr: D.RR_Header{Name: q.Question[0].Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 60}, A: net.IPv4(192, 0, 2, 99)}}
					if dc.WriteMsg(r) != nil {
						return
					}
				}
			}(raw)
		}
	}()
	t.Cleanup(func() {
		_ = ln.Close()
		close(p.release)
		p.conns.Range(func(key, _ any) bool { _ = key.(net.Conn).Close(); return true })
		p.wg.Wait()
	})
	return p
}

func androidDoTWait(t *testing.T, check func() bool) {
	t.Helper()
	until := time.Now().Add(time.Second)
	for !check() {
		if time.Now().After(until) {
			t.Fatal("DoT socket or pool did not reach expected state")
		}
		time.Sleep(2 * time.Millisecond)
	}
}

func androidDoTQuery(ctx context.Context, c *dnsOverTLS, name string) error {
	q := new(D.Msg).SetQuestion(name+".invalid.", D.TypeA)
	m, err := c.ExchangeContext(ctx, q)
	if err != nil {
		return err
	}
	if m == nil || m.Id != q.Id || len(m.Answer) != 1 {
		return errors.New("invalid DoT answer")
	}
	a, ok := m.Answer[0].(*D.A)
	if !ok || !a.A.Equal(net.IPv4(192, 0, 2, 99)) {
		return errors.New("invalid address")
	}
	return nil
}

func TestAndroidDoTDeadlineBorrowedConnection(t *testing.T) {
	p := newAndroidDoTPeer(t, 0)
	c := newDoTClient(p.ln.Addr().String(), nil, nil, nil, "")
	defer c.Close()
	// A later caller must replace the old socket deadline when borrowing.
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	if err := androidDoTQuery(ctx, c, "warm"); err != nil {
		t.Fatal(err)
	}
	cancel()
	time.Sleep(550 * time.Millisecond)
	if err := androidDoTQuery(context.Background(), c, "reuse"); err != nil {
		t.Fatal(err)
	}
	if p.opened.Load() != 1 {
		t.Fatal("ordinary reuse was lost")
	}
	// A short real deadline on a pooled socket must release it promptly,
	// even when the peer has sent only part of the DNS response.
	ctx, cancel = context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	err := androidDoTQuery(ctx, c, "blocked")
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	androidDoTWait(t, func() bool { return p.closed.Load() == 1 })
	if err := androidDoTQuery(context.Background(), c, "redial"); err != nil {
		t.Fatal(err)
	}
	if p.opened.Load() != 2 {
		t.Fatal("failed connection not replaced")
	}
	c.ResetConnection()
	androidDoTWait(t, func() bool { return p.closed.Load() == 2 })
}

type androidDoTWinner struct{ peer *androidDoTPeer }

func (w androidDoTWinner) Address() string  { return "local-winner" }
func (w androidDoTWinner) ResetConnection() {}
func (w androidDoTWinner) ExchangeContext(ctx context.Context, m *D.Msg) (*D.Msg, error) {
	select {
	case <-w.peer.arrivals:
		return new(D.Msg).SetReply(m), nil
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func TestAndroidDoTLosingRaceRetainsReuse(t *testing.T) {
	p := newAndroidDoTPeer(t, 0)
	c := newDoTClient(p.ln.Addr().String(), nil, nil, nil, "")
	defer c.Close()
	q := new(D.Msg).SetQuestion("late.invalid.", D.TypeA)
	if m, _, err := batchExchange(context.Background(), []dnsClient{c, androidDoTWinner{p}}, q); err != nil || m == nil {
		t.Fatal(err)
	}
	// Ordinary winner cancellation must not discard a TLS connection
	// whose complete, valid reply arrives before its original deadline.
	androidDoTWait(t, func() bool { c.access.Lock(); defer c.access.Unlock(); return c.connections.Len() == 1 })
	if err := androidDoTQuery(context.Background(), c, "reuse"); err != nil {
		t.Fatal(err)
	}
	if p.opened.Load() != 1 || p.queries.Load() != 2 {
		t.Fatal("canceling a race loser caused a new handshake")
	}
}

func TestAndroidDoTDeadlineAfterHandshake(t *testing.T) {
	p := newAndroidDoTPeer(t, 150*time.Millisecond)
	c := newDoTClient(p.ln.Addr().String(), nil, nil, nil, "")
	defer c.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 400*time.Millisecond)
	defer cancel()
	err := androidDoTQuery(ctx, c, "blocked")
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	if p.queries.Load() != 1 {
		t.Fatal("did not reach read after TLS handshake")
	}
	androidDoTWait(t, func() bool { return p.closed.Load() == 1 })
}

type unpublishedDoTDeadline struct {
	context.Context
	deadline time.Time
}

func (c unpublishedDoTDeadline) Deadline() (time.Time, bool) { return c.deadline, true }

func TestAndroidDoTDeadlineErrorMapping(t *testing.T) {
	timeout := &net.OpError{Op: "read", Net: "tcp", Err: os.ErrDeadlineExceeded}
	expired := unpublishedDoTDeadline{Context: context.Background(), deadline: time.Now().Add(-time.Millisecond)}
	active := unpublishedDoTDeadline{Context: context.Background(), deadline: time.Now().Add(time.Hour)}
	if !errors.Is(expiredDoTBudget(expired, timeout), context.DeadlineExceeded) {
		t.Fatal("socket deadline won the race against context timer")
	}
	if expiredDoTBudget(active, timeout) != nil || expiredDoTBudget(expired, io.ErrUnexpectedEOF) != nil {
		t.Fatal("unrelated errors changed")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if !errors.Is(expiredDoTBudget(ctx, timeout), context.Canceled) {
		t.Fatal("published cancellation lost precedence")
	}
}
