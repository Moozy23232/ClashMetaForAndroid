package com.github.kr328.clash.util

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExitIpProbeTest {
    @Test fun requireConfirmedVpnWhileRunning() {
        assertTrue(ExitIpProbe.routeAllowed(true, true, true, true, true))
        assertFalse(ExitIpProbe.routeAllowed(true, true, false, true, true))
        assertFalse(ExitIpProbe.routeAllowed(true, true, true, false, true))
        assertFalse(ExitIpProbe.routeAllowed(true, true, true, true, false))
        assertFalse(ExitIpProbe.routeAllowed(true, false, false, false, false))
        assertFalse(ExitIpProbe.routeAllowed(false, true, true, true, true))
        assertTrue(ExitIpProbe.routeAllowed(false, false, false, false, false, confirmedDirect = true))
        assertFalse(ExitIpProbe.routeAllowed(false, false, false, false, false))
        assertFalse(ExitIpProbe.routeAllowed(false, false, false, true, false))
        assertFalse(ExitIpProbe.routeAllowed(false, false, false, true, true, confirmedDirect = true))
        assertFalse(ExitIpProbe.routeAllowed(false, false, true, false, false, confirmedDirect = true))
        assertFalse(ExitIpProbe.routeAllowed(true, false, false, false, false, confirmedDirect = true))
    }

    @Test fun classifyAndEstimate() {
        assertEquals(ExitIpProbe.Type.RESIDENTIAL, ExitIpProbe.classify(false, false))
        assertEquals(ExitIpProbe.Type.UNKNOWN, ExitIpProbe.classify(null, false))
        assertEquals(ExitIpProbe.Type.HOSTING, ExitIpProbe.classify(true, true))
        assertEquals(ExitIpProbe.Type.MOBILE, ExitIpProbe.classify(true, false))
        assertEquals(75, ExitIpProbe.score(ExitIpProbe.Type.HOSTING, false, false, false))
        assertEquals(30, ExitIpProbe.score(ExitIpProbe.Type.RESIDENTIAL, false, false, true))
        assertEquals(20, ExitIpProbe.score(ExitIpProbe.Type.RESIDENTIAL, false, false, false, 80))
        assertNull(ExitIpProbe.score(ExitIpProbe.Type.HOSTING, null, false, false))
    }
    @Test fun parseCompleteAndMissingFields() {
        val full = ExitIpProbe.parse(JSONObject("""{"ip":"1.1.1.1","location":{"country_code":"au"},"isp":{"org":"Example","asn":"AS1"},"risk":{"is_mobile":false,"is_datacenter":true,"is_vpn":false,"is_proxy":false,"is_tor":false,"risk_score":0}}"""))
        assertEquals("AU", full.country)
        assertEquals("Example", full.organization)
        assertEquals(ExitIpProbe.Type.HOSTING, full.type)
        assertEquals(75, full.score)
        val absent = ExitIpProbe.parse(JSONObject("""{"ip":"2001:db8::1","risk":{"is_mobile":"false","is_datacenter":false}}"""))
        assertEquals(ExitIpProbe.Type.UNKNOWN, absent.type)
        assertNull(absent.score)
        assertNull(absent.country)
        val ipv4 = ExitIpProbe.parse(JSONObject("""{"ip":"203.0.113.1"}"""))
        assertNull(ipv4.score)
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonIp() { ExitIpProbe.parse(JSONObject("""{"ip":"999.1.1.1"}""")) }
}
