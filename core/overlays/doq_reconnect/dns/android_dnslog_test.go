package dns

import (
	"context"
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/log"
	D "github.com/miekg/dns"
)

func TestAndroidDNSLogFormat(t *testing.T) {
	for _, tc := range []struct {
		qtype uint16
		rr    string
	}{
		{D.TypeA, "A 192.0.2.51"},
		{D.TypeAAAA, "AAAA 2001:db8::1"},
		{D.TypeCNAME, "CNAME other.invalid."},
		{D.TypeHTTPS, `HTTPS 1 . alpn="h2,h3" ipv4hint="192.0.2.1" ipv6hint="2001:db8::1"`},
		{D.TypeTXT, ""},
	} {
		m := new(D.Msg).SetQuestion("log-format.invalid.", tc.qtype)
		if tc.rr != "" {
			rr, err := D.NewRR("log-format.invalid. 300 IN " + tc.rr)
			if err != nil {
				t.Fatal(err)
			}
			m.Answer = []D.RR{rr}
		}
		for _, exp := range []time.Time{{}, time.Date(2027, 1, 2, 3, 4, 5, 6, time.FixedZone("fixture", 19800))} {
			want := msgToLogString(m) + ", expire at " + exp.Format("2006-01-02 15:04:05")
			if got := fmt.Sprintf("%s, expire at %s", (*logAnswer)(m), logExpiry(exp)); got != want {
				t.Fatalf("qtype %d: got %q want %q", tc.qtype, got, want)
			}
		}
	}
}

func TestAndroidDNSLogSubscriber(t *testing.T) {
	c := &handoffClient{held: make(chan struct{}), release: make(chan struct{})}
	close(c.release)
	r := NewResolverFromClient(c)
	const domain = "log-subscriber.invalid"
	sub := log.Subscribe()
	defer log.UnSubscribe(sub)
	q := new(D.Msg).SetQuestion(domain+".", D.TypeA)
	for i := 0; i < 2; i++ {
		m, err := r.ExchangeContext(context.Background(), q.Copy())
		if err != nil {
			t.Fatal(err)
		}
		if got := msgToLogString(m); got != "[192.0.2.1] A" {
			t.Fatalf("answer %q", got)
		}
		// The caller can change the reply immediately. Pending events must
		// already contain a complete, immutable string.
		m.Answer = nil
	}
	if n := c.sends.Load(); n != 1 {
		t.Fatalf("expected one upstream call, got %d", n)
	}
	_, exp, ok := r.cache.GetWithExpire(q.Question[0].String())
	if !ok {
		t.Fatal("missing cache entry")
	}
	deadline := time.After(2 * time.Second)
	for _, want := range []string{
		"[DNS] resolve " + domain + " A from " + c.Address(),
		"[DNS] " + domain + " --> [192.0.2.1] A from " + c.Address(),
		"[DNS] cache hit " + domain + " --> [192.0.2.1] A, expire at " + exp.Format("2006-01-02 15:04:05"),
	} {
		for {
			select {
			case event, ok := <-sub:
				if !ok {
					t.Fatal("subscription closed")
				}
				if !strings.Contains(event.Payload, domain) {
					continue
				}
				if event.LogLevel != log.DEBUG || event.Payload != want {
					t.Fatalf("got %#v want %q", event, want)
				}
			case <-deadline:
				t.Fatalf("missing %q", want)
			}
			break
		}
	}
}
