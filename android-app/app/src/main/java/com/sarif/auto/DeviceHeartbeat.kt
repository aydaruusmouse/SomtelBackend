package com.sarif.auto

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * Reports this phone's status to the license server (portal "Devices" page): monitor on/off,
 * last balance, last transfer, today's totals, last error, accessibility and battery.
 *
 * Sent every [INTERVAL_MS] while the monitor runs, shortly after every Activity entry, as soon as
 * the network comes back, and once when the monitor stops. The server shows a phone as offline
 * when reports stop arriving. Transfers / errors made offline wait in [DeviceEventQueue] and go
 * up with the next report that gets through, with the app's warning/error log lines ([DeviceLogQueue],
 * numbers and PINs masked). Never sends PINs, recipient numbers or SMS text.
 */
object DeviceHeartbeat {

    private const val TAG = "SarifHeartbeat"
    private const val INTERVAL_MS = 3 * 60_000L
    /** Coalesce bursts (transfer + receipt + summary) into one report. */
    private const val KICK_DELAY_MS = 4_000L
    private const val MAX_ROUNDS = 25
    /**
     * Keep each report small: the server drops request bodies over ~16 KB (empty body → 422),
     * so a backlog goes up in several small reports instead of one big one.
     */
    private const val EVENTS_PER_REPORT = 25
    private const val LOGS_PER_REPORT = 30
    private const val MAX_BODY_CHARS = 12_000

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var loopJob: Job? = null
    @Volatile private var kickJob: Job? = null
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastOkAtMs = 0L
    /** Loop, kicks and reconnects can overlap — one upload at a time. */
    private val sendLock = Mutex()

    /** Called when the monitor starts; replaces any previous loop. */
    fun startLoop(context: Context) {
        val app = context.applicationContext
        if (loopJob == null) DeviceEventQueue(app).add("monitor_start")
        loopJob?.cancel()
        registerNetworkCallback(app)
        loopJob = ioScope.launch {
            while (isActive) {
                send(app, monitorRunning = true)
                delay(INTERVAL_MS)
            }
        }
    }

    /** Called when the monitor stops: last report says "stopped" so the portal doesn't show offline. */
    fun stopLoop(context: Context) {
        loopJob?.cancel()
        loopJob = null
        kickJob?.cancel()
        val app = context.applicationContext
        unregisterNetworkCallback(app)
        DeviceEventQueue(app).add("monitor_stop")
        ioScope.launch { send(app, monitorRunning = false) }
    }

