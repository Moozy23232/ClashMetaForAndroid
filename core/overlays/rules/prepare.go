// Generate derived rules/common files next to earlier overlays, never inside Mihomo.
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
	domainSuffixSHA  = "8accbdb97833b0e7654026bc6d1f2f87efa0ddd2cdff92622a45b16f261abe54"
	domainKeywordSHA = "61993406fee81b8d03309d2b20b21a3354ad1ae3ddcf0e469911cad1c4e649a7"
	domainSHA        = "0e4da0a3a014c43683825deca7ab9409a114070743e7d89b7731277b10a8810f"
	processSHA       = "4d0cc44f4fedce4810dc6e7d6ce91c07ca120c6ad04d247027c807c140f6cb98"
	ipcidrSHA        = "d17152dbb26dcb517d76398df5d89d75cc6f389128822deed8f891768bf9091a"
	ipsuffixSHA      = "c4dacf95e6f5c8df770c0beb3f26bc20191a25ce0bd7d92357b6946beb517943"
	uidSHA           = "5ca81bd516b46b1e3bf955af31937e09a8f3c80a3fabf3c489bc715c91dbcaaf"
	geositeSHA        = "b8e567636eebc185543f89a7dc280d5eda4fe17ef001ce6528341cd01d6df84f"
	geoipSHA          = "3fad2722bb1af00f0b23c27caf164de261be9e9b8a0ff5a34dace2647b74e66b"
	ipasnSHA          = "e1d32a3214d9fc766fbd0a7f6a5dbc37c6198f521ad4c7447ac9e3d97c4926ee"
	domainWildcardSHA = "a23ec692697f21602c88529fcbf2633b5c2fb490ff5a7980e432795e24bbb1a9"
)

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}

