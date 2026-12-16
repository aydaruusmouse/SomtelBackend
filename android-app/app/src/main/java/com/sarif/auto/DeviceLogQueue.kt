package com.sarif.auto

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Keeps this app's warning / error log lines (from its own logcat) in a small file, so they reach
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
                    val level = m.groupValues[2]
                    val text = mask(m.groupValues[4].trim()).take(MAX_TEXT)
                    if (text.isEmpty()) continue
                    fresh += JSONObject().put("at_ms", atMs).put("level", level)
                        .put("tag", m.groupValues[3].trim().take(32)).put("text", text).toString()
                    if (atMs > newest) newest = atMs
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

    companion object {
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
