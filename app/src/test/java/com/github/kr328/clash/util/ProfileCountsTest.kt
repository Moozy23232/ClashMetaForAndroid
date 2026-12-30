package com.github.kr328.clash.util

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ProfileCountsTest {
    @Test fun nestedSequencesAndProvidersAreCountedOnlyAtTheirOwnLevel() {
        val yaml = """
            proxies:
            - name: A
              type: direct
            - { name: B, type: direct }
            proxy-groups:
              - name: First
                proxies:
                  - A
                  - B
            rules:
              - DOMAIN,example.org,First
              - MATCH,DIRECT
            proxy-providers:
              network:
                type: file
                path: abc
            rule-providers:
              domains: {}
              private: {}
        """.trimIndent()
        assertEquals(ProfileCounts(1, 2, 2, 3), profileCounts(yaml))
    }

    @Test fun inlineAndMultilineFlowHandleQuotesAndComments() {
        val yaml = """
            proxies: [{ name: 'Node, 1' }, { name: "Node #2" }] # sample
            proxy-groups: [
              { name: Main, proxies: [A, B] },
              { name: Other, proxies: [C] }]
            rules: ['MATCH,DIRECT']
            proxy-providers: { first: { type: http }, second: {} }
            rule-providers: {}
        """.trimIndent()
        assertEquals(ProfileCounts(2, 2, 1, 2), profileCounts(yaml))
        assertEquals(ProfileCounts(0, 0, 0, 0), profileCounts("rules: []"))
    }

    @Test fun aliasesDuplicatesAndUnknownShapesDoNotInventStatistics() {
        assertNull(profileCounts("port: 0"))
        assertNull(profileCounts("proxies: []\nproxies: []"))
        assertNull(profileCounts("<<: *defaults\nrules: []"))
        assertEquals(ProfileCounts(0, null, null, null), profileCounts(
            "proxies: *remote\nrules: invalid\nrule-providers: { <<: *shared }"))
        assertNull(profileCounts("proxy-providers:\n  a: {}\n  a: {}")!!.providers)
        assertNull(profileCounts("proxy-providers: { a: {}, a: {} }")!!.providers)
    }

    @Test fun oversizedEmptyOrMissingFileIsUnavailable() {
        val file = File.createTempFile("profile-counts", ".yaml")
        try {
            assertNull(readProfileCounts(file))
            file.writeText("rules: ['MATCH,DIRECT']")
            assertEquals(1, readProfileCounts(file)?.rules)
            java.io.RandomAccessFile(file, "rw").use { it.setLength(8L * 1024 * 1024 + 1) }
            assertNull(readProfileCounts(file))
        } finally {
            file.delete()
        }
        assertNull(readProfileCounts(file))
    }
}
