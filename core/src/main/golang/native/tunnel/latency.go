package tunnel

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"net"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/common/utils"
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

// Mihomo registers a group's explicit URL as an extra check on providers
// referenced via "use". Reading only their primary URL would hide that result.
// The pinned ProxyGroup exposes testUrl/expectedStatus through MarshalJSON.
// Skip that allocation for ordinary inline groups on the frequent list path.
func groupChecks(group outboundgroup.ProxyGroup, manual bool) (checkTargets, utils.IntRanges[uint16]) {
	providers := group.Providers()
	urls := targetsFor(providers)
	if !manual && len(providers) == 1 && providers[0].VehicleType() == provider.Compatible {
		return urls, nil
	}
	var settings struct {
		URL    string `json:"testUrl"`
		Status string `json:"expectedStatus"`
	}
	data, err := group.MarshalJSON()
	if err != nil || json.Unmarshal(data, &settings) != nil {
		return urls, nil
	}
	url := strings.TrimSpace(settings.URL)
	if url == "" {
		return urls, nil
	}
	// Without an explicit setting the parser inherits the first provider's URL.
	// Other providers then continue to probe their own respective URLs.
	var inherited string
	for _, pd := range providers {
		if pd.VehicleType() != provider.Compatible && pd.HealthCheckURL() != "" {
			inherited = strings.TrimSpace(pd.HealthCheckURL())
			break
		}
	}
	if url != inherited {
		for _, pd := range providers {
			for _, p := range pd.Proxies() {
				urls[p] = url
			}
		}
	}
	expected, _ := utils.NewUnsignedRanges[uint16](settings.Status)
	return urls, expected
}

// With no primary URL (e.g. a provider with only registered extra checks),
// use the most recent real sample. Give timestamp ties a stable ordering.
func (urls checkTargets) sample(p C.Proxy) (string, int) {
	target := urls[p]
	// Limit the projection to Mihomo's own proxy. Wrappers can provide their
	// own history. Unmodified Go builds continue to use the public interface.
	if proxy, ok := p.(*adapter.Proxy); ok {
		if sample, ok := any(proxy).(interface{ SampleDelayForURL(string) (string, int) }); ok {
			return sample.SampleDelayForURL(target)
		}
	}
	history := p.ExtraDelayHistories()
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

func testMember(proxies []C.Proxy, urls checkTargets, name string, expected utils.IntRanges[uint16]) error {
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
	_, err := member.URLTest(ctx, url, expected)
	if err == nil && !member.AliveForTestUrl(url) {
		return errors.New("PROBE_FAILED")
	}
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
