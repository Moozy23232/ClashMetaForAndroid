package constant

import "strconv"

func appendHostPortIPv6Aware(dst []byte, host string, isIPv6 bool, port uint16) []byte {
	if isIPv6 {
		dst = append(dst, '[')
		dst = append(dst, host...)
		dst = append(dst, ']', ':')
	} else {
		dst = append(dst, host...)
		dst = append(dst, ':')
	}
	return strconv.AppendUint(dst, uint64(port), 10)
}

func (m *Metadata) formatRemoteAddress() string {
	var buf [64]byte
	b := buf[:0]
	if m.Host != "" {
		isV6 := false
		for i := 0; i < len(m.Host); i++ {
			if m.Host[i] == ':' {
				isV6 = true
				break
			}
		}
		return string(appendHostPortIPv6Aware(b, m.Host, isV6, m.DstPort))
	}
	if m.DstIP.IsValid() {
		if m.DstIP.Is6() {
			b = append(b, '[')
			b = m.DstIP.AppendTo(b)
			b = append(b, ']', ':')
		} else {
			b = m.DstIP.AppendTo(b)
			b = append(b, ':')
		}
		b = strconv.AppendUint(b, uint64(m.DstPort), 10)
		return string(b)
	}
	b = append(b, "<nil>:"...)
	b = strconv.AppendUint(b, uint64(m.DstPort), 10)
	return string(b)
}

func (m *Metadata) appendSourceAddress(dst []byte) []byte {
	if !m.SrcIP.IsValid() {
		dst = append(dst, "invalid IP:"...)
	} else if m.SrcIP.Is6() {
		dst = append(dst, '[')
		dst = m.SrcIP.AppendTo(dst)
		dst = append(dst, ']', ':')
	} else {
		dst = m.SrcIP.AppendTo(dst)
		dst = append(dst, ':')
	}
	return strconv.AppendUint(dst, uint64(m.SrcPort), 10)
}

func (m *Metadata) formatSourceAddress() string {
	var buf [64]byte
	return string(m.appendSourceAddress(buf[:0]))
}

func (m *Metadata) formatSourceDetail() string {
	if m.Type == INNER {
		return MihomoName
	}
	var buf [96]byte
	b := m.appendSourceAddress(buf[:0])
	switch {
	case m.Process != "" && m.Uid != 0:
		b = append(b, '(')
		b = append(b, m.Process...)
		b = append(b, ", uid="...)
		b = strconv.AppendUint(b, uint64(m.Uid), 10)
		b = append(b, ')')
	case m.Uid != 0:
		b = append(b, "(uid="...)
		b = strconv.AppendUint(b, uint64(m.Uid), 10)
		b = append(b, ')')
	case m.Process != "":
		b = append(b, '(')
		b = append(b, m.Process...)
		b = append(b, ')')
	}
	return string(b)
}
