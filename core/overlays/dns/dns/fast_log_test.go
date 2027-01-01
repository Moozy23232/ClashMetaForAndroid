package dns

import (
	"context"
	"net"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/lru"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/log"

	D "github.com/miekg/dns"
)

func TestDNSCacheHitSkipsDebugFormattingWhenDisabled(t *testing.T) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(log.Event) {})

	cache := lru.New[D.Question, *D.Msg](lru.WithSize[D.Question, *D.Msg](64))
	r := &Resolver{cache: cache}
	q := D.Question{Name: "example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	req := &D.Msg{Question: []D.Question{q}}
	resp := &D.Msg{Question: []D.Question{q}}
	resp.Answer = []D.RR{&D.A{
		Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(93, 184, 216, 34).To4(),
	}}
	resp.Extra = []D.RR{
		&D.OPT{Hdr: D.RR_Header{Name: ".", Rrtype: D.TypeOPT}},
		&D.TXT{Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeTXT, Class: D.ClassINET, Ttl: 120}, Txt: []string{"ok"}},
	}
	putMsgToCache(cache, q, resp)

	got, err := r.ExchangeContext(context.Background(), req)
	if err != nil {
		t.Fatalf("ExchangeContext cache hit failed: %v", err)
	}
	if len(got.Answer) != 1 {
		t.Fatalf("cached answers = %d, want 1", len(got.Answer))
	}
	if len(got.Extra) != 1 || got.Extra[0].Header().Rrtype != D.TypeTXT {
		t.Fatalf("expected OPT stripped and TXT preserved in Extra, got %+v", got.Extra)
	}
	if got.Answer[0].Header().Ttl > 120 || got.Answer[0].Header().Ttl == 0 {
		t.Fatalf("expected minimal TTL <= 120, got %d", got.Answer[0].Header().Ttl)
	}
}

func TestLookupIPDualStackCacheHitNoTimer(t *testing.T) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(log.Event) {})

	cache := lru.New[D.Question, *D.Msg](lru.WithSize[D.Question, *D.Msg](64))
	r := &Resolver{cache: cache, ipv6: true, ipv6Timeout: 100 * time.Millisecond}
	qa := D.Question{Name: "dual.example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	qaaaa := D.Question{Name: "dual.example.com.", Qtype: D.TypeAAAA, Qclass: D.ClassINET}
	respA := &D.Msg{Question: []D.Question{qa}, Answer: []D.RR{&D.A{
		Hdr: D.RR_Header{Name: qa.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(93, 184, 216, 34).To4(),
	}}}
	respAAAA := &D.Msg{Question: []D.Question{qaaaa}, Answer: []D.RR{&D.AAAA{
		Hdr:  D.RR_Header{Name: qaaaa.Name, Rrtype: D.TypeAAAA, Class: D.ClassINET, Ttl: 300},
		AAAA: net.ParseIP("2606:2800:220:1:248:1893:25c8:1946"),
	}}}
	cache.SetWithExpire(qa, respA, time.Now().Add(time.Hour))
	cache.SetWithExpire(qaaaa, respAAAA, time.Now().Add(time.Hour))

	ips, err := r.LookupIP(context.Background(), "dual.example.com")
	if err != nil {
		t.Fatalf("LookupIP dual-stack failed: %v", err)
	}
	if len(ips) != 2 {
		t.Fatalf("got %d IPs (%v), want 2", len(ips), ips)
	}

	qaEmpty := D.Question{Name: "miss.example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	qaaaaEmpty := D.Question{Name: "miss.example.com.", Qtype: D.TypeAAAA, Qclass: D.ClassINET}
	cache.SetWithExpire(qaEmpty, &D.Msg{Question: []D.Question{qaEmpty}}, time.Now().Add(time.Hour))
	cache.SetWithExpire(qaaaaEmpty, &D.Msg{Question: []D.Question{qaaaaEmpty}}, time.Now().Add(time.Hour))
	if _, err := r.LookupIP(context.Background(), "miss.example.com"); err != resolver.ErrIPNotFound {
		t.Fatalf("LookupIP empty cache = %v, want ErrIPNotFound", err)
	}

	// Literal IPv4 and IPv6 fast paths.
	if got, err := r.LookupIP(context.Background(), "1.1.1.1"); err != nil || len(got) != 1 || got[0].String() != "1.1.1.1" {
		t.Fatalf("LookupIP IPv4 literal = (%v, %v)", got, err)
	}
	if got, err := r.LookupIP(context.Background(), "2001:db8::1"); err != nil || len(got) != 1 || got[0].String() != "2001:db8::1" {
		t.Fatalf("LookupIP IPv6 literal = (%v, %v)", got, err)
	}
	if got, err := r.LookupIPPrimaryIPv4(context.Background(), "dual.example.com"); err != nil || len(got) != 1 || got[0].String() != "93.184.216.34" {
		t.Fatalf("LookupIPPrimaryIPv4 cached = (%v, %v)", got, err)
	}
	if got, err := r.LookupIPv4(context.Background(), "dual.example.com"); err != nil || len(got) != 1 {
		t.Fatalf("LookupIPv4 cached = (%v, %v)", got, err)
	}
	if got, err := r.LookupIPv6(context.Background(), "dual.example.com"); err != nil || len(got) != 1 {
		t.Fatalf("LookupIPv6 cached = (%v, %v)", got, err)
	}
	if _, err := r.LookupIPv6(context.Background(), "1.1.1.1"); err != resolver.ErrIPVersion {
		t.Fatalf("LookupIPv6 on IPv4 literal = %v, want ErrIPVersion", err)
	}

	// A-only cached + AAAA-empty cached.
	qaOnly := D.Question{Name: "v4only.example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	qaaaaNone := D.Question{Name: "v4only.example.com.", Qtype: D.TypeAAAA, Qclass: D.ClassINET}
	cache.SetWithExpire(qaOnly, &D.Msg{Question: []D.Question{qaOnly}, Answer: []D.RR{&D.A{
		Hdr: D.RR_Header{Name: qaOnly.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(198, 51, 100, 1).To4(),
	}}}, time.Now().Add(time.Hour))
	cache.SetWithExpire(qaaaaNone, &D.Msg{Question: []D.Question{qaaaaNone}}, time.Now().Add(time.Hour))
	if got, err := r.LookupIP(context.Background(), "v4only.example.com"); err != nil || len(got) != 1 || got[0].String() != "198.51.100.1" {
		t.Fatalf("LookupIP v4only = (%v, %v)", got, err)
	}

	// singleflightQuestionKey uniqueness across (Name, Qtype, Qclass).
	kA := singleflightQuestionKey(D.Question{Name: "a.example.", Qtype: D.TypeA, Qclass: D.ClassINET})
	kAAAA := singleflightQuestionKey(D.Question{Name: "a.example.", Qtype: D.TypeAAAA, Qclass: D.ClassINET})
	kHTTPS := singleflightQuestionKey(D.Question{Name: "a.example.", Qtype: D.TypeHTTPS, Qclass: D.ClassINET})
	kTXT := singleflightQuestionKey(D.Question{Name: "a.example.", Qtype: D.TypeTXT, Qclass: D.ClassINET})
	kOtherClass := singleflightQuestionKey(D.Question{Name: "a.example.", Qtype: D.TypeA, Qclass: D.ClassCHAOS})
	kOtherName := singleflightQuestionKey(D.Question{Name: "b.example.", Qtype: D.TypeA, Qclass: D.ClassINET})
	seen := map[string]struct{}{}
	for _, k := range []string{kA, kAAAA, kHTTPS, kTXT, kOtherClass, kOtherName} {
		if _, dup := seen[k]; dup {
			t.Fatalf("duplicate singleflightQuestionKey %q", k)
		}
		seen[k] = struct{}{}
	}
}

func BenchmarkDNSCacheHit(b *testing.B) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(log.Event) {})

	cache := lru.New[D.Question, *D.Msg](lru.WithSize[D.Question, *D.Msg](64))
	r := &Resolver{cache: cache}
	q := D.Question{Name: "example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	req := &D.Msg{Question: []D.Question{q}}
	resp := &D.Msg{Question: []D.Question{q}}
	resp.Answer = []D.RR{&D.A{
		Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(93, 184, 216, 34).To4(),
	}}
	cache.SetWithExpire(q, resp, time.Now().Add(time.Hour))

	b.Run("overlay-question-key-and-guarded", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if _, err := r.ExchangeContext(context.Background(), req); err != nil {
				b.Fatal(err)
			}
		}
	})

	b.Run("upstream-q-String-key-cost", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			_ = q.String()
		}
	})

	b.Run("upstream-debug-format-cost", func(b *testing.B) {
		expireTime := time.Now().Add(time.Hour)
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			_ = msgToLogString(resp)
			_ = expireTime.Format("2006-01-02 15:04:05")
		}
	})
}

