package com.sarif.auto

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/**
 * Persists SMS-triggered transfer amounts that have not yet succeeded, so a failed /
 * MMI / stuck USSD attempt is retried after the monitor restarts.
 */
class SmsPendingTransferStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class Item(
        val amount: BigDecimal,
        val enqueuedAtMs: Long,
        var attempts: Int,
        /** Unique SMS reference (`Tixraac: …`) when present — used for dedupe, not amount. */
        val tixraacId: String? = null,
    )

    fun load(): MutableList<Item> {
        val raw = prefs.getString(KEY_QUEUE, null)?.trim().orEmpty()
        if (raw.isEmpty()) return mutableListOf()
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<Item>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val amt = parseAmount(o.optString("amount", "")) ?: continue
                if (amt <= BigDecimal.ZERO) continue
                val tix = o.optString("tixraac", "").trim().takeIf { it.isNotEmpty() }
                out.add(
                    Item(
                        amount = amt,
                        enqueuedAtMs = o.optLong("enqueued_at", System.currentTimeMillis()),
                        attempts = o.optInt("attempts", 0).coerceAtLeast(0),
                        tixraacId = tix,
                    )
                )
            }
            out
        }.getOrElse {
            Log.w(TAG, "load failed: ${it.message}")
            mutableListOf()
        }
    }

    fun save(items: List<Item>) {
        val arr = JSONArray()
        for (it in items) {
            val o = JSONObject()
                .put("amount", it.amount.toPlainString())
                .put("enqueued_at", it.enqueuedAtMs)
                .put("attempts", it.attempts)
            if (!it.tixraacId.isNullOrBlank()) {
                o.put("tixraac", it.tixraacId)
            }
            arr.put(o)
        }
        prefs.edit().putString(KEY_QUEUE, arr.toString()).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_QUEUE).apply()
    }

    private fun parseAmount(raw: String): BigDecimal? =
        runCatching { BigDecimal(raw.trim()) }.getOrNull()?.takeIf { it > BigDecimal.ZERO }

    companion object {
        private const val TAG = "SarifSmsPending"
        private const val PREFS_NAME = "sarif_sms_pending"
        private const val KEY_QUEUE = "queue_json"
    }
}
