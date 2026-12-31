package dns

import D "github.com/miekg/dns"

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
