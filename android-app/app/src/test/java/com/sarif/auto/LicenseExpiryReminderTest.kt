package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LicenseExpiryReminderTest {
    private val hour = 60 * 60 * 1000L
    private val day = 24 * hour

    @Test
    fun noReminderWithMoreThanAWeekLeft() {
        assertNull(LicenseExpiryReminder.stepFor(8 * day))
        assertNull(LicenseExpiryReminder.stepFor(7 * day + hour))
    }

    @Test
    fun stepsByDaysLeft() {
        assertEquals(7, LicenseExpiryReminder.stepFor(7 * day))
        assertEquals(7, LicenseExpiryReminder.stepFor(4 * day))
        assertEquals(3, LicenseExpiryReminder.stepFor(3 * day))
        assertEquals(3, LicenseExpiryReminder.stepFor(day + hour))
        assertEquals(1, LicenseExpiryReminder.stepFor(day))
        assertEquals(1, LicenseExpiryReminder.stepFor(hour))
    }

    @Test
    fun expired() {
        assertEquals(0, LicenseExpiryReminder.stepFor(0L))
        assertEquals(0, LicenseExpiryReminder.stepFor(-day))
    }
}
