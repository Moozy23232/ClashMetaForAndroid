package cachefile

import (
	"errors"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/metacubex/bbolt"
)

func pairFile(t *testing.T, path string) *FakeIpStore {
	t.Helper()
	db, err := bbolt.Open(path, 0600, &bbolt.Options{Timeout: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	db.MaxBatchDelay = 0
	t.Cleanup(func() { _ = db.Close() })
	return (&CacheFile{DB: db}).FakeIpStore()
}

func checkPair(t *testing.T, s *FakeIpStore, addr netip.Addr, host string) {
	t.Helper()
	if got, ok := s.GetByHost(host); !ok || got != addr {
		t.Fatalf("forward = %v, %v", got, ok)
	}
	if got, ok := s.GetByIP(addr); !ok || got != host {
		t.Fatalf("reverse = %q, %v", got, ok)
	}
}

func TestPairRollback(t *testing.T) {
	s := pairFile(t, filepath.Join(t.TempDir(), "test.db"))
	ip := netip.MustParseAddr("198.18.0.4")
	s.PutByHost("old.invalid", ip)
	s.PutByIP(ip, "old.invalid")
	// A rejected forward key must roll back the removal and reverse update too.
	if err := s.PutPair(ip, ""); !errors.Is(err, bbolt.ErrKeyRequired) {
		t.Fatal(err)
	}
	checkPair(t, s, ip, "old.invalid")
	abort := errors.New("abort")
	if err := s.DB.Update(func(tx *bbolt.Tx) error {
		if err := s.replacePair(tx, ip, "other.invalid"); err != nil {
			return err
		}
		return abort
	}); !errors.Is(err, abort) {
		t.Fatal(err)
	}
	checkPair(t, s, ip, "old.invalid")
	if _, ok := s.GetByHost("other.invalid"); ok {
		t.Fatal("uncommitted record survived")
	}
	if err := s.PutPair(ip, "new.invalid"); err != nil {
		t.Fatal(err)
	}
	checkPair(t, s, ip, "new.invalid")
	if _, ok := s.GetByHost("old.invalid"); ok {
		t.Fatal("stale host")
	}
}

func TestPairLegacyOverlap(t *testing.T) {
	s := pairFile(t, filepath.Join(t.TempDir(), "test.db"))
	a, b := netip.MustParseAddr("198.18.0.4"), netip.MustParseAddr("198.18.0.5")
	s.PutByIP(a, "same.invalid")
	if err := s.PutPair(b, "same.invalid"); err != nil {
		t.Fatal(err)
	}
	if err := s.PutPair(a, "other.invalid"); err != nil {
		t.Fatal(err)
	}
	checkPair(t, s, a, "other.invalid")
	checkPair(t, s, b, "same.invalid")
}

// Stop the process without defers on either side of Commit. The parent opens
// the file again and checks both indexes, including the evicted name.
func TestPairProcessExit(t *testing.T) {
	ip := netip.MustParseAddr("198.18.0.4")
	if file := os.Getenv("CMFA_PAIR_CHILD_DB"); file != "" {
		s := pairFile(t, file)
		if err := s.PutPair(ip, "old.invalid"); err != nil {
			t.Fatal(err)
		}
		if os.Getenv("CMFA_EXIT_PHASE") == "before" {
			tx, err := s.DB.Begin(true)
			if err != nil {
				t.Fatal(err)
			}
			if err = s.replacePair(tx, ip, "new.invalid"); err != nil {
				t.Fatal(err)
			}
			os.Exit(0)
		}
		if err := s.PutPair(ip, "new.invalid"); err != nil {
			t.Fatal(err)
		}
		os.Exit(0)
	}
	for _, phase := range []string{"before", "after"} {
		file := filepath.Join(t.TempDir(), "test.db")
		cmd := exec.Command(os.Args[0], "-test.run=^TestPairProcessExit$")
		cmd.Env = append(os.Environ(), "CMFA_PAIR_CHILD_DB="+file, "CMFA_EXIT_PHASE="+phase)
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("child: %v %s", err, out)
		}
		s := pairFile(t, file)
		keep, lose := "old.invalid", "new.invalid"
		if phase == "after" {
			keep, lose = lose, keep
		}
		checkPair(t, s, ip, keep)
		if _, ok := s.GetByHost(lose); ok {
			t.Fatal("unexpected other forward record")
		}
	}
}
