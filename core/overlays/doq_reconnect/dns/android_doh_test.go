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
	l, err := quic.Listen(p.udp, &tls.Config{Certificates: []tls.Certificate{{Certificate: cert.Certificate, PrivateKey: cert.PrivateKey}}, NextProtos: []string{"h3"}}, nil)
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
	count, total atomic.Int64
}

func (d *dohDatagrams) ReadFrom(b []byte) (int, net.Addr, error) {
	n, a, e := d.PacketConn.ReadFrom(b)
	if n > 0 {
		d.count.Add(1)
		d.total.Add(int64(n))
	}
	return n, a, e
}
func (d *dohDatagrams) WriteTo(b []byte, a net.Addr) (int, error) {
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
