package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The dollar balance comes from *800# (+ PIN + "1"); *801# is the shilling wallet (1.4.8 bug). */
class BalanceDollarCodeTest {

    @Test
    fun defaultBalanceCodeIsTheDollarOne() {
        assertEquals("*800#", SecurePrefs.DEFAULT_BALANCE_STEPS)
        assertNotEquals(SecurePrefs.SHILLING_BALANCE_STEPS, SecurePrefs.DEFAULT_BALANCE_STEPS)
    }
}
