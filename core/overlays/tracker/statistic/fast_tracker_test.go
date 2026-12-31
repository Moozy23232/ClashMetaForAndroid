package statistic

import (
	"io"
	"net"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/buf"
	C "github.com/metacubex/mihomo/constant"
)

type zeroReadConn struct{}

func (zeroReadConn) Read([]byte) (int, error)          { return 0, io.EOF }
func (zeroReadConn) Write(b []byte) (int, error)       { return 0, nil }
func (zeroReadConn) Close() error                      { return nil }
func (zeroReadConn) LocalAddr() net.Addr               { return nil }
func (zeroReadConn) RemoteAddr() net.Addr              { return nil }
func (zeroReadConn) SetDeadline(time.Time) error       { return nil }
func (zeroReadConn) SetReadDeadline(time.Time) error   { return nil }
func (zeroReadConn) SetWriteDeadline(time.Time) error  { return nil }
func (zeroReadConn) Chains() C.Chain                   { return nil }
func (zeroReadConn) ProviderChains() C.Chain           { return nil }
func (zeroReadConn) AppendToChains(C.ProxyAdapter)     {}
func (zeroReadConn) RemoteDestination() string         { return "" }
func (zeroReadConn) ReadBuffer(*buf.Buffer) error      { return io.EOF }
func (zeroReadConn) WriteBuffer(*buf.Buffer) error     { return nil }

func TestTrackerCachedIDAndZeroReadSkip(t *testing.T) {
	m := &Manager{}
	tr := NewTCPTracker(zeroReadConn{}, m, &C.Metadata{}, nil, 0, 0, true)
	id1 := tr.ID()
	id2 := tr.ID()
	if id1 == "" || id1 != id2 || id1 != tr.UUID.String() {
		t.Fatalf("unexpected cached tracker IDs: %q vs %q vs %q", id1, id2, tr.UUID.String())
	}
	if _, err := tr.Read(make([]byte, 8)); err != io.EOF {
		t.Fatalf("unexpected err: %v", err)
	}
	if tr.DownloadTotal.Load() != 0 {
		t.Fatalf("DownloadTotal = %d, want 0", tr.DownloadTotal.Load())
	}
	if err := tr.Close(); err != nil {
		t.Fatalf("Close err: %v", err)
	}
	if m.Get(id1) != nil {
		t.Fatal("tracker remained in manager after Close")
	}
}

func BenchmarkTrackerIDAndZeroRead(b *testing.B) {
	m := &Manager{}
	tr := NewTCPTracker(zeroReadConn{}, m, &C.Metadata{}, nil, 0, 0, true)
	defer tr.Close()
	buf := make([]byte, 8)

	b.Run("cached-ID", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if tr.ID() == "" {
				b.Fatal("empty")
			}
		}
	})
	b.Run("uuid-String-baseline", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if tr.UUID.String() == "" {
				b.Fatal("empty")
			}
		}
	})
	b.Run("zero-byte-read", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			_, _ = tr.Read(buf)
		}
	})
}
