// Generate derived transport/tuic files outside Mihomo.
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
	poolClientSHA = "59c861d0830ffbd9a7f356a72f8e5a82acbb83223ff0e51a9af9dd1962964755"
	v4ClientSHA   = "0685d9195a9b7baff1b1b0da3afc4c6b41f8f046dc6ec617cbb98cb70cc99dd1"
	v4ProtocolSHA = "9878287c25ecf245ed37a495d5a45d382ef7f19a00eb6b95dc3430f3d4636759"
	v5ClientSHA   = "96620839ba4f2d663f40f2747b8ac1fd72bee8623a6887781f11d463a1ec942f"
	v5ProtocolSHA = "8878b419ae27f98b3b47d9cff019291fa2895d60bb19a5f7c585609e1d682e4c"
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
			log.Fatalf("%s changed (%s). Review tuic overlay before updating the pin.", rel, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s, got %d", label, strings.Count(code, from))
		}
		return strings.Replace(code, from, to, 1)
	}

	// 1. transport/tuic/pool_client.go: hoist time.Now() out of eviction loop and reuse.
	poolPath, poolCode := loadVerified("transport/tuic/pool_client.go", poolClientSHA)
	poolCode = replaceOne(
		poolCode,
		"\t\tfor it := clients.Front(); it != nil; {\n\t\t\tclient := it.Value\n\t\t\tif client != bestClient && client.OpenStreams() == 0 && time.Now().Sub(client.LastVisited()) > 30*time.Minute {",
		"\t\tnow := time.Now()\n\t\tfor it := clients.Front(); it != nil; {\n\t\t\tclient := it.Value\n\t\t\tif client != bestClient && client.OpenStreams() == 0 && now.Sub(client.LastVisited()) > 30*time.Minute {",
		"tuic pool_client eviction now",
	)
	poolCode = replaceOne(
		poolCode,
		"\tvar bestClient Client\n\n\tfunc() {",
		"\tvar bestClient Client\n\tvar now time.Time\n\n\tfunc() {",
		"tuic pool_client now decl",
	)
	poolCode = replaceOne(
		poolCode,
		"\t\tnow := time.Now()",
		"\t\tnow = time.Now()",
		"tuic pool_client now assign",
	)
	poolCode = replaceOne(
		poolCode,
		"\t\tbestClient.SetLastVisited(time.Now())",
		"\t\tbestClient.SetLastVisited(now)",
		"tuic pool_client reuse now",
	)

	// 2. transport/tuic/v4/protocol.go: stack headers replacing binary.Read/Write reflection.
	v4ProtoPath, v4ProtoCode := loadVerified("transport/tuic/v4/protocol.go", v4ProtocolSHA)
	v4ProtoCode = replaceOne(
		v4ProtoCode,
		"\terr = binary.Read(reader, binary.BigEndian, &c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &c.LEN)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tvar hdr [6]byte\n\tif _, err = io.ReadFull(reader, hdr[:]); err != nil {\n\t\treturn\n\t}\n\tc.ASSOC_ID = binary.BigEndian.Uint32(hdr[:4])\n\tc.LEN = binary.BigEndian.Uint16(hdr[4:6])",
		"tuic v4 ReadPacketWithHead",
	)
	v4ProtoCode = replaceOne(
		v4ProtoCode,
		"\terr = binary.Write(writer, binary.BigEndian, c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Write(writer, binary.BigEndian, c.LEN)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 24)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 16)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.LEN >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.LEN)); err != nil {\n\t\treturn\n\t}",
		"tuic v4 Packet.WriteTo",
	)
	v4ProtoCode = replaceOne(
		v4ProtoCode,
		"\terr = binary.Read(reader, binary.BigEndian, &c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\treturn\n}\n\nfunc ReadDissociate(reader BufferedReader)",
		"\tvar hdr [4]byte\n\tif _, err = io.ReadFull(reader, hdr[:]); err != nil {\n\t\treturn\n\t}\n\tc.ASSOC_ID = binary.BigEndian.Uint32(hdr[:])\n\treturn\n}\n\nfunc ReadDissociate(reader BufferedReader)",
		"tuic v4 ReadDissociateWithHead",
	)
	v4ProtoCode = replaceOne(
		v4ProtoCode,
		"\terr = binary.Write(writer, binary.BigEndian, c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\treturn\n}\n\nfunc (c Dissociate) BytesLen()",
		"\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 24)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 16)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID)); err != nil {\n\t\treturn\n\t}\n\treturn\n}\n\nfunc (c Dissociate) BytesLen()",
		"tuic v4 Dissociate.WriteTo",
	)
	v4ProtoCode = replaceOne(
		v4ProtoCode,
		"\terr = binary.Read(reader, binary.BigEndian, &c.PORT)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tvar portBuf [2]byte\n\tif _, err = io.ReadFull(reader, portBuf[:]); err != nil {\n\t\treturn\n\t}\n\tc.PORT = binary.BigEndian.Uint16(portBuf[:])",
		"tuic v4 ReadAddress port",
	)
	v4ProtoCode = replaceOne(
		v4ProtoCode,
		"\terr = binary.Write(writer, binary.BigEndian, c.PORT)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tif err = writer.WriteByte(byte(c.PORT >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.PORT)); err != nil {\n\t\treturn\n\t}",
		"tuic v4 Address.WriteTo port",
	)

	// 3. transport/tuic/v5/protocol.go: stack headers replacing 5x binary.Read/Write reflection.
	v5ProtoPath, v5ProtoCode := loadVerified("transport/tuic/v5/protocol.go", v5ProtocolSHA)
	v5ProtoCode = replaceOne(
		v5ProtoCode,
		"\terr = binary.Read(reader, binary.BigEndian, &c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &c.PKT_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &c.FRAG_TOTAL)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &c.FRAG_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Read(reader, binary.BigEndian, &c.SIZE)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tvar hdr [8]byte\n\tif _, err = io.ReadFull(reader, hdr[:]); err != nil {\n\t\treturn\n\t}\n\tc.ASSOC_ID = binary.BigEndian.Uint16(hdr[0:2])\n\tc.PKT_ID = binary.BigEndian.Uint16(hdr[2:4])\n\tc.FRAG_TOTAL = hdr[4]\n\tc.FRAG_ID = hdr[5]\n\tc.SIZE = binary.BigEndian.Uint16(hdr[6:8])",
		"tuic v5 ReadPacketWithHead",
	)
	v5ProtoCode = replaceOne(
		v5ProtoCode,
		"\terr = binary.Write(writer, binary.BigEndian, c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Write(writer, binary.BigEndian, c.PKT_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Write(writer, binary.BigEndian, c.FRAG_TOTAL)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Write(writer, binary.BigEndian, c.FRAG_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\terr = binary.Write(writer, binary.BigEndian, c.SIZE)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.PKT_ID >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.PKT_ID)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(c.FRAG_TOTAL); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(c.FRAG_ID); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.SIZE >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.SIZE)); err != nil {\n\t\treturn\n\t}",
		"tuic v5 Packet.WriteTo",
	)
	v5ProtoCode = replaceOne(
		v5ProtoCode,
		"\terr = binary.Read(reader, binary.BigEndian, &c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\treturn\n}\n\nfunc ReadDissociate(reader BufferedReader)",
		"\tvar hdr [2]byte\n\tif _, err = io.ReadFull(reader, hdr[:]); err != nil {\n\t\treturn\n\t}\n\tc.ASSOC_ID = binary.BigEndian.Uint16(hdr[:])\n\treturn\n}\n\nfunc ReadDissociate(reader BufferedReader)",
		"tuic v5 ReadDissociateWithHead",
	)
	v5ProtoCode = replaceOne(
		v5ProtoCode,
		"\terr = binary.Write(writer, binary.BigEndian, c.ASSOC_ID)\n\tif err != nil {\n\t\treturn\n\t}\n\treturn\n}\n\nfunc (c Dissociate) BytesLen()",
		"\tif err = writer.WriteByte(byte(c.ASSOC_ID >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.ASSOC_ID)); err != nil {\n\t\treturn\n\t}\n\treturn\n}\n\nfunc (c Dissociate) BytesLen()",
		"tuic v5 Dissociate.WriteTo",
	)
	v5ProtoCode = replaceOne(
		v5ProtoCode,
		"\terr = binary.Read(reader, binary.BigEndian, &c.PORT)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tvar portBuf [2]byte\n\tif _, err = io.ReadFull(reader, portBuf[:]); err != nil {\n\t\treturn\n\t}\n\tc.PORT = binary.BigEndian.Uint16(portBuf[:])",
		"tuic v5 ReadAddress port",
	)
	v5ProtoCode = replaceOne(
		v5ProtoCode,
		"\terr = binary.Write(writer, binary.BigEndian, c.PORT)\n\tif err != nil {\n\t\treturn\n\t}",
		"\tif err = writer.WriteByte(byte(c.PORT >> 8)); err != nil {\n\t\treturn\n\t}\n\tif err = writer.WriteByte(byte(c.PORT)); err != nil {\n\t\treturn\n\t}",
		"tuic v5 Address.WriteTo port",
	)

	// 4. transport/tuic/v4/client.go: validated zero-alloc frame demux in handleMessage.
	v4CliPath, v4CliCode := loadVerified("transport/tuic/v4/client.go", v4ClientSHA)
	v4CliCode = replaceOne(v4CliCode, "\t\"bytes\"\n", "", "tuic v4 client bytes import")
	v4CliCode = replaceOne(
		v4CliCode,
		"\t\tgo func() (err error) {\n\t\t\tvar assocId uint32\n\t\t\tdefer func() {\n\t\t\t\tt.deferQuicConn(quicConn, err)\n\t\t\t\tif err != nil && assocId != 0 {\n\t\t\t\t\tif val, ok := t.udpInputMap.LoadAndDelete(assocId); ok {\n\t\t\t\t\t\tif conn, ok := val.(net.Conn); ok {\n\t\t\t\t\t\t\t_ = conn.Close()\n\t\t\t\t\t\t}\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}()\n\t\t\treader := bytes.NewBuffer(message)\n\t\t\tcommandHead, err := ReadCommandHead(reader)\n\t\t\tif err != nil {\n\t\t\t\treturn\n\t\t\t}\n\t\t\tswitch commandHead.TYPE {\n\t\t\tcase PacketType:\n\t\t\t\tvar packet Packet\n\t\t\t\tpacket, err = ReadPacketWithHead(commandHead, reader)\n\t\t\t\tif err != nil {\n\t\t\t\t\treturn\n\t\t\t\t}\n\t\t\t\tif t.udp && t.UdpRelayMode == types.NATIVE {\n\t\t\t\t\tassocId = packet.ASSOC_ID\n\t\t\t\t\tif val, ok := t.udpInputMap.Load(assocId); ok {\n\t\t\t\t\t\tif conn, ok := val.(net.Conn); ok {\n\t\t\t\t\t\t\t_, _ = conn.Write(message)\n\t\t\t\t\t\t}\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t\treturn\n\t\t}()",
		"\t\tif !t.udp || t.UdpRelayMode != types.NATIVE {\n\t\t\tcontinue\n\t\t}\n\t\tassocId, end, ok := tuicV4NativePacketFrame(message)\n\t\tif !ok {\n\t\t\tcontinue\n\t\t}\n\t\tif val, ok := t.udpInputMap.Load(assocId); ok {\n\t\t\tif conn, ok := val.(net.Conn); ok {\n\t\t\t\tgo func(conn net.Conn, msg []byte) {\n\t\t\t\t\t_, _ = conn.Write(msg)\n\t\t\t\t}(conn, message[:end])\n\t\t\t}\n\t\t}",
		"tuic v4 handleMessage",
	)

	// 5. transport/tuic/v5/client.go: validated zero-alloc frame demux + zero-goroutine heartbeat in handleMessage.
	v5CliPath, v5CliCode := loadVerified("transport/tuic/v5/client.go", v5ClientSHA)
	v5CliCode = replaceOne(v5CliCode, "\t\"bytes\"\n", "", "tuic v5 client bytes import")
	v5CliCode = replaceOne(
		v5CliCode,
		"\t\tgo func() (err error) {\n\t\t\tvar assocId uint16\n\t\t\tdefer func() {\n\t\t\t\tt.deferQuicConn(quicConn, err)\n\t\t\t\tif err != nil && assocId != 0 {\n\t\t\t\t\tif val, ok := t.udpInputMap.LoadAndDelete(assocId); ok {\n\t\t\t\t\t\tif conn, ok := val.(net.Conn); ok {\n\t\t\t\t\t\t\t_ = conn.Close()\n\t\t\t\t\t\t}\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}()\n\t\t\treader := bytes.NewBuffer(message)\n\t\t\tcommandHead, err := ReadCommandHead(reader)\n\t\t\tif err != nil {\n\t\t\t\treturn\n\t\t\t}\n\t\t\tswitch commandHead.TYPE {\n\t\t\tcase PacketType:\n\t\t\t\tvar packet Packet\n\t\t\t\tpacket, err = ReadPacketWithHead(commandHead, reader)\n\t\t\t\tif err != nil {\n\t\t\t\t\treturn\n\t\t\t\t}\n\t\t\t\tif t.udp && t.UdpRelayMode == types.NATIVE {\n\t\t\t\t\tassocId = packet.ASSOC_ID\n\t\t\t\t\tif val, ok := t.udpInputMap.Load(assocId); ok {\n\t\t\t\t\t\tif conn, ok := val.(net.Conn); ok {\n\t\t\t\t\t\t\t_, _ = conn.Write(message)\n\t\t\t\t\t\t}\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\tcase HeartbeatType:\n\t\t\t\tvar heartbeat Heartbeat\n\t\t\t\theartbeat, err = ReadHeartbeatWithHead(commandHead, reader)\n\t\t\t\tif err != nil {\n\t\t\t\t\treturn\n\t\t\t\t}\n\t\t\t\theartbeat.BytesLen()\n\t\t\t}\n\t\t\treturn\n\t\t}()",
		"\t\tif !t.udp || t.UdpRelayMode != types.NATIVE || len(message) < 2 {\n\t\t\tcontinue\n\t\t}\n\t\tswitch CommandType(message[1]) {\n\t\tcase PacketType:\n\t\t\tassocId, end, ok := tuicV5NativePacketFrame(message)\n\t\t\tif !ok {\n\t\t\t\tcontinue\n\t\t\t}\n\t\t\tif val, ok := t.udpInputMap.Load(assocId); ok {\n\t\t\t\tif conn, ok := val.(net.Conn); ok {\n\t\t\t\t\tgo func(conn net.Conn, msg []byte) {\n\t\t\t\t\t\t_, _ = conn.Write(msg)\n\t\t\t\t\t}(conn, message[:end])\n\t\t\t\t}\n\t\t\t}\n\t\tcase HeartbeatType:\n\t\t}\n",
		"tuic v5 handleMessage",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{poolPath, v4ProtoPath, v5ProtoPath, v4CliPath, v5CliPath} {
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
	writeOut(poolPath, "pool_client.go", poolCode)
	writeOut(v4ProtoPath, "v4_protocol.go", v4ProtoCode)
	writeOut(v5ProtoPath, "v5_protocol.go", v5ProtoCode)
	writeOut(v4CliPath, "v4_client.go", v4CliCode)
	writeOut(v5CliPath, "v5_client.go", v5CliCode)

	extras := [][2]string{
		{"transport/tuic/v4/fast_tuic_v4.go", "v4/fast_tuic_v4.go"},
		{"transport/tuic/v4/fast_tuic_v4_test.go", "v4/fast_tuic_v4_test.go"},
		{"transport/tuic/v5/fast_tuic_v5.go", "v5/fast_tuic_v5.go"},
		{"transport/tuic/v5/fast_tuic_v5_test.go", "v5/fast_tuic_v5_test.go"},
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
	fmt.Println("Prepared Android tuic overlay (pool now hoist, stack packet/dissociate headers, direct handleMessage demux)")
}
