package com.github.kr328.clash.core.util

import com.github.kr328.clash.core.model.Traffic
import java.util.Locale

/** Bytes (or bytes per second for queryTrafficNow) after decoding JNI's wire format. */
data class TrafficBytes(val upload: Long, val download: Long) {
    val total: Long
        get() = upload + download
}

/**
 * bridge_helper.c packs each direction into a word: two high bits select
 * B/KiB/MiB/GiB, and the low 30 bits are raw bytes for B or hundredths of
 * the chosen unit otherwise. Never interpret the packed word as raw bytes.
 */
fun Traffic.decodeTraffic(): TrafficBytes =
    TrafficBytes(decodeTrafficWord(this ushr 32), decodeTrafficWord(this))

internal fun decodeTrafficWord(word: Long): Long {
    val unit = ((word ushr 30) and 3L).toInt()
    val mantissa = word and 0x3FFF_FFFFL
    if (unit == 0) return mantissa

    // Decode to the closest integer byte; precision discarded in native
    // quantization cannot be recovered. The product fits signed Long.
    return (mantissa * (1L shl (10 * unit)) + 50L) / 100L
}

fun Traffic.trafficUpload(): String = trafficString(decodeTrafficWord(this ushr 32))
fun Traffic.trafficDownload(): String = trafficString(decodeTrafficWord(this))
fun Traffic.trafficTotal(): String = trafficString(decodeTraffic().total)

private fun trafficString(bytes: Long): String {
    val unit = when {
        bytes >= (1L shl 40) -> 4
        bytes >= (1L shl 30) -> 3
        bytes >= (1L shl 20) -> 2
        bytes >= (1L shl 10) -> 1
        else -> return "$bytes Bytes"
    }
    val suffix = when (unit) {
        1 -> "KiB"
        2 -> "MiB"
        3 -> "GiB"
        else -> "TiB"
    }
    return String.format(Locale.getDefault(), "%.2f %s", bytes.toDouble() / (1L shl (unit * 10)), suffix)
}
