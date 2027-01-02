package dns

import (
	"context"
	"errors"
	"sync/atomic"
	"testing"
	"testing/synctest"

	D "github.com/miekg/dns"
)

// Do not inspect the query in this control. The race under test is whether
// any work was started at all, independently of the answer's ownership.
type batchPeer struct {
	calls atomic.Int32
	fail  bool
}

func (p *batchPeer) Address() string  { return "peer.test" }
func (p *batchPeer) ResetConnection() {}
func (p *batchPeer) ExchangeContext(_ context.Context, _ *D.Msg) (*D.Msg, error) {
	p.calls.Add(1)
	if p.fail {
		return nil, errors.New("unexpected upstream")
	}
	return new(D.Msg).SetReply(new(D.Msg).SetQuestion("fixed.test.", D.TypeA)), nil
}

func TestAndroidDNSBatchFirstPlainRCode(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		peer := &batchPeer{fail: true}
		for code, name := range []string{"success", "format_error", "server_failure", "name_error", "not_implemented", "refused"} {
			for pos := 0; pos <= 3; pos++ {
				list := []dnsClient{peer, peer, peer, peer, newRCodeClient("refused")}
				list[pos] = newRCodeClient(name)
				m := new(D.Msg).SetQuestion("fixed.test.", D.TypeTXT)
				m.SetEdns0(1232, true)
				id, q := m.Id, m.Question[0]
				msg, cache, err := batchExchange(context.Background(), list, m)
				if err != nil || cache || msg == nil || !msg.Response || msg.Rcode != code || msg.Id != id || len(msg.Question) != 1 || msg.Question[0] != q || msg.IsEdns0() == nil || !msg.IsEdns0().Do() {
					t.Fatalf("%s at %d: %v cache=%t error=%v", name, pos, msg, cache, err)
				}
			}
		}
		synctest.Wait()
		if got := peer.calls.Load(); got != 0 {
			t.Fatalf("started %d peers despite a fixed response", got)
		}
	})
}

func TestAndroidDNSBatchOrdinaryCompetition(t *testing.T) {
	// A transport wrapper must not be unwrapped into a priority override.
	raw := newRCodeClient("refused")
	filtered := rewrapClient(raw, map[string]string{"disable-ipv4": "true"})
	subnet := rewrapClient(raw, map[string]string{"ecs": "192.0.2.0/24"})
	peer := &batchPeer{}
	query := func(clients ...dnsClient) *D.Msg {
		t.Helper()
		q := new(D.Msg).SetQuestion("fixed.test.", D.TypeA)
		reply, cache, err := batchExchange(context.Background(), clients, q)
		if err != nil || reply == nil || !reply.Response || reply.Rcode != D.RcodeSuccess || !cache {
			t.Fatalf("reply=%v cache=%t error=%v", reply, cache, err)
		}
		return reply
	}
	if reply := query(filtered); len(reply.Answer) != 0 || !reply.Authoritative {
		t.Fatal(reply)
	}
	query(subnet, peer)
	query(peer, peer)
	if n := peer.calls.Load(); n != 3 {
		t.Fatalf("peer attempts=%d, want 3", n)
	}
	msg, cache, err := batchExchange(context.Background(), nil, new(D.Msg).SetQuestion("fixed.test.", D.TypeA))
	if err == nil || msg != nil || !cache {
		t.Fatal(msg, cache, err)
	}
}
