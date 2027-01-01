package trie

import (
	"strings"
	"unicode/utf8"
)

func isASCIISpace(c byte) bool {
	return c == ' ' || (c >= '\t' && c <= '\r')
}

// fastSearch avoids ValidAndSplitDomain allocations on empty tries and ASCII domain lookups
// while preserving identical validation and wildcard precedence rules.
func (t *DomainTrie[T]) fastSearch(domain string) *Node[T] {
	if t == nil || t.root == nil || (len(t.root.childMap) == 0 && t.root.childNode == nil) {
		return nil
	}
	if domain == "" || domain[0] == '.' || domain[len(domain)-1] == '.' {
		return nil
	}
	if isASCIISpace(domain[0]) || isASCIISpace(domain[len(domain)-1]) {
		return nil
	}

	hasUpper := false
	for i := 0; i < len(domain); i++ {
		c := domain[i]
		if c >= utf8.RuneSelf {
			return t.slowSearch(domain)
		}
		if c >= 'A' && c <= 'Z' {
			hasUpper = true
		}
	}

	if hasUpper {
		if len(domain) <= 256 {
			var lowerBuf [256]byte
			for i := 0; i < len(domain); i++ {
				c := domain[i]
				if c >= 'A' && c <= 'Z' {
					c += 'a' - 'A'
				}
				lowerBuf[i] = c
			}
			b := lowerBuf[:len(domain)]
			if !validDomainBytes(b) {
				return nil
			}
			n := t.searchBytes(t.root, b, len(b))
			if n.isEmpty() {
				return nil
			}
			return n
		}
		domain = strings.ToLower(domain)
	}

	if !validDomainString(domain) {
		return nil
	}
	n := t.searchString(t.root, domain, len(domain))
	if n.isEmpty() {
		return nil
	}
	return n
}

func (t *DomainTrie[T]) slowSearch(domain string) *Node[T] {
	parts, err := ValidAndSplitDomain(domain)
	if err != nil || parts[0] == "" {
		return nil
	}
	n := t.search(t.root, parts)
	if n.isEmpty() {
		return nil
	}
	return n
}

func validDomainString(domain string) bool {
	hasDot := false
	for i := 0; i < len(domain); i++ {
		if domain[i] == '.' {
			hasDot = true
			break
		}
	}
	start := 0
	labelIndex := 0
	for i := 0; i <= len(domain); i++ {
		if i == len(domain) || domain[i] == '.' {
			part := domain[start:i]
			if len(part) == 0 {
				return false
			}
			hasPlus := false
			hasStar := false
			for j := 0; j < len(part); j++ {
				switch part[j] {
				case '+':
					hasPlus = true
				case '*':
					hasStar = true
				}
			}
			if hasPlus && (len(part) != 1 || labelIndex != 0 || !hasDot) {
				return false
			}
			if hasStar && len(part) != 1 {
				return false
			}
			start = i + 1
			labelIndex++
		}
	}
	return true
}

func validDomainBytes(domain []byte) bool {
	hasDot := false
	for i := 0; i < len(domain); i++ {
		if domain[i] == '.' {
			hasDot = true
			break
		}
	}
	start := 0
	labelIndex := 0
	for i := 0; i <= len(domain); i++ {
		if i == len(domain) || domain[i] == '.' {
			part := domain[start:i]
			if len(part) == 0 {
				return false
			}
			hasPlus := false
			hasStar := false
			for j := 0; j < len(part); j++ {
				switch part[j] {
				case '+':
					hasPlus = true
				case '*':
					hasStar = true
				}
			}
			if hasPlus && (len(part) != 1 || labelIndex != 0 || !hasDot) {
				return false
			}
			if hasStar && len(part) != 1 {
				return false
			}
			start = i + 1
			labelIndex++
		}
	}
	return true
}

func (t *DomainTrie[T]) searchString(node *Node[T], domain string, end int) *Node[T] {
	if end == 0 {
		return node
	}
	start := end - 1
	for start >= 0 && domain[start] != '.' {
		start--
	}
	label := domain[start+1 : end]
	nextEnd := start
	if nextEnd < 0 {
		nextEnd = 0
	}

	if c := node.getChild(label); c != nil {
		if n := t.searchString(c, domain, nextEnd); !n.isEmpty() {
			return n
		}
	}

	if c := node.getChild(wildcard); c != nil {
		if n := t.searchString(c, domain, nextEnd); !n.isEmpty() {
			return n
		}
	}

	return node.getChild(dotWildcard)
}

func (n *Node[T]) getChildBytes(s []byte) *Node[T] {
	if n.childMap == nil {
		if n.childNode != nil && len(n.childStr) == len(s) && string(s) == n.childStr {
			return n.childNode
		}
		return nil
	}
	return n.childMap[string(s)]
}

func (t *DomainTrie[T]) searchBytes(node *Node[T], domain []byte, end int) *Node[T] {
	if end == 0 {
		return node
	}
	start := end - 1
	for start >= 0 && domain[start] != '.' {
		start--
	}
	label := domain[start+1 : end]
	nextEnd := start
	if nextEnd < 0 {
		nextEnd = 0
	}

	if c := node.getChildBytes(label); c != nil {
		if n := t.searchBytes(c, domain, nextEnd); !n.isEmpty() {
			return n
		}
	}

	if c := node.getChild(wildcard); c != nil {
		if n := t.searchBytes(c, domain, nextEnd); !n.isEmpty() {
			return n
		}
	}

	return node.getChild(dotWildcard)
}
