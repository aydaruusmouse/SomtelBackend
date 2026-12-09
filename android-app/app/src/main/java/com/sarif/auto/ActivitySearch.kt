package com.sarif.auto

import android.content.Context
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Activity tab search: every word must match. A number like "0.5" / "$0.50" matches the amount
 * exactly; a date like "15 Oct", "2026-10-15", "15/10" or "today" matches the day; a long number
 * matches the Tixraac / Tix; anything else matches the card text.
 */
object ActivitySearch {

    fun filter(context: Context, entries: List<UssdLogEntry>, query: String): List<UssdLogEntry> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return entries
        val today = LocalDate.now()
        return entries.filter { e ->
            val haystack = haystack(e, ServedRequestsAdapter.formatEntryTime(context, e.timeMs), today)
            tokens.all { matches(it, e.amountPlain, haystack) }
        }
    }

    internal fun tokenize(query: String): List<String> =
        query.lowercase().split(Regex("""\s+""")).map { it.trim() }.filter { it.isNotEmpty() }

    /** All searchable text for one entry, lower-case, including several date spellings. */
    internal fun haystack(e: UssdLogEntry, shownTime: String, today: LocalDate): String {
        val day = Instant.ofEpochMilli(e.timeMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val dates = buildList {
            add(shownTime)
            add(day.toString()) // 2026-10-15
            add(day.format(DateTimeFormatter.ofPattern("d/M/yyyy")))
            add(day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")))
            add(day.format(DateTimeFormatter.ofPattern("d-M-yyyy")))
            add(day.format(DateTimeFormatter.ofPattern("d.M.yyyy")))
            if (day == today) add("today")
            if (day == today.minusDays(1)) add("yesterday")
        }
        return (listOf(e.title, e.summary, e.where, e.detail, e.tix, e.to, "$" + e.amountPlain) + dates)
            .joinToString("\n")
            .lowercase()
    }

    internal fun matches(token: String, amountPlain: String, haystack: String): Boolean {
        val money = token.removePrefix("$").replace(',', '.')
        val isAmount = Regex("""\d{1,4}(\.\d{1,2})?|\.\d{1,2}""").matches(money)
        if (isAmount && (token.startsWith("$") || money.contains('.'))) {
            // "0.5", "$0.50", "$1" → exact amount.
            val q = money.toBigDecimalOrNull() ?: return false
            val a = amountPlain.replace(',', '.').toBigDecimalOrNull() ?: return false
            return q.compareTo(a) == 0
        }
        return haystack.contains(token)
    }
}
