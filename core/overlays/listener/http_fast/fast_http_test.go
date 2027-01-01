package http

import (
	"bytes"
	"testing"

	"github.com/metacubex/http"
)

func TestWriteConnectOKAndAuthenticate(t *testing.T) {
	var buf bytes.Buffer
	for _, tc := range []struct {
		major, minor int
		want         string
	}{
		{1, 1, "HTTP/1.1 200 Connection established\r\n\r\n"},
		{1, 0, "HTTP/1.0 200 Connection established\r\n\r\n"},
		{2, 0, "HTTP/2.0 200 Connection established\r\n\r\n"},
	} {
		buf.Reset()
		if err := writeConnectOK(&buf, tc.major, tc.minor); err != nil {
			t.Fatalf("writeConnectOK(%d,%d): %v", tc.major, tc.minor, err)
		}
		if got := buf.String(); got != tc.want {
			t.Fatalf("writeConnectOK(%d,%d) = %q, want %q", tc.major, tc.minor, got, tc.want)
		}
	}

	req := &http.Request{
		Proto:      "HTTP/1.1",
		ProtoMajor: 1,
		ProtoMinor: 1,
		RemoteAddr: "127.0.0.1:12345",
		Header:     http.Header{},
	}
	resp, user := authenticate(req, nil)
	if resp != nil || user != "" {
		t.Fatalf("authenticate(empty, nil) = (%v, %q), want (nil, \"\")", resp, user)
	}

	req.Header.Set("Proxy-Authorization", "Basic dXNlcjpwYXNz")
	resp, user = authenticate(req, nil)
	if resp != nil || user != "user" {
		t.Fatalf("authenticate(basic, nil) = (%v, %q), want (nil, \"user\")", resp, user)
	}
}

func BenchmarkWriteConnectOK(b *testing.B) {
	var buf bytes.Buffer
	buf.Grow(64)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		buf.Reset()
		if err := writeConnectOK(&buf, 1, 1); err != nil {
			b.Fatal(err)
		}
	}
}

func BenchmarkAuthenticateNoAuth(b *testing.B) {
	req := &http.Request{
		Proto:      "HTTP/1.1",
		ProtoMajor: 1,
		ProtoMinor: 1,
		RemoteAddr: "127.0.0.1:12345",
		Header:     http.Header{},
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		resp, user := authenticate(req, nil)
		if resp != nil || user != "" {
			b.Fatal("unexpected auth result")
		}
	}
}
