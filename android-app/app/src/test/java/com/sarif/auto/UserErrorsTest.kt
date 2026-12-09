package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserErrorsTest {

    private fun assertNoAddress(text: String) {
        val out = UserErrors.scrub(text)
        assertFalse("URL left in: $out", out.contains("://"))
        assertFalse("host left in: $out", Regex("""[a-z0-9-]+\.(com|net|so|app|io)""", RegexOption.IGNORE_CASE).containsMatchIn(out))
        assertFalse("IP left in: $out", Regex("""\d+\.\d+\.\d+\.\d+""").containsMatchIn(out))
    }

    @Test
    fun okHttpConnectMessagesLoseTheServerAddress() {
        assertNoAddress("Failed to connect to license.nasiye.com/203.0.113.7:443")
        assertNoAddress("Unable to resolve host \"api.nasiye.so\": No address associated with hostname")
        assertNoAddress("failed to connect to /10.0.2.2 (port 8001) from /10.0.2.16 (port 51234) after 10000ms")
        assertNoAddress("HTTP 502: <html>Bad gateway at https://license.example.com/api/v1/auth/login</html>")
    }

    @Test
    fun ordinaryMessagesAndAmountsStay() {
        assertEquals("Invalid credentials", UserErrors.scrub("Invalid credentials"))
        assertEquals("License expired", UserErrors.scrub("License expired"))
        assertTrue(UserErrors.scrub("Amount 1.50 is below the minimum").contains("1.50"))
    }

    @Test
    fun networkFailuresAreRecognisedThroughWrappers() {
        val wrapped = java.io.IOException("call failed", java.net.UnknownHostException("api.nasiye.so"))
        assertTrue(UserErrors.isNetwork(wrapped))
        assertFalse(UserErrors.isNetwork(java.io.IOException("HTTP 401")))
    }
}
