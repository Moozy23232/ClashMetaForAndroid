package com.github.kr328.clash.util

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OfflineGroupsTest {
    @Test fun groupOrderTypeAndUnknownHistorySurviveFlowAndIndentlessLists() {
        val config = """
            rules:
              - MATCH,DIRECT
            proxies: [{name: "North #1", type: anytls},
              {name: 'Delta, 2', type: vmess}]
            proxy-groups:
            - name: Primary
              type: select
              proxies:
              - 'North #1'
              - 'Delta, 2'
              - Secondary
              - DIRECT
              - Unknown
            - {name: Secondary, type: fallback, proxies: [
                 "North #1", 'Delta, 2']}
        """.trimIndent().replace("\n", "\r\n")
        val groups = parseOfflineGroups(config, "Provider")
        assertEquals(listOf("Primary", "Secondary"), groups.map { it.name })
        val first = groups[0].members
        assertEquals(listOf("North #1", "Delta, 2", "Secondary", "DIRECT", "Unknown"), first.map { it.name })
        assertEquals(listOf("anytls", "vmess", "fallback", "DIRECT", ""), first.map { it.type })
        assertEquals(listOf(false, false, true, false, false), first.map { it.isGroup })
        assertTrue(groups.flatMap { it.members }.all { it.delay == 0 })
        assertEquals(first.take(2), groups[1].members)
        assertEquals(ProfileCounts(2, 2, 1, 0), profileCounts(config))
    }

    @Test fun statisticsDoNotKeepSkippedPropertiesOrCountNestedValues() {
        val config = """
            proxy-providers:
              alpha:
                type: file
                health-check:
                  enable: true
            rule-providers:
              a: {}
              b: {}
            proxies:
              - name: Server
                type: vmess
                nested:
                  name: something-else
            proxy-groups:
              - {name: Preview, type: select, use: [alpha, beta]}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val provider = parseOfflineGroups(config, "From providers").single().members.single()
        assertEquals("From providers", provider.name)
        assertEquals("alpha, beta", provider.subtitle)
        assertEquals(0, provider.delay)
        assertEquals(ProfileCounts(1, 1, 1, 3), profileCounts(config))
    }

    @Test fun invalidSectionsStayUnknownAndAbsentOnesStayZero() {
        assertEquals(ProfileCounts(0, null, 1, 0), profileCounts("proxies:\nrules: [MATCH]"))
        assertEquals(ProfileCounts(0, null, 0, 0), profileCounts("proxies:\n  [A]\n  - B"))
        assertEquals(ProfileCounts(0, 0, null, 0), profileCounts("rules:\n   - One\n  - Two"))
        assertEquals(ProfileCounts(0, 0, 0, null), profileCounts("proxy-providers: {A: {}, A: {}}"))
        assertEquals(ProfileCounts(0, 0, 0, null), profileCounts("rule-providers:\n  <<: *shared"))
        assertNull(profileCounts("proxies: []\nproxies: []"))
        assertNull(profileCounts("rules:\n" + "- MATCH,DIRECT\n".repeat(150_000)))
    }

    @Test fun largeRuleTailDoesNotHideSubsequentGroups() {
        val config = buildString {
            appendLine("proxies:")
            repeat(174) { appendLine("  - { name: 'Route ${it + 1}', type: anytls }") }
            appendLine("rules:")
            repeat(42_000) { appendLine("  - DOMAIN-SUFFIX,test$it.invalid,Group 1") }
            appendLine("proxy-groups:")
            repeat(31) { group ->
                appendLine("  - name: 'Group ${group + 1}'")
                appendLine("    type: select")
                append("    proxies: [")
                repeat(174) {
                    if (it > 0) append(", ")
                    if (it % 4 == 0) append("\n      ")
                    append("'Route ${it + 1}'")
                }
                appendLine("]")
            }
        }
        val file = File.createTempFile("offline", ".yaml")
        try {
            file.writeText(config)
            val groups = loadOfflineGroups(file, "Provider")
            assertEquals(31, groups.size)
            assertEquals(5_394, groups.sumOf { it.members.size })
            assertTrue(groups.all { it.members.first().name == "Route 1" && it.members.last().name == "Route 174" })
            assertEquals(ProfileCounts(31, 174, 42_000, 0), readProfileCounts(file))
        } finally {
            file.delete()
        }
    }
}
