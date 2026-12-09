package com.sarif.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Phone restarted (or the app was updated): start the monitor again if the user had it running,
 * in the same mode (SMS trigger / auto loop come from settings). Never starts it on its own
 * otherwise, and only with a valid session + license, PIN and recipient — same gates as Start.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        val app = context.applicationContext
        DailySummary.schedule(app)
        LicenseExpiryReminder.check(app)
        LicenseExpiryReminder.schedule(app)
        val prefs = SecurePrefs(app)
        if (!prefs.monitorShouldRun) {
            Log.i(TAG, "$action: monitor was off — not starting")
            return
        }
        val reason = when {
            !prefs.mayRunAutomation -> "session/license invalid"
            prefs.pin.isBlank() -> "no PIN"
            prefs.activeTransferProblem != null -> "transfer method not ready (${prefs.transferMethod})"
            prefs.useAccessibilityUssdPin && !UssdAccessibilityService.isEnabled(app) -> "accessibility off"
            else -> null
        }
        if (reason != null) {
            Log.w(TAG, "$action: monitor not restarted — $reason")
            return
        }
        try {
            BalanceMonitorService.start(app)
            Log.i(TAG, "$action: monitor restarted (smsMode=${prefs.smsTriggerEnabled})")
        } catch (e: Exception) {
            Log.w(TAG, "$action: monitor restart failed: ${e.message}", e)
        }
    }

    private companion object {
        const val TAG = "SarifBoot"
    }
}
