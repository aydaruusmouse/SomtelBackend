package com.sarif.auto

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Keeps this app's problems (type + where, from its warning / error log lines) (from its own logcat) in a small file, so they reach
 * the portal ("Devices" → phone → Error log) with the next heartbeat — also after time offline.
 * Phone numbers and PINs are masked before anything is stored.
 */
class DeviceLogQueue(context: Context) {

    private val file = File(context.applicationContext.filesDir, "device_logs.jsonl")
    private val prefs = context.applicationContext.getSharedPreferences("device_log_queue", Context.MODE_PRIVATE)

    /** Reads new W/E lines of our tags from logcat into the file. */
    @Synchronized
    fun collect() {
        val since = prefs.getLong(KEY_LAST_MS, System.currentTimeMillis() - 10 * 60_000L)
        var newest = since
        val fresh = ArrayList<String>()
        var lastType = ""
        var lastText = ""
        var lastAt = 0L
        try {
            val p = ProcessBuilder(
                "logcat", "-d", "-v", "epoch",
                "SarifAuto:W", "SarifHeartbeat:W", "AndroidRuntime:E", "*:S",
            ).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val m = LINE.find(line) ?: continue
                    val atMs = (m.groupValues[1].toDouble() * 1000).toLong()
                    if (atMs <= since) continue
                    if (atMs > newest) newest = atMs
                    val level = m.groupValues[2]
                    val raw = m.groupValues[4].trim()
                    // Only real problems: noise (capture retries, network) is dropped here.
                    val issue = classify(m.groupValues[3].trim(), level, raw) ?: continue
                    val text = mask("${issue.where}: $raw").take(MAX_TEXT)
                    // Same problem repeated within 20 s → keep one line.
                    if (issue.type == lastType && text == lastText && atMs - lastAt < 20_000L) continue
                    lastType = issue.type; lastText = text; lastAt = atMs
                    fresh += JSONObject().put("at_ms", atMs).put("level", level)
                        .put("tag", issue.type).put("text", text).toString()
                }
            }
            p.waitFor()
        } catch (e: Exception) {
            Log.d("SarifHeartbeat", "log collect failed: ${e.message}")
            return
        }
        if (fresh.isEmpty()) return
        val all = readLines() + fresh
        write(all.takeLast(MAX_LINES))
        prefs.edit().putLong(KEY_LAST_MS, newest).apply()
    }

    @Synchronized
    fun pending(): List<JSONObject> = readLines().take(BATCH).mapNotNull { runCatching { JSONObject(it) }.getOrNull() }

    /** Drops the first [count] lines after the server accepted them. */
    @Synchronized
    fun removeFirst(count: Int) {
        if (count <= 0) return
        write(readLines().drop(count))
    }

    fun size(): Int = readLines().size

    private fun readLines(): List<String> =
        if (file.exists()) runCatching { file.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList()) else emptyList()

    private fun write(lines: List<String>) {
        runCatching { file.writeText(if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")) }
    }

    data class Issue(val type: String, val where: String)

    companion object {
        /**
         * Maps one log line to an issue type + where it happened, or null for noise.
         * Types: carrier_busy, connection, invalid_value, no_screen, step_timeout, wrong_screen,
         * insufficient, below_minimum, balance_failed, transfer_failed, unconfirmed, crash, error.
         */
        fun classify(tag: String, level: String, t: String): Issue? {
            val l = t.lowercase()
            val where = when {
                tag == "AndroidRuntime" -> "App"
                l.startsWith("sendmoney") || l.startsWith("executetransfer") || l.contains("smstransferworker") -> "Transfer"
                l.startsWith("interactive") || l.contains("balance") -> "Balance check"
                l.startsWith("ussd ax") -> "USSD screen"
                else -> "App"
            } + (Regex("""step (\d+)""").find(l)?.let { " step ${it.groupValues[1]}" } ?: "")
            fun i(type: String) = Issue(type, where)
            return when {
                tag == "AndroidRuntime" -> i("crash")
                l.contains("heartbeat failed") || l.contains("network callback") -> null
                l.contains("implausible capture") || l.contains("weak capture") || l.contains("not typing") -> null
                l.contains("546") || l.contains("carrier busy") -> i("carrier_busy")
                l.contains("invalid mmi") || l.contains("connection problem") || l.contains("modem mmi") -> i("connection")
                l.contains("invalid value") -> i("invalid_value")
                l.contains("wrong screen") || l.contains("transfer screen during balance") -> i("wrong_screen")
                l.contains("no screen") -> i("no_screen")
                l.contains("follow-up timeout") || l.contains("step timeout") -> i("step_timeout")
                l.contains("insufficient") -> i("insufficient")
                l.contains("below") && (l.contains("min") || l.contains("$0.50")) -> i("below_minimum")
                l.contains("unconfirmed") || l.contains("no receipt") -> i("unconfirmed")
                l.contains("balance failed") || l.contains("balance not parsed") || l.contains("cycle error") -> i("balance_failed")
                l.contains("hard failure") || l.contains("not successful") || l.contains("failed amount") ||
                    l.contains("abort") -> i("transfer_failed")
                level == "E" || level == "F" -> i("error")
                else -> null
            }
        }

        const val BATCH = 200
        private const val MAX_LINES = 3_000
        private const val MAX_TEXT = 480
        private const val KEY_LAST_MS = "last_ms"
        // "1734400000.123  1234  1250 W SarifAuto: text"
        private val LINE = Regex("""^\s*(\d+\.\d+)\s+\d+\s+\d+\s+([VDIWEF])\s+([^:]+):\s?(.*)$""")

        /** Phone/account numbers → •••123; a PIN after "PIN"/"pin=" → ••••. */
        fun mask(s: String): String {
            var t = Regex("(?i)(pin[^0-9]{0,12})\\d{4,6}").replace(s) { it.groupValues[1] + "••••" }
            t = Regex("(?i)(preview=|openerPreview=)\\d{4}\\b").replace(t) { it.groupValues[1] + "••••" }
            return DeviceHeartbeat.maskNumbers(t)
        }
    }
}
