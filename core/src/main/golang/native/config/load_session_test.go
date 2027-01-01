package config

import (
	"cfa/native/tunnel"
	"context"
	"errors"
	"path/filepath"
	"testing"
)

func TestLoadPreparedBeforeReset(t *testing.T) {
	missing := filepath.Join(t.TempDir(), "missing")
	prior := tunnel.CurrentConfigSession()
	run := PrepareLoad(missing)
	var during func() error
	tunnel.ResetConfigSession(func() { during = PrepareLoad(missing) })
	for _, task := range []func() error{run, during} {
		if err := task(); !errors.Is(err, context.Canceled) {
			t.Fatalf("read a file from a retired session: %v", err)
		}
	}
	if err := Load(missing); err == nil || errors.Is(err, context.Canceled) {
		t.Fatal("new load did not propagate its actual file error")
	}
	if err := publish(prior, nil, ""); !errors.Is(err, context.Canceled) {
		t.Fatal("a retired parse reached publication")
	}
}
