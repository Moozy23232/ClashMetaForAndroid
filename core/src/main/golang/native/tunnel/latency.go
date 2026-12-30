package tunnel

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"net"
	"strings"
	"time"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
)

// Provider health checks are keyed by URL. The same proxy object can belong to
// unrelated groups, or be supplied by a provider and absent from tunnel.Proxies.
type checkTargets map[C.Proxy]string

func targetsFor(providers []provider.ProxyProvider) checkTargets {
	urls := make(checkTargets)
	for _, pd := range providers {
		url := strings.TrimSpace(pd.HealthCheckURL())
		if url == "" {
			continue
		}
		for _, p := range pd.Proxies() {
			if _, exists := urls[p]; !exists {
				urls[p] = url
			}
		}
	}
	return urls
}

// With no primary URL (e.g. a provider with only registered extra checks),
// use the most recent real sample. Give timestamp ties a stable ordering.
func (urls checkTargets) sample(p C.Proxy) (string, int) {
	history := p.ExtraDelayHistories()
	target := urls[p]
	if target == "" {
		var newest time.Time
		for key, entry := range history {
			if key == "" || len(entry.History) == 0 {
				continue
			}
			at := entry.History[len(entry.History)-1].Time
			if target == "" || at.After(newest) || (at.Equal(newest) && key < target) {
				newest, target = at, key
			}
		}
		if target == "" {
			target = C.DefaultTestURL
		}
	}
	state := history[target]
	// LastDelayForTestUrl alone returns 65535 both without a sample and
	// after a failure. A completed failed/status-mismatched probe writes 0.
	if len(state.History) == 0 {
		return target, 0
	}
	last := state.History[len(state.History)-1]
	if !state.Alive || last.Delay == 0 {
		return target, 65535
	}
	return target, int(last.Delay)
}

var missingTarget = errors.New("NOT_FOUND")

func testMember(proxies []C.Proxy, urls checkTargets, name string) error {
	var member C.Proxy
	for _, p := range proxies {
		if p.Name() == name {
			if member != nil && member != p {
				return missingTarget
			}
			member = p
		}
	}
	if member == nil {
		return missingTarget
	}
	url, _ := urls.sample(member)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_, err := member.URLTest(ctx, url, nil)
	return checkError(err)
}

// Never send raw dial errors, host names, request URLs or node names across JNI.
func checkError(err error) error {
	if err == nil {
		return nil
	}
	var dns *net.DNSError
	var timeout net.Error
	var op *net.OpError
	var cert *tls.CertificateVerificationError
	var name x509.HostnameError
	var invalid x509.CertificateInvalidError
	var untrusted x509.UnknownAuthorityError
	var tlsRecord tls.RecordHeaderError
	switch {
	case errors.Is(err, context.Canceled):
		return errors.New("CANCELLED")
	case errors.Is(err, context.DeadlineExceeded), errors.As(err, &timeout) && timeout.Timeout():
		return errors.New("TIMEOUT")
	case errors.As(err, &dns):
		return errors.New("DNS")
	case errors.As(err, &cert), errors.As(err, &name), errors.As(err, &invalid),
		errors.As(err, &untrusted), errors.As(err, &tlsRecord):
		return errors.New("TLS")
	case errors.As(err, &op):
		return errors.New("CONNECT")
	default:
		return errors.New("PROBE_FAILED")
	}
}
