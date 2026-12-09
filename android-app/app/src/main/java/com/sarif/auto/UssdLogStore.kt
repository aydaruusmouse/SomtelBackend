package com.sarif.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists recent transfer outcomes and USSD/monitor errors for the Activity tab.
 */
class UssdLogStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadRecent(max: Int = MAX_ENTRIES): List<UssdLogEntry> {
        val raw = prefs.getString(KEY_LOG, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<UssdLogEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val kind = when (o.optString("k", "")) {
                    "e" -> ActivityEntryKind.ERROR
                    else -> ActivityEntryKind.TRANSFER
                }
                if (kind == ActivityEntryKind.TRANSFER && !o.has("amt")) continue
                out.add(
                    UssdLogEntry(
                        id = o.getLong("id"),
                        timeMs = o.getLong("t"),
                        kind = kind,
                        transferred = o.optBoolean("ok", false),
                        amountPlain = o.optString("amt", ""),
                        location = o.optString("loc", ""),
                        simLabel = o.optString("s", "def"),
                        // Older entries may hold raw carrier/screen text — mask personal data.
                        detail = ActivityLogFormatter.scrubStoredDetail(o.optString("d", "")),
                        title = o.optString("ttl", ""),
                        where = o.optString("whr", ""),
                        summary = o.optString("sum", ""),
                        pendingConfirmation = o.optBoolean("pend", false),
                        tix = o.optString("tix", ""),
                        to = o.optString("to", ""),
                    )
                )
            }
            out.takeLast(max)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun append(entry: UssdLogEntry) = synchronized(LOCK) {
        val current = loadRecent(MAX_ENTRIES * 2).toMutableList()
        current.add(entry)
        save(if (current.size > MAX_ENTRIES) current.takeLast(MAX_ENTRIES) else current)
    }

    /**
     * Rewrites the entry with [id] in place (keeps its original time and position).
     * Returns false when the entry is no longer in the log.
     */
    fun update(id: Long, transform: (UssdLogEntry) -> UssdLogEntry): Boolean = synchronized(LOCK) {
        val current = loadRecent(MAX_ENTRIES * 2).toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return false
        current[index] = transform(current[index]).copy(id = id)
        save(current)
        return true
    }

    private fun save(trimmed: List<UssdLogEntry>) {
        val arr = JSONArray()
        for (e in trimmed) {
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("t", e.timeMs)
                    put("k", if (e.kind == ActivityEntryKind.ERROR) "e" else "t")
                    put("ok", e.transferred)
                    put("amt", e.amountPlain)
                    put("loc", e.location)
                    put("s", e.simLabel)
                    put("d", e.detail)
                    put("ttl", e.title)
                    put("whr", e.where)
                    put("sum", e.summary)
                    put("pend", e.pendingConfirmation)
                    if (e.tix.isNotEmpty()) put("tix", e.tix)
                    if (e.to.isNotEmpty()) put("to", e.to)
                }
            )
        }
        prefs.edit().putString(KEY_LOG, arr.toString()).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_LOG).apply()
    }

    companion object {
        private const val PREFS = "sarif_ussd_log"
        private const val KEY_LOG = "entries_json"
        /** Enough history for search to find last week's transfers on a busy phone. */
        private const val MAX_ENTRIES = 300
        private val LOCK = Any()
    }
}

data class UssdLogEntry(
    val id: Long,
    val timeMs: Long,
    val kind: ActivityEntryKind = ActivityEntryKind.TRANSFER,
    val transferred: Boolean,
    val amountPlain: String,
    /** Legacy field; prefer [where]. */
    val location: String,
    val simLabel: String,
    /** Carrier / technical snippet. */
    val detail: String,
    val title: String = "",
    val where: String = "",
    val summary: String = "",
    /** Transfer not confirmed on screen yet; the 898 SMS may still confirm it. */
    val pendingConfirmation: Boolean = false,
    /** "Tixraac <deposit> · Tix <receipt>" when known — searchable on the Activity tab. */
    val tix: String = "",
    /** Where the money went: the number, the flow + merchant/account, or the bank (transfers). */
    val to: String = "",
)

enum class ActivityEntryKind {
    TRANSFER,
    ERROR,
}
