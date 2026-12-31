package dns

import (
	"context"
	"net"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/lru"
	"github.com/metacubex/mihomo/log"

	D "github.com/miekg/dns"
)

func TestDNSCacheHitSkipsDebugFormattingWhenDisabled(t *testing.T) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(log.Event) {})

	cache := lru.New[string, *D.Msg](lru.WithSize[string, *D.Msg](64))
	r := &Resolver{cache: cache}
	q := D.Question{Name: "example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	req := &D.Msg{Question: []D.Question{q}}
	resp := &D.Msg{Question: []D.Question{q}}
	resp.Answer = []D.RR{&D.A{
		Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(93, 184, 216, 34).To4(),
	}}
	putMsgToCache(cache, q, resp)

	got, err := r.ExchangeContext(context.Background(), req)
	if err != nil {
		t.Fatalf("ExchangeContext cache hit failed: %v", err)
	}
	if len(got.Answer) != 1 {
		t.Fatalf("cached answers = %d, want 1", len(got.Answer))
	}
}

func BenchmarkDNSCacheHit(b *testing.B) {
	orig := log.Level()
	defer log.SetLevel(orig)
	defer log.SetMirror(nil, nil)
	log.SetLevel(log.WARNING)
	log.SetMirror(func() log.LogLevel { return log.WARNING }, func(log.Event) {})

	cache := lru.New[string, *D.Msg](lru.WithSize[string, *D.Msg](64))
	r := &Resolver{cache: cache}
	q := D.Question{Name: "example.com.", Qtype: D.TypeA, Qclass: D.ClassINET}
	req := &D.Msg{Question: []D.Question{q}}
	resp := &D.Msg{Question: []D.Question{q}}
	resp.Answer = []D.RR{&D.A{
		Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 300},
		A:   net.IPv4(93, 184, 216, 34).To4(),
	}}
	cache.SetWithExpire(q.String(), resp, time.Now().Add(time.Hour))

	b.Run("overlay-debug-guarded", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if _, err := r.ExchangeContext(context.Background(), req); err != nil {
				b.Fatal(err)
			}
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
