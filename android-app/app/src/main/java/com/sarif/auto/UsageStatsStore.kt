package com.sarif.auto

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/**
 * Per-calendar-month usage on device: distinct **monitor-running** days, transfer count, transfer sum.
 * Active days count only when [BalanceMonitorService] is on — not license/dashboard opens.
 * Uploaded to the license server on login / sync when internet is available.
 */
class UsageStatsStore(context: Context) {

    private val daily = DailySummaryStore(context)

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val zone = ZoneId.systemDefault()

    data class MonthSnapshot(
        val period: String,
        val daysActive: Int,
        val transferCount: Int,
        val transferSum: BigDecimal,
    )

    /** Lifetime transfer totals for the dashboard (all stored months). */
    data class DashboardTransferStats(
        val transferCount: Int,
        val transferSum: BigDecimal,
        val lastTransferAmount: BigDecimal?,
        val lastTransferAtMs: Long,
        /** Rejected for insufficient balance — "bounced" like a bounced check, not a USSD error. */
        val bouncedCount: Int = 0,
        /** Timed out / carrier error / permission / unknown — everything that is not a bounce. */
        val failedCount: Int = 0,
    ) {
        // Failed tries are kept (failedCount) and listed in Activity, but not part of the
        // percentages: a transfer that failed then succeeded on retry counts as a success.
        private val totalAttempts: Int get() = transferCount + bouncedCount

        val succeededPercent: Int get() = percentOf(transferCount)
        val bouncedPercent: Int get() = percentOf(bouncedCount)
        val failedPercent: Int get() = percentOf(failedCount)

        private fun percentOf(part: Int): Int {
            if (totalAttempts <= 0) return 0
            return ((part * 100.0) / totalAttempts).let { Math.round(it).toInt() }
        }
    }

    fun dashboardTransferStats(): DashboardTransferStats {
        val root = loadRoot()
        var count = 0
        var bounced = 0
        var failed = 0
        var sum = BigDecimal.ZERO
        val keys = root.keys()
        while (keys.hasNext()) {
            val period = keys.next()
            if (period == KEY_SYNCED || period == KEY_META) continue
            val month = root.optJSONObject(period) ?: continue
            count += month.optInt(KEY_TRANSFER_COUNT, 0)
            bounced += month.optInt(KEY_TRANSFER_BOUNCED_COUNT, 0)
            failed += month.optInt(KEY_TRANSFER_FAILED_COUNT, 0)
            sum = normalizeTransferSum(sum.add(parseAmount(month.optString(KEY_TRANSFER_SUM, "0"))))
        }
        val meta = root.optJSONObject(KEY_META) ?: JSONObject()
        val lastRaw = meta.optString(KEY_LAST_TRANSFER_AMOUNT, "").trim()
        val lastAmt = lastRaw.takeIf { it.isNotEmpty() }?.let {
            normalizeTransferAmount(BigDecimal(it.trim()))
        }?.takeIf { it > BigDecimal.ZERO }
        val lastAt = meta.optLong(KEY_LAST_TRANSFER_AT, 0L)
        return DashboardTransferStats(
            transferCount = count,
            transferSum = normalizeTransferSum(sum),
            lastTransferAmount = lastAmt,
            lastTransferAtMs = lastAt,
            bouncedCount = bounced,
            failedCount = failed,
        )
    }

    /** Distinct calendar days the balance/SMS monitor was running (all stored months). */
    fun totalActiveDays(): Int {
        val root = loadRoot()
        var total = 0
        val keys = root.keys()
        while (keys.hasNext()) {
            val period = keys.next()
            if (period == KEY_SYNCED || period == KEY_META) continue
            val month = root.optJSONObject(period) ?: continue
            total += monitorDaysArray(month).length()
        }
        return total
    }

    /**
     * Record today as a monitor-running day. Call only from [BalanceMonitorService]
     * (not from dashboard open / license sync).
     */
    fun recordDayActive(atMs: Long = System.currentTimeMillis()) {
        val period = periodFor(atMs)
        val day = dayFor(atMs)
        val root = loadRoot()
        val month = monthObject(root, period)
        val days = monitorDaysArray(month)
        for (i in 0 until days.length()) {
            if (days.optString(i) == day) {
                return
            }
        }
        days.put(day)
        month.put(KEY_MONITOR_DAYS, days)
        root.put(period, month)
        saveRoot(root)
        Log.d(TAG, "recordMonitorDay period=$period day=$day count=${days.length()}")
    }

