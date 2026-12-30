package com.github.kr328.clash.design.view

/** Dashboard precision is chosen before rounding, just like the original US decimal labels. */
internal object DashboardTraffic {
    private val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")

    fun parts(bytes: Long): Pair<String, String> {
        if (bytes < 1024L) return bytes.toString() to units[0]
        var step = 1024L
        var unit = 1
        while (unit < units.lastIndex && bytes >= step * 1024L) {
            step *= 1024L
            unit++
        }

        // Round non-negative values half up. Only scale the remainder to avoid overflow.
        val whole = bytes / step
        val scale = when {
            whole < 10 -> 100L
            whole < 100 -> 10L
            else -> 1L
        }
        val rounded = whole * scale + ((bytes % step) * scale + step / 2) / step
        val integer = rounded / scale
        val fraction = rounded % scale
        val number = when {
            fraction == 0L -> integer.toString()
            scale == 10L -> "$integer.$fraction"
            fraction < 10L -> "$integer.0$fraction"
            fraction % 10L == 0L -> "$integer.${fraction / 10L}"
            else -> "$integer.$fraction"
        }
        return number to units[unit]
    }

    fun compact(bytes: Long): String {
        val (value, unit) = parts(bytes)
        return "$value $unit"
    }
}
