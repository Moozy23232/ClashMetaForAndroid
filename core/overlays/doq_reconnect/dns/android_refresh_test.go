package dns

import (
	"context"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	D "github.com/miekg/dns"
)

// Hold a caller after taking the stale snapshot, outside the cache lock.
// The other caller can finish its entire refresh before this one resumes.
type delayedCacheRead struct {
	dnsCache
	started       atomic.Bool
	held, release chan struct{}
}

func (d *delayedCacheRead) GetWithExpire(key string) (*D.Msg, time.Time, bool) {
	m, expiry, ok := d.dnsCache.GetWithExpire(key)
	if d.started.CompareAndSwap(false, true) {
		close(d.held)
		<-d.release
	}
	return m, expiry, ok
}

func (d *delayedCacheRead) PeekWithExpire(key string) (*D.Msg, time.Time, bool) {
	return d.dnsCache.(refreshCache).PeekWithExpire(key)
}

func TestAndroidDNSRefresh(t *testing.T) {
	t.Setenv("GODEBUG", "asynctimerchan=0")
	for _, alg := range []string{"lru", "arc"} {
		for _, scenario := range []string{"completed", "expiredAgain", "flush", "edns", "truncated", "failure", "sharedFailure"} {
			t.Run(alg+"/"+scenario, func(t *testing.T) {
				synctest.Test(t, func(t *testing.T) { checkRefresh(t, alg, scenario) })
			})
		}
	}
}

func checkRefresh(t *testing.T, alg, scenario string) {
	failure := scenario == "failure" || scenario == "sharedFailure"
	c := &handoffClient{held: make(chan struct{}), release: make(chan struct{}), fails: failure}
	r := NewResolverFromClient(c)
	d := &delayedCacheRead{dnsCache: Config{CacheAlgorithm: alg}.newCache(), held: make(chan struct{}), release: make(chan struct{})}
	r.cache = d
	m := new(D.Msg).SetQuestion("refresh.invalid.", D.TypeA)
	key := m.Question[0].String()
	d.SetWithExpire(key, handoffAnswer(m, 99, 3600), time.Now().Add(-time.Minute))
	stale := func(q *D.Msg) {
		v, err := r.ExchangeContext(context.Background(), q)
		if err != nil || v == nil || len(v.Answer) != 1 || v.Answer[0].Header().Ttl != 1 || v.Answer[0].(*D.A).A.To4()[3] != 99 {
			t.Error("stale answer or TTL changed")
		}
	}
	if failure {
		close(d.release)
		stale(m.Copy())
		<-c.held
		if scenario == "sharedFailure" {
			for i := 0; i < 31; i++ {
				stale(m.Copy())
			}
		}
		synctest.Wait()
		close(c.release)
		synctest.Wait()
		// A sole failure retries once. A shared failure never triggers a
		// retry, even if the other callers did not consume the result.
		want := int32(2)
		if scenario == "sharedFailure" {
			want = 1
		}
		if got := c.sends.Load(); got != want {
			t.Fatalf("attempts %d, want %d", got, want)
		}
		return
	}
	close(c.release)
	q := m.Copy()
	if scenario == "edns" {
		q.SetEdns0(1232, true)
	}
	go stale(q)
	<-d.held
	stale(m.Copy())
	synctest.Wait()
	if c.sends.Load() != 1 {
		t.Fatal("initial refresh missing")
	}
	want := int32(2)
	switch scenario {
	case "completed":
		want = 1
	case "expiredAgain":
		time.Sleep(3601 * time.Second)
	case "flush":
		r.ClearCache()
		r.ResetConnection()
		want = 1
	case "truncated":
		short := handoffAnswer(m, 33, 3600)
		short.Truncated = true
		d.SetWithExpire(key, short, time.Now().Add(time.Hour))
	}
	close(d.release)
	synctest.Wait()
	if got := c.sends.Load(); got != want {
		t.Fatalf("attempts %d, want %d", got, want)
	}
	if scenario == "flush" {
		if _, _, hit := d.PeekWithExpire(key); hit {
			t.Fatal("pre-flush refill survived")
		}
		want++
	}
	ip, err := r.LookupIPv4(context.Background(), "refresh.invalid")
	synctest.Wait()
	if err != nil || len(ip) != 1 || ip[0].As4()[3] != byte(want) || c.sends.Load() != want {
		t.Fatalf("wrong final address or unexpected extra query: %v, %v, %d", ip, err, c.sends.Load())
	}
}

func TestAndroidDNSRefreshEligibility(t *testing.T) {
	m := new(D.Msg).SetQuestion("address.invalid.", D.TypeAAAA)
	if !plainAddressQuestion(m) {
		t.Fatal("plain AAAA excluded")
	}
	r := NewResolverFromClient(&handoffClient{})
	q := m.Question[0]
	key := q.String()
	for _, name := range []string{"aaaa", "a", "negative", "empty", "cname", "expired"} {
		v := new(D.Msg).SetReply(m)
		expiry := time.Now().Add(time.Hour)
		h := D.RR_Header{Name: q.Name, Rrtype: D.TypeAAAA, Class: D.ClassINET, Ttl: 3600}
		v.Answer = []D.RR{&D.AAAA{Hdr: h}}
		switch name {
		case "a":
			v = handoffAnswer(m, 1, 3600)
		case "negative":
			v.Rcode = D.RcodeServerFailure
		case "empty":
			v.Answer = nil
		case "cname":
			h.Rrtype = D.TypeCNAME
			v.Answer = []D.RR{&D.CNAME{Hdr: h, Target: "alias.invalid."}}
		case "expired":
			expiry = time.Now().Add(-time.Second)
		}
		r.cache.SetWithExpire(key, v, expiry)
		if r.refreshCovered(key, q.Qtype) != (name == "aaaa") {
			t.Fatalf("unexpected skip for %s", name)
		}
	}
	for _, alter := range []func(*D.Msg){
		func(m *D.Msg) { m.Question[0].Qclass = D.ClassCHAOS },
		func(m *D.Msg) { m.Question[0].Qtype = D.TypeHTTPS },
		func(m *D.Msg) { m.Question = append(m.Question, q) },
		func(m *D.Msg) { m.CheckingDisabled = true },
		func(m *D.Msg) { m.SetEdns0(1232, true) },
	} {
		x := m.Copy()
		alter(x)
		if plainAddressQuestion(x) {
			t.Fatal("unexpected eligible query")
		}
	}
}

func TestAndroidDNSRefreshEviction(t *testing.T) {
	for _, alg := range []string{"lru", "arc"} {
		cfg := Config{CacheAlgorithm: alg, CacheMaxSize: 2}
		control, observed := cfg.newCache(), cfg.newCache()
		for _, letter := range "abc" {
			key := string(letter)
			exp := time.Now().Add(time.Hour)
			m := new(D.Msg)
			control.SetWithExpire(key, m, exp)
			observed.SetWithExpire(key, m, exp)
			// The extra probe must not rescue an old entry or promote
			// an ARC ghost before the next insertion.
			observed.(refreshCache).PeekWithExpire("a")
		}
		for _, k := range []string{"a", "b", "c", "d"} {
			u, x, ok := control.GetWithExpire(k)
			v, y, seen := observed.GetWithExpire(k)
			if u != v || !x.Equal(y) || ok != seen {
				t.Fatalf("%s eviction changed for %s", alg, k)
			}
		}
	}
}
