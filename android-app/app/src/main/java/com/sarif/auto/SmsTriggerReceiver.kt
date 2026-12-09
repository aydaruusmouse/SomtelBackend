package com.sarif.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

/**
 * Manifest-registered receiver for [Telephony.Sms.Intents.SMS_RECEIVED_ACTION].
 * Prefer the dynamically registered path in [BalanceMonitorService] while SMS mode is active;
 * this remains a backup when the process is alive.
 */
class SmsTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        Log.i(TAG, "manifest onReceive action=${intent?.action}")
        if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        SmsListenHelper.processSmsReceivedIntent(context, intent)
    }

    companion object {
        private const val TAG = "SarifSms"
    }
}