    fun recordTransferSuccess(amount: BigDecimal, atMs: Long = System.currentTimeMillis()) {
        val normalized = normalizeTransferAmount(amount)
        if (normalized <= BigDecimal.ZERO) return
        val period = periodFor(atMs)
        val root = loadRoot()
        val month = monthObject(root, period)
        val count = month.optInt(KEY_TRANSFER_COUNT, 0) + 1
        val sum = normalizeTransferSum(
            parseAmount(month.optString(KEY_TRANSFER_SUM, "0")).add(normalized)
        )
        month.put(KEY_TRANSFER_COUNT, count)
        month.put(KEY_TRANSFER_SUM, sum.toPlainString())
        root.put(period, month)
        val meta = root.optJSONObject(KEY_META) ?: JSONObject()
        meta.put(KEY_LAST_TRANSFER_AMOUNT, normalized.toPlainString())
        meta.put(KEY_LAST_TRANSFER_AT, atMs)
        root.put(KEY_META, meta)
        saveRoot(root)
        Log.d(TAG, "recordTransferSuccess period=$period amount=$normalized count=$count sum=$sum")
        daily.recordSent(normalized, atMs)
    }

    /** Rejected for insufficient balance — "bounced" like a bounced check. */
    fun recordTransferBounced(atMs: Long = System.currentTimeMillis()) {
        bumpMonthCounter(KEY_TRANSFER_BOUNCED_COUNT, atMs)
        daily.recordBounced(atMs)
        Log.d(TAG, "recordTransferBounced period=${periodFor(atMs)}")
    }

    /** Timed out / carrier error / permission / unknown — anything not a bounce or a success. */
    fun recordTransferFailed(atMs: Long = System.currentTimeMillis()) {
        bumpMonthCounter(KEY_TRANSFER_FAILED_COUNT, atMs)
        daily.recordFailed(atMs)
        Log.d(TAG, "recordTransferFailed period=${periodFor(atMs)}")
    }

    private fun bumpMonthCounter(key: String, atMs: Long) {
        val period = periodFor(atMs)
        val root = loadRoot()
        val month = monthObject(root, period)
        month.put(key, month.optInt(key, 0) + 1)
        root.put(period, month)
        saveRoot(root)
    }

    /** Clears lifetime transfer totals on the dashboard (does not change bank balance). */
    fun resetTransferTotals() {
        val root = loadRoot()
        val keys = root.keys().asSequence().toList()
        for (period in keys) {
            if (period == KEY_SYNCED || period == KEY_META) continue
            val month = root.optJSONObject(period) ?: continue
            month.put(KEY_TRANSFER_COUNT, 0)
            month.put(KEY_TRANSFER_SUM, "0")
            month.put(KEY_TRANSFER_BOUNCED_COUNT, 0)
            month.put(KEY_TRANSFER_FAILED_COUNT, 0)
            root.put(period, month)
        }
        root.put(KEY_META, JSONObject())
        saveRoot(root)
        Log.i(TAG, "resetTransferTotals")
    }

