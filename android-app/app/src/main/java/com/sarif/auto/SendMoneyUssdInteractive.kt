package com.sarif.auto

import android.os.SystemClock

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Send-money USSD after balance check. When Accessibility PIN mode is on, runs opener via
 * [UssdExecutor.launchSystemUssdPopup] and injects PIN like [BalanceUssdInteractive] — Telephony-only
 * PIN often returns "invalid PIN format" on ZAAD.
 */
object SendMoneyUssdInteractive {

    private const val TAG = "SarifAuto"

    data class SendChainOutcome(
        val results: List<UssdResult>,
        val transferSucceeded: Boolean,
        /** Carrier rejected send because wallet cannot cover the amount (do not retry SMS queue). */
        val insufficientFunds: Boolean = false,
        /**
         * The Ma hubtaa prompt was reached (Haa may have gone through) but Telesom's final receipt
         * never arrived. Not a success and **must not be retried** — the 898 SMS decides.
         */
        val confirmationUnknown: Boolean = false,
    )

    private enum class ReceiptVerdict { CONFIRMED, INSUFFICIENT, FAILED, UNKNOWN }

    /**
     * Per-flow screen words for a portal-built [UssdFlow]. Non-empty [successWords] replace the
     * built-in Telesom receipt words for that transfer; [failureWords] mark a refusal (nothing sent).
     */
    data class FlowRules(
        val successWords: List<String>,
        val failureWords: List<String>,
        /** Close the transfer's last screen with Cancel (eDahab-style wallets), not OK/Send. */
        val cancelOnFinish: Boolean = false,
        /** Step 2 is the popup PIN (short flows); false = a menu choice (long *111# -> 1 -> 3 ...). */
        val pinSecond: Boolean = true,
    )

    /** Rules of the flow [runSendChain] is running right now (null for built-in bank / phone). */
    @Volatile private var activeRules: FlowRules? = null

    private fun looksLikeFlowFailure(t: String): Boolean {
        val low = t.lowercase()
        // Telesom refusing a PIN ("Invalid merchant Admin PIN") — any method, flow words or not.
        if (isRefusedPin(low)) return true
        val words = activeRules?.failureWords.orEmpty()
        if (words.isEmpty()) return false
        return words.any { low.contains(it) }
    }

    private fun isRefusedPin(t: String): Boolean {
        val low = t.lowercase()
        return low.contains("invalid") && low.contains("pin")
    }

    private fun isSendHardFailure(t: String): Boolean =
        BalanceParser.isHardFailure(t) || looksLikeFlowFailure(t)

    private const val RECEIPT_WAIT_MS = 15_000L
    /**
     * One-shot *806*…# after the PIN: Telesom took ~20s to answer (Oct 15) — longer than the
     * post-PIN menu wait. Wait this long for the USSD receipt or the outbound 898 SMS.
     * Oct 20: phone transfers still timed out at 45s on slow carrier days → 75s.
     */
    private const val ONE_SHOT_REPLY_WAIT_MS = 75_000L

    /** Elapsed time the latest outbound receipt SMS ("u dirtay" / "ku shub") arrived. */
    @Volatile private var lastOutboundReceiptSmsAt = 0L

