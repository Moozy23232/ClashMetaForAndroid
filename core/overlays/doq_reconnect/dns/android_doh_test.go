package dns

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"net"
	stdhttp "net/http"
	"net/http/httptest"
	"os"
	"runtime"
	"strconv"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/http"
	"github.com/metacubex/mihomo/component/ca"
	"github.com/metacubex/quic-go"
	"github.com/metacubex/quic-go/http3"
	"github.com/metacubex/tls"
	D "github.com/miekg/dns"
)

// Closures on the server side must not hold a reference to the resolver.
type dohPeer struct {
	udp                     *dohDatagrams
	ns                      NameServer
	opened, closed, queries atomic.Int32
	headers, resume         chan struct{}
}

func (p *dohPeer) reply(encoded string, flush func()) []byte {
	data, err := base64.RawURLEncoding.DecodeString(encoded)
	var q D.Msg
	if err != nil || q.Unpack(data) != nil || q.Id != 0 || len(q.Question) != 1 {
		return nil
	}
	p.queries.Add(1)
	if q.Question[0].Name == "held.invalid." {
		flush()
		select {
		case p.headers <- struct{}{}:
		default:
		}
		<-p.resume
	}
	r := new(D.Msg).SetReply(&q)
	r.Answer = []D.RR{&D.A{Hdr: D.RR_Header{Name: q.Question[0].Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 1}, A: net.IPv4(192, 0, 2, 77)}}
	b, _ := r.Pack()
	return b
}

func localDoH(t *testing.T, proto string) *dohPeer {
	t.Helper()
	return localDoHIdle(t, proto, nil)
}

func localDoHIdle(t *testing.T, proto string, cfg *quic.Config) *dohPeer {
	t.Helper()
	p := &dohPeer{headers: make(chan struct{}, 1), resume: make(chan struct{})}
	h2 := httptest.NewUnstartedServer(stdhttp.HandlerFunc(func(w stdhttp.ResponseWriter, r *stdhttp.Request) {
		if r.ProtoMajor != 2 {
			w.WriteHeader(400)
			return
		}
		w.Header().Set("Content-Type", "application/dns-message")
		b := p.reply(r.URL.Query().Get("dns"), w.(stdhttp.Flusher).Flush)
		_, _ = w.Write(b)
	}))
	h2.EnableHTTP2 = true
	h2.Config.ConnState = func(_ net.Conn, state stdhttp.ConnState) {
		switch state {
		case stdhttp.StateNew:
			p.opened.Add(1)
		case stdhttp.StateClosed:
			p.closed.Add(1)
		}
	}
	h2.StartTLS()
	t.Cleanup(h2.Close)
	cert := h2.TLS.Certificates[0]
	if err := ca.AddCertificate(string(cert.Certificate[0])); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(ca.ResetCertificate)
	p.ns = NameServer{Net: "https", Addr: h2.URL + "/dns-query"}
	if proto == "h2" {
		return p
	}
	h2.Close()
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { pc.Close() })
	p.udp = &dohDatagrams{PacketConn: pc}
	l, err := quic.Listen(p.udp, &tls.Config{Certificates: []tls.Certificate{{Certificate: cert.Certificate, PrivateKey: cert.PrivateKey}}, NextProtos: []string{"h3"}}, cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	srv := &http3.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/dns-message")
		b := p.reply(r.URL.Query().Get("dns"), w.(http.Flusher).Flush)
		_, _ = w.Write(b)
	})}
	go func() {
		for {
			c, e := l.Accept(context.Background())
			if e != nil {
				return
			}
			p.opened.Add(1)
			go func(c *quic.Conn) { _ = srv.ServeQUICConn(c); p.closed.Add(1) }(c)
		}
	}()
	p.ns = NameServer{Net: "https", Addr: "https://" + pc.LocalAddr().String() + "/dns-query", PreferH3: true, Params: map[string]string{"h3": "true"}}
	return p
}

func dohQuestion(c interface {
	ExchangeContext(context.Context, *D.Msg) (*D.Msg, error)
}, label string) error {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	q := new(D.Msg).SetQuestion(label+".invalid.", D.TypeA)
	r, err := c.ExchangeContext(ctx, q)
	if err != nil {
		return err
	}
	if r == nil || !r.Response || r.Id != q.Id || len(r.Question) != 1 || r.Question[0] != q.Question[0] || len(r.Answer) != 1 {
		return errors.New("unexpected response")
	}
	a, ok := r.Answer[0].(*D.A)
	if !ok || !a.A.Equal(net.IPv4(192, 0, 2, 77)) {
		return errors.New("unexpected address")
	}
	return nil
}

// Releasing a profile only drops its resolver references. Calling
// ResetConnection here would hide the retention bug.
func retireDoH(t *testing.T, p *dohPeer) {
	t.Helper()
	r := NewResolver(Config{Main: []NameServer{p.ns}})
	for i := 0; i < 3; i++ {
		runtime.GC()
		if err := dohQuestion(r, fmt.Sprint("warm", i)); err != nil {
			t.Fatal(err)
		}
	}
	if p.opened.Load() != 1 || p.closed.Load() != 0 || p.queries.Load() != 3 {
		t.Fatal("live resolver lost reuse")
	}
	runtime.KeepAlive(r)
}

