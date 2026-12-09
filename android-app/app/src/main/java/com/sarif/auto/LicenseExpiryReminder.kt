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
import java.text.SimpleDateFormat
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale

/**
 * Warns the customer before the license runs out: once at 7, 3 and 1 day(s) left, and once when
 * it has expired. Checked every morning (alarm) and on app start / boot. A renewed license has a
 * new expiry, so its reminders start over.
 */
object LicenseExpiryReminder {
    private const val TAG = "SarifLicense"
    private const val CHANNEL_ID = "sarif_license_expiry"
    private const val NOTIFY_ID = 2002
    private const val REQUEST_CODE = 2002
    private const val PREFS = "sarif_license_reminder"
    private const val K_EXPIRY = "expiry"
    private const val K_LAST_STEP = "lastStep"
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    /** Days-left steps that get a reminder; 0 = expired. */
    private val STEPS = intArrayOf(7, 3, 1, 0)
    private val CHECK_TIME: LocalTime = LocalTime.of(10, 0)

    fun schedule(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val now = ZonedDateTime.now()
        var next = now.with(CHECK_TIME).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), pendingIntent(app))
    }

    fun check(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val expiresAt = SecurePrefs(app).licenseExpiresAtMs
        if (expiresAt <= 0L) return
        val step = stepFor(expiresAt - nowMs) ?: return
        val state = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sameLicense = state.getLong(K_EXPIRY, 0L) == expiresAt
        // Steps only go down; never repeat one (or a bigger one) for the same expiry.
        if (sameLicense && state.getInt(K_LAST_STEP, Int.MAX_VALUE) <= step) return
        if (show(app, expiresAt, nowMs)) {
            state.edit().putLong(K_EXPIRY, expiresAt).putInt(K_LAST_STEP, step).apply()
        }
    }

    /** Smallest reminder step the remaining time falls into, or null when more than 7 days are left. */
    fun stepFor(remainingMs: Long): Int? {
        if (remainingMs <= 0L) return 0
        val daysLeft = ((remainingMs + DAY_MS - 1) / DAY_MS).toInt()
        return STEPS.filter { it > 0 && daysLeft <= it }.minOrNull()
    }

    /** The server revoked / ended the license and the app signed out ([LicenseRefresher]). */
    fun notifyLicenseEnded(context: Context, revoked: Boolean) {
        val app = context.applicationContext
        post(
            app,
            app.getString(if (revoked) R.string.license_revoked_title else R.string.license_expiry_title_expired),
            app.getString(R.string.license_ended_text),
        )
    }

    private fun show(app: Context, expiresAt: Long, nowMs: Long): Boolean {
        val remainingMs = expiresAt - nowMs
        val date = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(expiresAt))
        val title: String
        val text: String
        if (remainingMs <= 0L) {
            title = app.getString(R.string.license_expiry_title_expired)
            text = app.getString(R.string.license_expiry_text_expired, date)
        } else {
            val days = ((remainingMs + DAY_MS - 1) / DAY_MS).toInt()
            title = app.resources.getQuantityString(R.plurals.license_expiry_title_days, days, days)
            text = app.getString(R.string.license_expiry_text, date)
        }
        return post(app, title, text)
    }

    private fun post(app: Context, title: String, text: String): Boolean {
        app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                app.getString(R.string.license_expiry_channel),
                NotificationManager.IMPORTANCE_HIGH,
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
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(app).notify(NOTIFY_ID, n)
            Log.i(TAG, "license expiry reminder shown: $title")
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "license expiry reminder: notification permission missing", e)
            false
        }
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, LicenseExpiryReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

class LicenseExpiryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        LicenseRefresher.maybeRefresh(context)
        LicenseExpiryReminder.check(context)
        LicenseExpiryReminder.schedule(context)
    }
}
