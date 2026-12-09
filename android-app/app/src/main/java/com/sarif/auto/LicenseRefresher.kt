package com.sarif.auto

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the license token in step with the portal. Before this the token from login was never
 * renewed: a new end date never reached the phone and a revoke only took effect when the token ran
 * out (up to 30 days later).
 *
 * Refreshes when the app opens (at most every [MIN_GAP_MS]), when the heartbeat reply shows a
 * different status / end date than this phone has, and before the token itself runs out. A server
 * "revoked / expired / not activated" answer stops the monitor and signs out. Offline or server
 * errors change nothing — the token keeps working offline until its own `exp`.
 */
object LicenseRefresher {
    private const val TAG = "SarifLicense"
    private const val MIN_GAP_MS = 10 * 60_000L
    /** Renew the token this long before its `exp` (TTL is 30 days on the server). */
    private const val RENEW_BEFORE_MS = 7 * 24 * 60 * 60_000L
    private const val RETRY_GAP_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    @Volatile private var lastAttemptAtMs = 0L

    /** App opened / daily check: refresh unless one ran recently (always when the token ends soon). */
    fun maybeRefresh(context: Context) {
        val prefs = SecurePrefs(context)
        val tokenEndsSoon = prefs.licenseTokenExpiresAtMs - System.currentTimeMillis() < RENEW_BEFORE_MS
        val recent = System.currentTimeMillis() - lastAttemptAtMs < MIN_GAP_MS
        if (recent && !tokenEndsSoon) return
        // Ending/expired token: retry often, but not on every screen redraw.
        if (System.currentTimeMillis() - lastAttemptAtMs < RETRY_GAP_MS) return
        refreshNow(context, reason = if (tokenEndsSoon) "token ends soon" else "app check")
    }

    /**
     * Heartbeat reply's view of the license. [expiresAtSec] 0 = no end date.
     * Refresh at once when it differs from what this phone has.
     */
    fun onServerLicenseState(context: Context, status: String, expiresAtSec: Long) {
        val prefs = SecurePrefs(context)
        val serverEndMs = expiresAtSec.coerceAtLeast(0L) * 1000L
        when {
            status != "ok" -> refreshNow(context, reason = "server says $status")
            serverEndMs != prefs.licenseExpiresAtMs -> refreshNow(context, reason = "end date changed on portal")
            else -> maybeRefresh(context)
        }
    }

    /** Ask the server now (License screen: after a key switch or to pick up an approved payment). */
    fun refreshNowFromUi(context: Context) = refreshNow(context, reason = "license screen")

    private fun refreshNow(context: Context, reason: String) {
        val app = context.applicationContext
        lastAttemptAtMs = System.currentTimeMillis()
        scope.launch { refresh(app, reason) }
    }

    private suspend fun refresh(context: Context, reason: String) = lock.withLock {
        val prefs = SecurePrefs(context)
        val token = prefs.licenseJwt ?: return@withLock
        val before = prefs.licenseExpiresAtMs
        val result = try {
            LicenseApi.refresh(BuildConfig.LICENSE_API_BASE_URL, token, prefs.getOrCreateDeviceId())
        } catch (e: Exception) {
            Log.w(TAG, "license refresh ($reason) failed, keeping current token: ${e.message}")
            return@withLock
        }
        when (result) {
            is LicenseApi.RefreshResult.Ok -> {
                if (!prefs.replaceLicenseJwt(result.token, result.jwtPublicKeyPem)) return@withLock
                val after = prefs.licenseExpiresAtMs
                Log.i(TAG, "license refreshed ($reason): end $before → $after")
                if (after != before) LicenseExpiryReminder.check(context)
            }
            is LicenseApi.RefreshResult.Rejected -> {
                val msg = result.message.lowercase()
                // Only the server's definite answers sign out — a bad/unknown token (401) or a
                // validation error is logged and left alone.
                val revoked = msg.contains("revoked")
                // "expired" no longer signs out: the customer stays in and renews from the app.
                val ended = revoked || msg.contains("not activated") ||
                    msg.contains("not found")
                if (result.code == 401 || !ended) {
                    Log.w(TAG, "license refresh ($reason) rejected ${result.code}: ${result.message}")
                    return@withLock
                }
                Log.w(TAG, "license ended on the server (${result.message}) — stopping and signing out")
                BalanceMonitorService.stopAutomation(context)
                prefs.clearLicenseState()
                LicenseExpiryReminder.notifyLicenseEnded(context, revoked)
            }
        }
    }
}
