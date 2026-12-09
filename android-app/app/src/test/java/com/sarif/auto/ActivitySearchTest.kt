package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ActivitySearchTest {

    private val day = LocalDate.of(2026, 10, 15)
    private val entry = UssdLogEntry(
        id = 1L,
        timeMs = day.atTime(13, 55).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        transferred = true,
        amountPlain = "0.50",
        location = "",
        simLabel = "def",
        detail = "",
        title = "Transfer sent",
        summary = "\$0.50 sent to phone",
        tix = "Tixraac 16008375732 · Tix 16008377968",
    )

    private fun hit(query: String, today: LocalDate = day): Boolean {
        val hay = ActivitySearch.haystack(entry, "15 Oct 2026 · 13:55", today)
        return ActivitySearch.tokenize(query).all { ActivitySearch.matches(it, entry.amountPlain, hay) }
    }

    @Test fun amountMatchesExactlyInAnySpelling() {
        assertTrue(hit("0.5"))
        assertTrue(hit("\$0.50"))
        assertTrue(hit("0,50"))
        assertFalse(hit("0.05"))
        assertFalse(hit("\$5"))
    }

    @Test fun tixraacAndReceiptTixMatch() {
        assertTrue(hit("16008375732"))
        assertTrue(hit("8377968"))
        assertFalse(hit("16009999999"))
    }

    @Test fun datesMatch() {
        assertTrue(hit("2026-10-15"))
        assertTrue(hit("15/10/2026"))
        assertTrue(hit("15 oct"))
        assertTrue(hit("today"))
        assertTrue(hit("yesterday", today = day.plusDays(1)))
        assertFalse(hit("2026-10-14"))
    }

    @Test fun allWordsMustMatch() {
        assertTrue(hit("0.5 today"))
        assertFalse(hit("0.5 yesterday"))
    }

    @Test fun receiptTixExtracted() {
        val results = listOf(
            UssdResult.Message("PIN_SENT"),
            UssdResult.Message("<-ADEEGA SARIFKA- > Tix:16008377968, \$ 0.5 ayaad u dirtay NAME"),
        )
        assertEquals("16008377968", ActivityLogFormatter.extractReceiptTix(results))
        assertNull(ActivityLogFormatter.extractReceiptTix(listOf(UssdResult.Message("OK"))))
    }

    @Test fun secondsFormat() {
        assertEquals("24s", DailySummary.formatSeconds(24_300))
        assertEquals("1m 35s", DailySummary.formatSeconds(95_000))
    }
}
