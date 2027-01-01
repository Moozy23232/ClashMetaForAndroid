package dns

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/ca"
	"github.com/metacubex/quic-go"
	"github.com/metacubex/tls"
	D "github.com/miekg/dns"
)

// The real DoQ client talks to a loopback QUIC server. Trust just the local
// test certificate in the test process, with normal hostname verification.
type doqFixture struct {
	q                 *dnsOverQUIC
	accepts, requests atomic.Int32
	server            atomic.Pointer[quic.Conn]
	pause, resume     chan struct{}
}

func localDoQ(t *testing.T) *doqFixture {
	t.Helper()
	srv := httptest.NewTLSServer(nil)
	cert := srv.TLS.Certificates[0]
	srv.Close()
	if err := ca.AddCertificate(string(cert.Certificate[0])); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(ca.ResetCertificate)
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { pc.Close() })
	listener, err := quic.Listen(pc, &tls.Config{
		Certificates: []tls.Certificate{{Certificate: cert.Certificate, PrivateKey: cert.PrivateKey}},
		NextProtos:   []string{NextProtoDQ},
	}, nil)
	if err != nil {
		t.Fatal(err)
	}
	f := &doqFixture{q: newDoQ(pc.LocalAddr().String(), nil, nil, nil, ""), pause: make(chan struct{}, 1), resume: make(chan struct{})}
	t.Cleanup(func() { f.q.Close(); listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept(context.Background())
			if err != nil {
				return
			}
			f.server.Store(conn)
			f.accepts.Add(1)
			go f.serve(conn)
		}
	}()
	return f
}

func (f *doqFixture) serve(conn *quic.Conn) {
	for {
		st, err := conn.AcceptStream(context.Background())
		if err != nil {
			return
		}
		go func() {
			defer st.Close()
			raw, e := io.ReadAll(io.LimitReader(st, 4096))
			if e != nil || len(raw) < 2 || int(binary.BigEndian.Uint16(raw)) != len(raw)-2 {
				return
			}
			var q D.Msg
			if q.Unpack(raw[2:]) != nil || q.Id != 0 || len(q.Question) != 1 {
				return
			}
			f.requests.Add(1)
			switch q.Question[0].Name {
			case "held.invalid.":
				f.pause <- struct{}{}
				select {
				case <-f.resume:
				case <-conn.Context().Done():
					return
				}
			case "invalid.invalid.":
				_, _ = st.Write([]byte{0, 0})
				return
			}
			answer := new(D.Msg)
			answer.SetReply(&q)
			b, e := answer.Pack()
			if e == nil {
				_, _ = st.Write(append(binary.BigEndian.AppendUint16(nil, uint16(len(b))), b...))
			}
		}()
	}
}

func (f *doqFixture) ask(name string) error {
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	q := new(D.Msg)
	q.SetQuestion(name, D.TypeAAAA)
	q.Id = 31337
	resp, err := f.q.ExchangeContext(ctx, q)
	if err != nil {
		return err
	}
	if resp == nil || !resp.Response || resp.Id != 31337 || q.Id != 31337 || len(resp.Question) != 1 || resp.Question[0] != q.Question[0] {
		return errors.New("wrong DoQ reply or ID")
	}
	return nil
}

func (f *doqFixture) current() *quic.Conn {
	f.q.connMu.RLock()
	defer f.q.connMu.RUnlock()
	return f.q.conn
}

func (f *doqFixture) disconnect(t *testing.T) *quic.Conn {
	t.Helper()
	old := f.current()
	if old == nil || f.server.Load() == nil {
		t.Fatal("not connected")
	}
	if err := f.server.Load().CloseWithError(0, ""); err != nil {
		t.Fatal(err)
	}
	select {
	case <-old.Context().Done():
	case <-time.After(5 * time.Second):
		t.Fatal("peer disconnect did not arrive")
	}
	return old
}
func TestAndroidDoQReconnectOneDialPerGeneration(t *testing.T) {
	f := localDoQ(t)
	const n = 32
	for i, mode := range []string{"cold", "peer close", "reset", "warm"} {
		switch mode {
		case "peer close":
			f.disconnect(t)
		case "reset":
			f.q.ResetConnection()
		}
		start := make(chan struct{})
		done := make(chan error, n)
		for j := 0; j < n; j++ {
			go func(k int) { <-start; done <- f.ask(fmt.Sprintf("q%d.invalid.", k)) }(j)
		}
		close(start)
		for j := 0; j < n; j++ {
			if err := <-done; err != nil {
				t.Errorf("%s: %v", mode, err)
			}
		}
		if got, want := int(f.accepts.Load()), []int{1, 2, 3, 3}[i]; got != want {
			t.Fatalf("%s handshakes=%d want %d", mode, got, want)
		}
		if got, want := int(f.requests.Load()), (i+1)*n; got != want {
			t.Fatalf("%s upstream queries=%d want %d", mode, got, want)
		}
	}
}

