package com.sarif.auto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Sound notifications: Nasiye turned ON / OFF (an unexpected OFF means transfers stopped), and the
 * selected SIM missing. Sounds follow the phone's notification sound; each channel can be changed
 * or muted in Android's notification settings.
 */
object MonitorAlerts {
    private const val TAG = "SarifAlerts"
    private const val CHANNEL_ID = "sarif_monitor_on_off"
    private const val ID_ON_OFF = 3001
    private const val ID_SIM = 3002
    private const val SIM_ALERT_EVERY_MS = 10 * 60 * 1000L
    @Volatile private var lastSimAlertAt = 0L

    fun on(context: Context) = post(
        context, ID_ON_OFF,
        context.getString(R.string.alert_monitor_on_title),
        context.getString(R.string.alert_monitor_on_text),
        timeoutMs = 15_000L,
    )

    fun off(context: Context) = post(
        context, ID_ON_OFF,
        context.getString(R.string.alert_monitor_off_title),
        context.getString(R.string.alert_monitor_off_text),
    )

    /** The saved SIM can't be used — nothing was dialed. At most every 10 minutes. */
    fun simProblem(context: Context, @androidx.annotation.StringRes reason: Int) {
        val now = SystemClock.elapsedRealtime()
        if (lastSimAlertAt != 0L && now - lastSimAlertAt < SIM_ALERT_EVERY_MS) return
        lastSimAlertAt = now
        post(context, ID_SIM, context.getString(R.string.alert_sim_title), context.getString(reason))
    }

    private fun post(context: Context, id: Int, title: String, text: String, timeoutMs: Long = 0L) {
        val app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, app.getString(R.string.alert_channel_name), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = app.getString(R.string.alert_channel_description)
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build(),
                    )
                    enableVibration(true)
                }
            )
        }
        val open = PendingIntent.getActivity(
            app, 0,
            Intent(app, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
        if (timeoutMs > 0) b.setTimeoutAfter(timeoutMs)
        try {
            NotificationManagerCompat.from(app).notify(id, b.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "notification permission missing", e)
        }
    }
}
