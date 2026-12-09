package com.sarif.auto

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Per-day counters for the evening summary notification ("Today: 12 deposits, $9.50 sent, 0 failed").
 * Kept apart from [UssdLogStore] (only the last 50 entries) so a busy day is counted in full.
 */
class DailySummaryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class Day(
        val deposits: Int,
        val depositSum: BigDecimal,
        val sent: Int,
        val sentSum: BigDecimal,
        val failed: Int,
        val bounced: Int,
        val unconfirmed: Int,
        /** SMS-triggered transfers timed from deposit SMS to confirmed send. */
        val speedCount: Int = 0,
        val speedTotalMs: Long = 0L,
        val fastestMs: Long = 0L,
    ) {
        val avgSpeedMs: Long
            get() = if (speedCount > 0) speedTotalMs / speedCount else 0L

        val isEmpty: Boolean
            get() = deposits == 0 && sent == 0 && failed == 0 && bounced == 0 && unconfirmed == 0
    }

    fun recordDeposit(amount: BigDecimal, atMs: Long = System.currentTimeMillis()) =
        bump(atMs) { it.put(K_DEP, it.optInt(K_DEP) + 1).put(K_DEP_SUM, add(it, K_DEP_SUM, amount)) }

    fun recordSent(amount: BigDecimal, atMs: Long = System.currentTimeMillis()) =
        bump(atMs) { it.put(K_SENT, it.optInt(K_SENT) + 1).put(K_SENT_SUM, add(it, K_SENT_SUM, amount)) }

    fun recordFailed(atMs: Long = System.currentTimeMillis()) =
        bump(atMs) { it.put(K_FAIL, it.optInt(K_FAIL) + 1) }

    fun recordBounced(atMs: Long = System.currentTimeMillis()) =
        bump(atMs) { it.put(K_BOUNCE, it.optInt(K_BOUNCE) + 1) }

    fun recordUnconfirmed(atMs: Long = System.currentTimeMillis()) =
        bump(atMs) { it.put(K_UNCONF, it.optInt(K_UNCONF) + 1) }

    /** Deposit SMS → transfer confirmed, for "Avg SMS → sent" on Home and in the summary. */
    fun recordSpeed(ms: Long, atMs: Long = System.currentTimeMillis()) {
        if (ms <= 0L) return
        bump(atMs) {
            val min = it.optLong(K_SPD_MIN, 0L)
            it.put(K_SPD_N, it.optInt(K_SPD_N) + 1)
                .put(K_SPD_SUM, it.optLong(K_SPD_SUM) + ms)
                .put(K_SPD_MIN, if (min == 0L) ms else minOf(min, ms))
        }
    }

    /** A late 898 receipt confirmed an earlier unconfirmed transfer (it is counted as sent separately). */
    fun resolveUnconfirmed(atMs: Long) =
        bump(atMs) { it.put(K_UNCONF, (it.optInt(K_UNCONF) - 1).coerceAtLeast(0)) }

    fun day(date: LocalDate): Day {
        val o = load(key(date))
        return Day(
            deposits = o.optInt(K_DEP),
            depositSum = o.optString(K_DEP_SUM, "0").toBigDecimalOrNull() ?: BigDecimal.ZERO,
            sent = o.optInt(K_SENT),
            sentSum = o.optString(K_SENT_SUM, "0").toBigDecimalOrNull() ?: BigDecimal.ZERO,
            failed = o.optInt(K_FAIL),
            bounced = o.optInt(K_BOUNCE),
            unconfirmed = o.optInt(K_UNCONF),
            speedCount = o.optInt(K_SPD_N),
            speedTotalMs = o.optLong(K_SPD_SUM),
            fastestMs = o.optLong(K_SPD_MIN),
        )
    }

    private fun add(o: JSONObject, k: String, amount: BigDecimal): String =
        ((o.optString(k, "0").toBigDecimalOrNull() ?: BigDecimal.ZERO) + amount).toPlainString()

    private fun bump(atMs: Long, change: (JSONObject) -> Unit) = synchronized(LOCK) {
        val date = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(atMs), ZoneId.systemDefault()).toLocalDate()
        val k = key(date)
        val o = load(k)
        change(o)
        val edit = prefs.edit().putString(k, o.toString())
        // Keep about three months of days.
        val oldest = key(date.minusDays(KEEP_DAYS))
        prefs.all.keys.filter { it.startsWith(DAY_PREFIX) && it < oldest }.forEach { edit.remove(it) }
        edit.apply()
    }

    private fun load(k: String): JSONObject =
        prefs.getString(k, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun key(date: LocalDate) = DAY_PREFIX + date.toString()

    companion object {
        private const val PREFS = "sarif_daily_summary"
        private const val DAY_PREFIX = "d_"
        /** Days the dashboard report can go back (date picker range). */
        const val KEEP_DAYS = 92L
        private const val K_DEP = "dep"
        private const val K_DEP_SUM = "depSum"
        private const val K_SENT = "sent"
        private const val K_SENT_SUM = "sentSum"
        private const val K_FAIL = "fail"
        private const val K_BOUNCE = "bounce"
        private const val K_UNCONF = "unconf"
        private const val K_SPD_N = "spdN"
        private const val K_SPD_SUM = "spdSum"
        private const val K_SPD_MIN = "spdMin"
        private val LOCK = Any()
    }
}