func main() {
	if len(os.Args) != 4 {
		log.Fatal("usage: go run prepare.go RULES_COMMON_DIR INPUT_OVERLAY OUTPUT_DIR")
	}
	src, err := filepath.Abs(os.Args[1])
	must(err)
	out, err := filepath.Abs(os.Args[3])
	must(err)
	if src == out {
		log.Fatal("output must be outside Mihomo")
	}
	here, err := os.Getwd()
	must(err)

	loadVerified := func(name, wantHash string) (string, string) {
		path := filepath.Join(src, name)
		data, err := os.ReadFile(path)
		must(err)
		code := strings.ReplaceAll(string(data), "\r\n", "\n")
		if hash := fmt.Sprintf("%x", sha256.Sum256([]byte(code))); hash != wantHash {
			log.Fatalf("rules/common/%s changed (%s). Review fast_rules.go before updating the pin.", name, hash)
		}
		return path, code
	}

	replaceOne := func(code, from, to, label string) string {
		if strings.Count(code, from) != 1 {
			log.Fatalf("expected one occurrence of %s", label)
		}
		return strings.Replace(code, from, to, 1)
	}

	suffixPath, suffixCode := loadVerified("domain_suffix.go", domainSuffixSHA)
	suffixCode = replaceOne(suffixCode, "\tsuffix  string\n", "\tsuffix    string\n\tdotSuffix string\n", "DomainSuffix field")
	suffixCode = replaceOne(
		suffixCode,
		"func (ds *DomainSuffix) Match(metadata *C.Metadata, helper C.RuleMatchHelper) (bool, string) {\n\tdomain := strings.ToLower(metadata.RuleHost())\n\treturn strings.HasSuffix(domain, \".\"+ds.suffix) || domain == ds.suffix, ds.adapter\n}",
		"func (ds *DomainSuffix) Match(metadata *C.Metadata, helper C.RuleMatchHelper) (bool, string) {\n\treturn matchDomainSuffix(metadata.RuleHost(), ds.suffix, ds.dotSuffix), ds.adapter\n}",
		"DomainSuffix.Match",
	)
	suffixCode = replaceOne(
		suffixCode,
		"\treturn &DomainSuffix{\n\t\tBase:    Base{},\n\t\tsuffix:  strings.ToLower(suffix),\n\t\tadapter: adapter,\n\t}",
		"\tlower := strings.ToLower(suffix)\n\treturn &DomainSuffix{\n\t\tBase:      Base{},\n\t\tsuffix:    lower,\n\t\tdotSuffix: \".\" + lower,\n\t\tadapter:   adapter,\n\t}",
		"NewDomainSuffix",
	)

	keywordPath, keywordCode := loadVerified("domain_keyword.go", domainKeywordSHA)
	keywordCode = replaceOne(
		keywordCode,
		"func (dk *DomainKeyword) Match(metadata *C.Metadata, helper C.RuleMatchHelper) (bool, string) {\n\tdomain := strings.ToLower(metadata.RuleHost())\n\treturn strings.Contains(domain, dk.keyword), dk.adapter\n}",
		"func (dk *DomainKeyword) Match(metadata *C.Metadata, helper C.RuleMatchHelper) (bool, string) {\n\treturn matchDomainKeyword(metadata.RuleHost(), dk.keyword), dk.adapter\n}",
		"DomainKeyword.Match",
	)

	domainPath, domainCode := loadVerified("domain.go", domainSHA)
	domainCode = replaceOne(
		domainCode,
		"func (d *Domain) Match(metadata *C.Metadata, helper C.RuleMatchHelper) (bool, string) {\n\tdomain := strings.ToLower(metadata.RuleHost())\n\treturn domain == d.domain, d.adapter\n}",
		"func (d *Domain) Match(metadata *C.Metadata, helper C.RuleMatchHelper) (bool, string) {\n\treturn matchDomainExact(metadata.RuleHost(), d.domain), d.adapter\n}",
		"Domain.Match",
	)

	processPath, processCode := loadVerified("process.go", processSHA)
	processCode = replaceOne(processCode, "\tpattern  string\n", "\tpattern      string\n\tlowerPattern string\n", "Process field")
	processCode = replaceOne(
		processCode,
		"return wildcard.Match(strings.ToLower(ps.pattern), strings.ToLower(target)), ps.adapter",
		"return wildcard.Match(ps.lowerPattern, lowerASCIIOrUnicode(target)), ps.adapter",
		"Process wildcard Match",
	)
	processCode = replaceOne(
		processCode,
		"\t\tpattern:  pattern,\n",
		"\t\tpattern:      pattern,\n\t\tlowerPattern: strings.ToLower(pattern),\n",
		"NewProcess lowerPattern",
	)

	ipcidrPath, ipcidrCode := loadVerified("ipcidr.go", ipcidrSHA)
	ipcidrCode = replaceOne(
		ipcidrCode,
		"\tipnet       netip.Prefix\n",
		"\tipnet       netip.Prefix\n\tpayload     string\n",
		"IPCIDR payload field",
	)
	ipcidrCode = replaceOne(
		ipcidrCode,
		"func (i *IPCIDR) Payload() string {\n\treturn i.ipnet.String()\n}",
		"func (i *IPCIDR) Payload() string {\n\treturn i.payload\n}",
		"IPCIDR.Payload",
	)
	ipcidrCode = replaceOne(
		ipcidrCode,
		"\t\tipnet:   ipnet,\n",
		"\t\tipnet:   ipnet,\n\t\tpayload: ipnet.String(),\n",
		"NewIPCIDR payload init",
	)

	ipsuffixPath, ipsuffixCode := loadVerified("ipsuffix.go", ipsuffixSHA)
	ipsuffixCode = replaceOne(
		ipsuffixCode,
		"\tmIPBytes := ip.AsSlice()\n",
		"\tvar a4 [4]byte\n\tvar a16 [16]byte\n\tvar mIPBytes []byte\n\tif ip.Is4() {\n\t\ta4 = ip.As4()\n\t\tmIPBytes = a4[:]\n\t} else if ip.Is6() {\n\t\ta16 = ip.As16()\n\t\tmIPBytes = a16[:]\n\t}\n",
		"IPSuffix.Match stack bytes",
	)

	uidPath, uidCode := loadVerified("uid.go", uidSHA)
	uidCode = replaceOne(
		uidCode,
		"\tif metadata.Uid != 0 {\n\t\tif u.uids.Check(metadata.Uid) {\n\t\t\treturn true, u.adapter\n\t\t}\n\t}\n\tlog.Warnln(\"[UID] could not get uid from %s\", metadata.String())\n\treturn false, \"\"",
		"\tif metadata.Uid != 0 {\n\t\tif u.uids.Check(metadata.Uid) {\n\t\t\treturn true, u.adapter\n\t\t}\n\t\treturn false, \"\"\n\t}\n\tif log.Enabled(log.WARNING) {\n\t\tlog.Warnln(\"[UID] could not get uid from %s\", metadata.String())\n\t}\n\treturn false, \"\"",
		"Uid.Match non-match warning bug",
	)

	geositePath, geositeCode := loadVerified("geosite.go", geositeSHA)
	geositeCode = replaceOne(geositeCode, "\t\"strings\"\n", "", "geosite strings import")
	geositeCode = replaceOne(
		geositeCode,
		"\tdomain := strings.ToLower(metadata.RuleHost())\n",
		"\tdomain := lowerASCIIOrUnicode(metadata.RuleHost())\n",
		"GEOSITE.Match lowerASCIIOrUnicode",
	)

	geoipPath, geoipCode := loadVerified("geoip.go", geoipSHA)
	geoipCode = replaceOne(geoipCode, "\t\"github.com/metacubex/mihomo/component/mmdb\"\n", "", "geoip mmdb import")
	if strings.Count(geoipCode, "mmdb.IPInstance().LookupCode(ip.AsSlice())") != 3 {
		log.Fatalf("expected 3 LookupCode(ip.AsSlice()) calls in geoip.go, got %d", strings.Count(geoipCode, "mmdb.IPInstance().LookupCode(ip.AsSlice())"))
	}
	geoipCode = strings.ReplaceAll(geoipCode, "mmdb.IPInstance().LookupCode(ip.AsSlice())", "lookupGeoIPCodes(ip)")

	ipasnPath, ipasnCode := loadVerified("ipasn.go", ipasnSHA)
	ipasnCode = replaceOne(ipasnCode, "\t\"github.com/metacubex/mihomo/component/mmdb\"\n", "\t\"strings\"\n", "ipasn imports")
	ipasnCode = replaceOne(
		ipasnCode,
		"\tasn, aso := mmdb.ASNInstance().LookupASN(ip.AsSlice())\n\tif a.isSourceIP {\n\t\tmetadata.SrcIPASN = asn + \" \" + aso\n\t} else {\n\t\tmetadata.DstIPASN = asn + \" \" + aso\n\t}\n\n\treturn a.asn == asn, a.adapter",
		"\tvar cached string\n\tif a.isSourceIP {\n\t\tcached = metadata.SrcIPASN\n\t} else {\n\t\tcached = metadata.DstIPASN\n\t}\n\tif cached != \"\" {\n\t\tif idx := strings.IndexByte(cached, ' '); idx >= 0 {\n\t\t\treturn a.asn == cached[:idx], a.adapter\n\t\t}\n\t\treturn a.asn == cached, a.adapter\n\t}\n\n\tasn, aso := lookupASN(ip)\n\tif a.isSourceIP {\n\t\tmetadata.SrcIPASN = asn + \" \" + aso\n\t} else {\n\t\tmetadata.DstIPASN = asn + \" \" + aso\n\t}\n\n\treturn a.asn == asn, a.adapter",
		"ASN.Match cached + stack lookup",
	)

	wildcardPath, wildcardCode := loadVerified("domain_wildcard.go", domainWildcardSHA)
	wildcardCode = replaceOne(
		wildcardCode,
		"\tdomain := strings.ToLower(metadata.RuleHost())\n",
		"\tdomain := lowerASCIIOrUnicode(metadata.RuleHost())\n",
		"DomainWildcard.Match lowerASCIIOrUnicode",
	)

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{suffixPath, keywordPath, domainPath, processPath, ipcidrPath, ipsuffixPath, uidPath, geositePath, geoipPath, ipasnPath, wildcardPath} {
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
	writeOut(suffixPath, "domain_suffix.go", suffixCode)
	writeOut(keywordPath, "domain_keyword.go", keywordCode)
	writeOut(domainPath, "domain.go", domainCode)
	writeOut(processPath, "process.go", processCode)
	writeOut(ipcidrPath, "ipcidr.go", ipcidrCode)
	writeOut(ipsuffixPath, "ipsuffix.go", ipsuffixCode)
	writeOut(uidPath, "uid.go", uidCode)
	writeOut(geositePath, "geosite.go", geositeCode)
	writeOut(geoipPath, "geoip.go", geoipCode)
	writeOut(ipasnPath, "ipasn.go", ipasnCode)
	writeOut(wildcardPath, "domain_wildcard.go", wildcardCode)

	for _, name := range []string{"fast_rules.go", "fast_rules_test.go"} {
		dest := filepath.Join(src, name)
		if _, err := os.Stat(dest); !os.IsNotExist(err) || overlay.Replace[dest] != "" {
			log.Fatalf("unexpected file %s", dest)
		}
		overlay.Replace[dest] = filepath.Join(here, "common", name)
	}

	data, err := json.Marshal(overlay)
	must(err)
	must(os.WriteFile(filepath.Join(out, "overlay.json"), data, 0o644))
	fmt.Println("Prepared Android zero-alloc domain, wildcard, process, ipcidr, ipsuffix, uid, geosite, geoip & ipasn rule matching overlay")
}