func BenchmarkLookupIPCachedDualStack(b *testing.B) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(log.Event) {})

	cache := lru.New[D.Question, *D.Msg](lru.WithSize[D.Question, *D.Msg](64))
	r := &Resolver{cache: cache, ipv6: true, ipv6Timeout: 100 * time.Millisecond}
	qa := D.Question{Name: "dual.example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	qaaaa := D.Question{Name: "dual.example.com.", Qtype: D.TypeAAAA, Qclass: D.ClassINET}
	cache.SetWithExpire(qa, &D.Msg{Question: []D.Question{qa}, Answer: []D.RR{&D.A{
		Hdr: D.RR_Header{Name: qa.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(93, 184, 216, 34).To4(),
	}}}, time.Now().Add(time.Hour))
	cache.SetWithExpire(qaaaa, &D.Msg{Question: []D.Question{qaaaa}, Answer: []D.RR{&D.AAAA{
		Hdr:  D.RR_Header{Name: qaaaa.Name, Rrtype: D.TypeAAAA, Class: D.ClassINET, Ttl: 300},
		AAAA: net.ParseIP("2606:2800:220:1:248:1893:25c8:1946"),
	}}}, time.Now().Add(time.Hour))
	ctx := context.Background()
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if _, err := r.LookupIP(ctx, "dual.example.com"); err != nil {
			b.Fatal(err)
		}
	}
}

func BenchmarkDNSPutMsgToCache(b *testing.B) {
	cache := lru.New[D.Question, *D.Msg](lru.WithSize[D.Question, *D.Msg](64))
	q := D.Question{Name: "example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	resp := &D.Msg{Question: []D.Question{q}}
	resp.Answer = []D.RR{
		&D.A{Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300}, A: net.IPv4(93, 184, 216, 34).To4()},
		&D.A{Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 180}, A: net.IPv4(93, 184, 216, 35).To4()},
	}
	resp.Extra = []D.RR{&D.OPT{Hdr: D.RR_Header{Name: ".", Rrtype: D.TypeOPT}}}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		putMsgToCache(cache, q, resp)
	}
}