/** Schedules and shows the evening summary. Rescheduled on every app start and after each run. */
object DailySummary {
    private const val TAG = "SarifSummary"
    private const val CHANNEL_ID = "sarif_daily_summary"
    private const val NOTIFY_ID = 2001
    private const val REQUEST_CODE = 2001
    /** Evening summary time (local). */
    private val SUMMARY_TIME: LocalTime = LocalTime.of(21, 0)

    fun schedule(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val now = ZonedDateTime.now()
        var next = now.with(SUMMARY_TIME).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        // Inexact (no exact-alarm permission needed); fires within a few minutes of 21:00, also in Doze.
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), pendingIntent(app))
        Log.d(TAG, "next daily summary at $next")
    }

    fun show(context: Context, date: LocalDate = LocalDate.now()) {
        val app = context.applicationContext
        val d = DailySummaryStore(app).day(date)
        if (d.isEmpty) {
            Log.d(TAG, "no activity on $date — no summary")
            return
        }
        val title = app.getString(R.string.daily_summary_title)
        val text = buildText(app, d)
        val nm = app.getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                app.getString(R.string.daily_summary_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(app, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(app).notify(NOTIFY_ID, n)
            Log.i(TAG, "daily summary shown: $text")
        } catch (e: SecurityException) {
            Log.w(TAG, "daily summary: notification permission missing", e)
        }
    }

    private fun buildText(context: Context, d: DailySummaryStore.Day): String {
        val parts = mutableListOf(
            context.getString(R.string.daily_summary_deposits, d.deposits, money(d.depositSum)),
            context.getString(R.string.daily_summary_sent, money(d.sentSum), d.sent),
        )
        if (d.bounced > 0) parts.add(context.getString(R.string.daily_summary_bounced, d.bounced))
        if (d.unconfirmed > 0) parts.add(context.getString(R.string.daily_summary_unconfirmed, d.unconfirmed))
        if (d.speedCount > 0) parts.add(context.getString(R.string.daily_summary_speed, formatSeconds(d.avgSpeedMs)))
        return context.getString(R.string.daily_summary_prefix) + " " + parts.joinToString(" · ")
    }

    /** 24300 → "24s", 95000 → "1m 35s". */
    fun formatSeconds(ms: Long): String {
        val s = ((ms + 500) / 1000).coerceAtLeast(1)
        return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
    }

    private fun money(v: BigDecimal): String = "$" + v.setScale(2, java.math.RoundingMode.DOWN).toPlainString()

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, DailySummaryReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

class DailySummaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DailySummary.show(context)
        DailySummary.schedule(context)
    }
}
