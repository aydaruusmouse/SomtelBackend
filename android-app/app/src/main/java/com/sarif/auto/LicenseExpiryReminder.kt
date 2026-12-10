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
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Daily renewal reminder: from N days before the license end (portal setting) until sending stops
 * (end + grace days), once a day at the portal's reminder time. Tapping it opens the Renew page.
 */
object LicenseExpiryReminder {
    private const val TAG = "SarifLicense"
    private const val CHANNEL_ID = "sarif_license_expiry"
    private const val NOTIFY_ID = 2002
    private const val REQUEST_CODE = 2002
    private const val PREFS = "sarif_license_reminder"
    private const val K_LAST_DAY = "lastDay"
    private const val K_LAST_LEVEL = "lastLevel"

    private fun reminderTime(context: Context): LocalTime =
        runCatching { LocalTime.parse(BillingStatus.reminderTime(context)) }.getOrDefault(LocalTime.of(9, 0))

    fun schedule(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val now = ZonedDateTime.now()
        var next = now.with(reminderTime(app)).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), pendingIntent(app))
    }

    /** Shows today's reminder once when the license is ending soon, in grace, or stopped. */
    fun check(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        if (!SecurePrefs(app).isAccountSignedIn) return
        val status = BillingStatus.current(app, nowMs)
        if (status.level == BillingStatus.Level.OK) return
        val now = ZonedDateTime.now()
        val today = now.toLocalDate().toString()
        val state = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // A new state (ending soon -> expired -> stopped) is announced at once; the same state
        // repeats once a day at the portal's reminder time.
        val levelChanged = state.getString(K_LAST_LEVEL, null) != status.level.name
        if (!levelChanged) {
            if (now.toLocalTime().isBefore(reminderTime(app))) return
            if (state.getString(K_LAST_DAY, null) == today) return
        }
        val title = when (status.level) {
            BillingStatus.Level.SOON -> app.getString(R.string.renew_notify_title_soon)
            BillingStatus.Level.GRACE -> app.getString(R.string.renew_notify_title_grace)
            else -> app.getString(R.string.renew_notify_title_stopped)
        }
        if (post(app, title, status.text + " — " + app.getString(R.string.renew_notify_tap))) {
            state.edit().putString(K_LAST_DAY, today).putString(K_LAST_LEVEL, status.level.name).apply()
        }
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
            Intent(app, LicenseActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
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
