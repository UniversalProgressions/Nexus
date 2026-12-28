package io.github.universalprogressions.nexus.phoneapi

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostGuardTest {
    @Test
    fun `accepts localhost and loopback with any port`() {
        assertTrue(isAllowedHostHeader("localhost"))
        assertTrue(isAllowedHostHeader("localhost:8719"))
        assertTrue(isAllowedHostHeader("127.0.0.1"))
        assertTrue(isAllowedHostHeader("127.0.0.1:52198"))
        assertTrue(isAllowedHostHeader(" 127.0.0.1:80 "))
    }

    @Test
    fun `rejects non localhost host headers`() {
        assertFalse(isAllowedHostHeader(null))
        assertFalse(isAllowedHostHeader(""))
        assertFalse(isAllowedHostHeader("evil.example"))
        assertFalse(isAllowedHostHeader("127.0.0.1.evil.example"))
        assertFalse(isAllowedHostHeader("192.168.1.20:8720"))
        assertFalse(isAllowedHostHeader("127.0.0.2"))
        assertFalse(isAllowedHostHeader("localhost.evil.example:80"))
    }
}