func TestAndroidDoQLateFailuresLeaveSuccessorAndLiveStreamIntact(t *testing.T) {
	f := localDoQ(t)
	if err := f.ask("warm.invalid."); err != nil {
		t.Fatal(err)
	}
	old := f.disconnect(t)
	done := make(chan error, 1)
	go func() { done <- f.ask("held.invalid.") }()
	select {
	case <-f.pause:
	case err := <-done:
		t.Fatalf("unexpected early response: %v", err)
	case <-time.After(5 * time.Second):
		t.Fatal("server did not receive request")
	}
	owner := f.current()
	config := f.q.getQUICConfig()
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	// A second reader had already captured old before the first reader redialed.
	st, reused, err := f.q.openStream(ctx, old)
	if err != nil || reused != owner || reused == old {
		t.Fatal("stale open replaced the active connection", err)
	}
	st.CancelRead(0)
	st.CancelWrite(0)
	f.q.closeConnWithError(quic.Err0RTTRejected, old)
	if f.current() != owner || config != f.q.getQUICConfig() {
		t.Fatal("late failure reset a newer connection or its tokens")
	}
	close(f.resume)
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if f.accepts.Load() != 2 || f.requests.Load() != 2 {
		t.Fatal("unexpected redial or extra query")
	}
	// A real failure of the current connection must still invalidate it.
	f.q.closeConnWithError(quic.Err0RTTRejected, owner)
	if f.current() != nil || config == f.q.getQUICConfig() {
		t.Fatal("current failure did not invalidate connection and tokens")
	}
	if err := f.ask("again.invalid."); err != nil {
		t.Fatal(err)
	}
}

func TestAndroidDoQCancelAndInvalidReply(t *testing.T) {
	f := localDoQ(t)
	if err := f.ask("warm.invalid."); err != nil {
		t.Fatal(err)
	}
	owner := f.current()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := f.q.getConnection(ctx, owner); !errors.Is(err, context.Canceled) || f.current() != owner {
		t.Fatal("canceled waiter discarded an active pool", err)
	}
	bad := new(D.Msg)
	bad.SetQuestion("invalid name", D.TypeA)
	if _, err := f.q.ExchangeContext(context.Background(), bad); err == nil || f.current() != owner {
		t.Fatal("local encoding failure disturbed the pool")
	}
	if err := f.ask("invalid.invalid."); err == nil || f.current() != nil {
		t.Fatal("invalid reply must fail and retire its connection")
	}
	if err := f.ask("retry.invalid."); err != nil {
		t.Fatal(err)
	}
	if f.accepts.Load() != 2 || f.requests.Load() != 3 {
		t.Fatal("unexpected retries")
	}
}

// One request times out after its query has been sent. The other read is
// deliberately still pending on the very same physical connection.
func TestAndroidDoQCancelOneOfTwoStreams(t *testing.T) {
	f := localDoQ(t)
	live := make(chan error, 1)
	go func() { live <- f.ask("held.invalid.") }()
	wait := func() {
		t.Helper()
		select {
		case <-f.pause:
		case <-time.After(4 * time.Second):
			t.Fatal("server did not receive request")
		}
	}
	wait()
	owner := f.current()
	if owner.ConnectionState().Used0RTT {
		t.Fatal("expected ordinary Transport.Dial")
	}
	select {
	case <-owner.HandshakeComplete():
	default:
		t.Fatal("response before Dial handshake")
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	canceled := make(chan error, 1)
	go func() {
		q := new(D.Msg)
		q.SetQuestion("held.invalid.", D.TypeAAAA)
		_, err := f.q.ExchangeContext(ctx, q)
		canceled <- err
	}()
	wait()
	cancel()
	select {
	case err := <-canceled:
		if !errors.Is(err, context.Canceled) {
			t.Error("wrong cancellation", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("cancellation stalled")
	}
	if f.current() != owner {
		t.Error("cancel reset an unrelated stream's connection")
	}
	if _, err := f.q.getConnection(ctx, nil); !errors.Is(err, context.Canceled) {
		t.Error("fast path returned a connection to a canceled waiter", err)
	}
	q := new(D.Msg)
	q.SetQuestion("unsent.invalid.", D.TypeA)
	if _, err := f.q.ExchangeContext(ctx, q); !errors.Is(err, context.Canceled) {
		t.Error("already canceled query sent", err)
	}
	close(f.resume)
	if err := <-live; err != nil {
		t.Error("other query interrupted", err)
	}
	if err := f.ask("reuse.invalid."); err != nil {
		t.Fatal(err)
	}
	if f.accepts.Load() != 1 || f.requests.Load() != 3 {
		t.Fatal("unnecessary retry or redial")
	}
}