func (p *dohPeer) waitClosed(t *testing.T) {
	t.Helper()
	until := time.Now().Add(2 * time.Second)
	for time.Now().Before(until) {
		runtime.GC()
		if p.closed.Load() == 1 {
			return
		}
		time.Sleep(25 * time.Millisecond)
	}
	t.Fatalf("retired upstream still connected: opened=%d closed=%d", p.opened.Load(), p.closed.Load())
}

func TestAndroidDoHRelease(t *testing.T) {
	for _, proto := range []string{"h2", "h3"} {
		t.Run(proto, func(t *testing.T) {
			p := localDoH(t, proto)
			retireDoH(t, p)
			p.waitClosed(t)
		})
	}
}

func TestAndroidDoHBodyInFlight(t *testing.T) {
	for _, proto := range []string{"h2", "h3"} {
		t.Run(proto, func(t *testing.T) {
			p := localDoH(t, proto)
			result := make(chan error, 1)
			go func() { result <- dohQuestion(transform([]NameServer{p.ns}, nil)[0], "held") }()
			select {
			case <-p.headers:
			case err := <-result:
				close(p.resume)
				t.Fatalf("no held response: %v", err)
			case <-time.After(5 * time.Second):
				close(p.resume)
				t.Fatal("headers not sent")
			}
			for i := 0; i < 3; i++ {
				runtime.GC()
			}
			close(p.resume)
			if err := <-result; err != nil {
				t.Fatal(err)
			}
			if p.opened.Load() != 1 || p.queries.Load() != 1 {
				t.Fatal("unexpected retry")
			}
			p.waitClosed(t)
		})
	}
}

// Count real UDP datagrams only in this loopback fixture. No packet content
// or external destination is recorded. Do not infer TCP packets from reads.
type dohDatagrams struct {
	net.PacketConn
	count, total, drops atomic.Int64
	peer, lost          atomic.Value
}

func (d *dohDatagrams) ReadFrom(b []byte) (int, net.Addr, error) {
	for {
		n, a, e := d.PacketConn.ReadFrom(b)
		if n > 0 {
			d.count.Add(1)
			d.total.Add(int64(n))
			if e == nil && a != nil {
				addr := a.String()
				d.peer.Store(addr)
				if addr == d.lost.Load() {
					d.drops.Add(1)
					continue
				}
			}
		}
		return n, a, e
	}
}
func (d *dohDatagrams) WriteTo(b []byte, a net.Addr) (int, error) {
	if addr := d.lost.Load(); addr != nil && addr == a.String() {
		d.drops.Add(1)
		return len(b), nil
	}
	n, e := d.PacketConn.WriteTo(b, a)
	if n > 0 {
		d.count.Add(1)
		d.total.Add(int64(n))
	}
	return n, e
}

// Finish the warm-up in its own stack frame. Overwriting a local copy
// inside the measurement can leave a compiler temporary pointing at the
// resolver, which would measure a live transport on both arms.
func retainedDoH(t *testing.T, p *dohPeer, drop bool) Resolvers {
	t.Helper()
	owner := NewResolver(Config{Main: []NameServer{p.ns}})
	for i := 1; i <= 3; i++ {
		if err := dohQuestion(owner, strconv.Itoa(i)); err != nil {
			t.Fatal(err)
		}
	}
	time.Sleep(2 * time.Second)
	if drop {
		runtime.KeepAlive(owner)
		return Resolvers{}
	}
	return owner
}

func TestAndroidDoHIdleTraffic(t *testing.T) {
	seconds, err := strconv.Atoi(os.Getenv("CMFA_DOH_IDLE_SECONDS"))
	if err != nil || seconds < 1 {
		t.Skip("opt in to a real-time HTTP/3 loopback measurement")
	}
	for _, drop := range []bool{false, true} {
		t.Run(fmt.Sprintf("retire=%t", drop), func(t *testing.T) {
			p := localDoH(t, "h3")
			owner := retainedDoH(t, p, drop)
			d := p.udp
			n, b := d.count.Load(), d.total.Load()
			runtime.GC()
			time.Sleep(time.Duration(seconds) * time.Second)
			t.Logf("datagrams=%d bytes=%d opened=%d closed=%d queries=%d",
				d.count.Load()-n, d.total.Load()-b, p.opened.Load(), p.closed.Load(), p.queries.Load())
			if !drop {
				if err := dohQuestion(owner, "resume"); err != nil {
					t.Fatal(err)
				}
				if p.opened.Load() != 1 || p.queries.Load() != 4 {
					t.Fatal("unexpected live redial")
				}
				owner.ResetConnection()
			}
		})
	}
}

