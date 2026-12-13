package com.sarif.auto

import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred

/**
 * Coordinates [UssdAccessibilityService] with [BalanceUssdInteractive].
 */
object UssdPinBridge {

    private val lock = Any()

    @Volatile
    private var armedInputInternal: String? = null

    @Volatile
    private var armedInputKindInternal: InputKind? = null

    @Volatile
    private var armedAtElapsed: Long = 0L

    /** When true, [UssdAccessibilityService] uses shorter post-inject read delays (send-money chain). */
    @Volatile
    private var fastTransferPostInjectCapture: Boolean = false

    @Volatile
    private var ussdTimingsInternal: UssdRuntimeTimings = UssdRuntimeTimings.fromKeyDefaults()

    /** Hot-path mirror of [SecurePrefs] USSD timings; refresh via [applyRuntimeUssdTimings]. */
    val ussdTimings: UssdRuntimeTimings
        get() = ussdTimingsInternal

    fun applyRuntimeUssdTimings(p: SecurePrefs) {
        // One time per phone: drop old saved USSD timings (e.g. a 500 ms screen check) so the
        // current fast defaults apply.
        p.resetUssdTimingsOnce()
        ussdTimingsInternal = UssdRuntimeTimings.fromSecurePrefs(p)
    }

    /**
     * During send-money, balance-derived `{AMOUNT}` (whole units). When the USSD screen is
     * “Fadlan Geli lacagta”, inject this instead of a stray template menu digit (e.g. `4`).
     */
    @Volatile
    var sendChainPreferredAmountDigits: String? = null
        private set

    /**
     * A portal flow is running: type each step exactly as configured (number, amount, PIN, menu key),
     * never swap in the amount / bank PIN because of the words on the screen.
     */
    @Volatile var exactFlowSteps: Boolean = false
        set(v) { field = v; lastFlowTypedScreen = "" }

    /** The screen the previous flow step was typed on — the next step waits for a new one. */
    @Volatile var lastFlowTypedScreen: String = ""

    /** Digits-only bank USSD secret; used when AX sees bank PIN screen but the template step is still `{AMOUNT}`. */
    @Volatile
    var sendChainBankPinDigits: String? = null
        private set

