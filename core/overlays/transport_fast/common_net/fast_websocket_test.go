package net

import "testing"

func TestGetWebSocketSecAccept(t *testing.T) {
	// RFC 6455 Section 4.2.2 test vector.
	got := GetWebSocketSecAccept("dGhlIHNhbXBsZSBub25jZQ==")
	const want = "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="
	if got != want {
		t.Fatalf("GetWebSocketSecAccept = %q, want %q", got, want)
	}
}

func BenchmarkGetWebSocketSecAccept(b *testing.B) {
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_ = GetWebSocketSecAccept("dGhlIHNhbXBsZSBub25jZQ==")
	}
}
