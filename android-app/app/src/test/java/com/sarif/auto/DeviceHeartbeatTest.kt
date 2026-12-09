package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceHeartbeatTest {

    @Test
    fun masksPhoneAndAccountNumbers() {
        assertEquals(
            "Transfer to •••000 failed",
            DeviceHeartbeat.maskNumbers("Transfer to 252630000000 failed"),
        )
        assertEquals("Tix •••789", DeviceHeartbeat.maskNumbers("Tix 1234567789"))
    }

    @Test
    fun keepsShortNumbersAndAmounts() {
        assertEquals("Balance \$12.50 · step 3 of 4", DeviceHeartbeat.maskNumbers("Balance \$12.50 · step 3 of 4"))
        assertEquals("*800#", DeviceHeartbeat.maskNumbers("*800#"))
    }
}
