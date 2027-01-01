package com.github.kr328.clash.core.util

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL

fun parseInetSocketAddress(address: String): InetSocketAddress {
    parseNumericInetSocketAddress(address)?.let { return it }

    val url = URL("https://$address")
    return InetSocketAddress(InetAddress.getByName(url.host), url.port)
}

internal fun parseNumericInetSocketAddress(address: String): InetSocketAddress? {
    if (address.isEmpty()) return null
    val colon: Int
    val hostStart: Int
    val hostEnd: Int
    val bracketed = address[0] == '['
    if (bracketed) {
        val close = address.indexOf(']')
        if (close <= 1 || close + 2 >= address.length || address[close + 1] != ':') return null
        hostStart = 1
        hostEnd = close
        colon = close + 1
    } else {
        colon = address.lastIndexOf(':')
        if (colon <= 0 || colon + 1 >= address.length) return null
        hostStart = 0
        hostEnd = colon
    }

    val port = parsePort(address, colon + 1, address.length) ?: return null
    val bytes = if (bracketed) {
        parseIpv6Bytes(address, hostStart, hostEnd)
    } else {
        parseIpv4Bytes(address, hostStart, hostEnd)
    } ?: return null

    return InetSocketAddress(InetAddress.getByAddress(bytes), port)
}

private fun parsePort(s: String, start: Int, end: Int): Int? {
    var port = 0
    for (i in start until end) {
        val digit = s[i] - '0'
        if (digit !in 0..9) return null
        port = port * 10 + digit
        if (port > 65535) return null
    }
    return port
}

private fun parseIpv4Bytes(s: String, start: Int, end: Int): ByteArray? {
    val bytes = ByteArray(4)
    var octet = 0
    var value = 0
    var digits = 0
    for (i in start until end) {
        val c = s[i]
        if (c == '.') {
            if (digits == 0 || octet == 3) return null
            bytes[octet++] = value.toByte()
            value = 0
            digits = 0
        } else {
            val digit = c - '0'
            if (digit !in 0..9) return null
            value = value * 10 + digit
            if (value > 255) return null
            digits++
        }
    }
    if (digits == 0 || octet != 3) return null
    bytes[3] = value.toByte()
    return bytes
}

private fun parseIpv6Bytes(s: String, start: Int, end: Int): ByteArray? {
    // Delegate zone-scoped literals to the fallback URL/getByName path.
    for (i in start until end) {
        if (s[i] == '%') return null
    }
    val out = ByteArray(16)
    val left = IntArray(8)
    var leftCount = 0
    val right = IntArray(8)
    var rightCount = 0
    var seenDoubleColon = false
    var i = start
    while (i < end) {
        if (s[i] == ':') {
            if (i + 1 < end && s[i + 1] == ':') {
                if (seenDoubleColon || (i + 2 < end && s[i + 2] == ':')) return null
                seenDoubleColon = true
                i += 2
                continue
            }
            if (i == start || i + 1 == end) return null
            i++
        }
        val groupStart = i
        var hasDot = false
        while (i < end && s[i] != ':') {
            if (s[i] == '.') hasDot = true
            i++
        }
        if (hasDot) {
            if (i != end) return null
            val v4 = parseIpv4Bytes(s, groupStart, i) ?: return null
            val hi = ((v4[0].toInt() and 0xFF) shl 8) or (v4[1].toInt() and 0xFF)
            val lo = ((v4[2].toInt() and 0xFF) shl 8) or (v4[3].toInt() and 0xFF)
            if (seenDoubleColon) {
                if (rightCount + 2 > 8) return null
                right[rightCount++] = hi
                right[rightCount++] = lo
            } else {
                if (leftCount + 2 != 8) return null
                left[leftCount++] = hi
                left[leftCount++] = lo
            }
            break
        }
        if (i - groupStart !in 1..4) return null
        var value = 0
        for (j in groupStart until i) {
            val hex = hexValue(s[j])
            if (hex < 0) return null
            value = (value shl 4) or hex
        }
        if (seenDoubleColon) {
            if (rightCount >= 8) return null
            right[rightCount++] = value
        } else {
            if (leftCount >= 8) return null
            left[leftCount++] = value
        }
    }
    if (seenDoubleColon) {
        if (leftCount + rightCount >= 8) return null
    } else if (leftCount != 8) {
        return null
    }
    for (idx in 0 until leftCount) {
        out[idx * 2] = (left[idx] ushr 8).toByte()
        out[idx * 2 + 1] = left[idx].toByte()
    }
    val rightStart = 8 - rightCount
    for (idx in 0 until rightCount) {
        val pos = (rightStart + idx) * 2
        out[pos] = (right[idx] ushr 8).toByte()
        out[pos + 1] = right[idx].toByte()
    }
    return out
}

private fun hexValue(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}