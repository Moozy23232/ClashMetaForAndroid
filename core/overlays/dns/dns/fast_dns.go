package dns

import (
	"context"
	"encoding/binary"
	"net/netip"
	"strings"
	"time"

	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/log"

	D "github.com/miekg/dns"
)

func minRecordsTTL(records []D.RR) uint32 {
	if len(records) == 0 {
		return 0
	}
	minTTL := records[0].Header().Ttl
	for i := 1; i < len(records); i++ {
		if ttl := records[i].Header().Ttl; ttl < minTTL {
			minTTL = ttl
		}
	}
	return minTTL
}

func minMsgTTL(answer, ns, extra []D.RR) uint32 {
	var minTTL uint32
	found := false
	scan := func(records []D.RR) {
		for _, rr := range records {
			ttl := rr.Header().Ttl
			if !found || ttl < minTTL {
				minTTL = ttl
				found = true
			}
		}
	}
	scan(answer)
	scan(ns)
	scan(extra)
	return minTTL
}

func filterOutOPT(records []D.RR) []D.RR {
	if len(records) == 0 {
		return records
	}
	out := records[:0]
	for _, rr := range records {
		if rr.Header().Rrtype != D.TypeOPT {
			out = append(out, rr)
		}
	}
	// Clear trailing references for GC.
	for i := len(out); i < len(records); i++ {
		records[i] = nil
	}
	return out
}

func dnsLikelyDomainHost(host string) bool {
	end := len(host)
	for end > 0 && host[end-1] == '.' {
		end--
	}
	if end == 0 {
		return false
	}
	last := host[end-1]
	if !((last >= 'a' && last <= 'z') || (last >= 'A' && last <= 'Z')) {
		return false
	}
	for i := 0; i < end; i++ {
		if host[i] == ':' || host[i] == '%' {
			return false
		}
	}
	return true
}

func countValidMsgIPs(msg *D.Msg) int {
	n := 0
	for _, answer := range msg.Answer {
		switch ans := answer.(type) {
		case *D.AAAA:
			if len(ans.AAAA) == 16 || len(ans.AAAA) == 4 {
				n++
			}
		case *D.A:
			if len(ans.A) == 4 || len(ans.A) == 16 {
				n++
			}
		}
	}
	return n
}

func appendMsgIPs(dst []netip.Addr, msg *D.Msg) []netip.Addr {
	for _, answer := range msg.Answer {
		var ip netip.Addr
		switch ans := answer.(type) {
		case *D.AAAA:
			ip, _ = netip.AddrFromSlice(ans.AAAA)
		case *D.A:
			ip, _ = netip.AddrFromSlice(ans.A)
		default:
			continue
		}
		if !ip.IsValid() {
			continue
		}
		dst = append(dst, ip.Unmap())
	}
	return dst
}

func (r *Resolver) onReadOnlyCacheHit(q D.Question, msg *D.Msg, expireTime, now time.Time) {
	if log.Enabled(log.DEBUG) {
		log.Debugln("[DNS] cache hit %s --> %s, expire at %s", strings.TrimRight(q.Name, "."), msgToLogString(msg), expireTime.Format("2006-01-02 15:04:05"))
	}
	if expireTime.Before(now) {
		m := &D.Msg{Question: []D.Question{q}}
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), resolver.DefaultDNSTimeout)
			defer cancel()
			_, _ = r.exchangeWithoutCache(ctx, m)
		}()
	}
}

