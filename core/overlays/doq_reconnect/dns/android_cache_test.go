package dns

import (
	"context"
	"errors"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	D "github.com/miekg/dns"
)

// Keep the question constant. The answer's last octet identifies the upstream
// attempt. Only the first attempt can be held or fail.
type handoffClient struct {
	held, release chan struct{}
	fails         bool
	sends         atomic.Int32
}

func (c *handoffClient) Address() string  { return "synthetic.invalid" }
func (c *handoffClient) ResetConnection() {}
func (c *handoffClient) ExchangeContext(ctx context.Context, m *D.Msg) (*D.Msg, error) {
	n := c.sends.Add(1)
	if n == 1 {
		close(c.held)
		select {
		case <-c.release:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
		if c.fails {
			return nil, errors.New("retired network")
		}
	}
	return handoffAnswer(m, byte(n), 3600), nil
}

func handoffAnswer(m *D.Msg, id byte, ttl uint32) *D.Msg {
	reply := new(D.Msg).SetReply(m)
	reply.Answer = []D.RR{&D.A{
		Hdr: D.RR_Header{Name: m.Question[0].Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: ttl},
		A:   net.IPv4(192, 0, 2, id),
	}}
	return reply
}

func TestAndroidDNSCacheHandoff(t *testing.T) {
	// Only virtual time requires synchronous timer channels. The UDP test runs in either mode.
	t.Setenv("GODEBUG", "asynctimerchan=0")
	for _, alg := range []string{"lru", "arc"} {
		for _, scenario := range []string{
			"late", "error", "canceled", "canceledError", "expired", "manualFlush",
			"sameNetwork", "sameFailure", "sameCanceled",
		} {
			t.Run(alg+"/"+scenario, func(t *testing.T) {
				synctest.Test(t, func(t *testing.T) { checkHandoff(t, alg, scenario) })
			})
		}
	}
}

func checkHandoff(t *testing.T, alg, scenario string) {
	c := &handoffClient{
		held: make(chan struct{}), release: make(chan struct{}),
		fails: scenario == "error" || scenario == "sameFailure" || scenario == "canceledError",
	}
	r := NewResolverFromClient(c)
	r.cache = Config{CacheAlgorithm: alg}.newCache()
	var once sync.Once
	unblock := func() { once.Do(func() { close(c.release) }) }
	defer unblock()
	request := func() *D.Msg { return new(D.Msg).SetQuestion("handoff.invalid.", D.TypeA) }
	const canceled, failed = -1, -2
	query := func(ctx context.Context) int {
		reply, err := r.ExchangeContext(ctx, request())
		if errors.Is(err, context.Canceled) {
			return canceled
		}
		if err != nil {
			return failed
		}
		if reply == nil || len(reply.Answer) != 1 {
			t.Error("invalid synthetic response")
			return 0
		}
		return int(reply.Answer[0].(*D.A).A.To4()[3])
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	if scenario == "expired" {
		m := request()
		putMsgToCache(r.cache, m.Question[0], handoffAnswer(m, 99, 1))
		time.Sleep(2 * time.Second) // synctest clock, trigger serve-stale and refill
	}
	old := make(chan int, 1)
	go func() { old <- query(ctx) }()
	<-c.held
	synctest.Wait()
	wantOld, wantAttempts := 1, 2
	switch scenario {
	case "sameNetwork":
		// All peers must continue to share an in-flight lookup.
		wantAttempts = 1
		peers := make(chan int, 10)
		for j := 0; j < cap(peers); j++ {
			go func() { peers <- query(context.Background()) }()
		}
		synctest.Wait()
		unblock()
		for j := 0; j < cap(peers); j++ {
			if got := <-peers; got != 1 {
				t.Fatalf("shared answer %d", got)
			}
		}
	case "sameFailure":
		wantOld = failed // With no flush the normal retry must fill the cache.
	case "sameCanceled":
		cancel()
		synctest.Wait()
		wantOld, wantAttempts = canceled, 1
	case "manualFlush":
		r.ClearCache() // The next lookup after old completes must miss.
	default:
		r.ClearCache()
		r.ResetConnection()
		if got := query(context.Background()); got != 2 {
			t.Fatalf("new network answer %d", got)
		}
		switch scenario {
		case "error":
			wantOld = failed
		case "canceled", "canceledError":
			cancel()
			synctest.Wait()
			wantOld = canceled
		case "expired":
			wantOld = 99
		}
	}
	unblock()
	if got := <-old; got != wantOld {
		t.Fatalf("initial caller got %d, want %d", got, wantOld)
	}
	synctest.Wait()
	got := query(context.Background())
	synctest.Wait()
	if got != wantAttempts || int(c.sends.Load()) != wantAttempts {
		t.Fatalf("final answer %d, %d attempts, want both %d", got, c.sends.Load(), wantAttempts)
	}
}
