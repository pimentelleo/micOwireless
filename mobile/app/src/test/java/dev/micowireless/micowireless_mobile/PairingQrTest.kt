package dev.micowireless.micowireless_mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingQrTest {

    @Test
    fun parse_acceptsValidSecureAndInsecurePayloads() {
        val secure = PairingQr.parse("micowireless://pair?ip=192.168.1.42&port=49000&code=ABCD2345&secure=1")
        assertNotNull(secure)
        assertEquals("192.168.1.42", secure!!.ip)
        assertEquals(49000, secure.port)
        assertEquals("ABCD2345", secure.pairCode)
        assertTrue(secure.secureMode)
        assertEquals("", secure.hostId)
        assertEquals("", secure.hostName)

        val withIdentity = PairingQr.parse(
            "micowireless://pair?ip=192.168.42.10&port=49000&code=ABCD2345&secure=1&id=0123456789ABCDEF0123456789ABCDEF&name=Studio+PC",
        )
        assertNotNull(withIdentity)
        assertEquals("0123456789abcdef0123456789abcdef", withIdentity!!.hostId)
        assertEquals("Studio PC", withIdentity.hostName)

        val insecure = PairingQr.parse("micowireless://pair?ip=10.0.0.8&port=49500&code=&secure=0")
        assertNotNull(insecure)
        assertEquals("10.0.0.8", insecure!!.ip)
        assertEquals(49500, insecure.port)
        assertEquals("", insecure.pairCode)
        assertFalse(insecure.secureMode)

        val identityOnly = PairingQr.parse(
            "micowireless://pair?id=0123456789ABCDEF0123456789ABCDEF&name=Studio+PC&port=49000&code=ABCD2345&secure=1",
        )
        assertNotNull(identityOnly)
        assertEquals("", identityOnly!!.ip)
        assertEquals("0123456789abcdef0123456789abcdef", identityOnly.hostId)
        assertEquals("Studio PC", identityOnly.hostName)
        assertEquals(49000, identityOnly.port)
        assertEquals("ABCD2345", identityOnly.pairCode)
        assertTrue(identityOnly.secureMode)

        val encoded = PairingQr.parse("micowireless://pair?ip=192.168.0.10&port=49000&code=AB%2B12345&secure=true")
        assertNotNull(encoded)
        assertEquals("AB+12345", encoded!!.pairCode)
        assertTrue(encoded.secureMode)
    }

    @Test
    fun parse_rejectsInvalidSchemeIpPortOrShortCode() {
        assertNull(PairingQr.parse("https://example.com?ip=192.168.1.1&port=49000&code=ABCDEF12&secure=1"))
        assertNull(PairingQr.parse("micowireless://other?ip=192.168.1.1&port=49000&code=ABCDEF12&secure=1"))
        assertNull(PairingQr.parse("micowireless://pair?ip=999.1.1.1&port=49000&code=ABCDEF12&secure=1"))
        assertNull(PairingQr.parse("micowireless://pair?port=49000&code=ABCDEF12&secure=1"))
        assertNull(PairingQr.parse("micowireless://pair?ip=192.168.1.1&port=65535&code=ABCDEF12&secure=1"))
        assertNull(PairingQr.parse("micowireless://pair?ip=192.168.1.1&port=49000&code=12345&secure=1"))
        assertNull(PairingQr.parse("not a uri at all"))
    }
}
