// Generate derived transport hot-path files next to earlier overlays, never inside Mihomo.
package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"
)

// MetaCubeX/mihomo d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0, LF checkout.
const (
	vlessPacketSHA = "e4adf35b06f203541bd1c02dee7e5dc98082789d6d0cd61fee6b6d6858065c65"
	trojanSHA      = "7bee68a84c0f01d4e4962787cd816b84a40f321c21e4bd299470b0ddd2f5f4c8"
	socks5SHA      = "d1a79ea49d3567e4cd3d42477cb3984b1fee38fd3ccea6f5b435c70701e104fd"
	vmessChunkSHA  = "dcb819d97c47b8951ac69c3a6d0539944f9181219c4a87955e76c12962ac13a9"
	vmessAEADSHA        = "e3955162842ad32fd56cdeb02c2e7f889930e05b8d99510493db6cf95d332737"
	shadowaeadStreamSHA   = "96b3f0af2380560a686bf8f5da2bd15f1756c350199420e91d0b321e671c9639"
	hysteriaProtocolSHA   = "626c361016dc9f07047b807ca744938d22775b0336b335a4de1c6217adca54a2"
	shadowaeadPacketSHA   = "a57be213f360f4110a4a7be1c7f4bc58ccb13d1801fd023b5c06be8991f6f4e0"
	shadowstreamPacketSHA = "6c728d301378d88df2eb38f678c673fa552f4f8c49f8522dc68658a7c30aaedd"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go CLASH_ROOT INPUT_OVERLAY OUTPUT_DIR")
	}
	root, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if strings.HasPrefix(out, root+string(filepath.Separator)) || out == root {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)

	loadVerified := func(rel, wantHash string) (string, string) {
		path := filepath.Join(root, filepath.FromSlash(rel))
		data, err := os.ReadFile(path)
		must(err)
		code := strings.ReplaceAll(string(data), "\r\n", "\n")
		if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != wantHash {
			log.Fatalf("%s changed (%s). Review transport_fast overlay before updating the pin.", rel, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s, got %d", label, strings.Count(code, from))
		}
		return strings.Replace(code, from, to, 1)
	}

	// 1. transport/vless/packet.go: coalesced WriteTo + stack header ReadFrom/WaitReadFrom.
	vlessPath, vlessCode := loadVerified("transport/vless/packet.go", vlessPacketSHA)
	vlessCode = replaceOne(
		vlessCode,
		"func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\terr := binary.Write(c.Conn, binary.BigEndian, uint16(len(b)))\n\tif err != nil {\n\t\treturn 0, err\n\t}\n\n\treturn c.Conn.Write(b)\n}",
		"func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\tif len(b) > 0xffff {\n\t\treturn 0, io.ErrShortWrite\n\t}\n\tbuf := pool.Get(2 + len(b))\n\tdefer pool.Put(buf)\n\tbinary.BigEndian.PutUint16(buf[:2], uint16(len(b)))\n\tcopy(buf[2:], b)\n\tif _, err := c.Conn.Write(buf); err != nil {\n\t\treturn 0, err\n\t}\n\treturn len(b), nil\n}",
		"vless PacketConn.WriteTo",
	)
	vlessCode = replaceOne(
		vlessCode,
		"\tvar length uint16\n\terr := binary.Read(c.Conn, binary.BigEndian, &length)\n\tif err != nil {\n\t\treturn 0, nil, err\n\t}",
		"\tvar hdr []byte\n\tif len(b) >= 2 {\n\t\thdr = b[:2]\n\t} else {\n\t\tvar tmp [2]byte\n\t\thdr = tmp[:]\n\t}\n\t_, err := io.ReadFull(c.Conn, hdr)\n\tif err != nil {\n\t\treturn 0, nil, err\n\t}\n\tlength := binary.BigEndian.Uint16(hdr)",
		"vless PacketConn.ReadFrom",
	)
	vlessCode = replaceOne(
		vlessCode,
		"\tvar length uint16\n\terr = binary.Read(c.Conn, binary.BigEndian, &length)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tvar hdr [2]byte\n\tif _, err = io.ReadFull(c.Conn, hdr[:]); err != nil {\n\t\treturn\n\t}\n\tlength := binary.BigEndian.Uint16(hdr[:])",
		"vless PacketConn.WaitReadFrom",
	)

	// 2. transport/trojan/trojan.go: stack 4-byte len+CRLF, stack socks addr encode/read.
	trojanPath, trojanCode := loadVerified("transport/trojan/trojan.go", trojanSHA)
	trojanCode = replaceOne(
		trojanCode,
		"\tbinary.Write(buf, binary.BigEndian, uint16(len(payload)))\n\tbuf.Write(crlf)",
		"\tvar hdr [4]byte\n\tbinary.BigEndian.PutUint16(hdr[:2], uint16(len(payload)))\n\thdr[2] = '\\r'\n\thdr[3] = '\\n'\n\tbuf.Write(hdr[:])",
		"trojan writePacket len+crlf",
	)
	trojanCode = replaceOne(
		trojanCode,
		"func (pc *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\treturn WritePacket(pc, socks5.ParseAddrToSocksAddr(addr), b)\n}",
		"func (pc *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\tvar addrBuf [socks5.MaxAddrLen]byte\n\treturn WritePacket(pc, encodeTrojanSocksAddr(&addrBuf, addr), b)\n}",
		"trojan PacketConn.WriteTo",
	)
	trojanCode = replaceOne(
		trojanCode,
		"\tdestination, err := socks5.ReadAddr0(pc.Conn)\n",
		"\tvar addrBuf [socks5.MaxAddrLen]byte\n\tdestination, err := socks5.ReadAddr(pc.Conn, addrBuf[:])\n",
		"trojan PacketConn.WaitReadFrom",
	)

	// 3. transport/socks5/socks5.go: stack handshake replies, single-alloc UDP encode, As16().
	socks5Path, socks5Code := loadVerified("transport/socks5/socks5.go", socks5SHA)
	socks5Code = replaceOne(
		socks5Code,
		"\t\t\t// write VER REP RSV ATYP BND.ADDR BND.PORT\n\t\t\t_, err = rw.Write(bytes.Join([][]byte{{5, 0, 0}, localAddr}, []byte{}))",
		"\t\t\t// write VER REP RSV ATYP BND.ADDR BND.PORT\n\t\t\tvar reply [3 + MaxAddrLen]byte\n\t\t\treply[0] = 5\n\t\t\tn := 3 + copy(reply[3:], localAddr)\n\t\t\t_, err = rw.Write(reply[:n])",
		"socks5 ServerHandshake reply",
	)
	socks5Code = replaceOne(
		socks5Code,
		"\t// VER, CMD, RSV, ADDR\n\tif _, err := rw.Write(bytes.Join([][]byte{{5, command, 0}, addr}, []byte{})); err != nil {",
		"\t// VER, CMD, RSV, ADDR\n\tvar req [3 + MaxAddrLen]byte\n\treq[0], req[1] = 5, command\n\tn := 3 + copy(req[3:], addr)\n\tif _, err := rw.Write(req[:n]); err != nil {",
		"socks5 ClientHandshake req",
	)
	socks5Code = replaceOne(
		socks5Code,
		"\tcopy(buf[1:], addr.AsSlice())\n",
		"\ta16 := addr.As16()\n\tcopy(buf[1:], a16[:])\n",
		"socks5 AddrFromStdAddrPort As16",
	)
	socks5Code = replaceOne(
		socks5Code,
		"\tif !bytes.Equal(packet[:2], []byte{0, 0}) {",
		"\tif packet[0] != 0 || packet[1] != 0 {",
		"socks5 DecodeUDPPacket reserved check",
	)
	socks5Code = replaceOne(
		socks5Code,
		"\tpacket = bytes.Join([][]byte{{0, 0, 0}, addr, payload}, []byte{})\n",
		"\tpacket = make([]byte, 3+len(addr)+len(payload))\n\tcopy(packet[3:], addr)\n\tcopy(packet[3+len(addr):], payload)\n",
		"socks5 EncodeUDPPacket single alloc",
	)

	// 4. transport/vmess/chunk.go: inline sizeBuf [lenSize]byte.
	chunkPath, chunkCode := loadVerified("transport/vmess/chunk.go", vmessChunkSHA)
	chunkCode = replaceOne(chunkCode, "\tsizeBuf []byte\n", "\tsizeBuf [lenSize]byte\n", "vmess chunkReader sizeBuf")
	chunkCode = replaceOne(
		chunkCode,
		"func newChunkReader(reader io.Reader) *chunkReader {\n\treturn &chunkReader{Reader: reader, sizeBuf: make([]byte, lenSize)}\n}",
		"func newChunkReader(reader io.Reader) *chunkReader {\n\treturn &chunkReader{Reader: reader}\n}",
		"vmess newChunkReader",
	)
	chunkCode = replaceOne(chunkCode, "io.ReadFull(cr.Reader, cr.sizeBuf)", "io.ReadFull(cr.Reader, cr.sizeBuf[:])", "vmess chunkReader ReadFull")
	chunkCode = replaceOne(chunkCode, "binary.BigEndian.Uint16(cr.sizeBuf)", "binary.BigEndian.Uint16(cr.sizeBuf[:])", "vmess chunkReader Uint16")

	// 5. transport/vmess/aead.go: inline sizeBuf [lenSize]byte, underflow guard, pool.Put on Open error.
	aeadPath, aeadCode := loadVerified("transport/vmess/aead.go", vmessAEADSHA)
	aeadCode = replaceOne(aeadCode, "\tsizeBuf []byte\n", "\tsizeBuf [lenSize]byte\n", "vmess aeadReader sizeBuf")
	aeadCode = replaceOne(
		aeadCode,
		"func newAEADReader(r io.Reader, aead cipher.AEAD, iv []byte) *aeadReader {\n\treturn &aeadReader{Reader: r, AEAD: aead, iv: iv, sizeBuf: make([]byte, lenSize)}\n}",
		"func newAEADReader(r io.Reader, aead cipher.AEAD, iv []byte) *aeadReader {\n\treturn &aeadReader{Reader: r, AEAD: aead, iv: iv}\n}",
		"vmess newAEADReader",
	)
	aeadCode = replaceOne(aeadCode, "io.ReadFull(r.Reader, r.sizeBuf)", "io.ReadFull(r.Reader, r.sizeBuf[:])", "vmess aeadReader ReadFull")
	aeadCode = replaceOne(aeadCode, "binary.BigEndian.Uint16(r.sizeBuf)", "binary.BigEndian.Uint16(r.sizeBuf[:])", "vmess aeadReader Uint16")
	aeadCode = replaceOne(aeadCode, "\tif size > maxSize {\n", "\tif size < r.Overhead() || size > maxSize {\n", "vmess aeadReader size guard")
	aeadCode = replaceOne(
		aeadCode,
		"\t_, err = r.Open(buf[:0], r.nonce[:r.NonceSize()], buf[:size], nil)\n\tr.count++\n\tif err != nil {\n\t\treturn 0, err\n\t}",
		"\t_, err = r.Open(buf[:0], r.nonce[:r.NonceSize()], buf[:size], nil)\n\tr.count++\n\tif err != nil {\n\t\tpool.Put(buf)\n\t\treturn 0, err\n\t}",
		"vmess aeadReader Open err pool.Put",
	)

	// 6. transport/shadowsocks/shadowaead/stream.go: fix 17KB pool leaks + stack salt buffers.
	ssStreamPath, ssStreamCode := loadVerified("transport/shadowsocks/shadowaead/stream.go", shadowaeadStreamSHA)
	ssStreamCode = replaceOne(
		ssStreamCode,
		"\t\tb := pool.Get(bufSize)\n\t\tn, err := r.read(b)\n\t\tif err != nil {\n\t\t\treturn 0, err\n\t\t}",
		"\t\tb := pool.Get(bufSize)\n\t\tn, err := r.read(b)\n\t\tif err != nil {\n\t\t\tpool.Put(b)\n\t\t\treturn 0, err\n\t\t}",
		"shadowaead Reader.Read pool.Put on err",
	)
	ssStreamCode = replaceOne(
		ssStreamCode,
		"\t\tnr, er := r.read(r.buf)\n\t\tif er != nil {\n\t\t\tif er != io.EOF {\n\t\t\t\terr = er\n\t\t\t}\n\t\t\treturn\n\t\t}",
		"\t\tnr, er := r.read(r.buf[:cap(r.buf)])\n\t\tif er != nil {\n\t\t\tpool.Put(r.buf[:cap(r.buf)])\n\t\t\tr.buf = nil\n\t\t\tr.off = 0\n\t\t\tif er != io.EOF {\n\t\t\t\terr = er\n\t\t\t}\n\t\t\treturn\n\t\t}",
		"shadowaead Reader.WriteTo pool.Put on err",
	)
	ssStreamCode = replaceOne(
		ssStreamCode,
		"func (c *Conn) initReader() error {\n\tsalt := make([]byte, c.SaltSize())",
		"func (c *Conn) initReader() error {\n\tvar saltBuf [64]byte\n\tvar salt []byte\n\tif n := c.SaltSize(); n <= len(saltBuf) {\n\t\tsalt = saltBuf[:n]\n\t} else {\n\t\tsalt = make([]byte, n)\n\t}",
		"shadowaead Conn.initReader stack salt",
	)
	ssStreamCode = replaceOne(
		ssStreamCode,
		"func (c *Conn) initWriter() error {\n\tsalt := make([]byte, c.SaltSize())",
		"func (c *Conn) initWriter() error {\n\tvar saltBuf [64]byte\n\tvar salt []byte\n\tif n := c.SaltSize(); n <= len(saltBuf) {\n\t\tsalt = saltBuf[:n]\n\t} else {\n\t\tsalt = make([]byte, n)\n\t}",
		"shadowaead Conn.initWriter stack salt",
	)

	// 7. transport/hysteria/core/protocol.go: zero-reflection ReadClientRequest and udpMessage Pack/Unpack.
	hyProtoPath, hyProtoCode := loadVerified("transport/hysteria/core/protocol.go", hysteriaProtocolSHA)
	hyProtoCode = replaceOne(hyProtoCode, "\t\"bytes\"\n", "", "hysteria protocol bytes import")
	hyProtoCode = replaceOne(
		hyProtoCode,
		"func ReadClientRequest(stream io.Reader) (*ClientRequest, error) {\n\tvar clientRequest ClientRequest\n\terr := binary.Read(stream, binary.BigEndian, &clientRequest.UDP)\n\tif err != nil {\n\t\treturn nil, err\n\t}\n\tvar hostLen uint16\n\terr = binary.Read(stream, binary.BigEndian, &hostLen)\n\tif err != nil {\n\t\treturn nil, err\n\t}\n\thost := make([]byte, hostLen)\n\t_, err = io.ReadFull(stream, host)\n\tif err != nil {\n\t\treturn nil, err\n\t}\n\tclientRequest.Host = string(host)\n\terr = binary.Read(stream, binary.BigEndian, &clientRequest.Port)\n\tif err != nil {\n\t\treturn nil, err\n\t}\n\treturn &clientRequest, nil\n}",
		"func ReadClientRequest(stream io.Reader) (*ClientRequest, error) {\n\tvar hdr [3]byte\n\tif _, err := io.ReadFull(stream, hdr[:]); err != nil {\n\t\treturn nil, err\n\t}\n\tvar clientRequest ClientRequest\n\tclientRequest.UDP = hdr[0] != 0\n\thostLen := binary.BigEndian.Uint16(hdr[1:3])\n\thost := make([]byte, int(hostLen)+2)\n\tif _, err := io.ReadFull(stream, host); err != nil {\n\t\treturn nil, err\n\t}\n\tclientRequest.Host = string(host[:hostLen])\n\tclientRequest.Port = binary.BigEndian.Uint16(host[hostLen:])\n\treturn &clientRequest, nil\n}",
		"hysteria ReadClientRequest",
	)
	hyProtoCode = replaceOne(
		hyProtoCode,
		"func (m udpMessage) Pack() []byte {\n\tdata := make([]byte, 0, m.Size())\n\tbuffer := bytes.NewBuffer(data)\n\t_ = binary.Write(buffer, binary.BigEndian, m.SessionID)\n\t_ = binary.Write(buffer, binary.BigEndian, uint16(len(m.Host)))\n\tbuffer.WriteString(m.Host)\n\t_ = binary.Write(buffer, binary.BigEndian, m.Port)\n\t_ = binary.Write(buffer, binary.BigEndian, m.MsgID)\n\t_ = binary.Write(buffer, binary.BigEndian, m.FragID)\n\t_ = binary.Write(buffer, binary.BigEndian, m.FragCount)\n\t_ = binary.Write(buffer, binary.BigEndian, uint16(len(m.Data)))\n\tbuffer.Write(m.Data)\n\treturn buffer.Bytes()\n}",
		"func (m udpMessage) Pack() []byte {\n\tbuf := make([]byte, m.Size())\n\tbinary.BigEndian.PutUint32(buf[0:4], m.SessionID)\n\tbinary.BigEndian.PutUint16(buf[4:6], uint16(len(m.Host)))\n\toff := 6 + copy(buf[6:], m.Host)\n\tbinary.BigEndian.PutUint16(buf[off:off+2], m.Port)\n\tbinary.BigEndian.PutUint16(buf[off+2:off+4], m.MsgID)\n\tbuf[off+4] = m.FragID\n\tbuf[off+5] = m.FragCount\n\tbinary.BigEndian.PutUint16(buf[off+6:off+8], uint16(len(m.Data)))\n\tcopy(buf[off+8:], m.Data)\n\treturn buf\n}",
		"hysteria udpMessage.Pack",
	)
	hyProtoCode = replaceOne(
		hyProtoCode,
		"func (m *udpMessage) Unpack(data []byte) error {\n\treader := bytes.NewReader(data)\n\terr := binary.Read(reader, binary.BigEndian, &m.SessionID)\n\tif err != nil {\n\t\treturn err\n\t}\n\tvar hostLen uint16\n\terr = binary.Read(reader, binary.BigEndian, &hostLen)\n\tif err != nil {\n\t\treturn err\n\t}\n\thostBytes := make([]byte, hostLen)\n\t_, err = io.ReadFull(reader, hostBytes)\n\tif err != nil {\n\t\treturn err\n\t}\n\tm.Host = string(hostBytes)\n\terr = binary.Read(reader, binary.BigEndian, &m.Port)\n\tif err != nil {\n\t\treturn err\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &m.MsgID)\n\tif err != nil {\n\t\treturn err\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &m.FragID)\n\tif err != nil {\n\t\treturn err\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &m.FragCount)\n\tif err != nil {\n\t\treturn err\n\t}\n\tvar dataLen uint16\n\terr = binary.Read(reader, binary.BigEndian, &dataLen)\n\tif err != nil {\n\t\treturn err\n\t}\n\tif reader.Len() != int(dataLen) {\n\t\treturn errors.New(\"invalid data length\")\n\t}\n\tm.Data = data[len(data)-reader.Len():]\n\treturn nil\n}",
		"func (m *udpMessage) Unpack(data []byte) error {\n\tif len(data) < 6 {\n\t\treturn io.EOF\n\t}\n\tm.SessionID = binary.BigEndian.Uint32(data[0:4])\n\thostLen := int(binary.BigEndian.Uint16(data[4:6]))\n\toff := 6 + hostLen\n\tif len(data) < off+8 {\n\t\treturn io.ErrUnexpectedEOF\n\t}\n\tm.Host = string(data[6:off])\n\tm.Port = binary.BigEndian.Uint16(data[off : off+2])\n\tm.MsgID = binary.BigEndian.Uint16(data[off+2 : off+4])\n\tm.FragID = data[off+4]\n\tm.FragCount = data[off+5]\n\tdataLen := int(binary.BigEndian.Uint16(data[off+6 : off+8]))\n\tif len(data)-(off+8) != dataLen {\n\t\treturn errors.New(\"invalid data length\")\n\t}\n\tm.Data = data[off+8:]\n\treturn nil\n}",
		"hysteria udpMessage.Unpack",
	)

	// 8. transport/shadowsocks/shadowaead/packet.go: right-size pool.Get instead of 64 KB.
	ssAeadPktPath, ssAeadPktCode := loadVerified("transport/shadowsocks/shadowaead/packet.go", shadowaeadPacketSHA)
	ssAeadPktCode = replaceOne(
		ssAeadPktCode,
		"func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\tbuf := pool.Get(maxPacketSize)\n\tdefer pool.Put(buf)\n\tbuf, err := Pack(buf, b, c)",
		"func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\tneed := c.SaltSize() + len(b) + 32\n\tif need > maxPacketSize {\n\t\treturn 0, io.ErrShortBuffer\n\t}\n\traw := pool.Get(need)\n\tdefer pool.Put(raw)\n\tbuf, err := Pack(raw, b, c)",
		"shadowaead PacketConn.WriteTo pool size",
	)

	// 9. transport/shadowsocks/shadowstream/packet.go: right-size pool.Get instead of 64 KB.
	ssStrPktPath, ssStrPktCode := loadVerified("transport/shadowsocks/shadowstream/packet.go", shadowstreamPacketSHA)
	ssStrPktCode = replaceOne(
		ssStrPktCode,
		"func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\tbuf := pool.Get(maxPacketSize)\n\tdefer pool.Put(buf)\n\tbuf, err := Pack(buf, b, c.Cipher)",
		"func (c *PacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {\n\tneed := c.IVSize() + len(b)\n\tif need > maxPacketSize {\n\t\treturn 0, io.ErrShortBuffer\n\t}\n\traw := pool.Get(need)\n\tdefer pool.Put(raw)\n\tbuf, err := Pack(raw, b, c.Cipher)",
		"shadowstream PacketConn.WriteTo pool size",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{vlessPath, trojanPath, socks5Path, chunkPath, aeadPath, ssStreamPath, hyProtoPath, ssAeadPktPath, ssStrPktPath} {
		if len(overlay.Replace) == 0 || overlay.Replace[p] != "" {
			log.Fatalf("invalid input overlay for %s", p)
		}
	}

	must(os.MkdirAll(out, 0o755))
	writeOut := func(orig, name, content string) {
		dest := filepath.Join(out, name)
		must(os.WriteFile(dest, []byte(content), 0o644))
		overlay.Replace[orig] = dest
	}
	writeOut(vlessPath, "vless_packet.go", vlessCode)
	writeOut(trojanPath, "trojan.go", trojanCode)
	writeOut(socks5Path, "socks5.go", socks5Code)
	writeOut(chunkPath, "vmess_chunk.go", chunkCode)
	writeOut(aeadPath, "vmess_aead.go", aeadCode)
	writeOut(ssStreamPath, "shadowaead_stream.go", ssStreamCode)
	writeOut(hyProtoPath, "hysteria_protocol.go", hyProtoCode)
	writeOut(ssAeadPktPath, "shadowaead_packet.go", ssAeadPktCode)
	writeOut(ssStrPktPath, "shadowstream_packet.go", ssStrPktCode)

	extras := [][2]string{
		{"transport/vless/fast_packet_test.go", "vless/fast_packet_test.go"},
		{"transport/trojan/fast_trojan.go", "trojan/fast_trojan.go"},
		{"transport/trojan/fast_trojan_test.go", "trojan/fast_trojan_test.go"},
		{"transport/socks5/fast_socks5_test.go", "socks5/fast_socks5_test.go"},
		{"transport/vmess/fast_vmess_test.go", "vmess/fast_vmess_test.go"},
		{"transport/shadowsocks/shadowaead/fast_stream_test.go", "shadowaead/fast_stream_test.go"},
		{"transport/hysteria/core/fast_protocol_test.go", "hysteria_core/fast_protocol_test.go"},
	}
	for _, pair := range extras {
		dest := filepath.Join(root, filepath.FromSlash(pair[0]))
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, filepath.FromSlash(pair[1]))
	}

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android transport_fast overlay (vless, trojan, socks5, vmess, shadowaead, shadowstream, hysteria core)")
}
