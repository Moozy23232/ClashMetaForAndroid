package dns

import (
	"bytes"
	"context"
	"errors"
	"net"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	D "github.com/miekg/dns"
)

// A UDP TC reply and its dedicated TCP retry should send the same question.
// The stale extended RCODE is a sentinel. It must be zeroed in the two wire
// encodings without editing the question other upstream workers still read.
func TestAndroidWireQueryRetry(t *testing.T) {
	for _, kind := range []string{"plain", "opt", "options"} {
		t.Run(kind, func(t *testing.T) {
			ln, err := net.Listen("tcp4", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer ln.Close()
			addr := ln.Addr().String()
			pc, err := net.ListenPacket("udp4", addr)
			if err != nil {
				t.Fatal(err)
			}
			defer pc.Close()
			q := new(D.Msg).SetQuestion("same.invalid.", D.TypeA)
			if kind != "plain" {
				q.SetEdns0(1232, true)
				opt := q.IsEdns0()
				if kind == "options" {
					opt.Option = []D.EDNS0{
						&D.EDNS0_COOKIE{Code: D.EDNS0COOKIE, Cookie: "0001020304050607"},
						&D.EDNS0_SUBNET{Code: D.EDNS0SUBNET, Family: 1, SourceNetmask: 24, Address: net.IPv4(192, 0, 2, 0)},
						&D.EDNS0_PADDING{Padding: make([]byte, 21)},
					}
					q.Extra = append(q.Extra, &D.TXT{Hdr: D.RR_Header{Name: "extra.invalid.", Rrtype: D.TypeTXT, Class: D.ClassINET}, Txt: []string{"extra"}})
				}
			}
			wire, err := q.Pack()
			if err != nil {
				t.Fatal(err)
			}
			if opt := q.IsEdns0(); opt != nil {
				opt.SetExtendedRcode(16)
			}
			done := make(chan error, 1)
			go func() { done <- checkWireRetry(pc, ln.(*net.TCPListener), wire) }()
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			r, err := newClient(addr, nil, "udp", nil, nil, "").ExchangeContext(ctx, q)
			if err != nil || r == nil || r.Truncated || !r.Response || r.Id != q.Id {
				t.Fatalf("retry failed: %v %v", r, err)
			}
			if err = <-done; err != nil {
				t.Fatal(err)
			}
			if kind != "plain" && q.IsEdns0().ExtendedRcode() != 16 {
				t.Fatal("modified caller OPT")
			}
		})
	}
}

func checkWireRetry(pc net.PacketConn, ln *net.TCPListener, wire []byte) error {
	_ = pc.SetDeadline(time.Now().Add(4 * time.Second))
	buf := make([]byte, 1600)
	n, from, err := pc.ReadFrom(buf)
	if err != nil {
		return err
	}
	if !bytes.Equal(buf[:n], wire) {
		return errors.New("UDP question changed")
	}
	msg := new(D.Msg)
	if err = msg.Unpack(buf[:n]); err != nil {
		return err
	}
	r := new(D.Msg).SetReply(msg)
	r.Truncated = true
	p, err := r.Pack()
	if err != nil {
		return err
	}
	if _, err = pc.WriteTo(p, from); err != nil {
		return err
	}
	_ = ln.SetDeadline(time.Now().Add(4 * time.Second))
	conn, err := ln.Accept()
	if err != nil {
		return err
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
	tcp := &D.Conn{Conn: conn}
	p, err = tcp.ReadMsgHeader(nil)
	if err != nil {
		return err
	}
	if !bytes.Equal(p, wire) {
		return errors.New("TCP question changed")
	}
	r.Truncated = false
	return tcp.WriteMsg(r)
}

// Warm four independent DoT connections so packing, rather than dialing,
// can overlap. Production usually sees identical writes to a zero high byte.
// -race must stay clean even on that common path.
func TestAndroidWireQueryDoT(t *testing.T) {
	p := newAndroidDoTPeer(t, 0)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	var peers [4]*dnsOverTLS
	for i := range peers {
		c := newDoTClient(p.ln.Addr().String(), nil, nil, nil, "")
		defer c.Close()
		if err := androidDoTQuery(ctx, c, "warm"); err != nil {
			t.Fatal(err)
		}
		peers[i] = c
	}
	q := new(D.Msg).SetQuestion("shared.invalid.", D.TypeA)
	q.SetEdns0(1232, true)
	for _, code := range []uint16{0, 16} {
		q.IsEdns0().SetExtendedRcode(code)
		start := make(chan struct{})
		errs := make(chan error, len(peers))
		for _, c := range peers {
			go func(c *dnsOverTLS) {
				<-start
				r, err := c.ExchangeContext(ctx, q)
				if err == nil && (r == nil || !r.Response || r.Id != q.Id || len(r.Answer) != 1) {
					err = errors.New("bad answer")
				}
				errs <- err
			}(c)
		}
		close(start)
		for range peers {
			if err := <-errs; err != nil {
				t.Fatal(err)
			}
		}
		if q.IsEdns0().ExtendedRcode() != int(code) {
			t.Fatal("modified caller OPT")
		}
	}
	if n := p.queries.Load(); n != 12 {
		t.Fatalf("queries %d", n)
	}
	if n := p.opened.Load(); n != 4 {
		t.Fatalf("connections %d", n)
	}
}

// The additional record follows OPT, so even testing IsEdns0 touches it.
// Count those inspections without relying on a race or allocation timing.
type wireInspection struct {
	D.RR
	reads atomic.Int32
}

func (p *wireInspection) Header() *D.RR_Header {
	p.reads.Add(1)
	return p.RR.Header()
}

func inspectedQuery() (*D.Msg, *wireInspection) {
	q := new(D.Msg).SetQuestion("inspect.invalid.", D.TypeA)
	q.SetEdns0(1232, true)
	p := &wireInspection{RR: &D.TXT{Hdr: D.RR_Header{Name: "inspect.invalid.", Rrtype: D.TypeTXT, Class: D.ClassINET}, Txt: []string{"test"}}}
	q.Extra = append(q.Extra, p)
	return q, p
}

type wireStartGate struct {
	context.Context
	entered, release chan struct{}
	first            atomic.Bool
}

func (g *wireStartGate) Err() error {
	if g.first.CompareAndSwap(false, true) {
		close(g.entered)
		<-g.release
	}
	return g.Context.Err()
}

func TestAndroidWireQueryCanceledDoT(t *testing.T) {
	t.Setenv("GODEBUG", "asynctimerchan=0") // virtual time only
	synctest.Test(t, func(t *testing.T) {
		q, p := inspectedQuery()
		c := new(dnsOverTLS)
		ctx, stop := context.WithCancel(context.Background())
		stop()
		_, early := c.ExchangeContext(ctx, q)
		synctest.Wait()
		if !errors.Is(early, context.Canceled) || p.reads.Load() != 0 {
			t.Errorf("already canceled: err=%v inspections=%d", early, p.reads.Load())
		}
		// Delay the worker's first context check until after the caller returned.
		p.reads.Store(0)
		live, cancel := context.WithCancel(context.Background())
		g := &wireStartGate{Context: live, entered: make(chan struct{}), release: make(chan struct{})}
		result := make(chan error, 1)
		go func() { _, err := c.ExchangeContext(g, q); result <- err }()
		<-g.entered
		cancel()
		err := <-result
		close(g.release)
		synctest.Wait()
		if !errors.Is(err, context.Canceled) || p.reads.Load() != 0 {
			t.Fatalf("late worker: err=%v inspections=%d", err, p.reads.Load())
		}
	})
}

func TestAndroidWireQueryRetryDoT(t *testing.T) {
	p := newAndroidDoTPeer(t, 0)
	c := newDoTClient(p.ln.Addr().String(), nil, nil, nil, "")
	defer c.Close()
	for i := 0; i < 2; i++ {
		old, remote := net.Pipe()
		remote.Close()
		c.connections.PushBack(old)
	}
	q, probe := inspectedQuery()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	a, err := c.ExchangeContext(ctx, q)
	if err != nil || a == nil || a.Id != q.Id || len(a.Answer) != 1 || probe.reads.Load() != 1 || p.queries.Load() != 1 {
		t.Fatalf("response=%v err=%v inspections=%d queries=%d", a, err, probe.reads.Load(), p.queries.Load())
	}
}
