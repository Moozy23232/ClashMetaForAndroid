package common

import (
	"net/netip"
	"strings"
	"unicode/utf8"

	"github.com/metacubex/mihomo/component/mmdb"
)

func asciiLowerByte(b byte) byte {
	if b >= 'A' && b <= 'Z' {
		return b + ('a' - 'A')
	}
	return b
}

func isASCII(s string) bool {
	for i := 0; i < len(s); i++ {
		if s[i] >= utf8.RuneSelf {
			return false
		}
	}
	return true
}

func lowerASCIIOrUnicode(s string) string {
	for i := 0; i < len(s); i++ {
		c := s[i]
		if c >= 'A' && c <= 'Z' || c >= utf8.RuneSelf {
			return strings.ToLower(s)
		}
	}
	return s
}

func matchDomainExact(host, lowerDomain string) bool {
	if len(host) == len(lowerDomain) {
		for i := 0; i < len(host); i++ {
			hb, db := host[i], lowerDomain[i]
			if hb >= utf8.RuneSelf || db >= utf8.RuneSelf {
				return strings.ToLower(host) == lowerDomain
			}
			if asciiLowerByte(hb) != db {
				return false
			}
		}
		return true
	}
	if isASCII(host) && isASCII(lowerDomain) {
		return false
	}
	return strings.ToLower(host) == lowerDomain
}

func matchDomainSuffix(host, lowerSuffix, dotSuffix string) bool {
	hl := len(host)
	sl := len(lowerSuffix)
	if hl < sl {
		if isASCII(host) && isASCII(lowerSuffix) {
			return false
		}
		domain := strings.ToLower(host)
		return strings.HasSuffix(domain, dotSuffix) || domain == lowerSuffix
	}
	if hl == sl {
		return matchDomainExact(host, lowerSuffix)
	}
	// Check right-to-left for dot + suffix without allocating "."+suffix or lowercasing.
	offset := hl - sl
	if host[offset-1] != '.' {
		if isASCII(host) && isASCII(lowerSuffix) {
			return false
		}
		domain := strings.ToLower(host)
		return strings.HasSuffix(domain, dotSuffix) || domain == lowerSuffix
	}
	for i := sl - 1; i >= 0; i-- {
		hb, sb := host[offset+i], lowerSuffix[i]
		if hb >= utf8.RuneSelf || sb >= utf8.RuneSelf {
			domain := strings.ToLower(host)
			return strings.HasSuffix(domain, dotSuffix) || domain == lowerSuffix
		}
		if asciiLowerByte(hb) != sb {
			return false
		}
	}
	return true
}

func matchDomainKeyword(host, lowerKeyword string) bool {
	if len(host) < len(lowerKeyword) && isASCII(host) && isASCII(lowerKeyword) {
		return false
	}
	return strings.Contains(lowerASCIIOrUnicode(host), lowerKeyword)
}

func lookupGeoIPCodes(ip netip.Addr) []string {
	if ip.Is4() {
		a4 := ip.As4()
		return mmdb.IPInstance().LookupCode(a4[:])
	}
	if ip.Is6() {
		a16 := ip.As16()
		return mmdb.IPInstance().LookupCode(a16[:])
	}
	return mmdb.IPInstance().LookupCode(nil)
}

func lookupASN(ip netip.Addr) (string, string) {
	if ip.Is4() {
		a4 := ip.As4()
		return mmdb.ASNInstance().LookupASN(a4[:])
	}
	if ip.Is6() {
		a16 := ip.As16()
		return mmdb.ASNInstance().LookupASN(a16[:])
	}
	return mmdb.ASNInstance().LookupASN(nil)
}
