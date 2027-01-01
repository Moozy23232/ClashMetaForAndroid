package http

import (
	"fmt"
	"io"
)

var (
	connectOK11 = []byte("HTTP/1.1 200 Connection established\r\n\r\n")
	connectOK10 = []byte("HTTP/1.0 200 Connection established\r\n\r\n")
)

func writeConnectOK(w io.Writer, major, minor int) error {
	var err error
	switch {
	case major == 1 && minor == 1:
		_, err = w.Write(connectOK11)
	case major == 1 && minor == 0:
		_, err = w.Write(connectOK10)
	default:
		_, err = fmt.Fprintf(w, "HTTP/%d.%d %03d %s\r\n\r\n", major, minor, 200, "Connection established")
	}
	return err
}
