package com.sarif.auto

import android.content.Context

/**
 * Error text for toasts and dialogs. Exception messages from OkHttp/Java often name the server
 * ("Failed to connect to api.example.com/1.2.3.4:443", "Unable to resolve host …"); users must
 * not see the backend address. The full exception still goes to Logcat.
 */
object UserErrors {

    /** A plain message for [e]: no server address, host, IP or port. */
    fun message(context: Context, e: Throwable): String {
        if (isNetwork(e)) return context.getString(R.string.error_server_unreachable)
        val raw = e.message?.trim().orEmpty()
        val clean = scrub(raw)
        return clean.ifEmpty { context.getString(R.string.error_generic) }
    }

    /** True for no internet / server down / timeout (anywhere in the cause chain). */
    fun isNetwork(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) {
            when (t) {
                is java.net.ConnectException,
                is java.net.UnknownHostException,
                is java.net.SocketTimeoutException,
                is java.net.NoRouteToHostException,
                is javax.net.ssl.SSLException -> return true
            }
            t = t.cause
        }
        return false
    }

    /** Removes URLs, host names, IP addresses and ports from [text]. */
    fun scrub(text: String): String {
        var s = text
        s = URL.replace(s, "")
        s = IP_PORT.replace(s, "")
        s = HOST.replace(s, "")
        s = s.replace(Regex("""\s{2,}"""), " ")
            .replace(Regex("""\s+([,.:;)])"""), "$1")
            .replace(Regex("""(to|from|at|host)\s*[:,]?\s*$""", RegexOption.IGNORE_CASE), "")
            .trim(' ', ':', ',', '-', '—', '"', '\'')
        return s
    }

    private val URL = Regex("""\b(?:https?|wss?|ftp)://\S+""", RegexOption.IGNORE_CASE)
    private val IP_PORT = Regex("""/?\b\d{1,3}(?:\.\d{1,3}){3}(?::\d{1,5})?\b""")
    /** a.b or a.b.c with a known-looking TLD part; keeps "1.50" and "e.g." alone. */
    private val HOST = Regex(
        """"?\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|app|dev|so|info|biz|co|xyz|cloud|online|site|tech|me|local)\b(?::\d{1,5})?(?:/\S*)?"?""",
        RegexOption.IGNORE_CASE,
    )
}