    /** Months to upload: current month always; past months not yet marked synced. */
    fun monthsPendingSync(): List<MonthSnapshot> {
        val root = loadRoot()
        val synced = syncedPeriods()
        val current = currentPeriod()
        val out = mutableListOf<MonthSnapshot>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val period = keys.next()
            if (period == KEY_SYNCED || period == KEY_META) continue
            if (period !in synced || period == current) {
                snapshotForPeriod(root, period)?.let { out.add(it) }
            }
        }
        return out.sortedBy { it.period }
    }

    fun markSyncedAfterUpload(periods: List<String>) {
        if (periods.isEmpty()) return
        val current = currentPeriod()
        val synced = syncedPeriods().toMutableSet()
        periods.filter { it != current }.forEach { synced.add(it) }
        val root = loadRoot()
        val arr = JSONArray()
        synced.sorted().forEach { arr.put(it) }
        root.put(KEY_SYNCED, arr)
        saveRoot(root)
        Log.d(TAG, "markSyncedAfterUpload periods=${periods.filter { it != current }}")
    }

    private fun snapshotForPeriod(root: JSONObject, period: String): MonthSnapshot? {
        val month = root.optJSONObject(period) ?: return null
        val days = monitorDaysArray(month).length()
        val count = month.optInt(KEY_TRANSFER_COUNT, 0)
        val sum = normalizeTransferSum(parseAmount(month.optString(KEY_TRANSFER_SUM, "0")))
        if (days == 0 && count == 0 && sum <= BigDecimal.ZERO) return null
        return MonthSnapshot(
            period = period,
            daysActive = days,
            transferCount = count,
            transferSum = sum,
        )
    }

    /** USD: max 2 decimals. Whole amounts (e.g. SLSH): no fractional cents. */
    private fun normalizeTransferAmount(amount: BigDecimal): BigDecimal {
        if (amount <= BigDecimal.ZERO) return BigDecimal.ZERO
        val stripped = amount.stripTrailingZeros()
        if (stripped.scale() <= 0) {
            return stripped.setScale(0, RoundingMode.DOWN)
        }
        return amount.setScale(2, RoundingMode.DOWN)
    }

    private fun normalizeTransferSum(sum: BigDecimal): BigDecimal {
        if (sum <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (sum.remainder(BigDecimal.ONE).compareTo(BigDecimal.ZERO) == 0) {
            return sum.setScale(0, RoundingMode.DOWN)
        }
        return sum.setScale(2, RoundingMode.DOWN)
    }

    private fun parseAmount(raw: String): BigDecimal =
        runCatching { normalizeTransferSum(BigDecimal(raw.trim())) }.getOrDefault(BigDecimal.ZERO)

    /** Prefer [KEY_MONITOR_DAYS]; ignore legacy license/dashboard [KEY_DAYS]. */
    private fun monitorDaysArray(month: JSONObject): JSONArray =
        month.optJSONArray(KEY_MONITOR_DAYS) ?: JSONArray()

    private fun loadRoot(): JSONObject {
        val raw = prefs.getString(KEY_ROOT, null)?.trim().orEmpty()
        if (raw.isEmpty()) return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun saveRoot(root: JSONObject) {
        prefs.edit().putString(KEY_ROOT, root.toString()).apply()
    }

    private fun monthObject(root: JSONObject, period: String): JSONObject {
        val existing = root.optJSONObject(period)
        if (existing != null) return existing
        val created = JSONObject()
            .put(KEY_MONITOR_DAYS, JSONArray())
            .put(KEY_TRANSFER_COUNT, 0)
            .put(KEY_TRANSFER_SUM, "0")
        root.put(period, created)
        return created
    }

    private fun syncedPeriods(): Set<String> {
        val root = loadRoot()
        val arr = root.optJSONArray(KEY_SYNCED) ?: return emptySet()
        val out = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        return out
    }

    private fun periodFor(atMs: Long): String =
        YearMonth.from(Instant.ofEpochMilli(atMs).atZone(zone)).format(PERIOD_FMT)

    private fun dayFor(atMs: Long): String =
        // LocalDate.ofInstant is API 34 — would crash Android 8–13 phones.
        Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate().format(DAY_FMT)

    private fun currentPeriod(): String = YearMonth.now(zone).format(PERIOD_FMT)

    companion object {
        private const val TAG = "SarifUsage"
        private const val PREFS_NAME = "sarif_usage_stats"
        private const val KEY_ROOT = "usage_root_json"
        private const val KEY_DAYS = "days" // legacy (dashboard/license opens) — ignored
        private const val KEY_MONITOR_DAYS = "monitor_days"
        private const val KEY_TRANSFER_COUNT = "transfer_count"
        private const val KEY_TRANSFER_SUM = "transfer_sum"
        private const val KEY_TRANSFER_BOUNCED_COUNT = "transfer_bounced_count"
        private const val KEY_TRANSFER_FAILED_COUNT = "transfer_failed_count"
        private const val KEY_SYNCED = "synced_periods"
        private const val KEY_META = "_meta"
        private const val KEY_LAST_TRANSFER_AMOUNT = "last_transfer_amount"
        private const val KEY_LAST_TRANSFER_AT = "last_transfer_at_ms"
        private val PERIOD_FMT = DateTimeFormatter.ofPattern("yyyy-MM")
        private val DAY_FMT = DateTimeFormatter.ISO_LOCAL_DATE
    }
}