    /** Called for every trusted outbound receipt SMS so a waiting one-shot transfer can finish. */
    fun noteOutboundReceiptSms(amount: java.math.BigDecimal?) {
        lastOutboundReceiptSmsAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "sendMoney: outbound receipt SMS noted amount=${amount?.toPlainString() ?: "?"}")
    }
    private const val RE_HAA_AFTER_MS = 3_000L
    private const val ERROR_PIN_GRACE_MS = 600L
    /** Dials per transfer that may end in "Internal service error" before giving up this cycle. */
    private const val MAX_CARRIER_ERROR_DIALS = 4
    /**
     * Re-dial of *806* after an "Internal service error" reply waits this long after that reply.
     * Radio log: re-dials ~5s after the error often failed again; ~10s later they went through.
     * (Not applied to the first dial — waiting there did not stop the first error.)
     */
    private const val TRANSFER_DIAL_GAP_MS = 8_000L

    /**
     * After Haa, a transfer counts as sent only once Telesom's final receipt shows
     * ("Waxaad $X ku shubtey …" / "… u dirtay …"). If the Ma hubtaa prompt is still waiting after
     * [RE_HAA_AFTER_MS] and no "USSD code running…" appeared, Haa never reached the carrier — answer
     * it once more. (Cannot double-send: Telesom only accepts it while the prompt is still open.)
     */
    private suspend fun awaitTransferReceipt(
        appCtx: Context,
        haaCapture: String,
        promptSeenAt: Long,
    ): Pair<ReceiptVerdict, String> {
        fun classify(t: String): ReceiptVerdict? {
            if (t.isBlank() || t.contains("hubtaa", ignoreCase = true)) return null
            if (looksLikeFlowFailure(t)) return ReceiptVerdict.FAILED
            if (looksLikeInsufficientBalanceForSend(t)) return ReceiptVerdict.INSUFFICIENT
            if (looksLikeSendMoneySuccessOrBankReceipt(t.lowercase())) return ReceiptVerdict.CONFIRMED
            return null
        }
        classify(haaCapture)?.let { return it to haaCapture }
        // Our own window in front blocks dialog reads (and the Haa answer) — hand focus back.
        YieldFocusForUssd.yield()
        val deadline = promptSeenAt + RECEIPT_WAIT_MS
        var reHaaDone = false
        var ticks = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            val ev = UssdAccessibilityService.dialogEventTextSince(promptSeenAt)
            classify(ev)?.let { return it to ev }
            if (ticks % 5 == 0) {
                val snap = UssdAccessibilityService.quickUssdSnapshot()
                classify(snap)?.let { return it to snap }
                val carrierWorking = ev.contains("ussd code running", ignoreCase = true)
                // The phone's newest dialog event is still the prompt ⇒ no newer screen came up,
                // even when the window read is blocked by focus.
                val promptStillLatest = ev.isEmpty() &&
                    UssdAccessibilityService.dialogEventTextSince(0L).contains("hubtaa", ignoreCase = true)
                if (!reHaaDone && !carrierWorking &&
                    SystemClock.elapsedRealtime() - promptSeenAt > RE_HAA_AFTER_MS &&
                    (snap.contains("hubtaa", ignoreCase = true) || promptStillLatest)
                ) {
                    YieldFocusForUssd.yield()
                    reHaaDone = true
                    Log.w(TAG, "sendMoney: Ma hubtaa still waiting after Haa — answering 1 again")
                    val again = sendStepThroughAccessibility(appCtx, "1", staleMenuRetry = 1)
                    val t = (again as? UssdResult.Message)?.text.orEmpty()
                    classify(t)?.let { return it to t }
                }
            }
            ticks++
            delay(100L)
        }
        Log.w(TAG, "sendMoney: no final receipt ${RECEIPT_WAIT_MS}ms after Ma hubtaa — status unknown")
        return ReceiptVerdict.UNKNOWN to ""
    }

    /**
     * One-shot *806*…# with the PIN already typed: there is no menu to come, only Telesom's final
     * reply. The PIN goes straight into the "Ma hubtaa …" screen (no separate PIN screen), so that
     * prompt is the screen we answered, never the reply. Ends on a receipt / insufficient-funds
     * dialog or the outbound receipt SMS, whichever comes first.
     */
    private suspend fun awaitOneShotReply(pinTypedAt: Long): Pair<ReceiptVerdict, String> {
        fun classify(t: String): ReceiptVerdict? {
            if (t.isBlank() || t.contains("hubtaa", ignoreCase = true)) return null
            if (looksLikeSmsNoiseCapture(t)) return null
            if (looksLikeFlowFailure(t)) return ReceiptVerdict.FAILED
            if (looksLikeInsufficientBalanceForSend(t)) return ReceiptVerdict.INSUFFICIENT
            if (looksLikeSendMoneySuccessOrBankReceipt(t.lowercase())) return ReceiptVerdict.CONFIRMED
            return null
        }
        Log.i(TAG, "sendMoney: one-shot PIN typed — waiting for final reply (no menu expected)")
        YieldFocusForUssd.yield()
        val start = SystemClock.elapsedRealtime()
        val deadline = pinTypedAt + ONE_SHOT_REPLY_WAIT_MS
        var ticks = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            val ev = UssdAccessibilityService.dialogEventTextSince(pinTypedAt).trim()
            classify(ev)?.let {
                Log.i(TAG, "sendMoney: one-shot reply from dialog event after ${SystemClock.elapsedRealtime() - start}ms")
                return it to ev
            }
            if (lastOutboundReceiptSmsAt > pinTypedAt) {
                Log.i(TAG, "sendMoney: one-shot confirmed by receipt SMS after ${SystemClock.elapsedRealtime() - start}ms")
                return ReceiptVerdict.CONFIRMED to "OK"
            }
            if (ticks % 5 == 0) {
                val snap = UssdAccessibilityService.quickUssdSnapshot().trim()
                classify(snap)?.let {
                    Log.i(TAG, "sendMoney: one-shot reply from window read after ${SystemClock.elapsedRealtime() - start}ms")
                    return it to snap
                }
            }
            // SMS heads-up can steal focus mid-wait — re-yield about every 3s.
            if (ticks > 0 && ticks % 30 == 0) YieldFocusForUssd.yield()
            ticks++
            delay(100L)
        }
        Log.w(TAG, "sendMoney: no one-shot reply ${ONE_SHOT_REPLY_WAIT_MS}ms after PIN — status unknown")
        return ReceiptVerdict.UNKNOWN to ""
    }

    fun transferSucceededInResults(results: List<UssdResult>): Boolean {
        val messages = results.filterIsInstance<UssdResult.Message>()
        if (messages.any { looksLikeInsufficientBalanceForSend(it.text) }) return false
        if (messages.any { BalanceParser.looksLikeStackedPhoneUssdModemError(it.text) }) return false
        if (messages.any { looksLikeSendMoneySuccessOrBankReceipt(it.text.lowercase()) }) {
            return true
        }
        if (messages.any { it.text.contains("hubtaa", ignoreCase = true) }) {
            val lastStep = results.lastOrNull()
            if (lastStep is UssdResult.Message) {
                val t = lastStep.text.trim()
                // "OK" sentinel means AX sent Haa but the receipt closed before capture — success.
                if (t.equals("OK", ignoreCase = true) || t.isBlank()) return true
                if (looksLikeSendMoneySuccessOrBankReceipt(t.lowercase())) return true
            }
        }
        return false
    }

    /** Log-safe opener: a stacked `*806*…*{PIN}#` code ends in the PIN — mask that last field. */
    private fun maskOpenerPin(opener: String): String =
        if (opener.count { it == '*' } >= 3) opener.replace(Regex("""\*\d+#$"""), "*****#") else opener

    /** USSD dialers sometimes receive fullwidth * or bidi marks — breaks startsWith("*") checks. */
    private fun normalizeUssd(s: String): String {
        return s.trim()
            .trimStart {
                it == '\u200E' || it == '\u200F' || it == '\u202A' || it == '\u202B' ||
                    it == '\u2066' || it == '\u2067' || it == '\u2068' || it == '\u2069'
            }
            .replace('\uFF0A', '*')
            .replace('\u2217', '*')
    }

    /** `*220*…#` stacked transfer or `*800#` menu transfer — popup opener + AX service PIN. */
    private fun isAxPopupFirstSendStep(s: String): Boolean {
        return PlaceholderUssd.isAxPopupPinSendOpener(normalizeUssd(s))
    }

    private fun isPinDigits(s: String): Boolean {
        val t = s.trim()
        return t.isNotEmpty() && t.all { it.isDigit() } && t.length in 4..12
    }

    /** Still on “Enter Your PIN” after opener inject — must not send menu “5” yet. */
    internal fun looksLikeStillOnPinPrompt(text: String): Boolean {
        val b = text.lowercase()
        if (b.contains("dooro") && b.contains("adeega")) return false
        if (b.contains("enter your pin")) return true
        if (b.contains("geli pin") || b.contains("pin-kaaga") || b.contains("pin kaaga")) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink")) && !b.contains("dooro")) {
            return true
        }
        return false
    }

    private fun looksLikePostPinServiceMenu(text: String): Boolean =
        BalanceParser.looksLikeZaadPostPinServiceMenu(text)

    private fun looksLikeSmsNoiseCapture(text: String): Boolean =
        BalanceParser.looksLikeSmsNoiseUssdCapture(text)

    /** Acceptable screen to continue menu keys (confirmed menu or soft numbered picker). */
    internal fun isUsablePostPinScreen(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.equals("PIN_SENT", ignoreCase = true)) return false
        if (BalanceParser.looksLikeNonUssdForeignAppCapture(t)) return false
        if (looksLikeSmsNoiseCapture(t)) return false
        if (looksLikeStillOnPinPrompt(t)) return false
        if (BalanceParser.looksLikeStackedPhoneUssdModemError(t)) return false
        // Portal flow: any screen asking for input is the next step's screen, whatever it says.
        if (UssdPinBridge.exactFlowSteps && t.lowercase().contains("send") && !t.lowercase().contains("running")) return true
        if (looksLikePostPinServiceMenu(t)) return true
        if (BalanceParser.looksLikeNumberedZaadMenu(t)) return true
        // Long flows (*105*00# -> 1 -> number -> amount -> PIN): the next screen asks for a value.
        if (UssdScreens.looksLikeNumberEntryPrompt(t) || UssdScreens.looksLikeAmountEntryPrompt(t) ||
            UssdScreens.looksLikeSendSummaryPinPrompt(t)
        ) return true
        // One-shot phone-number transfer (e.g. *806*{RECIPIENT}*{AMOUNT}*{PIN2}#): the post-PIN
        // capture can already be the terminal receipt (success or "kuguma filna"), not a menu.
        // Treat it as usable immediately so the caller doesn't burn the full poll budget waiting
        // for a menu that will never appear and misreport a completed answer as "did not finish".
        if (looksLikeSendMoneySuccessOrBankReceipt(t.lowercase())) return true
        if (looksLikeInsufficientBalanceForSend(t)) return true
        // One-shot *806*…# answers the PIN with "Ma hubtaa inaad $X u dirtid …" (confirm: 1. Haa).
        if (t.contains("hubtaa", ignoreCase = true)) return true
        // Non-PIN USSD dialog with real content (AX often truncates titles).
        return t.length > 40 &&
            (
                t.contains("fadlan", ignoreCase = true) ||
                    t.contains("dooro", ignoreCase = true) ||
                    t.contains("adeeg", ignoreCase = true) ||
                    Regex("""(?m)^\s*[1-9][\).\-\:]""").containsMatchIn(t)
                )
    }

    /**
     * [text] is the PIN-session capture (null on timeout). [pinTyped]: AX typed the PIN, so the request
     * may have reached ZAAD. [carrierErrorBeforePin]: the carrier answered the opener with an error
     * ("Internal service error please try again") while the PIN was still armed — nothing was sent.
     */
    private data class OpenerPinResult(
        val text: String?,
        val pinTyped: Boolean,
        val carrierErrorBeforePin: String? = null,
    )

    /**
     * Waits for the opener's PIN capture like `withTimeoutOrNull(timeoutMs) { pinDeferred.await() }`,
     * but returns at once when the dialog shows a carrier error before any PIN screen, instead of
     * sitting on the error popup until the timeout.
     */
    private suspend fun awaitOpenerPin(
        pinDeferred: kotlinx.coroutines.CompletableDeferred<String?>,
        timeoutMs: Long,
        dialedAt: Long,
    ): OpenerPinResult {
        var deadline = SystemClock.elapsedRealtime() + timeoutMs
        // Slow network: the first screen can take longer than the timeout. While the phone still
        // shows "USSD code running…" and nothing was typed, keep waiting (up to this hard cap)
        // instead of moving on and typing the next step into the wrong screen.
        val hardCap = dialedAt + timeoutMs + OPENER_SLOW_EXTRA_MS
        var errorSeenAt = 0L
        while (true) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                val ev = UssdAccessibilityService.dialogEventTextSince(dialedAt).trim()
                val stillRunning = UssdPinBridge.armedPin != null &&
                    (ev.isEmpty() || ev.contains("USSD code running", ignoreCase = true))
                if (stillRunning && SystemClock.elapsedRealtime() < hardCap) {
                    Log.w(TAG, "sendMoney: opener still running — wait longer for its first screen")
                    deadline = hardCap
                } else {
                    break
                }
            }
            if (pinDeferred.isCompleted) {
                return OpenerPinResult(pinDeferred.await(), pinTyped = UssdPinBridge.armedPin == null)
            }
            // PIN still armed ⇒ no PIN field has been filled, so an error now is the carrier
            // rejecting the request itself.
            if (UssdPinBridge.armedPin != null) {
                val ev = UssdAccessibilityService.dialogEventTextSince(dialedAt).trim()
                if (ev.isNotEmpty() && isSendHardFailure(ev)) {
                    if (errorSeenAt == 0L) errorSeenAt = SystemClock.elapsedRealtime()
                    // An older error popup can replay its text just as the real PIN screen opens;
                    // give the PIN a moment to go in before calling this attempt failed.
                    if (SystemClock.elapsedRealtime() - errorSeenAt >= ERROR_PIN_GRACE_MS) {
                        return OpenerPinResult(null, pinTyped = false, carrierErrorBeforePin = ev)
                    }
                }
            }
            delay(50L)
        }
        val pinTyped = UssdPinBridge.armedPin == null
        return OpenerPinResult(if (pinDeferred.isCompleted) pinDeferred.await() else null, pinTyped)
    }

    private val OPENER_SLOW_EXTRA_MS = 15_000L

    private suspend fun readUssdCapture(timeoutMs: Long): String {
        UssdPinBridge.abortReadUssdTextCapture()
        val deferred = UssdPinBridge.beginReadUssdTextCapture()
        UssdAccessibilityService.scheduleReadCaptureAssisted()
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }.orEmpty().trim()
        } finally {
            UssdPinBridge.abortReadUssdTextCapture()
            UssdAccessibilityService.cancelReadCaptureSchedules()
        }
    }

    /**
     * After PIN + Send, AX often returns empty / stale PIN text before ZAAD shows the menu.
     * Poll until the service picker is visible so we do not type menu digits into the PIN field.
     */
    private suspend fun awaitPostPinServiceMenu(
        initial: String?,
        extended: Boolean = false,
        /** Opener path only: the pre-armed next key belongs to this menu, so type it on sight. */
        typePreArmedNext: Boolean = false,
    ): String? {
        val start = initial.orEmpty()
        if (isUsablePostPinScreen(start)) return start
        val needsWait = start.equals("PIN_SENT", ignoreCase = true) ||
            looksLikeStillOnPinPrompt(start) ||
            start.isBlank() ||
            !isUsablePostPinScreen(start)
        if (!needsWait) return start

        Log.w(
            TAG,
            "sendMoney: waiting for post-PIN ZAAD menu before menu keys extended=$extended"
        )
        YieldFocusForUssd.yield()
        delay(if (extended) 200L else 60L)

        // Fast phase: check the phone's dialog event text every 50ms (free) and do a single-walk
        // window read every 200ms for menus that show without an event.
        val fastStart = SystemClock.elapsedRealtime()
        // The reply to the PIN can land as a dialog event before this wait starts (one-shot *806*
        // showed "Ma hubtaa…" 11ms after the PIN) — accept events from the PIN submit onward.
        val lastInject = UssdPinBridge.lastInjectAtElapsed
        val eventFloor = if (lastInject > 0L && fastStart - lastInject in 0L..30_000L) lastInject else fastStart
        val fastDeadline = fastStart + if (extended) 14_000L else 12_000L
        var ticks = 0
        while (SystemClock.elapsedRealtime() < fastDeadline) {
            val fromEvent = UssdAccessibilityService.dialogEventTextSince(eventFloor).trim()
            val snap = when {
                fromEvent.isNotEmpty() && isUsablePostPinScreen(fromEvent) -> fromEvent
                ticks % 4 == 0 -> UssdAccessibilityService.quickUssdSnapshot().trim()
                else -> ""
            }
            ticks++
            if (snap.isNotEmpty() && isUsablePostPinScreen(snap)) {
                Log.i(
                    TAG,
                    "sendMoney: post-PIN menu ready after ${SystemClock.elapsedRealtime() - fastStart}ms " +
                        "(${if (snap === fromEvent) "event" else "read"})"
                )
                if (typePreArmedNext) UssdAccessibilityService.typePreArmedNextOn(snap)
                return snap
            }
            // SMS heads-up can steal focus mid-wait — re-yield about every 3s.
            if (ticks % 60 == 0) YieldFocusForUssd.yield()
            delay(50L)
        }

        val deadline = SystemClock.elapsedRealtime() + if (extended) 10_000L else 6_000L
        var attempt = 0
        var lastNonEmpty = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            if (attempt > 0) {
                delay(
                    when {
                        attempt > 15 -> 320L
                        attempt > 8 -> 240L
                        else -> 160L
                    }
                )
            }
            // SMS/heads-up often steals focus mid-wait — re-yield periodically.
            if (attempt > 0 && attempt % 6 == 0) {
                YieldFocusForUssd.yield()
                delay(120L)
            }
            val snapWait = when {
                attempt > 10 -> 2_400L
                attempt > 5 -> 1_400L
                attempt > 2 -> 800L
                else -> 400L
            }
            // A slow carrier menu can arrive only as a dialog event while our app holds focus
            // (window reads are skipped then) — check it on every attempt, not just the fast phase.
            val lateEvent = UssdAccessibilityService.dialogEventTextSince(eventFloor).trim()
            if (lateEvent.isNotEmpty() && isUsablePostPinScreen(lateEvent)) {
                Log.i(TAG, "sendMoney: post-PIN menu ready from dialog event (attempt=$attempt)")
                return lateEvent
            }
            var snap = UssdAccessibilityService.snapshotPhoneUssdTextNow(snapWait).trim()
            if (snap.isEmpty() || looksLikeSmsNoiseCapture(snap) || looksLikeStillOnPinPrompt(snap)) {
                val readTimeout = when {
                    attempt > 12 -> 3_000L
                    attempt > 6 -> 1_200L
                    attempt > 2 -> 600L
                    else -> 400L
                }
                val read = readUssdCapture(readTimeout)
                if (read.isNotBlank() && !looksLikeSmsNoiseCapture(read)) {
                    snap = read
                }
            }
            attempt++
            if (snap.isEmpty() || looksLikeSmsNoiseCapture(snap)) {
                if (attempt == 1 || attempt % 5 == 0) {
                    Log.d(TAG, "sendMoney: post-PIN poll attempt=$attempt (empty/noise)")
                }
                continue
            }
            lastNonEmpty = snap
            if (attempt == 1 || attempt % 5 == 0) {
                Log.d(
                    TAG,
                    "sendMoney: post-PIN poll attempt=$attempt len=${snap.length} " +
                        "preview=${snap.take(72).replace('\n', ' ')}"
                )
            }
            if (isUsablePostPinScreen(snap)) {
                Log.i(TAG, "sendMoney: post-PIN menu ready (attempt=$attempt)")
                return snap
            }
            if (BalanceParser.looksLikeStackedPhoneUssdModemError(snap)) {
                // Transient MMI flash — keep polling a bit; only abort if it persists.
                if (attempt > 8) {
                    Log.w(TAG, "sendMoney: MMI/connection while waiting for post-PIN menu")
                    return null
                }
            }
        }

        Log.w(TAG, "sendMoney: post-PIN deadline — final extended capture")
        YieldFocusForUssd.yield()
        delay(250L)
        val finalEvent = UssdAccessibilityService.dialogEventTextSince(eventFloor).trim()
        if (finalEvent.isNotEmpty() && isUsablePostPinScreen(finalEvent)) {
            Log.i(TAG, "sendMoney: post-PIN menu recovered from dialog event len=${finalEvent.length}")
            return finalEvent
        }
        val last = readUssdCapture(5_000L).ifBlank {
            UssdAccessibilityService.snapshotPhoneUssdTextNow(2_500L).trim()
        }.ifBlank { lastNonEmpty }
        if (isUsablePostPinScreen(last)) {
            Log.i(TAG, "sendMoney: post-PIN menu recovered on final capture len=${last.length}")
            return last
        }
        Log.w(TAG, "sendMoney: post-PIN menu not confirmed after $attempt polls")
        return null
    }

    /**
     * PIN dialog still open after opener — inject PIN again without re-dialing *800# (avoids MMI).
     */
    private suspend fun reinjectPinOnLiveDialog(
        appCtx: Context,
        pinDigits: String,
        ut: UssdRuntimeTimings,
    ): String? {
        if (!UssdAccessibilityService.hasLingeringOverlay(appCtx)) {
            Log.w(TAG, "sendMoney: reinject PIN skipped — no live USSD overlay")
            return null
        }
        val snap = UssdAccessibilityService.snapshotPhoneUssdTextNow(1_200L).trim()
        if (snap.isNotBlank() && isUsablePostPinScreen(snap)) return snap
        if (snap.isNotBlank() &&
            !looksLikeStillOnPinPrompt(snap) &&
            !snap.equals("PIN_SENT", ignoreCase = true) &&
            !looksLikeSmsNoiseCapture(snap)
        ) {
            // Not a PIN screen — don't retype PIN into a menu.
            return if (isUsablePostPinScreen(snap)) snap else null
        }
        Log.w(TAG, "sendMoney: re-injecting PIN into live dialog (no re-dial)")
        YieldFocusForUssd.yield()
        UssdPinBridge.abortSession()
        UssdAccessibilityService.prepareArmedInjectSession()
        val deferred = UssdPinBridge.beginPinSession(pinDigits)
        UssdAccessibilityService.scheduleArmedInjectKicks()
        delay(ut.sendArmDelayPinSlowMs.coerceAtLeast(350L))
        val captured = withTimeoutOrNull(ut.sendPinAfterOpenTimeoutMs) { deferred.await() }
            ?.trim()
            .orEmpty()
        if (captured.isBlank() || captured.equals("PIN_SENT", ignoreCase = true) ||
            looksLikeStillOnPinPrompt(captured)
        ) {
            return awaitPostPinServiceMenu(
                captured.ifBlank { "PIN_SENT" },
                extended = true,
            )
        }
        if (isUsablePostPinScreen(captured)) return captured
        return awaitPostPinServiceMenu(captured, extended = true)
    }

    /**
     * Full recovery: clear stale UI, re-launch opener + PIN once, then wait for menu.
     */
    private suspend fun relaunchOpenerForPostPin(
        appCtx: Context,
        executor: UssdExecutor,
        opener: String,
        pinDigits: String,
        ut: UssdRuntimeTimings,
        fastTransfer: Boolean,
    ): String? {
        Log.w(TAG, "sendMoney: post-PIN full recovery — dismiss + re-dial opener once")
        UssdPinBridge.abortSession()
        UssdAccessibilityService.recoverStaleUssdSession(appCtx, backPresses = 2, gapMs = 250L)
        delay(ut.carrierFailureBackoffMs.coerceIn(400L..900L))
        UssdAccessibilityService.awaitGapSinceLastUssdReply(TRANSFER_DIAL_GAP_MS)
        YieldFocusForUssd.yieldAndSettle(280L)
        val pinDeferred = UssdPinBridge.beginPinSession(pinDigits)
        delay(if (fastTransfer) ut.sendOpenerPinDelayFastMs else ut.sendOpenerPinDelaySlowMs)
        val dialedAt = SystemClock.elapsedRealtime()
        val launched = executor.launchSystemUssdPopup(opener)
        if (!launched) {
            UssdPinBridge.abortSession()
            Log.w(TAG, "sendMoney: post-PIN recovery launch failed")
            return null
        }
        val pinResult = awaitOpenerPin(pinDeferred, ut.sendPinAfterOpenTimeoutMs, dialedAt)
        if (pinResult.carrierErrorBeforePin != null) {
            UssdPinBridge.abortSession()
            Log.w(TAG, "sendMoney: post-PIN recovery — carrier error before PIN (nothing sent)")
            UssdAccessibilityService.dismissUntilClear(appCtx)
            return null
        }
        val captured = pinResult.text
            ?.trim()
            .orEmpty()
            .ifBlank { "PIN_SENT" }
        if (BalanceParser.looksLikeStackedPhoneUssdModemError(captured) ||
            isSendHardFailure(captured)
        ) {
            Log.w(TAG, "sendMoney: post-PIN recovery hit MMI/hard failure")
            return null
        }
        if (isUsablePostPinScreen(captured)) return captured
        return awaitPostPinServiceMenu(captured, extended = true)
    }

    /**
     * Steps Telephony cannot send mid-session (menu keys, amounts) — must use Accessibility
     * when continuing a *800# / *220*…# session.
     */
    fun isBareInSessionSendStep(step: String): Boolean = shouldInjectSendFollowUpViaAccessibility(step)

    /**
     * After *800# / *220*…# + AX PIN, Telephony [TelephonyManager.sendUssdRequest] cannot send
     * in-session menu keys ("5", "2") on many devices — use Accessibility instead.
     */
    /**
     * Same balance summary + "OK" after a menu digit means we never left the old USSD session
     * (common when the balance overlay was still open).
     */
    private fun looksLikeStaleZaadBalanceOkScreen(text: String): Boolean {
        val t = text.lowercase()
        if (t.length > 900) return false
        // Real carrier errors (e.g. "Hadhaagaagu kuguma filna… OK") must not be retried as stale.
        if (looksLikeInsufficientBalanceForSend(t)) return false
        // Bank top-up / transfer receipts often repeat "hadhaaga…" plus an OK control — not stale menu.
        if (looksLikeSendMoneySuccessOrBankReceipt(t)) return false
        // Avoid "ok" inside words (book, token, account…); match a standalone OK / acknowledgment.
        if (!Regex("""(?iu)(?<!\p{L})ok(?!\p{L})""").containsMatchIn(text)) return false
        if (!t.contains("hadhaag") && !t.contains("xisaab")) return false
        if (t.contains("dooro") && t.contains("adeega")) return false
        if (t.contains("fadlan") && t.contains("lacag")) return false
        if (t.contains("geli") || t.contains("gali")) return false
        if (t.contains("maclum") || t.contains("macluum")) return false
        return true
    }

    /** Lines that look like money movement / deposit success, not a stuck ZAAD balance-only overlay. */
    private fun looksLikeSendMoneySuccessOrBankReceipt(t: String): Boolean {
        activeRules?.successWords?.takeIf { it.isNotEmpty() }?.let { words ->
            val low = t.lowercase()
            return !looksLikeFlowFailure(low) && words.any { low.contains(it) }
        }
        if (t.contains("bank account") || t.contains("account-kaaga") || t.contains("account kaaga")) return true
        if (t.contains("ku shub") || t.contains("shubtey") || t.contains("shubay") || t.contains("shubtay")) return true
        if (t.contains("waxaad") && (t.contains("dirtay") || t.contains("sariftay") || t.contains("haysatay"))) return true
        if (t.contains("ayaad u dirtay") || t.contains("ka heshay")) return true
        if (t.contains("waxaad slsh")) return true
        if (t.contains("tixraac") && (t.contains("sariftay") || t.contains("waxaad"))) return true
        // e.g. "Waxaad $1 ku shubtey bank account…"
        if (Regex("""(?i)waxaad\s*\$""").containsMatchIn(t) && (t.contains("shub") || t.contains("bank"))) return true
        return false
    }

    private fun looksLikeInsufficientBalanceForSend(t: String): Boolean {
        val b = t.lowercase()
        return b.contains("kuguma filna") ||
            b.contains("kuma filna") ||
            b.contains("insufficient") ||
            // Somtel: "Hadhaa Kugu Filan Kuguma Jiro" (you do not have enough balance).
            // Somtel: "Hadhaa Kugu Filani Kuuguma Jiro." (spelling varies: kuguma / kuuguma, filan / filani).
            Regex("""ku+gu+ma\s+jiro""").containsMatchIn(b) ||
            (b.contains("filan") && b.contains("jiro") && b.contains("hadha")) ||
            (b.contains("hadhaaga") && b.contains("waa") && b.contains("filna"))
    }

    fun isInsufficientBalanceMessage(text: String): Boolean =
        looksLikeInsufficientBalanceForSend(text)

    /** Parse "Hadhaagaagu waa 0.081" style balance from an insufficient-funds USSD line. */
    fun parseBalanceFromInsufficientMessage(text: String): java.math.BigDecimal? {
        if (!looksLikeInsufficientBalanceForSend(text)) return null
        // The number right after "waa" is the wallet; read it first so trailing reference / account
        // digits (e.g. "…waa 0.0014------4200 OK") can never be taken as the balance.
        return Regex("""(?i)waa[ \t]*\$?[ \t]*([\d]+(?:[.,]\d+)?)""")
            .find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace(',', '.')
            ?.toBigDecimalOrNull()
            ?: BalanceParser.parseLargestPositiveAmount(text)
    }

    /** After “Ma hubtaa … Haa”, the next template line is often redundant (PIN already entered). */
    private fun isPostConfirmHaaStep(step: String, results: List<UssdResult>): Boolean {
        if (step.trim() != "1") return false
        return results.filterIsInstance<UssdResult.Message>().any {
            it.text.contains("hubtaa", ignoreCase = true)
        }
    }

    private fun shouldInjectSendFollowUpViaAccessibility(step: String): Boolean {
        val t = step.trim()
        if (t.isEmpty()) return false
        val c0 = t[0]
        if (c0 == '*' || c0 == '#') return false
        if (t.all { it.isDigit() }) return true
        return t.matches(Regex("""^\d+\.\d{1,6}$"""))
    }

    private suspend fun sendStepThroughAccessibility(
        appCtx: Context,
        step: String,
        staleMenuRetry: Int = 0,
        lastCapture: String = "",
    ): UssdResult {
        val ut = UssdPinBridge.ussdTimings
        val t = step.trim()
        val preArmed = if (staleMenuRetry == 0) UssdPinBridge.takePreArmed(t) else null
        val deferred = if (preArmed != null) {
            Log.d(TAG, "sendMoney: step already typed by AX on prompt — awaiting its reply")
            preArmed
        } else {
            armStepSession(appCtx, t, lastCapture, ut)
        }
        val captured = withTimeoutOrNull(ut.sendAxFollowTimeoutMs) { deferred.await() }
        if (captured.isNullOrBlank()) {
            UssdPinBridge.abortSession()
            Log.w(TAG, "sendMoney: AX follow-up timeout stepLen=${t.length}")
            return UssdResult.Failure(-6, "accessibility follow-up timeout")
        }
        val singleMenuDigit = t.length == 1 && t[0].isDigit()
        if (singleMenuDigit && staleMenuRetry < 1 && looksLikeStaleZaadBalanceOkScreen(captured)) {
            Log.w(TAG, "sendMoney: menu digit produced stale balance screen — BACK + retry once")
            UssdPinBridge.abortSession()
            UssdAccessibilityService.dismissUntilClear(appCtx)
            delay(maxOf(ut.sendStaleMenuRetryMs, 450L))
            return sendStepThroughAccessibility(appCtx, step, staleMenuRetry + 1)
        }
        if (isSendHardFailure(captured)) {
            UssdPinBridge.abortSession()
            UssdAccessibilityService.recoverStaleUssdSession(appCtx)
        }
        if (BalanceParser.looksLikeNonUssdForeignAppCapture(captured)) {
            // A wallet app's own screen or a live call UI, not the USSD dialog — treat like a
            // capture timeout so the caller re-captures the real menu instead of recording this.
            Log.w(TAG, "sendMoney: AX follow-up captured non-USSD foreign app screen — retrying")
            return UssdResult.Failure(-6, "accessibility follow-up captured non-USSD screen")
        }
        return UssdResult.Message(captured)
    }

    /** 3+ digits: service/bank secrets; also a full {BANK_PIN} match (1–2 digits) so a menu session is
     *  never armed on "Fadlan Geli … sirta ee Bangiga" (AX would skip-inject or stall).
     *  A portal flow types recipients and amounts as follow-ups too, so there only the real PIN /
     *  PIN2 count — a phone number armed as a PIN waits forever on "Fadlan Geli Mobile-ka". */
    private fun isPinSendStep(t: String, bankDigits: String, pinDigits: String): Boolean {
        val digits = t.filter { it.isDigit() }
        if (bankDigits.isNotEmpty() && digits == bankDigits) return true
        if (activeRules != null) return t.all { it.isDigit() } && t == pinDigits
        return t.length in 3..12 && t.all { it.isDigit() }
    }

    /**
     * Screens on which the chain continues with the next template input — mirrors the stop checks
     * [runSendChain] applies to each step's reply, so a pre-armed input is never typed where the
     * chain would abort, finish or retry instead.
     */
    private fun preArmAllowedOn(screen: String, currentIsSingleMenuDigit: Boolean, needPostPinMenu: Boolean): Boolean {
        if (looksLikeInsufficientBalanceForSend(screen)) return false
        if (looksLikeSendMoneySuccessOrBankReceipt(screen)) return false
        if (isSendHardFailure(screen)) return false
        if (BalanceParser.looksLikeStackedPhoneUssdModemError(screen)) return false
        if (BalanceParser.looksLikeNonUssdForeignAppCapture(screen)) return false
        if (looksLikeSmsNoiseCapture(screen)) return false
        if (currentIsSingleMenuDigit && looksLikeStaleZaadBalanceOkScreen(screen)) return false
        if (needPostPinMenu && !isUsablePostPinScreen(screen)) return false
        return true
    }

    private suspend fun armStepSession(
        appCtx: Context,
        t: String,
        lastCapture: String,
        ut: UssdRuntimeTimings,
    ): kotlinx.coroutines.CompletableDeferred<String?> {
        UssdPinBridge.abortSession()
        UssdAccessibilityService.prepareArmedInjectSession()
        val prefs = SecurePrefs(appCtx)
        val bankDigits = prefs.activeTransferPin2.filter { it.isDigit() }
        val isPinStep = isPinSendStep(t, bankDigits, PlaceholderUssd.resolvePinDigitsForUssd(prefs.pin))
        val deferred = if (isPinStep) {
            UssdPinBridge.beginPinSession(t)
        } else {
            UssdPinBridge.beginMenuSession(t)
        }
        UssdAccessibilityService.scheduleArmedInjectKicks()
        // If the previous capture already shows an interactive USSD prompt the carrier has advanced
        // the dialog — inject immediately with only a minimal event-queue yield (15ms).
        // Same for a PIN step when the capture is the bank/service PIN prompt it answers.
        val dialogReadyNow = lastCapture.isNotBlank() && (
            if (isPinStep) {
                looksLikeStillOnPinPrompt(lastCapture)
            } else {
                isUsablePostPinScreen(lastCapture) && !looksLikeStillOnPinPrompt(lastCapture)
            }
            )
        val pinDelayMs = when {
            dialogReadyNow -> 0L
            !isPinStep -> ut.sendArmDelayNonPinMs
            UssdPinBridge.isFastTransferCapture() && t.length >= 6 -> ut.sendArmDelayPinFastLongMs
            UssdPinBridge.isFastTransferCapture() -> ut.sendArmDelayPinFastShortMs
            else -> ut.sendArmDelayPinSlowMs
        }
        if (pinDelayMs > 0L) delay(pinDelayMs)
        return deferred
    }

    suspend fun runSendChain(
        context: Context,
        executor: UssdExecutor,
        steps: List<String>,
        prefs: SecurePrefs,
        initialStepIndex: Int = 0,
        onEachStep: ((stepIndex: Int, result: UssdResult) -> Unit)? = null,
        /**
         * When balance was already *800# / *888# and send template starts with menu keys (no new
         * `*800#` line), Telephony must not be used for those keys — same USSD session continues.
         */
        assumeAccessibilityMenuFollowUps: Boolean = false,
        /** Portal-built flow being run; its first step is the popup opener, its second the popup PIN. */
        flowRules: FlowRules? = null,
    ): SendChainOutcome {
        activeRules = flowRules
        UssdPinBridge.exactFlowSteps = flowRules != null
        UssdAccessibilityService.preferCancelOnReceipt = flowRules?.cancelOnFinish == true
        try {
            return runSendChainSteps(
                context, executor, steps, prefs, initialStepIndex, onEachStep,
                assumeAccessibilityMenuFollowUps, isFlow = flowRules != null,
                flowMenuSecond = flowRules?.pinSecond == false,
            )
        } finally {
            UssdPinBridge.exactFlowSteps = false
            activeRules = null
            UssdAccessibilityService.preferCancelOnReceipt = false
        }
    }

    private suspend fun runSendChainSteps(
        context: Context,
        executor: UssdExecutor,
        steps: List<String>,
        prefs: SecurePrefs,
        initialStepIndex: Int,
        onEachStep: ((stepIndex: Int, result: UssdResult) -> Unit)?,
        assumeAccessibilityMenuFollowUps: Boolean,
        isFlow: Boolean,
        flowMenuSecond: Boolean = false,
    ): SendChainOutcome = withContext(Dispatchers.Main) {
        val appCtx = context.applicationContext
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
        val ut = UssdPinBridge.ussdTimings
        val trimmed = steps.map { it.trim() }.filter { it.isNotEmpty() }
        if (trimmed.isEmpty()) return@withContext SendChainOutcome(emptyList(), false)

        val axEnabled = UssdAccessibilityService.isEnabled(appCtx)
        val preferAx = prefs.useAccessibilityUssdPin && axEnabled
        val transferPauseMs = prefs.transferStepDelayMs.coerceAtLeast(ut.sendStepDelayFloorMs)

        val results = mutableListOf<UssdResult>()
        var transferSucceeded = false
        var insufficientFunds = false
        /** Elapsed time the Ma hubtaa prompt first came back; from then on Haa may have gone through. */
        var confirmPromptSeenAt = 0L
        fun finish(): SendChainOutcome =
            SendChainOutcome(
                results.toList(),
                transferSucceeded,
                insufficientFunds,
                confirmationUnknown = confirmPromptSeenAt != 0L && !transferSucceeded && !insufficientFunds,
            )
        /** Resolve a Haa step from Telesom's final receipt; never assume success. */
        suspend fun settleAfterHaa(haaCapture: String) {
            // Haa is being resolved, so the prompt was up: never let this fall back to "retryable".
            if (confirmPromptSeenAt == 0L) confirmPromptSeenAt = SystemClock.elapsedRealtime()
            val (verdict, receipt) = awaitTransferReceipt(appCtx, haaCapture, confirmPromptSeenAt)
            when (verdict) {
                ReceiptVerdict.CONFIRMED -> {
                    Log.i(TAG, "sendMoney: final receipt received — transfer confirmed")
                    if (receipt != haaCapture) results.add(UssdResult.Message(receipt))
                    transferSucceeded = true
                }
                ReceiptVerdict.INSUFFICIENT -> {
                    Log.w(TAG, "sendMoney: carrier rejected after Haa — balance not enough")
                    if (receipt != haaCapture) results.add(UssdResult.Message(receipt))
                    insufficientFunds = true
                }
                // Refused after Haa: conservative — stays "not confirmed", never retried.
                ReceiptVerdict.FAILED, ReceiptVerdict.UNKNOWN -> Unit
            }
            UssdAccessibilityService.dismissReceiptGently(appCtx)
        }
        fun appendAndNotify(r: UssdResult) {
            results.add(r)
            val n = initialStepIndex + results.size
            Log.d(TAG, "sendMoney: step $n -> ${r::class.simpleName}")
            onEachStep?.invoke(n, r)
        }

        // No accessibility service: only Telephony API (PIN-in-dialog won't work reliably).
        if (!axEnabled) {
            val chain = executor.sendChain(trimmed, betweenStepsMs = transferPauseMs)
            chain.forEach { appendAndNotify(it) }
            transferSucceeded = transferSucceededInResults(results)
            return@withContext finish()
        }

        val fastTransfer = preferAx
        if (fastTransfer) UssdPinBridge.setFastTransferCapture(true)
        try {
            var i = 0
            /** True after *800# / *220*…# popup + successful AX PIN — remaining steps use AX, not Telephony. */
            var useAccessibilityFollowUps = assumeAccessibilityMenuFollowUps
            var followUpTimeoutRecoveredOnce = false
            /** Set when each send step starts — dialog events after it are that step's reply. */
            var stepStartedAt = SystemClock.elapsedRealtime()
            var lastStepCapture = ""
            fun betweenStepPause(): Long = transferPauseMs
            val bankDigits = prefs.activeTransferPin2.filter { it.isDigit() }
            val pinDigits = PlaceholderUssd.resolvePinDigitsForUssd(prefs.pin)
            /**
             * Hand AX the input that follows the current step so it is typed the instant its prompt
             * shows (no coroutine round trip, no keyboard wait). Replaces any stale hint.
             */
            fun armNextStep(nextIndex: Int, currentStep: String?, needPostPinMenu: Boolean) {
                val next = trimmed.getOrNull(nextIndex)?.let { normalizeUssd(it).trim() }
                if (next == null || !preferAx || !shouldInjectSendFollowUpViaAccessibility(next) ||
                    (currentStep != null && isPostConfirmHaaStep(currentStep, results))
                ) {
                    UssdPinBridge.setPreArmNext(null)
                    return
                }
                val single = currentStep?.trim()?.let { it.length == 1 && it[0].isDigit() } == true
                UssdPinBridge.setPreArmNext(
                    UssdPinBridge.PreArm(next, isPinSendStep(next, bankDigits, pinDigits)) { screen ->
                        preArmAllowedOn(screen, single, needPostPinMenu)
                    }
                )
            }
            while (i < trimmed.size) {
                val openerRaw = trimmed[i]
                val opener = normalizeUssd(openerRaw)
                // A flow's step 2 is always the popup PIN (portal-enforced), whatever its length.
                val flowOpener = isFlow && i == 0
                val nextPinDigits = if (i + 1 < trimmed.size &&
                    (isPinDigits(trimmed[i + 1]) || (flowOpener && trimmed[i + 1].all { it.isDigit() }))
                ) {
                    trimmed[i + 1]
                } else {
                    null
                }
                val axPopupOpener = isAxPopupFirstSendStep(opener) || flowOpener
                Log.d(
                    TAG,
                    "sendMoney: axEnabled=$axEnabled preferAx=$preferAx axPopupOpener=$axPopupOpener " +
                        "openerLen=${opener.length} openerPreview=${maskOpenerPin(opener).take(28)}"
                )
                if (axPopupOpener) {
                    val pinDigits = nextPinDigits ?: PlaceholderUssd.resolvePinDigitsForUssd(prefs.pin)
                    Log.i(TAG, "sendMoney: popup opener → AX service PIN, then menu/stacked follow-up")
                    // Somtel was busy (546) or slow in the last 2 min: give it a moment before a new session.
                    val sinceTrouble = SystemClock.elapsedRealtime() - UssdAccessibilityService.lastCarrierTroubleAt
                    if (UssdAccessibilityService.lastCarrierTroubleAt > 0L && sinceTrouble < 120_000L) {
                        Log.i(TAG, "sendMoney: carrier was busy/slow ${sinceTrouble / 1000}s ago — pause 4000ms before dial")
                        delay(4_000L)
                    }
                    var openerAttempt = 0
                    // Every retry below happens before any PIN was typed, so nothing was sent yet.
                    val maxOpenerAttempts = 3
                    var captured: String? = null
                    var pinTyped = false
                    var carrierErrorDials = 0
                    while (openerAttempt < maxOpenerAttempts) {
                        openerAttempt++
                        UssdAccessibilityService.awaitUssdLineFree()
                        if (carrierErrorDials > 0) {
                            UssdAccessibilityService.awaitGapSinceLastUssdReply(TRANSFER_DIAL_GAP_MS)
                        }
                        // Same PIN hand-off as the balance opener: fresh inject state, PIN armed,
                        // backup kicks scheduled, dial at once — PIN goes in the moment its screen shows.
                        UssdAccessibilityService.prepareArmedInjectSession()
                        UssdPinBridge.abortSession()
                        // Long flows: step 2 is a menu choice ("1" on "1.Dollar 2.Shilling"), not a PIN.
                        val pinDeferred = if (flowMenuSecond && i == 0) {
                            UssdPinBridge.beginMenuSession(pinDigits)
                        } else {
                            UssdPinBridge.beginPinSession(pinDigits)
                        }
                        UssdAccessibilityService.scheduleArmedInjectKicks()
                        val dialedAt = SystemClock.elapsedRealtime()
                        val launched = executor.launchSystemUssdPopup(opener)
                        Log.d(TAG, "sendMoney: dial took ${SystemClock.elapsedRealtime() - dialedAt}ms")
                        if (!launched) {
                            UssdPinBridge.abortSession()
                            if (openerAttempt < maxOpenerAttempts) {
                                Log.w(
                                    TAG,
                                    "sendMoney: popup launch failed — dismiss + retry " +
                                        "($openerAttempt/$maxOpenerAttempts)"
                                )
                                UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                                delay(ut.carrierFailureBackoffMs)
                                continue
                            }
                            appendAndNotify(
                                UssdResult.Failure(
                                    UssdResult.FAILURE_USSD_LAUNCH,
                                    "failed to launch transfer USSD popup"
                                )
                            )
                            return@withContext finish()
                        }
                        armNextStep(i + if (nextPinDigits != null) 2 else 1, null, needPostPinMenu = true)
                        val pinResult = awaitOpenerPin(pinDeferred, ut.sendPinAfterOpenTimeoutMs, dialedAt)
                        val carrierError = pinResult.carrierErrorBeforePin
                        if (carrierError != null) {
                            UssdPinBridge.abortSession()
                            val cleared = UssdAccessibilityService.dismissUntilClear(appCtx)
                            carrierErrorDials++
                            if (carrierErrorDials < MAX_CARRIER_ERROR_DIALS) {
                                // The re-dial waits TRANSFER_DIAL_GAP_MS after this error reply at the
                                // top of the loop — dialing sooner just gets the same error.
                                Log.w(
                                    TAG,
                                    "sendMoney: carrier error before PIN (nothing sent) — re-dial " +
                                        "($carrierErrorDials/$MAX_CARRIER_ERROR_DIALS, popup cleared=$cleared)"
                                )
                                // Carrier-error dials have their own budget, separate from launch/MMI retries.
                                openerAttempt--
                                continue
                            }
                            Log.w(TAG, "sendMoney: carrier error before PIN on every attempt — not sent")
                            appendAndNotify(
                                UssdResult.Failure(
                                    UssdResult.FAILURE_USSD_LAUNCH,
                                    "carrier error before PIN — not sent"
                                )
                            )
                            return@withContext finish()
                        }
                        pinTyped = pinResult.pinTyped
                        captured = pinResult.text
                        if (captured.isNullOrBlank()) {
                            UssdPinBridge.abortSession()
                            // AX often injects PIN + Send successfully but then reads the launcher
                            // (empty / implausible capture). Re-dialing *800# causes
                            // "Connection problem or invalid MMI". Continue menu steps instead.
                            Log.w(
                                TAG,
                                "sendMoney: empty/implausible capture after PIN opener " +
                                    "(attempt $openerAttempt) — continue AX follow-ups, do not re-dial"
                            )
                            captured = "PIN_SENT"
                            useAccessibilityFollowUps = preferAx
                            break
                        }
                        if (BalanceParser.looksLikeStackedPhoneUssdModemError(captured) &&
                            openerAttempt < maxOpenerAttempts
                        ) {
                            Log.w(
                                TAG,
                                "sendMoney: MMI/connection on opener — dismiss + retry " +
                                    "($openerAttempt/$maxOpenerAttempts)"
                            )
                            UssdAccessibilityService.dismissUntilClear(appCtx)
                            delay(ut.carrierFailureBackoffMs)
                            continue
                        }
                        if (isSendHardFailure(captured)) {
                            Log.w(TAG, "sendMoney: hard failure detected on opener, aborting transfer")
                            // Wrong PIN: stop here — retrying it can lock the wallet.
                            if (isRefusedPin(captured)) confirmPromptSeenAt = SystemClock.elapsedRealtime()
                            UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                            appendAndNotify(UssdResult.Message(captured))
                            return@withContext finish()
                        }
                        useAccessibilityFollowUps = preferAx
                        break
                    }
                    // One-shot *806*…# carries recipient + amount in the code: once its PIN was typed the
                    // money may already be gone, so re-dialing it could send twice.
                    val oneShot = i + (if (nextPinDigits != null) 2 else 1) >= trimmed.size
                    val first = captured.orEmpty()
                    if (oneShot && pinTyped &&
                        !looksLikeSendMoneySuccessOrBankReceipt(first.lowercase()) &&
                        !looksLikeInsufficientBalanceForSend(first)
                    ) {
                        UssdAccessibilityService.dialogEventTextSince(0L).takeIf {
                            it.contains("hubtaa", ignoreCase = true)
                        }?.let { Log.d(TAG, "sendMoney: one-shot prompt answered=${it.replace('\n', ' ')}") }
                        val pinAt = UssdPinBridge.lastInjectAtElapsed.takeIf { it > 0L }
                            ?: SystemClock.elapsedRealtime()
                        val (verdict, reply) = awaitOneShotReply(pinAt)
                        when (verdict) {
                            ReceiptVerdict.CONFIRMED -> {
                                Log.i(TAG, "sendMoney: one-shot transfer confirmed")
                                appendAndNotify(UssdResult.Message(reply))
                                transferSucceeded = true
                                UssdAccessibilityService.dismissReceiptGently(appCtx)
                            }
                            ReceiptVerdict.INSUFFICIENT -> {
                                Log.w(TAG, "sendMoney: insufficient balance on one-shot transfer reply")
                                appendAndNotify(UssdResult.Message(reply))
                                insufficientFunds = true
                                UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                            }
                            ReceiptVerdict.FAILED -> {
                                // Flow failure words: Telesom refused it, nothing was sent — retryable.
                                // Except a refused PIN: re-dialing it again and again can lock the wallet.
                                Log.w(TAG, "sendMoney: one-shot transfer refused by carrier (flow failure words)")
                                if (isRefusedPin(reply)) confirmPromptSeenAt = SystemClock.elapsedRealtime()
                                appendAndNotify(UssdResult.Message(reply))
                                UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                            }
                            ReceiptVerdict.UNKNOWN -> {
                                Log.w(TAG, "sendMoney: one-shot PIN typed but no reply — not re-dialing (unconfirmed)")
                                confirmPromptSeenAt = SystemClock.elapsedRealtime()
                                UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                                appendAndNotify(
                                    UssdResult.Failure(
                                        UssdResult.FAILURE_USSD_LAUNCH,
                                        "one-shot transfer reply not received"
                                    )
                                )
                            }
                        }
                        return@withContext finish()
                    }
                    var postPin = awaitPostPinServiceMenu(captured, typePreArmedNext = true)
                    if (postPin == null) {
                        Log.w(TAG, "sendMoney: post-PIN — try PIN re-inject on live dialog")
                        postPin = reinjectPinOnLiveDialog(appCtx, pinDigits, ut)
                    }
                    if (postPin == null && oneShot && pinTyped) {
                        Log.w(TAG, "sendMoney: one-shot PIN typed but no reply — not re-dialing (unconfirmed)")
                        confirmPromptSeenAt = SystemClock.elapsedRealtime()
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        appendAndNotify(
                            UssdResult.Failure(
                                UssdResult.FAILURE_USSD_LAUNCH,
                                "one-shot transfer reply not received"
                            )
                        )
                        return@withContext finish()
                    }
                    if (postPin == null) {
                        postPin = relaunchOpenerForPostPin(
                            appCtx = appCtx,
                            executor = executor,
                            opener = opener,
                            pinDigits = pinDigits,
                            ut = ut,
                            fastTransfer = fastTransfer,
                        )
                    }
                    if (postPin == null) {
                        // Last chance: any non-PIN live overlay text.
                        YieldFocusForUssd.yield()
                        val soft = UssdAccessibilityService.snapshotPhoneUssdTextNow(2_000L).trim()
                        if (isUsablePostPinScreen(soft) ||
                            (
                                soft.length > 25 &&
                                    !looksLikeStillOnPinPrompt(soft) &&
                                    !looksLikeSmsNoiseCapture(soft) &&
                                    !BalanceParser.looksLikeStackedPhoneUssdModemError(soft) &&
                                    !BalanceParser.looksLikeNonUssdForeignAppCapture(soft) &&
                                    UssdAccessibilityService.hasLingeringOverlay(appCtx)
                                )
                        ) {
                            Log.w(
                                TAG,
                                "sendMoney: post-PIN soft-continue on live overlay len=${soft.length}"
                            )
                            postPin = soft.ifBlank { "MENU_READY" }
                        }
                    }
                    if (postPin == null) {
                        Log.w(TAG, "sendMoney: abort — no post-PIN menu after reinject+relaunch")
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        appendAndNotify(
                            UssdResult.Failure(
                                UssdResult.FAILURE_USSD_LAUNCH,
                                "post-PIN menu not ready"
                            )
                        )
                        return@withContext finish()
                    }
                    captured = postPin
                    appendAndNotify(UssdResult.Message(captured))
                    lastStepCapture = captured
                    i += if (nextPinDigits != null) 2 else 1
                    if (i >= trimmed.size) {
                        // No configured follow-up steps (e.g. one-shot *806*{RECIPIENT}*{AMOUNT}*{PIN2}#
                        // phone-number transfer) — this post-PIN capture IS the final receipt.
                        if (looksLikeInsufficientBalanceForSend(captured)) {
                            Log.w(TAG, "sendMoney: insufficient balance on one-shot transfer receipt")
                            insufficientFunds = true
                            UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                            return@withContext finish()
                        }
                        if (looksLikeSendMoneySuccessOrBankReceipt(captured)) {
                            Log.i(TAG, "sendMoney: one-shot transfer receipt — transfer complete")
                            transferSucceeded = true
                            UssdAccessibilityService.dismissReceiptGently(appCtx)
                        } else if (captured.contains("hubtaa", ignoreCase = true)) {
                            // Stopped on the Ma hubtaa prompt — success only on Telesom's receipt.
                            settleAfterHaa(captured)
                        } else if (isSendHardFailure(captured)) {
                            Log.w(TAG, "sendMoney: hard failure on one-shot transfer receipt")
                            UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        }
                        return@withContext finish()
                    }
                    // Menu already confirmed on screen — type the next key immediately (Automate-style).
                    if (!isUsablePostPinScreen(captured)) {
                        val pause = maxOf(betweenStepPause(), 260L)
                        Log.d(TAG, "sendMoney: pause ${pause}ms before next transfer step (menu unconfirmed)")
                        delay(pause)
                    }
                    continue
                }

                val followUp = useAccessibilityFollowUps && preferAx &&
                    shouldInjectSendFollowUpViaAccessibility(opener)
                Log.d(TAG, "sendMoney: step followUpAx=$followUp preview=${opener.take(24)}")
                // A "not enough balance" dialog may already be up (capture can miss short dialogs):
                // never type the next input (e.g. the PIN) into it — stop and close it.
                UssdAccessibilityService.dialogEventTextSince(stepStartedAt).takeIf {
                    looksLikeInsufficientBalanceForSend(it)
                }?.let { live ->
                    Log.w(TAG, "sendMoney: insufficient-balance dialog before step — stop, no retry")
                    appendAndNotify(UssdResult.Message(live))
                    insufficientFunds = true
                    UssdAccessibilityService.dismissUntilClear(appCtx, timeoutMs = 1_500L)
                    return@withContext finish()
                }
                // Wrong screen guard: a phone number / amount must never go into a numbered menu
                // (e.g. a stale "1.Dollar 2.Shilling" screen left after a 546). Stop; the worker retries clean.
                if (opener.length >= 3 && !opener.startsWith("*")) {
                    // Use the captured screen of the last step; the dialog event can still be the menu
                    // shown just before it. Only block when neither of them asks for input.
                    val event = UssdAccessibilityService.dialogEventTextSince(stepStartedAt)
                    val screen = lastStepCapture.ifBlank { event }
                    val inputRx = Regex("(?i)geli|enter|qor")
                    val isMenu = Regex("""(^|\s)1\s*\.""").containsMatchIn(screen) &&
                        Regex("""(^|\s)2\s*\.""").containsMatchIn(screen)
                    val asksInput = inputRx.containsMatchIn(screen) || inputRx.containsMatchIn(event)
                    if (isMenu && !asksInput) {
                        Log.w(TAG, "sendMoney: menu on screen, step expects input — wrong screen, abort + retry clean")
                        // Disarm any queued input first, so nothing is typed while we close the screen.
                        UssdPinBridge.abortSession()
                        appendAndNotify(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "wrong USSD screen"))
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        UssdAccessibilityService.dismissUntilClear(appCtx, timeoutMs = 2_500L)
                        return@withContext finish()
                    }
                }
                val thisIsPinStep = isPinSendStep(
                    opener,
                    prefs.activeTransferPin2.filter { it.isDigit() },
                    PlaceholderUssd.resolvePinDigitsForUssd(prefs.pin),
                )
                stepStartedAt = SystemClock.elapsedRealtime()
                val stepResult = if (followUp) {
                    armNextStep(i + 1, opener, needPostPinMenu = false)
                    sendStepThroughAccessibility(appCtx, opener, lastCapture = lastStepCapture)
                } else {
                    executor.sendOneStep(opener)
                }
                appendAndNotify(stepResult)
                // Whatever the carrier answered (the event can beat a weak window capture): a
                // not-enough-balance reply ends the transfer here.
                UssdAccessibilityService.dialogEventTextSince(stepStartedAt).takeIf {
                    looksLikeInsufficientBalanceForSend(it)
                }?.let { live ->
                    Log.w(TAG, "sendMoney: insufficient-balance reply — stop, close dialog, no retry")
                    results[results.lastIndex] = UssdResult.Message(live)
                    insufficientFunds = true
                    UssdAccessibilityService.dismissUntilClear(appCtx, timeoutMs = 1_500L)
                    return@withContext finish()
                }
                lastStepCapture = (results.lastOrNull() as? UssdResult.Message)?.text.orEmpty()
                if (confirmPromptSeenAt == 0L && lastStepCapture.contains("hubtaa", ignoreCase = true)) {
                    confirmPromptSeenAt = SystemClock.elapsedRealtime()
                }
                // Final PIN sent but its screen not read yet: the receipt usually arrives 1-3 s later as
                // its own dialog. Wait for it (up to 6 s) so the transfer is confirmed from the screen,
                // not only later by SMS.
                if (confirmPromptSeenAt == 0L && thisIsPinStep && i == trimmed.lastIndex &&
                    (lastStepCapture.isBlank() || lastStepCapture.trim() == "PIN_SENT")
                ) {
                    val since = SystemClock.elapsedRealtime()
                    val until = since + 6_000L
                    while (SystemClock.elapsedRealtime() < until) {
                        val ev = UssdAccessibilityService.dialogEventTextSince(since).trim()
                        val low = ev.lowercase()
                        if (ev.length >= 12 && !low.contains("ussd code running") &&
                            !low.contains("diraysaa") && !low.contains("geli") && !low.contains("pin")
                        ) {
                            Log.i(TAG, "sendMoney: receipt after PIN read from dialog event len=${ev.length}")
                            results[results.lastIndex] = UssdResult.Message(ev)
                            lastStepCapture = ev
                            break
                        }
                        delay(120L)
                    }
                }
                // PIN was typed and sent but the receipt screen was not read in time (it can come a
                // moment later): the money may have moved. Treat as "unconfirmed" — never retried, the
                // queue goes on at once and the receipt SMS confirms it in the background.
                if (confirmPromptSeenAt == 0L && thisIsPinStep && i == trimmed.lastIndex &&
                    (lastStepCapture.isBlank() || lastStepCapture.trim() == "PIN_SENT")
                ) {
                    Log.w(TAG, "sendMoney: PIN sent, no receipt read yet — unconfirmed, confirm by SMS in background")
                    confirmPromptSeenAt = SystemClock.elapsedRealtime()
                }
                val res = results.last()
                if (res is UssdResult.Failure && res.code == -6) {
                    val priorMessages = results.filterIsInstance<UssdResult.Message>()
                    val hadConfirmPrompt = priorMessages.any {
                        it.text.contains("hubtaa", ignoreCase = true)
                    }
                    val isConfirmStep = hadConfirmPrompt && opener.trim() == "1"
                    val menuLikeStep = opener.trim().all { it.isDigit() }
                    // The confirm ("Haa") step never leads to another menu — recognize success
                    // immediately instead of burning ~20s polling for a menu that will not reappear.
                    // After the PIN the next screen is the result (success or failure): never re-type
                    // the PIN in the background — close and let the caller decide (balance / retry).
                    if (thisIsPinStep) {
                        Log.w(TAG, "sendMoney: no reply captured after PIN — close dialog, no PIN retry")
                        UssdAccessibilityService.dismissUntilClear(appCtx, timeoutMs = 1_500L)
                        return@withContext finish()
                    }
                    if (followUp &&
                        menuLikeStep &&
                        !isConfirmStep &&
                        !followUpTimeoutRecoveredOnce
                    ) {
                        Log.w(
                            TAG,
                            "sendMoney: AX follow-up timeout on menu step '$opener' — " +
                                "re-capture menu and retry same step once"
                        )
                        val recoveredMenu = awaitPostPinServiceMenu("PIN_SENT", extended = true)
                        if (!recoveredMenu.isNullOrBlank()) {
                            followUpTimeoutRecoveredOnce = true
                            // Remove timeout failure and continue from the recovered live menu.
                            results.removeAt(results.lastIndex)
                            appendAndNotify(UssdResult.Message(recoveredMenu))
                            val pause = maxOf(betweenStepPause(), 260L)
                            delay(pause)
                            continue
                        }
                    }
                    val sawInsufficient = priorMessages.any {
                        looksLikeInsufficientBalanceForSend(it.text)
                    }
                    if (sawInsufficient) {
                        Log.w(TAG, "sendMoney: abort after insufficient-balance screen (not a success timeout)")
                        insufficientFunds = true
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        return@withContext finish()
                    }
                    val sawModemError = priorMessages.any {
                        BalanceParser.looksLikeStackedPhoneUssdModemError(it.text)
                    }
                    if (sawModemError) {
                        Log.w(TAG, "sendMoney: abort after MMI/connection error (not a success timeout)")
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        return@withContext finish()
                    }
                    if (isConfirmStep) {
                        Log.w(TAG, "sendMoney: confirm (Haa) step timed out — waiting for Telesom's receipt")
                        results[results.lastIndex] = UssdResult.Message("")
                        settleAfterHaa("")
                        return@withContext finish()
                    } else {
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        return@withContext finish()
                    }
                } else if (res is UssdResult.Failure) {
                    UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                    return@withContext finish()
                }
                if (res is UssdResult.Message) {
                    val body = res.text
                    if (looksLikeInsufficientBalanceForSend(body)) {
                        Log.w(TAG, "sendMoney: insufficient balance for requested amount — aborting transfer")
                        insufficientFunds = true
                        UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                        return@withContext finish()
                    }
                    if (looksLikeSendMoneySuccessOrBankReceipt(body)) {
                        Log.i(TAG, "sendMoney: deposit success receipt — transfer complete")
                        transferSucceeded = true
                        UssdAccessibilityService.dismissReceiptGently(appCtx)
                        return@withContext finish()
                    }
                    if (isPostConfirmHaaStep(opener, results)) {
                        Log.i(TAG, "sendMoney: Haa sent — waiting for Telesom's final receipt")
                        settleAfterHaa(body)
                        return@withContext finish()
                    }
                }
                if (res is UssdResult.Message && isSendHardFailure(res.text)) {
                    Log.w(TAG, "sendMoney: hard failure detected in step, aborting transfer")
                    UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                    return@withContext finish()
                }
                i += 1
            }
        } finally {
            UssdPinBridge.clearPreArm()
            if (fastTransfer) UssdPinBridge.setFastTransferCapture(false)
        }
        finish()
    }
}
