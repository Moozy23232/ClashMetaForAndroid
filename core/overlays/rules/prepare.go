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

	prior, err := os.ReadFile(os.Args[2])
	must(err)
	var overlay struct{ Replace map[string]string }
	must(json.Unmarshal(prior, &overlay))
	for _, p := range []string{suffixPath, keywordPath, domainPath, processPath} {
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
	fmt.Println("Prepared Android zero-alloc domain & process rule matching overlay")
}
