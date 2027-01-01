package com.github.kr328.clash.core.util

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NetTest {
    @Test fun numericIpv4AndIpv6MatchOriginalWithoutDnsLookup() {
        val cases = listOf(
            "127.0.0.1:8080",
            "172.19.0.1:53",
            "203.0.113.42:443",
            "0.0.0.0:0",
            "255.255.255.255:65535",
            "[::1]:1080",
            "[2001:db8::1]:443",
            "[fdfe:dcba:9876::1]:53",
            "[::ffff:192.0.2.1]:80",
            "[2001:0db8:85a3:0000:0000:8a2e:0370:7334]:8443",
        )
        for (input in cases) {
            val fast = parseNumericInetSocketAddress(input)
            assertNotNull("Expected fast parse for $input", fast)
            val url = URL("https://$input")
            val original = InetSocketAddress(InetAddress.getByName(url.host), url.port)
            assertEquals("Mismatch for $input", original, parseInetSocketAddress(input))
        }
    }

    @Test fun rejectsMalformedAndHostnameInputsFromFastPath() {
        val rejected = listOf(
            "",
            "localhost:8080",
            "example.com:443",
            "127.0.0.1",
            "127.0.0.1:",
            "127.0.0.1:70000",
            "256.0.0.1:80",
            "1.2.3:80",
            "1.2.3.4.5:80",
            "[::1]",
            "[::1]:abc",
            "[2001:db8:::1]:443",
            "[fe80::1%eth0]:53",
            "[1:2:3:4:5:6:7:8:9]:443",
            "[1:2:3:4:5:6:7::8]:443",
        )
        for (input in rejected) {
            assertNull("Expected null for $input", parseNumericInetSocketAddress(input))
        }
    }

    @Test fun hostnameFallbackStillWorks() {
        val addr = parseInetSocketAddress("127.0.0.1:9090")
        assertEquals(9090, addr.port)
        val lo = parseInetSocketAddress("localhost:1234")
        assertEquals(1234, lo.port)
    }

    @Test fun numericFastPathBenchmarksAgainstUrlParser() {
        val inputs = arrayOf("172.19.0.1:41234", "[fdfe:dcba:9876::1]:53", "203.0.113.7:443")
        repeat(2000) { i ->
            val s = inputs[i % inputs.size]
            parseNumericInetSocketAddress(s)
            val url = URL("https://$s")
            InetSocketAddress(InetAddress.getByName(url.host), url.port)
        }
        val iterations = 50_000
        val t0 = System.nanoTime()
        var sink = 0
        repeat(iterations) { i -> sink += parseNumericInetSocketAddress(inputs[i % inputs.size])!!.port }
        val fastNs = (System.nanoTime() - t0).toDouble() / iterations

        val t1 = System.nanoTime()
        repeat(iterations) { i ->
            val url = URL("https://${inputs[i % inputs.size]}")
            sink += InetSocketAddress(InetAddress.getByName(url.host), url.port).port
        }
        val oldNs = (System.nanoTime() - t1).toDouble() / iterations
        println("parseInetSocketAddress: old=${"%.1f".format(oldNs)} ns/op, fast=${"%.1f".format(fastNs)} ns/op, speedup=${"%.2f".format(oldNs / fastNs)}x (sink=$sink)")
        assertEquals(true, fastNs > 0 && oldNs > 0)
    }
}