    /** Network back after being offline → report now instead of waiting for the next tick. */
    private fun registerNetworkCallback(app: Context) {
        if (networkCallback != null) return
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Also fires right after registering; skip when we just reported.
                if (System.currentTimeMillis() - lastOkAtMs > 30_000L) kick(app)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "network callback not registered: ${e.message}")
        }
    }

    private fun unregisterNetworkCallback(app: Context) {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    /** Something worth reporting happened (transfer, error) — send soon, coalesced. */
    fun kick(context: Context) {
        val app = context.applicationContext
        kickJob?.cancel()
        kickJob = ioScope.launch {
            delay(KICK_DELAY_MS)
            send(app, monitorRunning = BalanceMonitorService.isServiceRunning)
        }
    }

    /** One report now (e.g. app opened) without touching the loop. */
    fun sendOnce(context: Context) {
        val app = context.applicationContext
        ioScope.launch { send(app, monitorRunning = BalanceMonitorService.isServiceRunning) }
    }

    private suspend fun send(context: Context, monitorRunning: Boolean) = withContext(Dispatchers.IO) {
        val prefs = SecurePrefs(context)
        val token = prefs.licenseJwt
        if (token.isNullOrBlank() || !prefs.mayRunAutomation) return@withContext
        val queue = DeviceEventQueue(context)
        val logs = DeviceLogQueue(context)
        sendLock.withLock {
            logs.collect()
            // Several rounds only when a backlog built up offline (100 events per report).
            repeat(MAX_ROUNDS) {
                var events = queue.pending().take(EVENTS_PER_REPORT)
                var logLines = logs.pending().take(LOGS_PER_REPORT)
                var payload = buildPayload(context, prefs, monitorRunning)
                    .put("events", JSONArray(events))
                    .put("logs", JSONArray(logLines))
                // Still too big (long messages): halve until it fits.
                while (payload.toString().length > MAX_BODY_CHARS && (events.size > 1 || logLines.isNotEmpty())) {
                    if (logLines.isNotEmpty()) logLines = logLines.take(logLines.size / 2)
                    else events = events.take(events.size / 2)
                    payload = buildPayload(context, prefs, monitorRunning)
                        .put("events", JSONArray(events))
                        .put("logs", JSONArray(logLines))
                }
                try {
                    val reply = AuthApi.sendHeartbeat(BuildConfig.LICENSE_API_BASE_URL, token, payload)
                    reply.optString("flows_version").takeIf { it.isNotEmpty() }?.let {
                        UssdFlowSync.syncIfChanged(context, it)
                    }
                    reply.optJSONObject("license")?.let {
                        LicenseRefresher.onServerLicenseState(
                            context,
                            it.optString("status", "ok"),
                            it.optLong("expires_at", 0L),
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "heartbeat failed (${queue.size()} events kept): ${e.message}")
                    return@withLock
                }
                lastOkAtMs = System.currentTimeMillis()
                queue.remove(events.map { it.optString("id") })
                logs.removeFirst(logLines.size)
                Log.d(TAG, "heartbeat ok running=$monitorRunning events=${events.size} logs=${logLines.size}")
                if (queue.size() == 0 && logs.size() == 0) return@withLock
            }
        }
    }

    private fun buildPayload(context: Context, prefs: SecurePrefs, monitorRunning: Boolean): JSONObject {
        val o = JSONObject()
            .put("device_id", prefs.getOrCreateDeviceId())
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("app_version_code", BuildConfig.VERSION_CODE)
            .put("monitor_running", monitorRunning)
            .put("mode", if (prefs.smsTriggerEnabled) "sms" else "loop")
            .put("accessibility_enabled", UssdAccessibilityService.isEnabled(context))
            .put("ussd_busy", BalanceMonitorService.isUssdSessionBusy)
            .put("device_maker", android.os.Build.MANUFACTURER.orEmpty().take(64))
            .put("device_model", android.os.Build.MODEL.orEmpty().take(64))
            .put("android_version", android.os.Build.VERSION.RELEASE.orEmpty().take(16))
        // Marketing name as shown in the phone's settings (Samsung: "Galaxy A04e"); may be renamed by the user.
        runCatching {
            android.provider.Settings.Global.getString(context.contentResolver, "device_name")
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { o.put("device_name", it.take(64)) }

        prefs.lastParsedBalancePlain.toBigDecimalOrNull()?.let { o.put("last_balance", it.toPlainString()) }
        prefs.lastParsedBalanceAtMs.takeIf { it > 0 }?.let { o.put("last_balance_at_ms", it) }

        battery(context)?.let { (pct, charging) ->
            o.put("battery_pct", pct).put("charging", charging)
        }

        val today = DailySummaryStore(context).day(LocalDate.now())
        o.put("today_deposits", today.deposits)
            .put("today_sent", today.sent)
            .put("today_sent_sum", today.sentSum.toPlainString())
            .put("today_failed", today.failed)
            .put("today_unconfirmed", today.unconfirmed)

        val recent = UssdLogStore(context).loadRecent(60)
        recent.filter { it.kind == ActivityEntryKind.TRANSFER }.maxByOrNull { it.timeMs }?.let { t ->
            o.put("last_transfer_amount", t.amountPlain.filter { it.isDigit() || it == '.' })
                .put("last_transfer_at_ms", t.timeMs)
                .put(
                    "last_transfer_status",
                    when {
                        t.pendingConfirmation -> "unconfirmed"
                        t.transferred -> "sent"
                        else -> "failed"
                    },
                )
        }
        o.put("unconfirmed_count", recent.count { it.kind == ActivityEntryKind.TRANSFER && it.pendingConfirmation })
        recent.filter { it.kind == ActivityEntryKind.ERROR }.maxByOrNull { it.timeMs }?.let { e ->
            o.put("last_error", maskNumbers(e.title.ifBlank { e.summary }).take(200))
                .put("last_error_at_ms", e.timeMs)
        }
        return o
    }

    private fun battery(context: Context): Pair<Int, Boolean>? {
        val i: Intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return (level * 100 / scale) to charging
    }

    /** Phone / account numbers (6+ digits) → "•••123". */
    internal fun maskNumbers(s: String): String =
        Regex("\\d{6,}").replace(s) { "•••" + it.value.takeLast(3) }
}
