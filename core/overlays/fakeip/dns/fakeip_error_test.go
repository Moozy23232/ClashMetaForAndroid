package dns

import (
	"context"
	"net/netip"
	"os"
	"os/exec"
	"testing"

	"github.com/metacubex/mihomo/component/fakeip"
	"github.com/metacubex/mihomo/component/profile/cachefile"
	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
	D "github.com/miekg/dns"
)

// Keep the singleton cache isolated from other tests by using a subprocess.
func TestFakeIPWriteFailure(t *testing.T) {
	if os.Getenv("CMFA_DNS_CHILD") != "failed-database" {
		cmd := exec.Command(os.Args[0], "-test.run=^TestFakeIPWriteFailure$")
		cmd.Env = append(os.Environ(), "CMFA_DNS_CHILD=failed-database")
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("dns child %v %s", err, out)
		}
		return
	}
	C.SetHomeDir(t.TempDir())
	pool := func(subnet string) *fakeip.Pool {
		p, err := fakeip.New(fakeip.Options{IPNet: netip.MustParsePrefix(subnet), Persistence: true})
		if err != nil {
			t.Fatal(err)
		}
		return p
	}
	v4, v6 := pool("198.18.0.0/29"), pool("fd00::/125")
	// Exercise the DNS relay used by the TUN hijack. A nil next handler
	// would panic if a failed commit fell through to an upstream query.
	resolver.DefaultService = &Service{handler: withFakeIP(&fakeip.Skipper{}, v4, v6, 1)(nil)}
	exchange := func(host string, typ uint16, want int) {
		t.Helper()
		request := new(D.Msg).SetQuestion(host, typ).SetEdns0(1232, false)
		raw, err := request.Pack()
		if err != nil {
			t.Fatal(err)
		}
		wire, err := resolver.RelayDnsPacket(context.Background(), raw, make([]byte, resolver.SafeDnsPacketSize))
		if err != nil {
			t.Fatal(err)
		}
		reply := new(D.Msg)
		if err := reply.Unpack(wire); err != nil {
			t.Fatal(err)
		}
		if !reply.Response || reply.Id != request.Id || reply.Rcode != want {
			t.Fatalf("unexpected reply for type %d, rcode=%d", typ, reply.Rcode)
		}
		if want == D.RcodeSuccess {
			if len(reply.Answer) != 1 || reply.Answer[0].Header().Rrtype != typ || reply.Answer[0].Header().Ttl != 1 {
				t.Fatal("wrong FakeIP answer")
			}
		} else if len(reply.Answer) != 0 {
			t.Fatal("returned an uncommitted mapping")
		}
	}
	for _, typ := range []uint16{D.TypeA, D.TypeAAAA} {
		exchange("ok.fixture.invalid.", typ, D.RcodeSuccess)
	}
	if err := cachefile.Cache().Close(); err != nil {
		t.Fatal(err)
	}
	for _, typ := range []uint16{D.TypeA, D.TypeAAAA} {
		exchange("fresh.fixture.invalid.", typ, D.RcodeServerFailure)
	}
}
