package executor

import (
	"sync"
	"testing"

	"github.com/metacubex/mihomo/component/process"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/tunnel"
)

func fixtureGeneral(t *testing.T) (base, first, next *config.General) {
	t.Helper()
	saved := GetGeneral()
	t.Cleanup(func() { commitGeneral(saved) })
	base, first, next = GetGeneral(), GetGeneral(), GetGeneral()
	base.Mode, base.FindProcessMode, base.UnifiedDelay = tunnel.Rule, process.FindProcessStrict, false
	first.Mode, first.FindProcessMode, first.UnifiedDelay = tunnel.Direct, process.FindProcessOff, false
	next.Mode, next.FindProcessMode, next.UnifiedDelay = tunnel.Global, process.FindProcessAlways, true
	commitGeneral(base)
	return
}

func checkGeneral(t *testing.T, want *config.General) {
	t.Helper()
	got := GetGeneral()
	if got.Mode != want.Mode || got.FindProcessMode != want.FindProcessMode || got.UnifiedDelay != want.UnifiedDelay {
		t.Fatalf("got %v/%v/%t, want %v/%v/%t", got.Mode, got.FindProcessMode, got.UnifiedDelay, want.Mode, want.FindProcessMode, want.UnifiedDelay)
	}
}

func TestAndroidGeneralBorrowOrder(t *testing.T) {
	base, a, b := fixtureGeneral(t)
	restoreA := temporaryUpdateGeneral(a)
	checkGeneral(t, a)
	restoreB := temporaryUpdateGeneral(b)
	checkGeneral(t, b)
	restoreB()
	checkGeneral(t, a)
	restoreA()
	checkGeneral(t, base)

	restoreA = temporaryUpdateGeneral(a)
	restoreB = temporaryUpdateGeneral(b)
	restoreA()
	checkGeneral(t, b)
	restoreB()
	checkGeneral(t, base)
}

func TestAndroidGeneralCommitRetiresEarlierParses(t *testing.T) {
	base, a, b := fixtureGeneral(t)
	restoreA := temporaryUpdateGeneral(a)
	restoreB := temporaryUpdateGeneral(base)
	commitGeneral(b)
	current := temporaryUpdateGeneral(a)
	restoreB()
	restoreA()
	checkGeneral(t, a)
	current()
	checkGeneral(t, b)
}

func TestAndroidGeneralParserError(t *testing.T) {
	base, _, b := fixtureGeneral(t)
	finish := temporaryUpdateGeneral(b)
	if _, err := ParseWithBytes([]byte("mode: direct\nrules:\n  - NO_SUCH_RULE,test,DIRECT\n")); err == nil {
		t.Fatal("expected invalid rule")
	}
	checkGeneral(t, b)
	finish()
	checkGeneral(t, base)
}

func TestAndroidGeneralConcurrentCleanup(t *testing.T) {
	_, a, b := fixtureGeneral(t)
	const count = 16
	var ready, done sync.WaitGroup
	ready.Add(count)
	done.Add(count)
	release := make(chan struct{})
	for i := 0; i < count; i++ {
		go func() {
			defer done.Done()
			rollback := temporaryUpdateGeneral(a)
			ready.Done()
			<-release
			rollback()
		}()
	}
	ready.Wait()
	close(release)
	commitGeneral(b)
	done.Wait()
	checkGeneral(t, b)
	if n := len(pendingGeneral.active); n != 0 {
		t.Fatalf("%d outstanding snapshots", n)
	}
}
