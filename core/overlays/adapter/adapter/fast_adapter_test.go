package adapter

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/common/atomic"
	"github.com/metacubex/mihomo/common/queue"
	C "github.com/metacubex/mihomo/constant"
)

func putExtraState(p *Proxy, url string, alive bool, h C.DelayHistory) {
	st := &internalProxyState{
		alive:   atomic.NewBool(alive),
		history: queue.New[C.DelayHistory](defaultHistoriesNum),
	}
	st.history.Put(h)
	p.extra.Store(url, st)
}

func TestSampleDelayForURLAndLazyExtra(t *testing.T) {
	p := NewProxy(outbound.NewDirect())
	if got := p.ExtraDelayHistories(); got != nil {
		t.Fatalf("expected nil ExtraDelayHistories on empty proxy, got %#v", got)
	}
	raw, err := p.MarshalJSON()
	if err != nil {
		t.Fatal(err)
	}
	var obj map[string]any
	if err := json.Unmarshal(raw, &obj); err != nil {
		t.Fatal(err)
	}
	extra, ok := obj["extra"].(map[string]any)
	if !ok || len(extra) != 0 {
		t.Fatalf("expected JSON extra={}, got %#v", obj["extra"])
	}

	url, delay := p.SampleDelayForURL("")
	if url != C.DefaultTestURL || delay != 0 {
		t.Fatalf("empty sample = (%q, %d), want (%q, 0)", url, delay, C.DefaultTestURL)
	}

	if allocs := testing.AllocsPerRun(100, func() {
		_, _ = p.SampleDelayForURL("")
		_, _ = p.SampleDelayForURL(C.DefaultTestURL)
	}); allocs != 0 {
		t.Fatalf("expected 0 allocs on SampleDelayForURL, got %v", allocs)
	}

	t0 := time.Unix(100, 0)
	putExtraState(p, "https://b.example/204", true, C.DelayHistory{Time: t0, Delay: 120})
	putExtraState(p, "https://a.example/204", true, C.DelayHistory{Time: t0, Delay: 85})
	putExtraState(p, "https://c.example/204", false, C.DelayHistory{Time: t0.Add(time.Second), Delay: 0})

	// Newest timestamp wins (c.example failed -> 65535).
	if gotURL, gotDelay := p.SampleDelayForURL(""); gotURL != "https://c.example/204" || gotDelay != 65535 {
		t.Fatalf("newest failed sample = (%q, %d)", gotURL, gotDelay)
	}
	if gotURL, gotDelay := p.SampleDelayForURL("https://a.example/204"); gotURL != "https://a.example/204" || gotDelay != 85 {
		t.Fatalf("explicit sample = (%q, %d)", gotURL, gotDelay)
	}
	if got := p.ExtraDelayHistories(); len(got) != 3 {
		t.Fatalf("expected 3 extra histories, got %d", len(got))
	}
}
