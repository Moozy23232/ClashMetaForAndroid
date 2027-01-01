package mmdb

import "strings"

var (
	emptyGeoCodes  = []string{}
	isoLowerSlices [26 * 26][1]string
)

func init() {
	var slab [26 * 26 * 2]byte
	pos := 0
	for i := 0; i < 26; i++ {
		for j := 0; j < 26; j++ {
			slab[pos] = byte('a' + i)
			slab[pos+1] = byte('a' + j)
			pos += 2
		}
	}
	all := string(slab[:])
	for idx := 0; idx < 26*26; idx++ {
		isoLowerSlices[idx][0] = all[idx*2 : idx*2+2]
	}
}

func internLowerCountrySlice(code string) []string {
	if code == "" {
		return emptyGeoCodes[:0:0]
	}
	if len(code) == 2 {
		b0, b1 := code[0], code[1]
		if b0 >= 'A' && b0 <= 'Z' {
			b0 += 'a' - 'A'
		}
		if b1 >= 'A' && b1 <= 'Z' {
			b1 += 'a' - 'A'
		}
		if b0 >= 'a' && b0 <= 'z' && b1 >= 'a' && b1 <= 'z' {
			idx := int(b0-'a')*26 + int(b1-'a')
			return isoLowerSlices[idx][:1:1]
		}
	}
	return []string{strings.ToLower(code)}
}

func internExactCountrySlice(code string) []string {
	if code == "" {
		return emptyGeoCodes[:0:0]
	}
	if len(code) == 2 {
		b0, b1 := code[0], code[1]
		if b0 >= 'a' && b0 <= 'z' && b1 >= 'a' && b1 <= 'z' {
			idx := int(b0-'a')*26 + int(b1-'a')
			return isoLowerSlices[idx][:1:1]
		}
	}
	return []string{code}
}
