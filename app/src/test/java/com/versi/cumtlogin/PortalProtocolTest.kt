package com.versi.cumtlogin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PortalProtocolTest {
    @Test
    fun ssidMatchingAcceptsOnlyCumtStu() {
        assertTrue(PortalProtocol.isTargetSsid("\"CUMT_Stu\""))
        assertTrue(PortalProtocol.isTargetSsid("CUMT_Stu"))
        assertTrue(PortalProtocol.isTargetSsid("cumtstu"))
        assertTrue(PortalProtocol.isTargetSsid("\"CUMT-Stu\""))

        assertFalse(PortalProtocol.isTargetSsid("\"CUMT_Tec\""))
        assertFalse(PortalProtocol.isTargetSsid("CUMT_Tec"))
        assertFalse(PortalProtocol.isTargetSsid("\"<unknown ssid>\""))
        assertFalse(PortalProtocol.isTargetSsid("HomeWifi_5G"))
        assertFalse(PortalProtocol.isTargetSsid(""))
        assertFalse(PortalProtocol.isTargetSsid(null))
        assertNull(PortalProtocol.normalizeSsid("<unknown ssid>"))
    }

    @Test
    fun jsonpParsingAndOnlineDetection() {
        val online = PortalProtocol.parseJsonp(""" campus_status({"result":1,"v4ip":"10.4.56.78"}); """)
        assertTrue(PortalProtocol.isOnline(online))
        assertEquals("10.4.56.78", online["v4ip"])

        val offline = PortalProtocol.parseJsonp("""{"result":0,"ss5":"10.4.12.34"}""")
        assertFalse(PortalProtocol.isOnline(offline))

        for (bad in listOf("<html>error</html>", """cb({"result":7})""", """cb({"result":1}); evil()""")) {
            try {
                PortalProtocol.parseJsonp(bad)
                fail("Expected PortalException for: $bad")
            } catch (_: PortalException) {
            }
        }
    }

    @Test
    fun clientInfoValidatesDrComAndCampusIpRange() {
        val page = "<!--Dr.COMWebLoginID_0.htm-->v4ip='10.4.12.34';olmac='12:34:56:ab:cd:ef';"
        val (ip, mac) = PortalProtocol.extractClientInfo(page, mapOf("result" to "0"))
        assertEquals("10.4.12.34", ip)
        assertEquals("123456abcdef", mac)

        val (fallbackIp, defaultMac) = PortalProtocol.extractClientInfo(
            "<!--Dr.COM-->",
            mapOf("result" to "0"),
            fallbackIpv4 = "10.4.56.78",
        )
        assertEquals("10.4.56.78", fallbackIp)
        assertEquals("000000000000", defaultMac)

        try {
            PortalProtocol.extractClientInfo("<!--Dr.COM-->v4ip='198.18.0.1';", mapOf("result" to "0"))
            fail("Expected PortalException for non-campus IP")
        } catch (e: PortalException) {
            assertFalse(e.retryable)
        }
    }

    @Test
    fun fastClientInfoSkipsExtraPageFetchWhenChkstatusHasCampusIp() {
        val fast = PortalProtocol.extractFastClientInfo(
            mapOf("result" to "0", "ss6" to "10.2.5.251", "v4ip" to "10.4.56.78", "olmac" to "12:34:56:ab:cd:ef"),
        )
        assertEquals("10.4.56.78" to "123456abcdef", fast)

        val fallback = PortalProtocol.extractFastClientInfo(
            mapOf("result" to "0", "ss6" to "10.2.5.251"),
            fallbackIpv4 = "10.4.56.78",
        )
        assertEquals("10.4.56.78" to "000000000000", fallback)

        assertNull(PortalProtocol.extractFastClientInfo(mapOf("result" to "0")))
        assertNull(PortalProtocol.extractFastClientInfo(mapOf("result" to "0", "ss6" to "10.2.5.251", "v4ip" to "198.18.0.1")))
    }

    @Test
    fun configJsonRoundTripMatchesDesktopSchema() {
        val cfg = PortalProtocol.validateConfig(" 20230001 ", "a&b+?\"\\中文 ", "中国电信")
        assertEquals("20230001@telecom", PortalProtocol.fullAccount(cfg))

        val encoded = PortalProtocol.encodeConfigJson(cfg)
        val decoded = PortalProtocol.decodeConfigJson(encoded)
        assertEquals(cfg, decoded)

        val explicit = PortalProtocol.validateConfig("20230001@cmcc", "secret", "中国电信")
        assertEquals("20230001@cmcc", PortalProtocol.fullAccount(explicit))
    }

    @Test
    fun urlEncodingPreservesSpecialPasswordCharacters() {
        val url = PortalProtocol.buildUrl(
            PortalProtocol.LOGIN_URL,
            linkedMapOf("user_password" to " a&b+?中文 "),
        )
        assertTrue(url.contains("user_password=%20a%26b%2B%3F%E4%B8%AD%E6%96%87%20"))
    }
}
