package com.sarif.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Transfers, errors and monitor start/stop waiting to reach the license server (portal Devices
 * page history). Kept on the phone until a heartbeat upload succeeds, so nothing is lost while
 * offline — same idea as [UsageStatsStore.markSyncedAfterUpload].
 */
class DeviceEventQueue(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** [type]: transfer | transfer_confirmed | error | monitor_start | monitor_stop */
    fun add(
        type: String,
        amount: String? = null,
        status: String? = null,
        message: String? = null,
        atMs: Long = System.currentTimeMillis(),
    ) = synchronized(LOCK) {
        val arr = load()
        arr.put(
            JSONObject()
                .put("id", "${atMs}-${System.nanoTime() % 1_000_000}")
                .put("type", type)
                .put("at_ms", atMs)
                .apply {
                    amount?.let { put("amount", it) }
                    status?.let { put("status", it) }
                    message?.let { put("message", DeviceHeartbeat.maskNumbers(it).take(200)) }
                }
        )
        // Weeks offline: keep the newest; the oldest are the least useful.
        val trimmed = if (arr.length() > MAX_EVENTS) {
            JSONArray().also { out -> for (i in arr.length() - MAX_EVENTS until arr.length()) out.put(arr.get(i)) }
        } else {
            arr
        }
        save(trimmed)
    }

    /** Oldest first, at most [max]. */
    fun pending(max: Int = BATCH): List<JSONObject> = synchronized(LOCK) {
        val arr = load()
        (0 until minOf(arr.length(), max)).map { arr.getJSONObject(it) }
    }

    fun size(): Int = synchronized(LOCK) { load().length() }

    /** Server stored these — drop them. Events added meanwhile stay. */
    fun remove(ids: Collection<String>) = synchronized(LOCK) {
        if (ids.isEmpty()) return@synchronized
        val keep = JSONArray()
        val arr = load()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") !in ids) keep.put(o)
        }
        save(keep)
    }

    private fun load(): JSONArray = try {
        JSONArray(prefs.getString(KEY, null) ?: "[]")
    } catch (_: Exception) {
        JSONArray()
    }

    private fun save(arr: JSONArray) {
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val PREFS = "sarif_device_events"
        private const val KEY = "pending_json"
        private const val MAX_EVENTS = 2000
        /** Per heartbeat; the rest follow right after a successful upload. */
        const val BATCH = 100
        private val LOCK = Any()
    }
}
