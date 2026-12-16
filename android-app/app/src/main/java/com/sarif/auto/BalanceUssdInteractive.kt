package com.sarif.auto

import android.os.SystemClock

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal

/**
 * Runs balance USSD in rounds: after each reply, may send PIN again (e.g. "Invalid PIN format")
 * or a menu key until [BalanceParser] finds a positive amount or limits hit.
 */
object BalanceUssdInteractive {

    private const val TAG = "SarifAuto"

    private fun timingLookup(prefs: SecurePrefs): (String) -> Long {
        val byKey = UssdTimingKeys.DEFINITIONS.associateBy { it.key }
        return { k -> prefs.ussdTimingMs(byKey.getValue(k)) }
    }
    /**
     * Balance openers that share the *222#-style flow: after AX PIN, may need forced menu **1**,
     * and a shorter post-open pause when the opener runs via Accessibility.
     */
    private fun isZaadStyleBalanceOpener(line: String): Boolean =
        line.contains("*222") || line.contains("*880") || line.contains("*800") || line.contains("*888")

    /** *800# / *888#: send menu **1** immediately after PIN (no extra second-scale waits). */
    private fun isQuickBalanceMenuOneOpener(line: String): Boolean =
        line.contains("*800") || line.contains("*888")

    /** Carrier said the PIN attempt was wrong or malformed — do not auto-send menu "1" on top of it. */
    private fun carrierRejectedPinMessage(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("invalid pin") ||
            t.contains("pin format") ||
            t.contains("wrong pin") ||
            t.contains("incorrect pin")
    }

    /** Accessibility dumped MainActivity (disclaimer) instead of the system USSD dialog. */
    private fun looksLikeCapturedAppDisclaimer(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("ussd behavior depends") && t.contains("stacked code per step")
    }

    internal fun looksLikeBalancePinPromptStill(text: String): Boolean {
        val b = text.lowercase()
        if (b.contains("dooro") && b.contains("adeega")) return false
        if (b.contains("itus hadhaaga")) return false
        return b.contains("geli pin") || b.contains("enter your pin") ||
            (b.contains("fadlan") && b.contains("pin") && !b.contains("dooro"))
    }

    private fun looksLikeZaadServiceMenu(text: String): Boolean =
        BalanceParser.looksLikeZaadPostPinServiceMenu(text)

    /** When the current balance opener was dialed — dialog events before this belong to an older session. */
    @Volatile private var openerLaunchedAt = 0L

    /** A dialog event that is the ZAAD picker (or another real post-PIN screen) for this session. */
    internal fun usablePostPinEventText(event: String): String? {
        val t = event.trim()
        if (t.isEmpty() || looksLikeSmsNoiseCapture(t) || looksLikeBalancePinPromptStill(t)) return null
        if (BalanceParser.looksLikeStackedPhoneUssdModemError(t)) return null
        return t.takeIf { looksLikeZaadServiceMenu(it) }
    }

    private fun looksLikeSmsNoiseCapture(text: String): Boolean =
        BalanceParser.looksLikeSmsNoiseUssdCapture(text)