func (r *Resolver) tryLookupIPFast(host string) (ips []netip.Addr, err error, ok bool) {
	if !dnsLikelyDomainHost(host) {
		if ip, parseErr := netip.ParseAddr(host); parseErr == nil {
			return []netip.Addr{ip.Unmap()}, nil, true
		}
	}
	if r == nil || r.cache == nil {
		return nil, nil, false
	}
	fqdn := D.Fqdn(host)
	qA := D.Question{Name: fqdn, Qtype: D.TypeA, Qclass: D.ClassINET}
	qAAAA := D.Question{Name: fqdn, Qtype: D.TypeAAAA, Qclass: D.ClassINET}
	msgA, expA, hitA := r.cache.GetWithExpire(qA)
	msgAAAA, expAAAA, hitAAAA := r.cache.GetWithExpire(qAAAA)
	if !hitA || msgA == nil || !hitAAAA || msgAAAA == nil {
		return nil, nil, false
	}
	now := time.Now()
	r.onReadOnlyCacheHit(qA, msgA, expA, now)
	r.onReadOnlyCacheHit(qAAAA, msgAAAA, expAAAA, now)
	total := countValidMsgIPs(msgA) + countValidMsgIPs(msgAAAA)
	if total == 0 {
		return nil, resolver.ErrIPNotFound, true
	}
	out := make([]netip.Addr, 0, total)
	out = appendMsgIPs(out, msgA)
	out = appendMsgIPs(out, msgAAAA)
	return out, nil, true
}

func (r *Resolver) tryLookupPrimaryIPv4Fast(host string) (ips []netip.Addr, ok bool) {
	if !dnsLikelyDomainHost(host) {
		if ip, parseErr := netip.ParseAddr(host); parseErr == nil {
			return []netip.Addr{ip.Unmap()}, true
		}
	}
	if r == nil || r.cache == nil {
		return nil, false
	}
	qA := D.Question{Name: D.Fqdn(host), Qtype: D.TypeA, Qclass: D.ClassINET}
	if msgA, expA, hitA := r.cache.GetWithExpire(qA); hitA && msgA != nil {
		if n := countValidMsgIPs(msgA); n > 0 {
			r.onReadOnlyCacheHit(qA, msgA, expA, time.Now())
			return appendMsgIPs(make([]netip.Addr, 0, n), msgA), true
		}
	}
	return nil, false
}

func (r *Resolver) tryLookupSingleFast(host string, dnsType uint16) (ips []netip.Addr, err error, ok bool) {
	if !dnsLikelyDomainHost(host) {
		if ip, parseErr := netip.ParseAddr(host); parseErr == nil {
			ip = ip.Unmap()
			isIPv4 := ip.Is4()
			if dnsType == D.TypeAAAA && !isIPv4 {
				return []netip.Addr{ip}, nil, true
			} else if dnsType == D.TypeA && isIPv4 {
				return []netip.Addr{ip}, nil, true
			}
			return []netip.Addr{}, resolver.ErrIPVersion, true
		}
	}
	if r == nil || r.cache == nil {
		return nil, nil, false
	}
	q := D.Question{Name: D.Fqdn(host), Qtype: dnsType, Qclass: D.ClassINET}
	if msg, exp, hit := r.cache.GetWithExpire(q); hit && msg != nil {
		r.onReadOnlyCacheHit(q, msg, exp, time.Now())
		n := countValidMsgIPs(msg)
		if n == 0 {
			return []netip.Addr{}, resolver.ErrIPNotFound, true
		}
		return appendMsgIPs(make([]netip.Addr, 0, n), msg), nil, true
	}
	return nil, nil, false
}

func singleflightQuestionKey(q D.Question) string {
	if q.Qclass == D.ClassINET {
		switch q.Qtype {
		case D.TypeA:
			return q.Name + "\x00A"
		case D.TypeAAAA:
			return q.Name + "\x00AAAA"
		case D.TypeHTTPS:
			return q.Name + "\x00HTTPS"
		}
	}
	var stack [64]byte
	buf := stack[:0]
	buf = append(buf, q.Name...)
	buf = append(buf, 0)
	var tail [4]byte
	binary.BigEndian.PutUint16(tail[:2], q.Qtype)
	binary.BigEndian.PutUint16(tail[2:], q.Qclass)
	buf = append(buf, tail[:]...)
	return string(buf)
}
