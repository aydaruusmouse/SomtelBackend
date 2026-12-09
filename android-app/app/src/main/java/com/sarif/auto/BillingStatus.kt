package com.sarif.auto

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Renewal settings from the portal (cached from `/billing`) and the one-line license status used by
 * the dashboard, the reminder notification and the Renew page.
 */
object BillingStatus {
    private const val PREFS = "sarif_billing"
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    enum class Level { OK, SOON, GRACE, STOPPED, NONE }

    data class Status(val level: Level, val text: String)

    fun saveSettings(context: Context, s: BillingApi.Settings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("remindDays", s.reminderDaysBefore)
            .putString("remindTime", s.reminderTime)
            .putFloat("rate", s.slshRate.toFloat())
            .putString("support", s.supportPhone)
            .putLong("savedAt", System.currentTimeMillis())
            .apply()
    }

    fun reminderDaysBefore(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("remindDays", 5)

    fun reminderTime(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("remindTime", "09:00") ?: "09:00"

    fun settingsAgeMs(context: Context): Long =
        System.currentTimeMillis() -
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("savedAt", 0L)

    fun date(ms: Long): String = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(ms))

    private fun daysUntil(ms: Long, now: Long): Int = ((ms - now + DAY_MS - 1) / DAY_MS).toInt().coerceAtLeast(0)

    fun current(context: Context, now: Long = System.currentTimeMillis()): Status {
        val prefs = SecurePrefs(context)
        val end = prefs.licenseExpiresAtMs
        if (end <= 0L) {
            return if (prefs.isLicenseActivated) Status(Level.OK, "Active — no end date")
            else Status(Level.NONE, "No active license — renew to start sending")
        }
        val stops = prefs.licenseStopsAtMs
        return when {
            now < end -> {
                val d = daysUntil(end, now)
                if (d <= reminderDaysBefore(context)) {
                    Status(Level.SOON, "Expires in $d day(s) — on ${date(end)}")
                } else {
                    Status(Level.OK, "Active until ${date(end)}")
                }
            }
            now < stops -> Status(
                Level.GRACE,
                "Expired on ${date(end)} — sending stops in ${daysUntil(stops, now)} day(s)",
            )
            else -> Status(Level.STOPPED, "Expired on ${date(end)} — sending stopped")
        }
    }
}
