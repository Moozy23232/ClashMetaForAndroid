package com.github.kr328.clash.design.view

import com.github.kr328.clash.core.util.decodeTraffic
import java.util.Locale
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardTrafficTest {
    private val units = listOf("B", "KiB", "MiB", "GiB", "TiB")

    // Retain the displayed result of the previous decimal formatter as the regression oracle.
    private fun reference(bytes: Long): String {
        var number = bytes.toDouble()
        var unit = 0
        while (number >= 1024 && unit < units.lastIndex) {
            unit++
            number /= 1024
        }
        val value = when {
            unit == 0 -> bytes.toString()
            number >= 100 -> "%.0f".format(Locale.US, number)
            number >= 10 -> "%.1f".format(Locale.US, number).removeSuffix(".0")
            else -> "%.2f".format(Locale.US, number).trimEnd('0').removeSuffix(".")
        }
        return "$value ${units[unit]}"
    }

    @Test fun thresholdsCarryAndHalfUpTiesAreUnchanged() {
        assertEquals("0 B", DashboardTraffic.compact(0))
        assertEquals("1.13 KiB", DashboardTraffic.compact(1152))
        assertEquals("10.3 KiB", DashboardTraffic.compact(10_496))
        assertEquals("101 KiB", DashboardTraffic.compact(102_912))
        for (unit in 1..4) {
            val step = 1L shl (unit * 10)
            for (whole in listOf(1L, 9L, 10L, 99L, 100L, 1023L, 1024L)) {
                for (fraction in listOf(0L, step / 8, step / 4, step / 2, step * 7 / 8)) {
                    for (offset in -1L..1L) {
                        val value = whole * step + fraction + offset
                        assertEquals("bytes=$value", reference(value), DashboardTraffic.compact(value))
                    }
                }
            }
        }
    }

    @Test fun packedSamplesAndCombinedTotalsKeepTheOriginalUnitsAndText() {
        val random = Random(602)
        repeat(2048) {
            val sample = random.nextLong().decodeTraffic()
            for (value in listOf(sample.upload, sample.download, sample.total)) {
                val (number, unit) = DashboardTraffic.parts(value)
                val expected = reference(value)
                assertEquals("bytes=$value", expected, "$number $unit")
                assertEquals(expected, DashboardTraffic.compact(value))
            }
        }
    }
}
