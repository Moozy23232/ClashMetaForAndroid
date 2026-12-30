package com.github.kr328.clash.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficTest {
    @Test
    fun decodesPackedUnits() {
        assertEquals(0L, decodeTrafficWord(0L))
        assertEquals(1024L, decodeTrafficWord(0x0000_0400L))
        assertEquals(1024L, decodeTrafficWord(0x4000_0064L))
        assertEquals(2048L, decodeTrafficWord(0x4000_00C8L))
        assertEquals(1_048_576L, decodeTrafficWord(0x8000_0064L))
        assertEquals(2_147_483_648L, decodeTrafficWord(0xC000_00C8L))
        assertEquals(11_529_215_035_331_052L, decodeTrafficWord(0xFFFF_FFFFL))
    }

    @Test
    fun directionsAndMixedUnitsAreIndependent() {
        val packed = (0xC000_00C8L shl 32) or 900L
        assertEquals(TrafficBytes(2_147_483_648L, 900L), packed.decodeTraffic())
        val mixed = (900L shl 32) or 0x4000_00C8L
        assertEquals(2948L, mixed.decodeTraffic().total)
        assertEquals(TrafficBytes(2048, 2048), ((0x4000_00C8L shl 32) or 0x4000_00C8L).decodeTraffic())
    }
}
