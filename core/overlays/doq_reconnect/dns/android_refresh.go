package dns

import (
	"time"

	D "github.com/miekg/dns"
)

// Only a stale hit on an ordinary recursive address question can skip work.
// In particular a canceled foreground miss still schedules its usual warm-up.
func plainAddressQuestion(m *D.Msg) bool {
	if len(m.Question) != 1 || m.MsgHdr != (D.MsgHdr{Id: m.Id, RecursionDesired: true}) ||
		len(m.Answer)+len(m.Ns)+len(m.Extra) != 0 {
		return false
	}
	q := m.Question[0]
	return q.Qclass == D.ClassINET && (q.Qtype == D.TypeA || q.Qtype == D.TypeAAAA)
}

type refreshCache interface {
	PeekWithExpire(string) (*D.Msg, time.Time, bool)
}

// A worker can run after another worker has finished the same refresh.
// Recheck without promoting entries, extending their TTL or returning a
// cached reply to a foreground caller. A race after this check still uses
// ordinary singleflight. Never hold its lock while consulting the cache.
func (r *Resolver) refreshCovered(key string, qtype uint16) bool {
	if r.group.ShareInFlight(key) {
		return true
	}
	c, ok := r.cache.(refreshCache)
	if !ok {
		return false
	}
	m, expiry, ok := c.PeekWithExpire(key)
	if !ok || m == nil || m.Truncated || m.Rcode != D.RcodeSuccess || !expiry.After(time.Now()) {
		return false
	}
	for _, rr := range m.Answer {
		if h := rr.Header(); h.Rrtype == qtype && h.Class == D.ClassINET {
			return true
		}
	}
	return false
}
