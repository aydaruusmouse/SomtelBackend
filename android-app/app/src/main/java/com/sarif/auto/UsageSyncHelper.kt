package com.sarif.auto

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Uploads [UsageStatsStore] to the license server (login / dashboard / logout). */
object UsageSyncHelper {

    private const val TAG = "SarifUsage"

    /**
     * Uploads pending month stats when [bearerToken] is present.
     * Does not count Active days — those are recorded only while the monitor is running.
     * Safe to call on login, dashboard open, and logout.
     */
    suspend fun trySync(context: Context, bearerToken: String?) = withContext(Dispatchers.IO) {
        val token = bearerToken?.trim().orEmpty()
        if (token.isEmpty()) {
            Log.d(TAG, "usage sync skipped: no bearer token")
            return@withContext
        }
        val store = UsageStatsStore(context)
        val months = store.monthsPendingSync()
        if (months.isEmpty()) {
            Log.d(TAG, "usage sync skipped: no local month stats yet")
            return@withContext
        }
        val payload = months.map {
            AuthApi.MonthUsagePayload(
                period = it.period,
                daysActive = it.daysActive,
                transferCount = it.transferCount,
                transferSum = it.transferSum.toPlainString(),
            )
        }
        try {
            AuthApi.syncUsage(
                BuildConfig.LICENSE_API_BASE_URL,
                token,
                SecurePrefs(context).getOrCreateDeviceId(),
                payload,
                appVersion = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
            )
            store.markSyncedAfterUpload(months.map { it.period })
            Log.i(
                TAG,
                "usage sync ok v${BuildConfig.VERSION_NAME} months=${months.size} " +
                    months.joinToString { "${it.period}:days=${it.daysActive},xfer=${it.transferCount}" }
            )
        } catch (e: Exception) {
            Log.w(TAG, "usage sync failed: ${e.message}", e)
        }
    }
}
