package app

import (
	"fmt"
	"strings"
	"sync"
	"testing"
)

func TestUIDSnapshotReplacesPreviousList(t *testing.T) {
	t.Cleanup(func() { NotifyInstallAppsChanged("") })
	NotifyInstallAppsChanged("10001:first,10002:other")
	if got := QueryAppByUid(10002); got != "other" {
		t.Fatalf("got %q", got)
	}
	NotifyInstallAppsChanged("bad:entry,10001:one,,10001:last,10003:a:b,10004,10005:,0:root,-1:legacy,10007:com.example.shared")
	for id, want := range map[int]string{0: "root", -1: "legacy", 10001: "last", 10002: "", 10003: "", 10004: "", 10005: "", 10007: "com.example.shared"} {
		if got := QueryAppByUid(id); got != want {
			t.Fatalf("%d: got %q, want %q", id, got, want)
		}
	}
	NotifyInstallAppsChanged("")
	if QueryAppByUid(10007) != "" {
		t.Fatal("retained entry from previous snapshot")
	}
}

// The service receives package updates independently of the process lookups
// performed by the tunnel. A reader may see either complete snapshot.
func TestUIDSnapshotConcurrent(t *testing.T) {
	const a = "10001:a,10002:stable"
	const b = "10001:b,10002:stable"
	NotifyInstallAppsChanged(a)
	t.Cleanup(func() { NotifyInstallAppsChanged("") })
	var group sync.WaitGroup
	start := make(chan struct{})
	for i := 0; i < 4; i++ {
		group.Add(1)
		go func() {
			defer group.Done()
			<-start
			for j := 0; j < 1000; j++ {
				if name := QueryAppByUid(10001); name != "a" && name != "b" {
					t.Errorf("incomplete name %q", name)
					return
				}
				if QueryAppByUid(10002) != "stable" {
					t.Error("missing stable mapping")
					return
				}
			}
		}()
	}
	close(start)
	for i := 0; i < 200; i++ {
		NotifyInstallAppsChanged(b)
		NotifyInstallAppsChanged(a)
	}
	group.Wait()
}

func BenchmarkInstallAppsChanged(b *testing.B) {
	var fixture strings.Builder
	for i := 0; i < 500; i++ {
		if i > 0 {
			fixture.WriteByte(',')
		}
		fmt.Fprintf(&fixture, "%d:com.example.case%d", i+10000, i)
	}
	names := fixture.String()
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		NotifyInstallAppsChanged(names)
	}
}

func BenchmarkQueryAppByUID(b *testing.B) {
	NotifyInstallAppsChanged("10001:a,10002:b,10003:c")
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if QueryAppByUid(10001+i%3) == "" {
			b.Fatal("lost mapping")
		}
	}
}