// Hold several requests on the same client until the test chooses which
// error arrives first. The replacement talks to a real H2 or H3 server.
type oldDoH chan chan error

func (tr oldDoH) RoundTrip(req *http.Request) (*http.Response, error) {
	failure := make(chan error, 1)
	select {
	case tr <- failure:
	case <-req.Context().Done():
		return nil, req.Context().Err()
	}
	select {
	case err := <-failure:
		return nil, err
	case <-req.Context().Done():
		return nil, req.Context().Err()
	}
}

func TestAndroidDoHDelayedFailure(t *testing.T) {
	for _, proto := range []string{"h2", "h3"} {
		t.Run(proto, func(t *testing.T) {
			p := localDoH(t, proto)
			d := transform([]NameServer{p.ns}, nil)[0].(*dnsOverHTTPS)
			defer d.ResetConnection()
			tr := make(oldDoH)
			d.client = &http.Client{Transport: tr}
			start := func(label string) <-chan error {
				done := make(chan error, 1)
				go func() { done <- dohQuestion(d, label) }()
				return done
			}
			type call struct {
				fail chan error
				done <-chan error
			}
			var calls [4]call
			for i := range calls {
				done := start(fmt.Sprint(i))
				select {
				case ch := <-tr:
					calls[i] = call{ch, done}
				case err := <-done:
					t.Fatalf("did not enter old transport: %v", err)
				case <-time.After(2 * time.Second):
					t.Fatal("transport timeout")
				}
			}
			before := d.getQUICConfig()
			calls[0].fail <- quic.Err0RTTRejected
			if err := <-calls[0].done; err != nil {
				t.Fatal(err)
			}
			fresh := d.getQUICConfig()
			if fresh.TokenStore == before.TokenStore {
				t.Fatal("current rejection left token store unchanged")
			}
			winner, _, _ := d.getClient(context.Background())
			held := start("held")
			var released bool
			defer func() {
				if !released {
					close(p.resume)
				}
			}()
			select {
			case <-p.headers:
			case err := <-held:
				t.Fatalf("held exchange ended early: %v", err)
			case <-time.After(2 * time.Second):
				t.Fatal("no headers")
			}
			terminal := errors.New("terminal failure")
			for i, fail := range []error{context.DeadlineExceeded, quic.Err0RTTRejected, terminal} {
				calls[i+1].fail <- fail
				err := <-calls[i+1].done
				if (fail == terminal && !errors.Is(err, terminal)) || (fail != terminal && err != nil) {
					t.Fatalf("error %d: %v", i, err)
				}
				current, _, _ := d.getClient(context.Background())
				if current != winner || d.getQUICConfig() != fresh {
					t.Fatalf("stale error %d replaced the successor", i)
				}
			}
			if p.opened.Load() != 1 || p.queries.Load() != 4 {
				t.Fatalf("opened=%d queries=%d", p.opened.Load(), p.queries.Load())
			}
			close(p.resume)
			released = true
			if err := <-held; err != nil {
				t.Fatal(err)
			}
			d.ResetConnection()
			if err := dohQuestion(d, "after-reset"); err != nil {
				t.Fatal(err)
			}
			if p.opened.Load() != 2 {
				t.Fatal("explicit reset did not replace the active client")
			}
		})
	}
}

// Only the established path is lost. A fresh source port still reaches
// the same peer. Use a real clock and the resolver's normal 5 s budget.
func TestAndroidDoHIdleHandover(t *testing.T) {
	if os.Getenv("CMFA_DOH_HANDOVER") != "1" {
		t.Skip("opt in to an idle path failure on loopback")
	}
	p := localDoHIdle(t, "h3", &quic.Config{MaxIdleTimeout: 5 * time.Second})
	r := NewResolverFromClient(transform([]NameServer{p.ns}, nil)[0])
	defer r.ResetConnection()
	for i := 0; i < 3; i++ {
		if err := dohQuestion(r, fmt.Sprint("warm", i)); err != nil {
			t.Fatal(err)
		}
	}
	d := p.udp
	time.Sleep(25 * time.Millisecond)
	d.lost.Store(d.peer.Load())
	start := d.count.Load()
	time.Sleep(4100 * time.Millisecond)
	const n = 16
	done := make(chan error, n)
	for i := 0; i < n; i++ {
		go func(i int) { done <- dohQuestion(r, fmt.Sprint("new", i)) }(i)
	}
	for i := 0; i < n; i++ {
		if err := <-done; err != nil {
			t.Error(err)
		}
	}
	if err := dohQuestion(r, "still-open"); err != nil {
		t.Error(err)
	}
	time.Sleep(180 * time.Millisecond)
	t.Logf("blocked=%d datagrams=%d handshakes=%d queries=%d", d.drops.Load(), d.count.Load()-start, p.opened.Load()-1, p.queries.Load())
	if d.drops.Load() == 0 || p.opened.Load() != 2 || p.queries.Load() != 3+n+1 {
		t.Fatal("expected exactly one replacement and all answers")
	}
}
