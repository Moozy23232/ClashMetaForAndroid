package dns

import (
	"context"
	"errors"
	"io"
	"net"
	"sync/atomic"
	"testing"
	"time"

	D "github.com/miekg/dns"
)

// Use the real UDP and TCP client entry point. Once the TCP server sees a
// question, it withholds the reply and waits for the peer to close.
func TestAndroidTruncatedDNSCancel(t *testing.T) {
	tcp, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer tcp.Close()
	addr := tcp.Addr().String()
	udp, err := net.ListenPacket("udp4", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer udp.Close()
	read, done := make(chan struct{}), make(chan error, 1)
	go func() {
		buf := make([]byte, 1024)
		n, peer, err := udp.ReadFrom(buf)
		if err != nil {
			done <- err
			return
		}
		q := new(D.Msg)
		if err := q.Unpack(buf[:n]); err != nil {
			done <- err
			return
		}
		reply := new(D.Msg).SetReply(q)
		reply.Truncated = true
		packet, err := reply.Pack()
		if err != nil {
			done <- err
			return
		}
		if _, err = udp.WriteTo(packet, peer); err != nil {
			done <- err
			return
		}
		c, err := tcp.Accept()
		if err != nil {
			done <- err
			return
		}
		defer c.Close()
		_ = c.SetDeadline(time.Now().Add(6 * time.Second))
		retry, err := (&D.Conn{Conn: c}).ReadMsg()
		if err != nil {
			done <- err
			return
		}
		if retry.Id != q.Id || len(retry.Question) != 1 || retry.Question[0] != q.Question[0] {
			done <- errors.New("TCP question changed")
			return
		}
		close(read)
		_, err = c.Read(buf[:1])
		done <- err
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	result := make(chan error, 1)
	go func() {
		client := newClient(addr, nil, "udp", nil, nil, "")
		_, err := client.ExchangeContext(ctx, new(D.Msg).SetQuestion("cancel.invalid.", D.TypeA))
		result <- err
	}()
	select {
	case <-read:
	case e := <-done:
		t.Fatalf("setup failed: %v", e)
	case <-ctx.Done():
		t.Fatal("TCP retry never arrived")
	}
	cancel()
	if err = <-result; !errors.Is(err, context.Canceled) {
		t.Fatal("caller", err)
	}
	select {
	case err = <-done:
		if !errors.Is(err, io.EOF) {
			t.Fatalf("want peer EOF, got %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("retry still blocked on the five-second DNS timeout")
	}
}

type countedFallback struct {
	net.Conn
	closes, writes     atomic.Int32
	closed, firstWrite chan struct{}
	delayClose         <-chan struct{}
}

func (c *countedFallback) Close() error {
	if c.closes.Add(1) == 1 {
		close(c.closed)
	}
	if c.delayClose != nil {
		<-c.delayClose
	}
	return c.Conn.Close()
}
func (c *countedFallback) Write(p []byte) (int, error) {
	if c.writes.Add(1) == 1 {
		close(c.firstWrite)
	}
	return c.Conn.Write(p)
}

func TestAndroidTruncatedDNSOwnership(t *testing.T) {
	for _, mode := range []string{"ok", "read", "write", "late", "failure"} {
		t.Run(mode, func(t *testing.T) {
			local, peer := net.Pipe()
			defer local.Close()
			defer peer.Close()
			c := &countedFallback{Conn: local, closed: make(chan struct{}), firstWrite: make(chan struct{})}
			gate := make(chan struct{})
			if mode == "ok" {
				c.delayClose = gate
				defer close(gate)
			}
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			q := new(D.Msg).SetQuestion("owner.invalid.", D.TypeAAAA)
			if mode == "late" {
				cancel()
			}
			result := make(chan error, 1)
			go func() {
				exchangeTruncatedTCP(ctx, &D.Client{Timeout: 4 * time.Second}, q, &D.Conn{Conn: c}, func(m *D.Msg, e error) {
					if e == nil && (m == nil || m.Id != q.Id || !m.Response || len(m.Question) != 1 || m.Question[0] != q.Question[0]) {
						e = errors.New("wrong reply")
					}
					result <- e
				})
			}()
			switch mode {
			case "ok", "read", "failure":
				_ = peer.SetDeadline(time.Now().Add(3 * time.Second))
				stream := &D.Conn{Conn: peer}
				got, err := stream.ReadMsg()
				if err != nil {
					t.Fatal(err)
				}
				switch mode {
				case "ok":
					if err := stream.WriteMsg(new(D.Msg).SetReply(got)); err != nil {
						t.Fatal(err)
					}
				case "failure":
					peer.Close()
				default:
					cancel()
				}
			case "write":
				select {
				case <-c.firstWrite:
				case <-time.After(2 * time.Second):
					t.Fatal("no write started")
				}
				cancel()
			}
			select {
			case err := <-result:
				switch mode {
				case "ok":
					if err != nil {
						t.Fatal(err)
					}
				case "failure":
					if err == nil || errors.Is(err, context.Canceled) {
						t.Fatal("lost independent failure", err)
					}
				default:
					if !errors.Is(err, context.Canceled) {
						t.Fatal(err)
					}
				}
			case <-time.After(2 * time.Second):
				t.Fatal("blocked exchange")
			}
			cancel()
			select {
			case <-c.closed:
			case <-time.After(time.Second):
				t.Fatal("no close")
			}
			if c.closes.Load() != 1 || mode == "late" && c.writes.Load() != 0 {
				t.Fatalf("closes=%d writes=%d", c.closes.Load(), c.writes.Load())
			}
		})
	}
}