    fun setSendChainPreferredAmountDigits(digits: String?) {
        sendChainPreferredAmountDigits = digits?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setSendChainBankPinDigits(digits: String?) {
        sendChainBankPinDigits = digits?.trim()?.takeIf { it.isNotEmpty() }
    }

    private var pending: CompletableDeferred<String?>? = null

    /**
     * Next send-chain input, typed by [UssdAccessibilityService] the instant its prompt shows —
     * no round trip through the send coroutine and no wait for the keyboard (Automate-style).
     * [guard] must reject any screen where the chain would stop instead of sending [input].
     */
    class PreArm(val input: String, val isPin: Boolean, val guard: (String) -> Boolean)

    private var preArmNext: PreArm? = null
    private var preArmed: Pair<String, CompletableDeferred<String?>>? = null

    fun setPreArmNext(next: PreArm?) = synchronized(lock) {
        preArmNext = next
    }

    /** AX side: [screen] was just delivered for the current step; arm the next input if allowed. */
    fun consumePreArmFor(screen: String): PreArm? = synchronized(lock) {
        val p = preArmNext ?: return null
        preArmNext = null
        if (!p.guard(screen)) return null
        val d = beginInputSessionLocked(p.input, if (p.isPin) InputKind.PIN else InputKind.MENU)
        preArmed = p.input to d
        p
    }

    /** Send side: the deferred for [input] if the AX service already armed (and typed) it. */
    fun takePreArmed(input: String): CompletableDeferred<String?>? = synchronized(lock) {
        val pa = preArmed ?: return null
        preArmed = null
        if (pa.first != input) return null
        if (pa.second !== pending && !pa.second.isCompleted) return null
        pa.second
    }

    fun clearPreArm() = synchronized(lock) {
        preArmNext = null
        preArmed = null
    }

    fun setFastTransferCapture(fast: Boolean) {
        fastTransferPostInjectCapture = fast
    }

    fun isFastTransferCapture(): Boolean = fastTransferPostInjectCapture

    /** Read-only: merge on-screen USSD text after Telephony follow-up (e.g. menu key `1`). */
    private var readCapturePending: CompletableDeferred<String?>? = null
    private var readCaptureBest: String = ""

    val armedPin: String?
        get() = if (armedInputKindInternal == InputKind.PIN) armedInputInternal else null

    val armedMenuKey: String?
        get() = if (armedInputKindInternal == InputKind.MENU) armedInputInternal else null

    fun beginPinSession(pin: String): CompletableDeferred<String?> = synchronized(lock) {
        beginInputSessionLocked(pin, InputKind.PIN)
    }

    fun beginMenuSession(menuKey: String): CompletableDeferred<String?> = synchronized(lock) {
        beginInputSessionLocked(menuKey, InputKind.MENU)
    }

    private fun beginInputSessionLocked(
        input: String,
        kind: InputKind
    ): CompletableDeferred<String?> {
        abortReadUssdTextCaptureLocked()
        armedInputInternal = input
        armedInputKindInternal = kind
        if (kind == InputKind.PIN && input.length >= 4 && input.all { it.isDigit() }) lastPinDigits = input
        armedAtElapsed = SystemClock.elapsedRealtime()
        return CompletableDeferred<String?>().also { pending = it }
    }

    fun sessionAgeMs(): Long = SystemClock.elapsedRealtime() - armedAtElapsed

    /** Last PIN armed for typing — only used to spot (and hide) a phone dialog that echoes it. */
    @Volatile
    var lastPinDigits: String = ""
        private set

    /** Elapsed time AX last typed + submitted armed input (PIN / menu key); 0 = never. */
    @Volatile
    var lastInjectAtElapsed: Long = 0L
        private set

    fun markInjected() {
        lastInjectAtElapsed = SystemClock.elapsedRealtime()
    }

    /** Stop watching for PIN prompt (after submit); capture still delivered via [finishWithCapturedText]. */
    fun clearArmedPin() = synchronized(lock) {
        clearArmedInputLocked()
    }

    fun clearArmedInput() = synchronized(lock) {
        clearArmedInputLocked()
    }

    fun finishWithCapturedText(text: String?) = synchronized(lock) {
        clearArmedInputLocked()
        pending?.complete(text)
        pending = null
    }

    fun abortSession() = synchronized(lock) {
        clearArmedInputLocked()
        pending?.complete(null)
        pending = null
    }

    /** Clears send-money-only context (call when the monitor cycle ends). */
    fun clearSendMoneySessionHints() {
        sendChainPreferredAmountDigits = null
        sendChainBankPinDigits = null
    }

    /**
     * Starts collecting accessibility snapshots of the phone USSD dialog.
     * [UssdAccessibilityService] calls [offerReadCaptureCandidate] from events/ticks;
     * [finalizeReadUssdTextCaptureFromAccessibility] completes the deferred with the longest good blob.
     */
    fun beginReadUssdTextCapture(): CompletableDeferred<String?> = synchronized(lock) {
        readCapturePending?.complete(null)
        readCaptureBest = ""
        armedAtElapsed = SystemClock.elapsedRealtime()
        CompletableDeferred<String?>().also { readCapturePending = it }
    }

    fun hasReadCapturePending(): Boolean = synchronized(lock) { readCapturePending != null }

    fun offerReadCaptureCandidate(blob: String) {
        val completeNow: Pair<CompletableDeferred<String?>, String>?
        synchronized(lock) {
            if (readCapturePending == null) return
            val t = blob.trim()
            if (!isAcceptableReadCaptureBlob(t)) return
            if (t.length > readCaptureBest.length) readCaptureBest = t
            // Finish early when ZAAD service menu is already visible — do not wait 1.6–3.2s finalize.
            if (looksLikeZaadServiceMenuBlob(readCaptureBest)) {
                val d = readCapturePending!!
                val best = readCaptureBest
                readCapturePending = null
                readCaptureBest = ""
                completeNow = d to best
            } else {
                completeNow = null
            }
        }
        completeNow?.let { (d, best) -> d.complete(best) }
    }

    /** Carrier error ("Error occurred (546)…") ends a read capture at once with that text. */
    fun finishReadCaptureWith(text: String) {
        val d = synchronized(lock) {
            val p = readCapturePending ?: return
            readCapturePending = null
            readCaptureBest = ""
            p
        }
        d.complete(text)
    }

    fun finalizeReadUssdTextCaptureFromAccessibility() {
        val complete: Pair<CompletableDeferred<String?>, String?>?
        synchronized(lock) {
            val d = readCapturePending ?: return
            val best = readCaptureBest
            readCapturePending = null
            readCaptureBest = ""
            complete = d to best.ifEmpty { null }
        }
        complete?.let { (d, best) -> d.complete(best) }
    }

    fun abortReadUssdTextCapture() = synchronized(lock) {
        abortReadUssdTextCaptureLocked()
    }

    private fun abortReadUssdTextCaptureLocked() {
        readCapturePending?.complete(null)
        readCapturePending = null
        readCaptureBest = ""
    }

    private fun clearArmedInputLocked() {
        armedInputInternal = null
        armedInputKindInternal = null
    }

    /** Ignore app disclaimer / junk that sometimes appears in dumps. */
    private fun isAcceptableReadCaptureBlob(blob: String): Boolean {
        if (blob.length < 8) return false
        val b = blob.lowercase()
        if (b.contains("ussd behavior depends")) return false
        if (b.contains("storing a pin on the device")) return false
        if (blobLooksLikeUssdDialogContent(blob)) return true
        return blob.length >= 48
    }

    private fun blobLooksLikeUssdDialogContent(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("zaad")) return true
        if (b.contains("[-zaad")) return true
        if (b.contains("adeega")) return true
        if (b.contains("itus hadhaaga") || b.contains("hadhaag")) return true
        if (b.contains("balance")) return true
        if (b.contains("haraad")) return true
        if (b.contains("lacag")) return true
        if (b.contains("$")) return true
        if (b.contains("geli") && b.contains("pin")) return true
        if (b.contains("fadlan") && b.contains("pin")) return true
        if (Regex("""\d{1,3}[.,]\d{2,3}\b""").containsMatchIn(blob)) return true
        return false
    }

    /** Same signals as Balance/SendMoney post-PIN menu checks. */
    private fun looksLikeZaadServiceMenuBlob(blob: String): Boolean =
        BalanceParser.looksLikeZaadPostPinServiceMenu(blob)


    private enum class InputKind {
        PIN,
        MENU
    }
}
