package adapter

import (
	"reflect"
	"sync"
	"testing"
	"time"

	C "github.com/metacubex/mihomo/constant"
)

func TestAndroidDelayHistory(t *testing.T) {
	p := NewProxy(nil)
	if p.DelayHistory() == nil || p.DelayHistoryForTestUrl("none") == nil || p.ExtraDelayHistories() == nil || !p.AliveForTestUrl("a") {
		t.Fatal("initial history or alive")
	}
	test := func(url, want string, n int) {
		t.Helper()
		if key, delay := p.SampleDelayForURL(url); key != want || delay != n {
			t.Fatalf("sample %q returned %q %d", url, key, delay)
		}
	}
	test("", C.DefaultTestURL, 0)
	test("a", "a", 0)
	add := func(k string, at int64, delay uint16, alive, ok bool) {
		p.recordDelay(k, C.DelayHistory{Time: time.Unix(at, 0), Delay: delay}, alive, ok)
	}
	add("b", 100, 60, true, true)
	add("a", 100, 45000, true, true)
	add("", 101, 77, true, true)
	test("", "a", 45000)
	test("c", "c", 0)
	test("b", "b", 60)
	add("c", 105, 80, true, false)
	test("", "c", 65535)
	if p.LastDelayForTestUrl("c") != 65535 || p.AliveForTestUrl("c") || !p.AliveForTestUrl("d") {
		t.Fatal("status mismatch changed transport")
	}
	if p.DelayHistory()[3].Delay != 80 || p.DelayHistoryForTestUrl("c")[0].Delay != 0 {
		t.Fatal("scoped history")
	}
	add("c", 106, 0, false, false)
	if p.AliveForTestUrl("d") || !p.AliveForTestUrl("a") {
		t.Fatal("transport failure")
	}
	for i := 1; i <= 21; i++ {
		add("c", int64(i+106), uint16(i), true, true)
	}
	test("", "c", 21)
	test("a", "a", 45000)
	if p.LastDelayForTestUrl("c") != 21 || p.LastDelayForTestUrl("d") != 65535 {
		t.Fatal("last delay")
	}
	a, b, c := p.DelayHistory(), p.DelayHistoryForTestUrl("c"), p.ExtraDelayHistories()["c"].History
	if len(a) != 10 || !reflect.DeepEqual(a, b) || !reflect.DeepEqual(b, c) {
		t.Fatal("window")
	}
	for i := range a {
		if a[i].Delay != uint16(12+i) {
			t.Fatal("order")
		}
	}
	a[0].Delay, b[1].Delay, c[2].Delay = 0, 0, 0
	if p.DelayHistory()[0].Delay != 12 || p.DelayHistoryForTestUrl("c")[1].Delay != 13 || p.ExtraDelayHistories()["c"].History[2].Delay != 14 {
		t.Fatal("snapshot alias")
	}
}

func TestAndroidDelaySentinelsAndIndependentAddresses(t *testing.T) {
	p := NewProxy(nil)
	p.recordDelay("first", C.DelayHistory{Delay: 65535}, true, true)
	if p.LastDelayForTestUrl("first") != 65535 || !p.AliveForTestUrl("first") {
		t.Fatal("a transport success at 65535 must remain alive")
	}
	p.recordDelay("other", C.DelayHistory{Delay: 21}, true, true)
	p.recordDelay("first", C.DelayHistory{}, false, false)
	if p.AliveForTestUrl("first") || p.LastDelayForTestUrl("other") != 21 {
		t.Fatal("failure crossed URL keys")
	}
	p.recordDelay("first", C.DelayHistory{Delay: 129}, true, true)
	if !p.AliveForTestUrl("first") || p.LastDelayForTestUrl("first") != 129 {
		t.Fatal("stale primary entry")
	}
	if _, delay := p.SampleDelayForURL("absent"); delay != 0 {
		t.Fatal("untested URL")
	}
	if _, delay := p.SampleDelayForURL("other"); delay != 21 {
		t.Fatal("wrong address after retry")
	}
	p.recordDelay("first", C.DelayHistory{}, true, true)
	if _, delay := p.SampleDelayForURL("first"); delay != 65535 || !p.AliveForTestUrl("first") {
		t.Fatal("zero sample is not an absent observation")
	}
}

func TestAndroidConcurrentDelay(t *testing.T) {
	p := NewProxy(nil)
	start := make(chan struct{})
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			<-start
			for j := 0; j < 400; j++ {
				if id%2 == 0 {
					p.recordDelay("test", C.DelayHistory{Delay: 42}, true, id%4 == 0)
				} else {
					p.LastDelayForTestUrl("test")
					p.SampleDelayForURL("")
					p.DelayHistory()
					state := p.ExtraDelayHistories()["test"]
					n := len(state.History)
					if n > 10 || (n > 0 && state.Alive != (state.History[n-1].Delay == 42)) {
						t.Error("torn sample")
						return
					}
				}
			}
		}(i)
	}
	close(start)
	wg.Wait()
	if len(p.DelayHistoryForTestUrl("test")) != 10 {
		t.Fatal("lost history")
	}
}
