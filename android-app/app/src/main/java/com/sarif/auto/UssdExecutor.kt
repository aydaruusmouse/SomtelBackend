package com.sarif.auto

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed class UssdResult {
    data class Message(val text: String) : UssdResult()
    data class Failure(val code: Int, val message: String?) : UssdResult()

    companion object {
        /** No callback from modem/RIL within the configured Telephony USSD callback timeout. */
        const val FAILURE_USSD_TIMEOUT = -3
        /** Could not launch system phone USSD UI. */
        const val FAILURE_USSD_LAUNCH = -4
    }
}

/**
 * Sends USSD strings one after another on the same subscription.
 * Note: Many networks do not treat follow-up API calls as the same interactive session;
 * if this fails, you may need a single stacked USSD string or an Accessibility-based flow.
 */
class UssdExecutor(
    context: Context,
    private val subscriptionId: Int
) {
    val appContext: Context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())

    private fun logStepMeta(index: Int, total: Int, ussd: String) {
        val kind = when {
            ussd.startsWith("*") || ussd.startsWith("#") -> "code"
            ussd.all { it.isDigit() } -> "digits"
            else -> "other"
        }
        Log.d(TAG, "USSD step ${index + 1}/$total kind=$kind len=${ussd.length} subId=$subscriptionId")
    }

    private fun telephonyForSub(): TelephonyManager {
        val tm = appContext.getSystemService(TelephonyManager::class.java)
        return if (subscriptionId >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            tm.createForSubscriptionId(subscriptionId)
        } else {
            tm
        }
    }

    @RequiresPermission(android.Manifest.permission.CALL_PHONE)
    suspend fun sendChain(
        steps: List<String>,
        betweenStepsMs: Long = 0L
    ): List<UssdResult> = withContext(Dispatchers.Main) {
        val out = mutableListOf<UssdResult>()
        val nonEmpty = steps.map { normalizeUssdCode(it) }.filter { it.isNotEmpty() }
        Log.d(TAG, "sendChain: ${nonEmpty.size} step(s), subId=$subscriptionId")
        nonEmpty.forEachIndexed { index, trimmed ->
            logStepMeta(index, nonEmpty.size, trimmed)
            out.add(sendOne(trimmed))
            val last = out.last()
            if (last is UssdResult.Failure) return@withContext out
            if (betweenStepsMs > 0 && index < nonEmpty.lastIndex) {
                delay(betweenStepsMs)
            }
        }
        out
    }

    @RequiresPermission(android.Manifest.permission.CALL_PHONE)
    suspend fun sendOneStep(ussd: String): UssdResult = withContext(Dispatchers.Main) {
        val t = normalizeUssdCode(ussd)
        logStepMeta(0, 1, t)
        sendOne(t)
    }

    /**
     * Opens the phone stack USSD / MMI popup via [Intent.ACTION_CALL].
     *
     * Clears any lingering USSD/MMI overlay first, yields Suge focus, then dials.
     * Never use [TelecomManager.placeCall] for `*800#` — Samsung treats that as a voice call.
     * Never attach [TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE] for USSD — on dual-SIM Samsung that
     * also routes through the call UI and ends as "Connection problem or invalid MMI code."
     * Prefer OEM slot / subscription extras so the dialer still picks the configured SIM.
     */
    @RequiresPermission(android.Manifest.permission.CALL_PHONE)
    suspend fun launchSystemUssdPopup(ussd: String): Boolean {
        val t = normalizeUssdCode(ussd)
        if (t.isEmpty()) return false
        if (!t.contains('*') && !t.contains('#')) {
            Log.w(TAG, "USSD popup reject: not an MMI/USSD code len=${t.length}")
            return false
        }
        // Back-to-back sessions: keep ≥1 s after the last one closed. A lone transfer never waits.
        val sinceEnd = android.os.SystemClock.elapsedRealtime() - lastSessionEndElapsed
        if (lastSessionEndElapsed > 0L && sinceEnd < MIN_GAP_AFTER_SESSION_MS) {
            val wait = MIN_GAP_AFTER_SESSION_MS - sinceEnd
            Log.d(TAG, "USSD popup: ${sinceEnd}ms since last session — wait ${wait}ms (carrier gap)")
            delay(wait)
        }
        // Clear stuck OK / Cancel / MMI before dialing — only when something is actually up.
        if (UssdAccessibilityService.hasLingeringOverlay(appContext)) {
            val cleared = UssdAccessibilityService.dismissUntilClear(appContext)
            if (!cleared) {
                Log.w(TAG, "USSD popup: overlay still lingering — recover once more before dial")
                UssdAccessibilityService.recoverStaleUssdSession(appContext, backPresses = 2, gapMs = 250L)
                delay(250)
            } else {
                delay(180)
            }
        }
        // Uri.encode turns trailing # into %23 — required so the dialer treats this as MMI/USSD.
        val uri = Uri.parse("tel:${Uri.encode(t)}")
        val subInfo = readSubscriptionInfo(subscriptionId)
        val slot = subInfo?.simSlotIndex ?: -1
        // "Ask always" / other default SIM: if the phone shows its SIM picker, tap the configured SIM.
        armSimPicker(subInfo)
        return try {
            YieldFocusForUssd.yieldAndSettle(120L)
            // The configured SIM is not the phone's default calling SIM (other SIM or "Ask always"):
            // place the call through Telecom with that SIM's account so the phone cannot pick another.
            if (subscriptionId >= 0 && defaultVoiceSubId() != subscriptionId && placeCallOnSim(uri)) {
                Log.d(TAG, "USSD popup placeCall on forced SIM subId=$subscriptionId slot=$slot")
                return true
            }
            val intent = Intent(Intent.ACTION_CALL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Dual-SIM hint only — do not put PhoneAccountHandle (breaks USSD→MMI on Samsung).
                if (slot >= 0) {
                    putExtra("com.android.phone.extra.slot", slot)
                    putExtra("slot", slot)
                    putExtra("simSlot", slot)
                    putExtra("com.android.phone.force.slot", slot)
                }
                if (subscriptionId >= 0) {
                    putExtra("subscription", subscriptionId)
                    putExtra("android.telephony.extra.SUBSCRIPTION_INDEX", subscriptionId)
                }
            }
            appContext.startActivity(intent)
            Log.d(
                TAG,
                "USSD popup ACTION_CALL ok len=${t.length} subId=$subscriptionId slot=$slot uri=${uri.toString().replace(Regex("""(\*[^*]*\*[^*]*\*[^*]*)\*\d+%23$"""), "$1*****%23")}"
            )
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "USSD popup launch denied", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "USSD popup launch error", e)
            false
        }
    }

    /** Phone's default calling SIM; -1 when it is "Ask always" or unknown. */
    private fun defaultVoiceSubId(): Int = try {
        SubscriptionManager.getDefaultVoiceSubscriptionId()
    } catch (_: Exception) {
        -1
    }

    /** Calling account of [subscriptionId], or null when the phone does not say which one it is. */
    private fun phoneAccountForSub(): android.telecom.PhoneAccountHandle? {
        val telecom = appContext.getSystemService(android.telecom.TelecomManager::class.java) ?: return null
        val tm = appContext.getSystemService(TelephonyManager::class.java) ?: return null
        return try {
            val accounts = telecom.callCapablePhoneAccounts
            accounts.firstOrNull { h ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    tm.getSubscriptionId(h) == subscriptionId
                } else {
                    h.id == subscriptionId.toString() ||
                        readSubscriptionInfo(subscriptionId)?.iccId?.let { h.id.startsWith(it) } == true
                }
            }
        } catch (_: SecurityException) {
            null
        }
    }

    /** TelecomManager.placeCall with the configured SIM's account. False when it can't be done. */
    private fun placeCallOnSim(uri: Uri): Boolean {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return false
        val handle = phoneAccountForSub() ?: return false
        val telecom = appContext.getSystemService(android.telecom.TelecomManager::class.java) ?: return false
        return try {
            telecom.placeCall(uri, android.os.Bundle().apply {
                putParcelable(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
            })
            true
        } catch (e: Exception) {
            Log.w(TAG, "placeCall on forced SIM failed — fall back to ACTION_CALL", e)
            false
        }
    }

    /** Names of the configured SIM and of the phone's other SIMs, for [UssdAccessibilityService.armSimPick]. */
    private fun armSimPicker(target: android.telephony.SubscriptionInfo?) {
        if (target == null) return
        fun labels(i: android.telephony.SubscriptionInfo) = listOfNotNull(
            i.displayName?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            "SIM ${i.simSlotIndex + 1}",
            "SIM${i.simSlotIndex + 1}",
        )
        val others = try {
            appContext.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList
                .orEmpty().filter { it.subscriptionId != target.subscriptionId }.flatMap { labels(it) }
        } catch (_: SecurityException) {
            emptyList()
        }
        UssdAccessibilityService.armSimPick(labels(target), others)
    }

    private fun readSubscriptionInfo(subId: Int): android.telephony.SubscriptionInfo? {
        if (subId < 0) return null
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val sm = appContext.getSystemService(SubscriptionManager::class.java) ?: return null
        return try {
            sm.activeSubscriptionInfoList?.firstOrNull { it.subscriptionId == subId }
        } catch (_: SecurityException) {
            null
        }
    }

    @RequiresPermission(android.Manifest.permission.CALL_PHONE)
    private suspend fun sendOne(ussd: String): UssdResult =
        withTimeoutOrNull(UssdPinBridge.ussdTimings.telephonyCallbackTimeoutMs) {
            suspendCancellableCoroutine { cont ->
                val tm = telephonyForSub()
                try {
                    tm.sendUssdRequest(
                        ussd,
                        object : TelephonyManager.UssdResponseCallback() {
                            override fun onReceiveUssdResponse(
                                telephonyManager: TelephonyManager,
                                request: String,
                                response: CharSequence?
                            ) {
                                if (cont.isActive) {
                                    val text = response?.toString().orEmpty()
                                    Log.d(TAG, "USSD response ok len=${text.length} preview=${text.take(160)}")
                                    cont.resume(UssdResult.Message(text))
                                }
                            }

                            override fun onReceiveUssdResponseFailed(
                                telephonyManager: TelephonyManager,
                                request: String?,
                                failureCode: Int
                            ) {
                                if (cont.isActive) {
                                    Log.w(
                                        TAG,
                                        "USSD failed failureCode=$failureCode " +
                                            "requestLen=${request?.length ?: 0} (${ussdFailureHint(failureCode)})"
                                    )
                                    cont.resume(UssdResult.Failure(failureCode, null))
                                }
                            }
                        },
                        handler
                    )
                } catch (e: SecurityException) {
                    Log.e(TAG, "USSD SecurityException", e)
                    if (cont.isActive) cont.resume(UssdResult.Failure(-1, e.message))
                } catch (e: Exception) {
                    Log.e(TAG, "USSD error", e)
                    if (cont.isActive) cont.resume(UssdResult.Failure(-2, e.message))
                }
            }
        } ?: run {
            Log.e(TAG, "USSD no response after ${UssdPinBridge.ussdTimings.telephonyCallbackTimeoutMs}ms (len=${ussd.length})")
            UssdResult.Failure(UssdResult.FAILURE_USSD_TIMEOUT, "timeout")
        }

    companion object {
        private const val TAG = "SarifAuto"

        /** Somtel rejects a new USSD sent right after the last one ("Error occurred (546)…"). */
        private const val MIN_GAP_AFTER_SESSION_MS = 1_000L

        @Volatile
        private var lastSessionEndElapsed = 0L

        /** Call when a transfer's USSD session has closed; the next dial keeps [MIN_GAP_AFTER_SESSION_MS]. */
        fun markSessionEnded() {
            lastSessionEndElapsed = android.os.SystemClock.elapsedRealtime()
        }


        /**
         * Strip bidi marks / fullwidth * # / interior spaces so the dialer sees a valid MMI string.
         * Garbage Unicode here is a common source of "invalid MMI code".
         */
        fun normalizeUssdCode(raw: String): String {
            return raw.trim()
                .trimStart {
                    it == '\u200E' || it == '\u200F' || it == '\u202A' || it == '\u202B' ||
                        it == '\u2066' || it == '\u2067' || it == '\u2068' || it == '\u2069'
                }
                .replace('\uFF0A', '*')
                .replace('\u2217', '*')
                .replace('\uFF03', '#')
                .filter { !it.isWhitespace() }
        }

        /**
         * [failureCode] is from [TelephonyManager.UssdResponseCallback.onReceiveUssdResponseFailed].
         * -1 is commonly USSD_RETURN_FAILURE: network/modem rejected the string (wrong format,
         * no coverage, USSD busy, or carrier blocks API-initiated USSD on this code).
         */
        private fun ussdFailureHint(failureCode: Int): String = when (failureCode) {
            TelephonyManager.USSD_RETURN_FAILURE ->
                "USSD_RETURN_FAILURE: wrong format, no signal, session busy, or carrier blocked API USSD"
            UssdResult.FAILURE_USSD_TIMEOUT -> "no modem callback within timeout"
            1 -> "USSD_ERROR_SERVICE_UNAVAILABLE (if supported on this API)"
            2 -> "USSD_ERROR_CONNECTION_LOST (if supported on this API)"
            else -> "see TelephonyManager / modem docs for code=$failureCode"
        }
    }
}
