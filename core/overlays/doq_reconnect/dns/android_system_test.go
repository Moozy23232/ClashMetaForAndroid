//go:build (android && cmfa) || cmfa_system_dns_fixture

package dns

import (
	"context"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	D "github.com/miekg/dns"
)

func TestAndroidSystemSnapshots(t *testing.T) {
	defer UpdateSystemDNS(nil)
	c := newSystemClient()
	// Scope, order, and duplicate entries are part of the observer's tuple.
	a := []string{"127.0.0.1:46001", "[fe80::1%19]:46002", "127.0.0.1:46001"}
	b := []string{"[::1]:46003"}
	const first = "system(udp://127.0.0.1:46001,udp://[fe80::1%19]:46002,udp://127.0.0.1:46001)"
	const second = "system(udp://[::1]:46003)"
	UpdateSystemDNS(a)
	if got := c.Address(); got != first {
		t.Fatal(got)
	}
	captured, _ := c.getDnsClients()
	UpdateSystemDNS(b)
	if got := c.Address(); got != second {
		t.Fatal(got)
	}
	if len(captured) != 3 || captured[1].Address() != "udp://[fe80::1%19]:46002" {
		t.Fatal("published list was edited")
	}
	UpdateSystemDNS(nil)
	if got := c.Address(); got != "system()" {
		t.Fatal(got)
	}
	c.defaultNS = transform([]NameServer{{Addr: "127.0.0.1:46004"}}, nil)
	const fallback = "system[defaultNS](udp://127.0.0.1:46004)"
	if got := c.Address(); got != fallback {
		t.Fatal(got)
	}

	// The Android observer writes serially. Resets and readers are concurrent.
	var wg sync.WaitGroup
	start := make(chan struct{})
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			for j := 0; j < 150; j++ {
				c.ResetConnection()
				switch got := c.Address(); got {
				case first, second, fallback:
				default:
					t.Errorf("partial system resolver list: %q", got)
					return
				}
			}
		}()
	}
	close(start)
	for n := 0; n < 80; n++ {
		UpdateSystemDNS(a)
		UpdateSystemDNS(b)
		UpdateSystemDNS(nil)
	}
	wg.Wait()
}

func TestAndroidSystemHandoff(t *testing.T) {
	t.Run("client", func(t *testing.T) { checkSystemHandoff(t, false) })
	t.Run("resolver", func(t *testing.T) { checkSystemHandoff(t, true) })
}

func checkSystemHandoff(t *testing.T, withCache bool) {
	defer UpdateSystemDNS(nil)
	entered, release := make(chan struct{}, 1), make(chan struct{})
	// Only the two loopback responders below are used, including for fallback.
	local := func(octet byte, hold bool) (string, *atomic.Int32) {
		pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		calls := new(atomic.Int32)
		ready := make(chan struct{})
		s := &D.Server{PacketConn: pc, NotifyStartedFunc: func() { close(ready) }, Handler: D.HandlerFunc(func(w D.ResponseWriter, m *D.Msg) {
			if calls.Add(1) == 1 && hold {
				entered <- struct{}{}
				<-release
			}
			r := new(D.Msg).SetReply(m)
			r.Answer = []D.RR{&D.A{Hdr: D.RR_Header{Name: m.Question[0].Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 3600}, A: net.IPv4(192, 0, 2, octet)}}
			_ = w.WriteMsg(r)
		})}
		done := make(chan error, 1)
		go func() { done <- s.ActivateAndServe() }()
		select {
		case <-ready:
		case err := <-done:
			pc.Close()
			t.Fatal(err)
		case <-time.After(2 * time.Second):
			pc.Close()
			t.Fatal("server did not start")
		}
		t.Cleanup(func() {
			_ = s.Shutdown()
			_ = pc.Close()
			if err := <-done; err != nil {
				t.Error(err)
			}
		})
		return pc.LocalAddr().String(), calls
	}
	a, first := local(7, true)
	b, second := local(8, false)
	var resume sync.Once
	unblock := func() { resume.Do(func() { close(release) }) }
	defer unblock()
	c := newSystemClient()
	exchange := c.ExchangeContext
	reset := c.ResetConnection
	if withCache {
		resolver := NewResolverFromClient(c)
		exchange = resolver.ExchangeContext
		reset = func() {
			resolver.ClearCache()
			resolver.ResetConnection()
		}
	}
	query := func() string {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		m, err := exchange(ctx, new(D.Msg).SetQuestion("handoff.invalid.", D.TypeA))
		if err != nil {
			return err.Error()
		}
		if m == nil || len(m.Answer) != 1 {
			return "no answer"
		}
		record, ok := m.Answer[0].(*D.A)
		if !ok {
			return "wrong record"
		}
		return record.A.String()
	}
	UpdateSystemDNS([]string{a})
	old := make(chan string, 1)
	go func() { old <- query() }()
	select {
	case <-entered:
	case got := <-old:
		t.Fatal(got)
	case <-time.After(2 * time.Second):
		t.Fatal("first request did not arrive")
	}
	UpdateSystemDNS([]string{b})
	reset()
	if got := query(); got != "192.0.2.8" {
		t.Fatal("post-change:", got)
	}
	unblock()
	if got := <-old; got != "192.0.2.7" {
		t.Fatal("in flight:", got)
	}
	if withCache {
		if got := query(); got != "192.0.2.8" || second.Load() != 1 {
			t.Fatal("late answer replaced current cache or caused another query", got, second.Load())
		}
		reset()
	}
	// Install fallback only after the handoff succeeded, so it cannot mask a lost update.
	c.defaultNS = transform([]NameServer{{Addr: b}}, nil)
	UpdateSystemDNS(nil)
	if got := query(); got != "192.0.2.8" {
		t.Fatal("fallback:", got)
	}
	if first.Load() != 1 || second.Load() != 2 {
		t.Fatal("unexpected packets", first.Load(), second.Load())
	}
}