    /** After PIN_SENT / empty dump, poll until the ZAAD picker is visible. */
    private suspend fun awaitZaadMenuAfterPin(): String? {
        Log.w(TAG, "interactive: waiting for ZAAD menu after weak PIN capture")
        YieldFocusForUssd.yield()
        val deadline = SystemClock.elapsedRealtime() + 14_000L
        val eventSince = openerLaunchedAt
        var attempt = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            if (attempt > 0) {
                delay(if (attempt > 6) 220L else 160L)
            }
            // While our app holds focus, window reads are skipped but the phone still sends the
            // menu as a dialog event — without this the balance check misses it entirely.
            usablePostPinEventText(UssdAccessibilityService.dialogEventTextSince(eventSince))?.let {
                Log.i(TAG, "interactive: post-PIN ZAAD menu ready from dialog event (attempt=$attempt)")
                return it
            }
            val snapWait = when {
                attempt > 6 -> 1_800L
                attempt > 3 -> 1_000L
                else -> 500L
            }
            var snap = UssdAccessibilityService.snapshotPhoneUssdTextNow(snapWait).trim()
            if (snap.isEmpty() || looksLikeSmsNoiseCapture(snap)) {
                UssdPinBridge.abortReadUssdTextCapture()
                val deferred = UssdPinBridge.beginReadUssdTextCapture()
                UssdAccessibilityService.scheduleReadCaptureAssisted()
                snap = try {
                    val readMs = if (attempt > 5) 1_200L else 700L
                    withTimeoutOrNull(readMs) { deferred.await() }.orEmpty().trim()
                } finally {
                    UssdPinBridge.abortReadUssdTextCapture()
                    UssdAccessibilityService.cancelReadCaptureSchedules()
                }
            }
            attempt++
            if (snap.isEmpty() || looksLikeSmsNoiseCapture(snap)) {
                if (attempt == 1 || attempt % 5 == 0) {
                    Log.d(TAG, "interactive: post-PIN menu poll attempt=$attempt (empty/noise)")
                }
                continue
            }
            Log.d(
                TAG,
                "interactive: post-PIN menu poll attempt=$attempt len=${snap.length} " +
                    "preview=${snap.take(64).replace('\n', ' ')}"
            )
            if (looksLikeZaadServiceMenu(snap)) {
                Log.i(TAG, "interactive: post-PIN ZAAD menu ready (attempt=$attempt)")
                return snap
            }
            if (!looksLikeBalancePinPromptStill(snap) &&
                snap.length > 30 &&
                !snap.equals("PIN_SENT", ignoreCase = true) &&
                !BalanceParser.looksLikeStackedPhoneUssdModemError(snap)
            ) {
                return snap
            }
        }
        usablePostPinEventText(UssdAccessibilityService.dialogEventTextSince(eventSince))?.let {
            Log.i(TAG, "interactive: post-PIN ZAAD menu recovered from dialog event")
            return it
        }
        Log.w(TAG, "interactive: post-PIN ZAAD menu not seen after $attempt polls")
        return null
    }

    /**
     * Opener already failed at modem/carrier — follow-up menu keys usually make things worse
     * (extra USSD while session is bad → AURTimeout / loading).
     */


    fun shouldSubmitPin(lastResponse: String): Boolean {
        val t = lastResponse.trim()
        if (t.isEmpty()) return false
        if (t.contains("invalid pin", ignoreCase = true)) return true
        if (!t.contains("pin", ignoreCase = true)) return false
        if (t.contains("zaad", ignoreCase = true)) return true
        return t.contains("enter", ignoreCase = true) ||
            t.contains("geli", ignoreCase = true) ||
            t.contains("gali", ignoreCase = true) ||
            t.contains("fadlan", ignoreCase = true) ||
            t.contains("your pin", ignoreCase = true)
    }

    private fun logUssdOutcome(label: String, r: UssdResult) {
        when (r) {
            is UssdResult.Message ->
                Log.d(TAG, "$label: ok len=${r.text.length} preview=${r.text.take(120)}")
            is UssdResult.Failure ->
                Log.w(TAG, "$label: fail code=${r.code} msg=${r.message}")
        }
    }

    /**
     * Some modems never call back for a bare PIN; retry once with trailing `#` after timeout/failure.
     */
    private suspend fun sendPinDigitsWithRetry(
        executor: UssdExecutor,
        pinDigits: String,
        retryAfterFailMs: Long,
    ): List<UssdResult> {
        val out = mutableListOf<UssdResult>()
        var r = executor.sendOneStep(pinDigits)
        out.add(r)
        logUssdOutcome("PIN 1st (digits only)", r)
        val retry = r is UssdResult.Failure && (
            r.code == UssdResult.FAILURE_USSD_TIMEOUT ||
                r.code == TelephonyManager.USSD_RETURN_FAILURE
            )
        if (retry) {
            delay(retryAfterFailMs)
            r = executor.sendOneStep(pinDigits + "#")
            out.add(r)
            logUssdOutcome("PIN 2nd (digits+#)", r)
        }
        return out
    }

    fun shouldTryMenuBalanceOption(lastResponse: String): Boolean {
        if (lastResponse.contains("invalid", ignoreCase = true)) return false
        if (lastResponse.contains("select valid", ignoreCase = true)) return false
        if (lastResponse.contains("valid option", ignoreCase = true)) return false
        if (BalanceParser.looksLikeTelesom800RootMenuBeforeZaad(lastResponse)) return false
        if (BalanceParser.isHardFailure(lastResponse)) return false
        if (lastResponse.contains("pin", ignoreCase = true) &&
            shouldSubmitPin(lastResponse)
        ) {
            return false
        }
        if (Regex("""(?m)^\s*1[\).\-\:]""").containsMatchIn(lastResponse)) return true
        if (Regex("""(?m)^\s*1\s+[-–—]""").containsMatchIn(lastResponse)) return true
        if (Regex("""(?i)\b(press|choose|select|dooro|riix)\s*1\b""").containsMatchIn(lastResponse)) {
            return true
        }
        if (Regex("""[\[\(]1[\]\)]""").containsMatchIn(lastResponse)) return true
        return false
    }

    /**
     * ZAAD *222# / *880# / *800#: after PIN, many handsets show a menu that does not match
     * [shouldTryMenuBalanceOption] (single line, OEM formatting). If we already submitted the PIN in
     * this run and the opener was one of those codes, send menu key **1** once.
     */
    /** Merge Telephony [UssdResult.Message] with accessibility snapshot of the same USSD session. */
    private fun mergeUssdApiAndSnapshot(apiText: String, snapshot: String?): String {
        val s = snapshot?.trim().orEmpty()
        val a = apiText.trim()
        if (s.isEmpty()) return a
        if (a.isEmpty()) return s
        if (s.contains(a, ignoreCase = true)) return s
        if (a.contains(s, ignoreCase = true)) return a
        return "$a\n$s"
    }

    private suspend fun mergeMenuStepWithAxReadIfNeeded(
        appCtx: Context,
        prefs: SecurePrefs,
        apiResult: UssdResult,
        menuMergeReadTimeoutMs: Long,
    ): UssdResult {
        if (apiResult !is UssdResult.Message) return apiResult
        if (!prefs.useAccessibilityUssdPin || !UssdAccessibilityService.isEnabled(appCtx)) {
            return apiResult
        }
        UssdPinBridge.abortReadUssdTextCapture()
        val deferred = UssdPinBridge.beginReadUssdTextCapture()
        UssdAccessibilityService.scheduleReadCaptureAssisted()
        val snapshot = try {
            withTimeoutOrNull(menuMergeReadTimeoutMs) { deferred.await() }
        } finally {
            UssdPinBridge.abortReadUssdTextCapture()
        }
        val merged = mergeUssdApiAndSnapshot(apiResult.text, snapshot)
        Log.d(TAG, "interactive: menu key merged apiLen=${apiResult.text.length} snapLen=${snapshot?.length ?: 0} outLen=${merged.length}")
        return UssdResult.Message(merged)
    }

    private suspend fun sendMenuOne(
        appCtx: Context,
        prefs: SecurePrefs,
        executor: UssdExecutor,
        tm: (String) -> Long,
        quickSend: Boolean = false
    ): UssdResult {
        // *800# / *888#: still wait briefly so the USSD layer shows the menu before injecting "1"
        // (immediate inject often hits "invalid menu / select valid option").
        val preAwait = if (quickSend) {
            tm("ussd_t_balance_menu_one_pre_await_quick_ms")
        } else {
            tm("ussd_t_balance_menu_one_pre_await_slow_ms")
        }
        val retryPauseLong = if (quickSend) {
            tm("ussd_t_balance_menu_one_retry_long_quick_ms")
        } else {
            tm("ussd_t_balance_menu_one_retry_long_slow_ms")
        }
        val retryPauseShort = if (quickSend) {
            tm("ussd_t_balance_menu_one_retry_short_quick_ms")
        } else {
            tm("ussd_t_balance_menu_one_retry_short_slow_ms")
        }
        val useAx = prefs.useAccessibilityUssdPin && UssdAccessibilityService.isEnabled(appCtx)
        if (useAx) {
            UssdAccessibilityService.prepareArmedInjectSession()
            UssdPinBridge.abortSession()
            val deferred = UssdPinBridge.beginMenuSession("1")
            UssdAccessibilityService.scheduleArmedInjectKicks()
            // *222# / *880#: brief pause so IME does not steal USSD; *800# / *888#: shorter settle (see preAwait).
            if (preAwait > 0L) delay(preAwait)
            var captured = withTimeoutOrNull(tm("ussd_t_balance_menu_one_ax_timeout_first_ms")) { deferred.await() }
            if (captured.isNullOrBlank()) {
                Log.w(TAG, "interactive: menu key AX timeout, retry after pause (focus may have left USSD)")
                UssdPinBridge.abortSession()
                delay(retryPauseLong)
                UssdAccessibilityService.prepareArmedInjectSession()
                val deferred2 = UssdPinBridge.beginMenuSession("1")
                UssdAccessibilityService.scheduleArmedInjectKicks()
                delay(retryPauseShort)
                captured = withTimeoutOrNull(tm("ussd_t_balance_menu_one_ax_timeout_retry_ms")) { deferred2.await() }
            }
            if (!captured.isNullOrBlank()) {
                Log.d(TAG, "interactive: menu key 1 sent via Accessibility len=${captured.length}")
                return UssdResult.Message(captured)
            }
            UssdPinBridge.abortSession()
            // Bare Telephony sendUssdRequest("1") starts a NEW session → "invalid MMI" on Samsung.
            Log.w(TAG, "interactive: menu key AX failed after retry — not using Telephony bare \"1\"")
            return UssdResult.Failure(
                UssdResult.FAILURE_USSD_TIMEOUT,
                "menu key AX inject failed"
            )
        }
        // Accessibility PIN mode off: Telephony may work for a fresh API session only.
        val apiMenu = executor.sendOneStep("1")
        return mergeMenuStepWithAxReadIfNeeded(appCtx, prefs, apiMenu, tm("ussd_t_balance_menu_merge_read_timeout_ms"))
    }

    /**
     * On *800# / *888#, do not fire menu "1" until the dialog looks like the ZAAD service picker;
     * otherwise the carrier often returns "invalid menu / select valid option".
     */
    private fun shouldOfferBalanceMenuOneAfterPinReply(openReply: String): Boolean {
        val t = openReply.trim()
        // Empty = PIN never landed / focus stuck on app — forcing "1" causes invalid MMI.
        if (t.isEmpty()) return false
        val low = t.lowercase()
        if (low.contains("invalid menu") || low.contains("invalid option")) return false
        if (low.contains("select valid") || low.contains("valid option")) return false
        if (BalanceParser.isHardFailure(openReply)) return false
        if (BalanceParser.looksLikeTelesom800RootMenuBeforeZaad(openReply)) return false
        // Already on a balance / account line — "1" is wrong and triggers invalid menu.
        if (Regex("""(?i)hadhaageedu|hadhaagaagu|hadhaaga\s+waa|xisaabtaada""").containsMatchIn(openReply)) {
            return false
        }
        return BalanceParser.looksLikeZaadDooroServiceMenuOnly(openReply) ||
            shouldTryMenuBalanceOption(openReply)
    }

    private fun shouldAutoSendMenuOneAfterPin(
        lastResponse: String,
        combinedSoFar: String,
        openerSteps: List<String>
    ): Boolean {
        if (lastResponse.isBlank()) return false
        if (lastResponse.contains("invalid", ignoreCase = true)) return false
        if (shouldSubmitPin(lastResponse)) return false
        val zaadSession = combinedSoFar.contains("zaad", ignoreCase = true) ||
            openerSteps.any { isZaadStyleBalanceOpener(it) }
        if (!zaadSession) return false
        if (openerSteps.any { isQuickBalanceMenuOneOpener(it) } &&
            !shouldOfferBalanceMenuOneAfterPinReply(lastResponse)
        ) {
            return false
        }
        return true
    }

    /**
     * Dial [steps][0] as the system popup, then type each following step into the open dialog —
     * PIN steps through a PIN session, menu numbers through a menu session. Stops at the first
     * step whose screen never comes.
     */
    private fun looksLikeTransferScreen(t: String): Boolean =
        Regex("(?i)diraysaa|geli\\s+lacagta|lamabarka|lambarka\\s+macmiil|ayaad\\s+u\\s+dir").containsMatchIn(t)

    private suspend fun walkStepsInPopup(
        executor: UssdExecutor,
        steps: List<String>,
        pinDigits: String,
        onResult: (UssdResult) -> Unit,
    ) {
        val ut = UssdPinBridge.ussdTimings
        fun isPin(t: String) = t == pinDigits || (t.length >= 4 && t.all { it.isDigit() })
        fun arm(t: String) = if (isPin(t)) UssdPinBridge.beginPinSession(t) else UssdPinBridge.beginMenuSession(t)

        UssdAccessibilityService.awaitUssdLineFree()
        // A late menu from the previous try must be closed, or this dial is typed into it ("Invalid value").
        if (UssdAccessibilityService.hasLingeringOverlay(executor.appContext)) {
            Log.w(TAG, "interactive: leftover USSD screen before dial — closing it")
            UssdAccessibilityService.dismissUntilClear(executor.appContext, timeoutMs = 2_500L)
            delay(300L)
        }
        UssdAccessibilityService.prepareArmedInjectSession()
        UssdPinBridge.abortSession()
        var deferred = arm(steps[1])
        UssdAccessibilityService.scheduleArmedInjectKicks()
        openerLaunchedAt = SystemClock.elapsedRealtime()
        if (!executor.launchSystemUssdPopup(steps[0])) {
            UssdPinBridge.abortSession()
            onResult(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "failed to launch system USSD popup"))
            return
        }
        Log.i(TAG, "interactive: popup steps — ${steps.size} step(s)")
        for (i in 1 until steps.size) {
            if (i > 1) {
                UssdPinBridge.abortSession()
                UssdAccessibilityService.prepareArmedInjectSession()
                deferred = arm(steps[i])
                UssdAccessibilityService.scheduleArmedInjectKicks()
                // The armed input waits for its own screen, so only a short settle is needed.
                delay(if (isPin(steps[i])) 40L else 15L)
            }
            val timeout = if (i == 1) ut.sendPinAfterOpenTimeoutMs else ut.sendAxFollowTimeoutMs
            var captured = withTimeoutOrNull(timeout) { deferred.await() }?.trim()
            if (captured.isNullOrBlank() && i == 1) {
                // Slow carrier: wait (up to 15 s more) while the phone still shows "USSD code running".
                val extraUntil = SystemClock.elapsedRealtime() + 15_000L
                var lateMenu = false
                Log.d(TAG, "interactive: opener still running — wait longer")
                UssdAccessibilityService.lastCarrierTroubleAt = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() < extraUntil) {
                    if (deferred.isCompleted) {
                        captured = runCatching { deferred.getCompleted() }.getOrNull()?.trim()
                        if (!captured.isNullOrBlank()) break
                    }
                    val ev = UssdAccessibilityService.dialogEventTextSince(openerLaunchedAt)
                    if (ev.isNotBlank() && !ev.contains("USSD code running", ignoreCase = true)) {
                        lateMenu = true
                        break
                    }
                    delay(250L)
                }
                if (captured.isNullOrBlank() && lateMenu) {
                    // First menu came late — arm the first input again so it is typed into that menu now.
                    Log.d(TAG, "interactive: late first screen — typing step 2 now")
                    UssdPinBridge.abortSession()
                    UssdAccessibilityService.prepareArmedInjectSession()
                    deferred = arm(steps[1])
                    UssdAccessibilityService.scheduleArmedInjectKicks()
                    captured = withTimeoutOrNull(ut.sendAxFollowTimeoutMs) { deferred.await() }?.trim()
                }
            }
            if (captured.isNullOrBlank()) {
                UssdPinBridge.abortSession()
                Log.w(TAG, "interactive: popup step ${i + 1} — no screen")
                // Close a late reply so it can't swallow the next dial.
                val lateUntil = SystemClock.elapsedRealtime() + 4_000L
                while (SystemClock.elapsedRealtime() < lateUntil) {
                    if (UssdAccessibilityService.hasLingeringOverlay(executor.appContext)) {
                        UssdAccessibilityService.dismissUntilClear(executor.appContext, timeoutMs = 2_000L)
                        break
                    }
                    delay(200L)
                }
                onResult(UssdResult.Failure(-6, "accessibility step timeout"))
                return
            }
            // Safety: a balance check must never walk a send-money screen (left over from a transfer).
            val ev = UssdAccessibilityService.dialogEventTextSince(openerLaunchedAt)
            if (looksLikeTransferScreen(captured) || looksLikeTransferScreen(ev)) {
                UssdPinBridge.abortSession()
                Log.w(TAG, "interactive: transfer screen during balance check — cancel, no PIN")
                UssdAccessibilityService.recoverStaleUssdSession(executor.appContext)
                onResult(UssdResult.Failure(-6, "transfer screen during balance check"))
                return
            }
            Log.d(TAG, "interactive: popup step ${i + 1} ok")
            onResult(UssdResult.Message(captured))
            if (BalanceParser.isHardFailure(captured)) return
            // Last step was the PIN and its screen was not read yet (PIN_SENT): the balance reply
            // comes a moment later as its own dialog. Wait for it instead of giving up right away.
            if (i == steps.size - 1 && isPin(steps[i]) &&
                (captured.equals("PIN_SENT", ignoreCase = true) || captured.length < 12)
            ) {
                val since = SystemClock.elapsedRealtime()
                val deadline = since + ut.sendAxFollowTimeoutMs.coerceAtLeast(6_000L)
                while (SystemClock.elapsedRealtime() < deadline) {
                    val ev = UssdAccessibilityService.dialogEventTextSince(since).trim()
                    if (ev.length >= 12 && !ev.contains("USSD code running", ignoreCase = true) &&
                        !looksLikeBalancePinPromptStill(ev)
                    ) {
                        Log.i(TAG, "interactive: reply after PIN read from dialog event len=${ev.length}")
                        onResult(UssdResult.Message(ev))
                        return
                    }
                    delay(120L)
                }
                Log.w(TAG, "interactive: no reply screen after PIN")
            }
        }
    }

    suspend fun runUntilBalanceParsed(
        context: Context,
        executor: UssdExecutor,
        rawTemplate: String,
        pin: String,
        recipient: String,
        stepDelayMs: Long,
        onEachStep: ((stepIndex: Int, result: UssdResult) -> Unit)? = null
    ): List<UssdResult> {
        val appCtx = context.applicationContext
        openerLaunchedAt = SystemClock.elapsedRealtime()
        val prefs = SecurePrefs(appCtx)
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
        val tm = timingLookup(prefs)
        val maxExtraSteps = tm("ussd_t_balance_max_extra_steps").toInt()
        val minDelayBeforePinMs = tm("ussd_t_balance_min_delay_before_pin_ms")
        val pinDigits = PlaceholderUssd.resolvePinDigitsForUssd(pin)
        val expanded = PlaceholderUssd.expandBalanceSteps(rawTemplate, pin, recipient)
        if (expanded.isEmpty()) return emptyList()

        val results = mutableListOf<UssdResult>()

        fun combinedText(): String = results.joinToString("\n") { r ->
            when (r) {
                is UssdResult.Message -> r.text
                is UssdResult.Failure -> "FAIL:${r.code}:${r.message}"
            }
        }

        fun appendAndNotify(r: UssdResult) {
            results.add(r)
            val n = results.size
            Log.d(TAG, "interactive: step $n -> ${r::class.simpleName}")
            onEachStep?.invoke(n, r)
        }

        val delayMs = stepDelayMs.coerceAtLeast(tm("ussd_t_balance_interactive_step_floor_ms"))
        suspend fun delayStep() = delay(delayMs)
        var submittedPinThisRun = false
        var sentMenuOneAfterPin = false
        val quickMenuOne =
            expanded.size == 1 && isQuickBalanceMenuOneOpener(expanded[0])

        val axForSteps = prefs.useAccessibilityUssdPin && UssdAccessibilityService.isEnabled(appCtx)
        if (expanded.size >= 2 && axForSteps) {
            // Menu-style balance (e.g. *111# -> 1 -> 2 -> PIN): the background USSD API cannot hold a
            // menu session, so dial the popup and type each step into it.
            walkStepsInPopup(executor, expanded, pinDigits) { appendAndNotify(it) }
            return results
        }
        if (expanded.size >= 2) {
            val chain = executor.sendChain(expanded, delayMs)
            chain.forEach { appendAndNotify(it) }
            if (chain.any { it is UssdResult.Failure }) return results
        } else {
            val singleOpener = expanded[0]
            val useAxForOpen = prefs.useAccessibilityUssdPin &&
                UssdAccessibilityService.isEnabled(appCtx)
            if (useAxForOpen) {
                Log.i(TAG, "interactive: opener via system USSD popup + immediate AX PIN")
                var openerAttempt = 0
                val maxOpenerAttempts = 2
                while (openerAttempt < maxOpenerAttempts) {
                    openerAttempt++
                    UssdAccessibilityService.awaitUssdLineFree()
                    UssdAccessibilityService.prepareArmedInjectSession()
                    UssdPinBridge.abortSession()
                    val pinDeferred = UssdPinBridge.beginPinSession(pinDigits)
                    UssdAccessibilityService.scheduleArmedInjectKicks()
                    openerLaunchedAt = SystemClock.elapsedRealtime()
                    val launched = executor.launchSystemUssdPopup(singleOpener)
                    if (!launched) {
                        UssdPinBridge.abortSession()
                        if (openerAttempt < maxOpenerAttempts) {
                            Log.w(TAG, "interactive: popup launch failed — dismiss + retry ($openerAttempt/$maxOpenerAttempts)")
                            UssdAccessibilityService.recoverStaleUssdSession(appCtx)
                            delay(tm("ussd_t_carrier_failure_backoff_ms"))
                            continue
                        }
                        appendAndNotify(
                            UssdResult.Failure(
                                UssdResult.FAILURE_USSD_LAUNCH,
                                "failed to launch system USSD popup"
                            )
                        )
                        return results
                    }

                    val afterPinText = withTimeoutOrNull(tm("ussd_t_balance_pin_after_open_timeout_ms")) { pinDeferred.await() }
                    if (afterPinText.isNullOrBlank()) {
                        Log.w(TAG, "interactive: AX PIN session timed out, falling back to read capture")
                        UssdPinBridge.abortSession()
                        UssdPinBridge.abortReadUssdTextCapture()
                        val deferred = UssdPinBridge.beginReadUssdTextCapture()
                        UssdAccessibilityService.scheduleReadCaptureAssisted()
                        val openerText = try {
                            withTimeoutOrNull(tm("ussd_t_balance_opener_read_fallback_timeout_ms")) { deferred.await() }
                        } finally {
                            UssdPinBridge.abortReadUssdTextCapture()
                        }
                        val text = openerText.orEmpty()
                        if (BalanceParser.looksLikeStackedPhoneUssdModemError(text) &&
                            openerAttempt < maxOpenerAttempts
                        ) {
                            Log.w(
                                TAG,
                                "interactive: MMI/connection after opener — dismiss + retry " +
                                    "($openerAttempt/$maxOpenerAttempts)"
                            )
                            UssdAccessibilityService.dismissUssdBeforeNewSession()
                            delay(tm("ussd_t_carrier_failure_backoff_ms"))
                            continue
                        }
                        // PIN never injected (app kept focus) — empty/junk capture. Retry opener;
                        // never fall through to forced menu "1" (that is the permanent MMI bug).
                        if ((text.isBlank() || looksLikeCapturedAppDisclaimer(text)) &&
                            openerAttempt < maxOpenerAttempts
                        ) {
                            Log.w(
                                TAG,
                                "interactive: PIN timeout with empty/app capture — dismiss + retry opener " +
                                    "($openerAttempt/$maxOpenerAttempts)"
                            )
                            UssdAccessibilityService.dismissUssdBeforeNewSession()
                            delay(tm("ussd_t_carrier_failure_backoff_ms"))
                            continue
                        }
                        appendAndNotify(UssdResult.Message(text))
                    } else {
                        var pinCapture = afterPinText
                        // Weak AX dump after a successful PIN+Send — wait for the real ZAAD menu
                        // instead of stopping the cycle (avoids "no follow-up" + next-cycle MMI).
                        if (pinCapture.equals("PIN_SENT", ignoreCase = true) ||
                            looksLikeSmsNoiseCapture(pinCapture) ||
                            looksLikeBalancePinPromptStill(pinCapture)
                        ) {
                            val waited = awaitZaadMenuAfterPin()
                            if (!waited.isNullOrBlank()) {
                                pinCapture = waited
                            }
                        }
                        if (BalanceParser.looksLikeStackedPhoneUssdModemError(pinCapture) &&
                            openerAttempt < maxOpenerAttempts
                        ) {
                            Log.w(
                                TAG,
                                "interactive: MMI/connection on PIN stage — dismiss + retry " +
                                    "($openerAttempt/$maxOpenerAttempts)"
                            )
                            UssdPinBridge.abortSession()
                            UssdAccessibilityService.dismissUssdBeforeNewSession()
                            delay(tm("ussd_t_carrier_failure_backoff_ms"))
                            continue
                        }
                        appendAndNotify(UssdResult.Message(pinCapture))
                        if (!carrierRejectedPinMessage(pinCapture) &&
                            !looksLikeCapturedAppDisclaimer(pinCapture) &&
                            !pinCapture.equals("PIN_SENT", ignoreCase = true) &&
                            !looksLikeSmsNoiseCapture(pinCapture)
                        ) {
                            submittedPinThisRun = true
                        } else if (pinCapture.equals("PIN_SENT", ignoreCase = true) ||
                            looksLikeSmsNoiseCapture(pinCapture)
                        ) {
                            // PIN was typed; menu text missing / SMS stole focus — still allow follow-up.
                            submittedPinThisRun = true
                        }
                    }
                    break
                }

                // For *222# / *880# / *800# / *888#, some handsets need menu "1" after PIN; others already show balance.
                // Only when PIN actually landed — never on empty/timeout openers (causes invalid MMI).
                if (!sentMenuOneAfterPin && submittedPinThisRun && isZaadStyleBalanceOpener(singleOpener)) {
                    val openReply = (results.lastOrNull() as? UssdResult.Message)?.text.orEmpty()
                    val haveBalanceAlready = BalanceParser.parseLargestPositiveAmount(combinedText())
                        ?.let { it > BigDecimal.ZERO } == true
                    when {
                        openReply.isBlank() -> {
                            Log.w(
                                TAG,
                                "interactive: skip forced menu 1 — empty opener reply (PIN session dead)"
                            )
                        }
                        carrierRejectedPinMessage(openReply) -> {
                            Log.w(
                                TAG,
                                "interactive: skip forced menu 1 — carrier PIN error; re-check PIN in app settings"
                            )
                        }
                        looksLikeCapturedAppDisclaimer(openReply) -> {
                            Log.w(
                                TAG,
                                "interactive: skip forced menu 1 — captured app screen text, not USSD dialog"
                            )
                        }
                        looksLikeSmsNoiseCapture(openReply) -> {
                            Log.w(
                                TAG,
                                "interactive: SMS heads-up stole PIN reply — wait for ZAAD menu (avoid invalid option)"
                            )
                            YieldFocusForUssd.yield()
                            val waited = awaitZaadMenuAfterPin()
                            if (!waited.isNullOrBlank()) {
                                appendAndNotify(UssdResult.Message(waited))
                            }
                        }
                        BalanceParser.isHardFailure(openReply) -> {
                            Log.w(
                                TAG,
                                "interactive: skip forced menu 1 — opener shows modem/carrier failure"
                            )
                            UssdAccessibilityService.dismissUssdBeforeNewSession()
                        }
                        haveBalanceAlready -> {
                            Log.d(
                                TAG,
                                "interactive: skip forced menu 1 — balance already in session after opener"
                            )
                        }
                        else -> {
                            val onNumberedServiceMenu =
                                shouldTryMenuBalanceOption(openReply) ||
                                    BalanceParser.looksLikeZaadDooroServiceMenuOnly(openReply) ||
                                    Regex("""(?i)itus\s+hadhaaga""").containsMatchIn(openReply)
                            // *800#/*888#: PIN capture often already IS the "1. Itus Hadhaaga" picker. Forcing menu 1
                            // in the same breath races IME/layout (see main-thread jank logs) → invalid menu / MMI noise.
                            // Defer to the follow-up loop after [postOpenPauseMs], which sends the same key once.
                            if (isQuickBalanceMenuOneOpener(singleOpener) && onNumberedServiceMenu) {
                                Log.d(
                                    TAG,
                                    "interactive: skip forced menu 1 — PIN reply already shows ZAAD service menu " +
                                        "(defer menu 1 to follow-up loop after settle)"
                                )
                            } else {
                                val offerForcedMenuOne =
                                    !quickMenuOne || shouldOfferBalanceMenuOneAfterPinReply(openReply)
                                if (offerForcedMenuOne) {
                                    Log.d(TAG, "interactive: forced menu key 1 after opener PIN stage")
                                    appendAndNotify(sendMenuOne(appCtx, prefs, executor, tm, quickSend = quickMenuOne))
                                    sentMenuOneAfterPin = true
                                } else {
                                    Log.d(
                                        TAG,
                                        "interactive: defer menu 1 (*800/*888) — " +
                                            "PIN reply not picker-shaped; refresh USSD text then loop"
                                    )
                                    delay(tm("ussd_t_balance_defer_menu_refresh_ms"))
                                    UssdPinBridge.abortReadUssdTextCapture()
                                    val readDef = UssdPinBridge.beginReadUssdTextCapture()
                                    UssdAccessibilityService.scheduleReadCaptureAssisted()
                                    val refreshed = try {
                                        withTimeoutOrNull(tm("ussd_t_balance_read_menu_after_pin_timeout_ms")) { readDef.await() }.orEmpty()
                                    } finally {
                                        UssdPinBridge.abortReadUssdTextCapture()
                                    }
                                    if (refreshed.isNotBlank() && refreshed.trim() != openReply.trim()) {
                                        appendAndNotify(UssdResult.Message(refreshed))
                                    }
                                }
                            }
                        }
                    }
                }
                // *800# / *888#: no extra pause before the extra-step loop (menu 1 already races to second screen).
                val postOpenPauseMs = when {
                    useAxForOpen && quickMenuOne -> 0L
                    useAxForOpen && isZaadStyleBalanceOpener(singleOpener) ->
                        delayMs.coerceIn(
                            tm("ussd_t_balance_post_open_pause_quick_min_ms")..tm("ussd_t_balance_post_open_pause_quick_max_ms")
                        )
                    else -> maxOf(delayMs, minDelayBeforePinMs)
                }
                delay(postOpenPauseMs)
            } else {
                appendAndNotify(executor.sendOneStep(singleOpener))
                delay(maxOf(delayMs, minDelayBeforePinMs))
            }
        }

        var extra = 0
        while (extra < maxExtraSteps) {
            val parsed = BalanceParser.parseLargestPositiveAmount(combinedText())
            if (parsed != null && parsed > BigDecimal.ZERO) {
                Log.d(TAG, "interactive: balance parsed=$parsed")
                return results
            }

            val last = results.lastOrNull() ?: break
            if (last is UssdResult.Failure) {
                val recoverable = BalanceParser.parseLargestPositiveAmount(combinedText())
                if (recoverable != null && recoverable > BigDecimal.ZERO) {
                    Log.d(
                        TAG,
                        "interactive: trailing Failure ignored — balance already in session ($recoverable)"
                    )
                    return results
                }
                break
            }

            val lastText = (last as UssdResult.Message).text
            if (BalanceParser.isHardFailure(lastText)) {
                Log.w(TAG, "interactive: hard failure detected in loop, aborting")
                UssdAccessibilityService.dismissUssdBeforeNewSession()
                break
            }

            when {
                shouldSubmitPin(lastText) -> {
                    val useAx = prefs.useAccessibilityUssdPin &&
                        UssdAccessibilityService.isEnabled(appCtx)
                    if (useAx) {
                        Log.i(TAG, "interactive: PIN via Accessibility (system USSD dialog)")
                        UssdPinBridge.abortSession()
                        val deferred = UssdPinBridge.beginPinSession(pinDigits)
                        delay(tm("ussd_t_balance_ax_pin_step_delay_ms"))
                        val captured = withTimeoutOrNull(tm("ussd_t_balance_ax_pin_step_timeout_ms")) { deferred.await() }
                        if (captured == null) {
                            UssdPinBridge.abortSession()
                            Log.w(TAG, "interactive: Accessibility PIN timeout")
                        }
                        appendAndNotify(UssdResult.Message(captured.orEmpty()))
                        submittedPinThisRun = true
                        extra++
                    } else {
                        if (prefs.useAccessibilityUssdPin) {
                            Log.w(
                                TAG,
                                "interactive: Accessibility enabled in app but service off — " +
                                    "using TelephonyManager (often no PIN callback)"
                            )
                        }
                        Log.d(TAG, "interactive: PIN via TelephonyManager len=${pinDigits.length}")
                        val pinRound = sendPinDigitsWithRetry(executor, pinDigits, tm("ussd_t_balance_pin_retry_after_fail_ms"))
                        pinRound.forEach { appendAndNotify(it) }
                        extra += pinRound.size
                        submittedPinThisRun = true
                    }
                    delayStep()
                }
                shouldTryMenuBalanceOption(lastText) ||
                    (
                        !sentMenuOneAfterPin && submittedPinThisRun &&
                            shouldAutoSendMenuOneAfterPin(lastText, combinedText(), expanded)
                        ) -> {
                    val explicitMenu = shouldTryMenuBalanceOption(lastText)
                    Log.d(
                        TAG,
                        "interactive: sending menu key 1 " +
                            "(numberedMenu=$explicitMenu, postPinFallback=${!explicitMenu && submittedPinThisRun})"
                    )
                    appendAndNotify(sendMenuOne(appCtx, prefs, executor, tm, quickSend = quickMenuOne))
                    sentMenuOneAfterPin = true
                    extra++
                    if (!quickMenuOne) delayStep()
                }
                else -> {
                    Log.d(TAG, "interactive: stopping (no follow-up rule) — session may need recovery on next cycle")
                    if (prefs.useAccessibilityUssdPin && UssdAccessibilityService.isEnabled(appCtx)) {
                        UssdAccessibilityService.dismissUssdBeforeNewSession()
                    }
                    break
                }
            }
        }

        return results
    }
}
