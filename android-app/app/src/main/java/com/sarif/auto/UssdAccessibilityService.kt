package com.sarif.auto

import com.sarif.auto.UssdScreens.ArmedInput
import com.sarif.auto.UssdScreens.blobContainsAppDisclaimerJunk
import com.sarif.auto.UssdScreens.decideArmedInput
import com.sarif.auto.UssdScreens.blobHasSomaliEnterVerb
import com.sarif.auto.UssdScreens.blobLooksLikeCarrierPinScreen
import com.sarif.auto.UssdScreens.blobLooksLikeCarrierUssdSnapshot
import com.sarif.auto.UssdScreens.blobLooksLikeLenientUssdOverlay
import com.sarif.auto.UssdScreens.hasCarrierUssdAnchor
import com.sarif.auto.UssdScreens.isArmedMenuKeySendAmount
import com.sarif.auto.UssdScreens.isLikelyUssdWindow
import com.sarif.auto.UssdScreens.isPhoneStackPackage
import com.sarif.auto.UssdScreens.isPlausibleUssdCapture
import com.sarif.auto.UssdScreens.isUssdDialogPackage
import com.sarif.auto.UssdScreens.looksLikeAmountEntryPrompt
import com.sarif.auto.UssdScreens.looksLikeArmedPinEntryScreen
import com.sarif.auto.UssdScreens.looksLikeBankSecretNumberPrompt
import com.sarif.auto.UssdScreens.looksLikeFlashTransferReceipt
import com.sarif.auto.UssdScreens.looksLikeIncomingSmsHeadsUp
import com.sarif.auto.UssdScreens.looksLikeInputPrompt
import com.sarif.auto.UssdScreens.looksLikeLingeringUssdDialog
import com.sarif.auto.UssdScreens.looksLikeMiscInfoEntryPrompt
import com.sarif.auto.UssdScreens.looksLikeNonUssdPhoneChrome
import com.sarif.auto.UssdScreens.looksLikePostPinServiceMenu
import com.sarif.auto.UssdScreens.looksLikeTransferConfirmationPrompt
import com.sarif.auto.UssdScreens.looksLikeUssdMenuPrompt
import com.sarif.auto.UssdScreens.looksLikeUssdPinPrompt
import com.sarif.auto.UssdScreens.mayHoldUssdOrMmi
import com.sarif.auto.UssdScreens.phoneWindowSortScore
import com.sarif.auto.UssdScreens.preferSameScoreUssdBlobOver
import com.sarif.auto.UssdScreens.screenSignature
import com.sarif.auto.UssdScreens.selectBetterUssdCapture
import com.sarif.auto.UssdScreens.ussdBlobPriorityScore
import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
/**
 * Enters the PIN into the **system USSD dialog** when [UssdPinBridge] is armed.
 */
class UssdAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastNotTypedBlob = ""
    @Volatile private var injecting = false
    private var consecutiveFillNoClick = 0
    private var lastFailureElapsed = 0L
    @Volatile private var skipInjectDeliveryScheduled = false
    @Volatile private var armedInjectWasConfirmation = false
    private var lastInjectScreenBlob: String = ""
    private var skipInjectGen = 0

    /** Bumped per successful inject and on every delivery; stale capture timers compare against it. */
    private var postInjectGen = 0
    private var earlyWatch: EarlyWatch? = null
    private var earlyCheckPosted = false
    @Volatile private var lastUssdWindowId = -1
    private var lastEarlyCheckEndElapsed = 0L
    private var lastEarlyCheckCostMs = 0L

    /**
     * "Wait until the screen shows X, then continue": after an inject, watch AX events (plus a light
     * poll) and deliver as soon as a plausible, *different* USSD screen is on display.
     */
    private class EarlyWatch(
        val gen: Int,
        val wasMenuOnly: Boolean,
        val preSignature: Set<String>,
        val startedAt: Long,
        var candidate: String = "",
        var settleScheduled: Boolean = false
    )

    // Watchdog: if no AX event arrives for WATCHDOG_MS during an active PIN/menu session,
    // the USSD dialog has likely frozen or lost focus — abort and press Back to unblock.
    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val WATCHDOG_MS = 22_000L
    private val watchdogRunnable = Runnable {
        val isArmed = UssdPinBridge.armedPin != null || UssdPinBridge.armedMenuKey != null
        val hasPending = UssdPinBridge.hasReadCapturePending()
        if (!isArmed && !hasPending) return@Runnable
        Log.e(TAG, "USSD AX: watchdog fired — no AX events for ${WATCHDOG_MS}ms during active session; aborting")
        UssdPinBridge.abortSession()
        UssdPinBridge.abortReadUssdTextCapture()
        try { performGlobalAction(GLOBAL_ACTION_BACK) } catch (_: Exception) { }
    }

    private fun kickWatchdog() {
        val isArmed = UssdPinBridge.armedPin != null || UssdPinBridge.armedMenuKey != null
        val hasPending = UssdPinBridge.hasReadCapturePending()
        if (!isArmed && !hasPending) {
            watchdogHandler.removeCallbacks(watchdogRunnable)
            return
        }
        watchdogHandler.removeCallbacks(watchdogRunnable)
        watchdogHandler.postDelayed(watchdogRunnable, WATCHDOG_MS)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        UssdPinBridge.applyRuntimeUssdTimings(SecurePrefs(this))
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        watchdogHandler.removeCallbacks(watchdogRunnable)
        UssdPinBridge.abortReadUssdTextCapture()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        // Phone asked which SIM to use for our dial ("Ask always"): pick the configured one.
        if (simPick != null && tryPickArmedSim()) return
        val pin = UssdPinBridge.armedPin
        val menuKey = UssdPinBridge.armedMenuKey
        val inputToInject = pin ?: menuKey
        // Text carried by the phone dialog's own event — free to read (no window walk / binder
        // calls into a busy phone process) and available the instant the dialog appears.
        val evText = ussdEventText(event)
        // Somtel "Error occurred (546). Please try after some time." — end the step with that text
        // (so the chain sees a carrier failure) and close the dialog so it never stays on screen.
        if (evText.isNotEmpty() && looksLikeCarrierBusy(evText)) {
            handleCarrierBusy(evText)
            return
        }
        if (inputToInject == null) {
            if (evText.isNotEmpty() && tryEarlyFinishFromEventText(evText)) return
            if (earlyWatch != null) requestEarlyCheck(fromPoll = false)
            if (UssdPinBridge.hasReadCapturePending()) {
                kickWatchdog()
                // Completes at once when the ZAAD service menu is in the event text.
                if (evText.isNotEmpty()) UssdPinBridge.offerReadCaptureCandidate(evText)
                if (UssdPinBridge.hasReadCapturePending()) tickReadCaptureSnapshot()
            }
            return
        }
        kickWatchdog()
        // System "Connection problem or invalid MMI code" must complete the session immediately —
        // waiting for a PIN screen leaves the blocking dialog up for the next dial.
        if (deliverModemMmiErrorIfPresent()) return
        tryInjectArmedInput(pin, menuKey, inputToInject)
    }

    /**
     * When an armed PIN/menu session sees the system MMI/connection dialog, finish with that text
     * and tap OK so the next USSD dial is not blocked.
     */
    private fun deliverModemMmiErrorIfPresent(): Boolean {
        for (root in collectCandidateRoots()) {
            try {
                val blob = dumpNodeTexts(root)
                if (!BalanceParser.looksLikeStackedPhoneUssdModemError(blob)) continue
                Log.w(TAG, "USSD AX: modem MMI/connection dialog — deliver failure + dismiss")
                clickConfirm(root)
                UssdPinBridge.finishWithCapturedText(blob)
                consecutiveFillNoClick = 0
                return true
            } finally {
                root.recycle()
            }
        }
        return false
    }

    /**
     * Runs one inject attempt (same as [onAccessibilityEvent] when armed). Used on events and on
     * timed kicks so menu “1” is not blocked waiting for the next slow OEM accessibility event.
     */
    private fun tryInjectArmedInput(
        pin: String?,
        menuKey: String?,
        inputToInject: String
    ) {
        val ut = UssdPinBridge.ussdTimings
        if (injecting || skipInjectDeliveryScheduled) return
        if (UssdPinBridge.sessionAgeMs() > ut.axSessionMaxMs) {
            UssdPinBridge.abortSession()
            consecutiveFillNoClick = 0
            return
        }

        val now = SystemClock.elapsedRealtime()
        val debounceMs = if (menuKey != null) ut.axInjectDebounceMenuMs else ut.axInjectDebouncePinMs
        if (consecutiveFillNoClick > 0 && now - lastFailureElapsed < debounceMs) return

        val roots = collectCandidateRoots()
        for (root in roots) {
            try {
                val pkg = root.packageName?.toString().orEmpty()
                val blob = dumpNodeTexts(root)
                val decision = (if (UssdPinBridge.exactFlowSteps) {
                    UssdScreens.decideFlowStepInput(pkg, blob, pin ?: menuKey, UssdPinBridge.lastFlowTypedScreen)
                } else null) ?: decideArmedInput(
                    pkg = pkg,
                    blob = blob,
                    pin = pin,
                    menuKey = menuKey,
                    prefAmount = UssdPinBridge.sendChainPreferredAmountDigits
                        .takeUnless { UssdPinBridge.exactFlowSteps },
                    bankPinDigits = UssdPinBridge.sendChainBankPinDigits
                        .takeUnless { UssdPinBridge.exactFlowSteps },
                )
                if (decision is ArmedInput.NotHere && pkg.contains("phone", ignoreCase = true) &&
                    blob.isNotBlank() && blob != lastNotTypedBlob
                ) {
                    // Debug: why a phone-dialog screen was not typed on (flow screens skipped).
                    lastNotTypedBlob = blob
                    Log.w(
                        TAG,
                        "USSD AX: not typing (screenRead=${decision.screenRead} flow=${UssdPinBridge.exactFlowSteps} " +
                            "pin=${pin != null} menu=${menuKey != null} lastFlowKey=${UssdPinBridge.lastFlowTypedScreen.take(40)}) " +
                            "pkg=$pkg blob=${blob.replace('\n', '|').take(400)}"
                    )
                }
                if (decision is ArmedInput.NotHere && !decision.screenRead) continue
                if (decision is ArmedInput.Type && UssdPinBridge.exactFlowSteps) {
                    UssdPinBridge.lastFlowTypedScreen = UssdScreens.flowScreenKey(blob)
                }
                armedInjectWasConfirmation =
                    menuKey != null && looksLikeTransferConfirmationPrompt(blob)
                lastInjectScreenBlob = blob
                val fillText: String
                val substitutingBankPinOnBankSirta: Boolean
                when (decision) {
                    is ArmedInput.NotHere -> continue
                    is ArmedInput.Skip -> {
                        Log.w(TAG, "USSD AX: ${decision.why} — skip inject")
                        scheduleSkipInjectDelivery(blob, ut, fast = UssdPinBridge.isFastTransferCapture())
                        return
                    }
                    is ArmedInput.Type -> {
                        decision.note?.let { Log.d(TAG, "USSD AX: $it") }
                        fillText = decision.text
                        substitutingBankPinOnBankSirta = decision.bankPinOnBankSirta
                    }
                }

                injecting = true
                val wasMenuOnly = menuKey != null
                val preferPlainMenuField = wasMenuOnly && !substitutingBankPinOnBankSirta
                val filled = fillInput(root, fillText, preferPlainFieldForMenu = preferPlainMenuField)
                val clicked = if (filled) clickConfirm(root) else false
                if (!filled || !clicked) {
                    Log.w(TAG, "USSD AX: pkg=$pkg fill=$filled click=$clicked (fail streak=$consecutiveFillNoClick)")
                    consecutiveFillNoClick++
                    lastFailureElapsed = SystemClock.elapsedRealtime()
                    injecting = false
                    if (consecutiveFillNoClick >= ut.axMaxFailStreak) {
                        Log.e(TAG, "USSD AX: abort after ${ut.axMaxFailStreak} failed inject attempts")
                        consecutiveFillNoClick = 0
                        UssdPinBridge.finishWithCapturedText(null)
                    }
                    continue
                }

                consecutiveFillNoClick = 0
                Log.d(TAG, "USSD AX: injected ${UssdPinBridge.sessionAgeMs()}ms after arm")
                UssdPinBridge.markInjected()
                UssdPinBridge.clearArmedInput()
                // Release before capture delays: PIN session can complete and [BalanceUssdInteractive]
                // arms menu "1" immediately; kicks must not hit `if (injecting) return` during 420ms+ waits.
                injecting = false
                val fastXfer = UssdPinBridge.isFastTransferCapture()
                val wasConfirmStep = armedInjectWasConfirmation
                // Every timed capture below is tied to this inject; once either the early watcher or
                // the ladder delivers, [finishPostInject] bumps the gen and the rest become no-ops.
                val gen = ++postInjectGen
                fun later(ms: Long, block: () -> Unit) {
                    mainHandler.postDelayed({ if (gen == postInjectGen) block() }, ms)
                }
                // Ma hubtaa (Haa): carrier closes the dialog right after Send — no multi-pass capture ladder.
                if (wasConfirmStep) {
                    later(ut.axSkipInjectDeliverFastMs) {
                        val snap = capturePhoneOrActiveWindowText()
                        val out = when {
                            snap.isNotBlank() && isPlausibleUssdCapture(snap) -> snap
                            else -> lastInjectScreenBlob.ifBlank { "OK" }
                        }
                        Log.d(TAG, "USSD AX: confirm step — fast finish after Haa len=${out.length}")
                        // Telesom still owes the final receipt; the next *800# must wait for it.
                        awaitingFinalReceiptSince = SystemClock.elapsedRealtime()
                        armedInjectWasConfirmation = false
                        finishPostInject(out.ifBlank { "OK" })
                    }
                    return
                }
                // Automate-style: continue the moment the next USSD screen is up; the ladder below
                // is only the fallback for OEMs that send no events.
                startEarlyPostInjectWatch(gen, wasMenuOnly, blob, fillText)
                val delay1 = when {
                    fastXfer && wasMenuOnly -> ut.axFastXferMenuCaptureFirstMs
                    wasMenuOnly -> ut.axCaptureDelayMenuMs
                    fastXfer -> ut.axFastXferAfterPinFirstMs
                    else -> ut.axCaptureDelayAfterPinMs
                }
                val delay2 = when {
                    fastXfer && wasMenuOnly -> ut.axFastXferMenuCaptureSecondMs
                    wasMenuOnly -> ut.axCaptureSecondMenuMs
                    fastXfer -> ut.axFastXferAfterPinSecondMs
                    else -> ut.axCaptureSecondPassMs
                }
                val thirdMenuMs = if (fastXfer && wasMenuOnly) ut.axFastXferThirdMenuMs else ut.axCaptureThirdMenuMs
                later(delay1) {
                    // After PIN, scan every window for ADEEGA before falling back to scored capture
                    // (launcher often wins the active-window race).
                    val first = if (!wasMenuOnly) {
                        captureZaadServiceMenuText().ifBlank { capturePhoneOrActiveWindowText() }
                    } else {
                        capturePhoneOrActiveWindowText()
                    }
                    val maxCaptureAttempts = if (fastXfer && wasMenuOnly) {
                        ut.axMenuMaxCaptureAttemptsFast
                    } else {
                        ut.axMenuMaxCaptureAttemptsSlow
                    }
                    fun deliverOrRetryCapture(merged: String, attempt: Int) {
                        // After Ma hubtaa + Haa (1), the USSD sheet closes — blank capture is success.
                        val confirmOk = armedInjectWasConfirmation
                        // SMS notification stole focus mid-USSD — never treat as PIN/menu reply.
                        val smsSteal = looksLikeNotificationSteal(merged)
                        if (smsSteal) {
                            if (attempt < maxCaptureAttempts) {
                                Log.w(
                                    TAG,
                                    "USSD AX: SMS/notification overlay during session — ignore, re-yield, retry"
                                )
                                YieldFocusForUssd.yield()
                                val wait = (ut.axImplausibleSlowBaseMs + ut.axImplausibleSlowStepMs * attempt)
                                    .coerceAtMost(ut.axImplausibleSlowCapMs)
                                later(wait) {
                                    val snap = capturePhoneOrActiveWindowText()
                                    val next = if (looksLikeIncomingSmsHeadsUp(snap)) "" else snap
                                    deliverOrRetryCapture(selectBetterUssdCapture("", next), attempt + 1)
                                }
                                return
                            }
                            // Exhausted retries: do not poison the session with SMS body text.
                            Log.w(TAG, "USSD AX: SMS overlay still on screen after retries — deliver PIN_SENT")
                            armedInjectWasConfirmation = false
                            finishPostInject(
                                if (!wasMenuOnly) "PIN_SENT" else lastInjectScreenBlob.ifBlank { "OK" }
                            )
                            return
                        }
                        if (isPlausibleUssdCapture(merged) || confirmOk || attempt >= maxCaptureAttempts) {
                            val stillOnPinAfterPinInject = !wasMenuOnly &&
                                merged.isNotBlank() &&
                                looksLikeUssdPinPrompt(merged) &&
                                !looksLikePostPinServiceMenu(merged)
                            val out = when {
                                // PIN was typed/sent but UI still shows the PIN dialog — do not
                                // pretend we already reached the service menu.
                                stillOnPinAfterPinInject -> "PIN_SENT"
                                // Out of retries: only real USSD text is handed on — never a dialer
                                // call log or any other screen that happened to be in front.
                                merged.isNotBlank() && (isPlausibleUssdCapture(merged) || confirmOk) -> merged
                                armedInjectWasConfirmation -> lastInjectScreenBlob.ifBlank { "OK" }
                                // Never treat the pre-inject PIN prompt as a successful post-PIN screen.
                                !wasMenuOnly -> "PIN_SENT"
                                else -> lastInjectScreenBlob.ifBlank { "OK" }
                            }
                            if (!isPlausibleUssdCapture(merged) && !confirmOk) {
                                Log.w(
                                    TAG,
                                    "USSD AX: weak capture after retries attempt=$attempt len=${merged.length} " +
                                        "delivering sentinel len=${out.length}"
                                )
                            } else if (confirmOk && merged.isBlank()) {
                                Log.d(TAG, "USSD AX: confirm step — dialog closed after Haa, continuing send chain")
                            }
                            Log.d(TAG, "USSD AX: captured len=${out.length} preview=${out.take(200)}")
                            armedInjectWasConfirmation = false
                            finishPostInject(out.ifBlank { "PIN_SENT" })
                            return
                        }
                        val wait = if (fastXfer && wasMenuOnly) {
                            (ut.axImplausibleRetryBaseMs + ut.axImplausibleRetryStepMs * attempt)
                                .coerceAtMost(ut.axImplausibleFastCapMs)
                        } else {
                            // Shorter ladder after PIN so we reach menu hunt sooner, but still retry a few times.
                            (ut.axImplausibleSlowBaseMs + ut.axImplausibleSlowStepMs * attempt)
                                .coerceAtMost(280L)
                        }
                        Log.w(TAG, "USSD AX: implausible capture (launcher/widget?) retry in ${wait}ms")
                        later(wait) {
                            // Prefer any window that already shows ADEEGA / Itus Hadhaaga.
                            val menu = captureZaadServiceMenuText()
                            if (!wasMenuOnly && menu.isNotBlank()) {
                                Log.i(TAG, "USSD AX: post-PIN menu found on retry attempt=$attempt")
                                deliverOrRetryCapture(menu, attempt + 1)
                                return@later
                            }
                            val snap = capturePhoneOrActiveWindowText()
                            deliverOrRetryCapture(selectBetterUssdCapture(merged, snap), attempt + 1)
                        }
                    }
                    // After PIN, ZAAD often shows “Dooro Adeega” menu quickly — avoid full 900+650ms wait.
                    val fastMenu = !wasMenuOnly && looksLikePostPinServiceMenu(first)
                    if (fastMenu) {
                        Log.d(TAG, "USSD AX: fast capture after PIN (service menu)")
                        later(ut.axCaptureFastPinMenuSecondMs) {
                            val second = capturePhoneOrActiveWindowText()
                            val merged = selectBetterUssdCapture(first, second)
                            deliverOrRetryCapture(merged, 0)
                        }
                    } else {
                        later(delay2) {
                            val second = capturePhoneOrActiveWindowText()
                            var merged = selectBetterUssdCapture(first, second)
                            if (wasMenuOnly) {
                                // Samsung: balance line can appear after IME/focus settles — one more read.
                                later(thirdMenuMs) {
                                    val third = capturePhoneOrActiveWindowText()
                                    merged = selectBetterUssdCapture(merged, third)
                                    deliverOrRetryCapture(merged, 0)
                                }
                            } else {
                                deliverOrRetryCapture(merged, 0)
                            }
                        }
                    }
                }
                return
            } finally {
                root.recycle()
            }
        }
    }

    private fun resetInjectDebouncingForNewSession() {
        consecutiveFillNoClick = 0
        lastFailureElapsed = 0L
        skipInjectDeliveryScheduled = false
        skipInjectGen++
        // A new step is being armed: any capture still pending for the previous inject must not
        // complete the new session's deferred.
        postInjectGen++
        earlyWatch = null
        armedInjectWasConfirmation = false
        lastInjectScreenBlob = ""
    }

    private fun looksLikeCarrierBusy(text: String): Boolean {
        val t = text.lowercase()
        return (t.contains("error occurred") && t.contains("try after")) || t.contains("try after some time")
    }

    private fun handleCarrierBusy(text: String) {
        val busyLine = text.lines().firstOrNull { looksLikeCarrierBusy(it) }?.trim() ?: text.trim()
        Log.w(TAG, "USSD AX: carrier busy — $busyLine — finish step + close dialog")
        lastCarrierTroubleAt = SystemClock.elapsedRealtime()
        // Deliver to whatever is waiting: an armed input / post-inject capture, or a balance read.
        if (UssdPinBridge.armedPin != null || UssdPinBridge.armedMenuKey != null || earlyWatch != null) {
            finishPostInject(busyLine)
        } else {
            UssdPinBridge.finishWithCapturedText(busyLine)
        }
        if (UssdPinBridge.hasReadCapturePending()) UssdPinBridge.finishReadCaptureWith(busyLine)
        injecting = false
        consecutiveFillNoClick = 0
        // Tap OK (now and once more shortly after — Samsung may redraw the dialog).
        val close = Runnable {
            for (root in collectCandidateRoots()) {
                try {
                    val blob = dumpNodeTexts(root)
                    if (looksLikeCarrierBusy(blob) && clickConfirm(root)) {
                        Log.d(TAG, "USSD AX: carrier busy dialog closed")
                    }
                } finally {
                    root.recycle()
                }
            }
        }
        close.run()
        mainHandler.postDelayed(close, 400L)
    }

    private fun finishPostInject(text: String?) {
        postInjectGen++
        earlyWatch = null
        UssdPinBridge.finishWithCapturedText(text)
    }

    private fun ussdEventText(event: android.view.accessibility.AccessibilityEvent?): String {
        if (event == null) return ""
        if (event.eventType != android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return ""
        val pkg = event.packageName?.toString().orEmpty()
        if (!isUssdDialogPackage(pkg)) return ""
        val sb = StringBuilder()
        for (t in event.text) if (!t.isNullOrEmpty()) sb.append(t).append('\n')
        event.contentDescription?.let { if (it.isNotEmpty()) sb.append(it).append('\n') }
        val text = sb.toString().trim()
        if (looksLikePinEcho(text)) {
            // Samsung echoes the typed PIN in a "<PIN> OK" popup while the carrier finishes —
            // close it at once and never treat it as a carrier reply.
            Log.d(TAG, "USSD AX: PIN echo popup — dismissing")
            mainHandler.post { tryDismissPhoneUssdOverlay() }
            return ""
        }
        if (text.isNotEmpty()) {
            trackUssdLineState(text)
            lastDialogEventText = text
            lastDialogEventAt = SystemClock.elapsedRealtime()
        }
        if (text.isNotEmpty()) {
            val sinceInject = earlyWatch?.let { SystemClock.elapsedRealtime() - it.startedAt }
            Log.d(
                TAG,
                "USSD AX: dialog event pkg=${pkg.take(32)} sinceInject=${sinceInject ?: "-"}ms " +
                    "preview=${text.take(80).replace('\n', ' ')}"
            )
        }
        return text
    }

    /** A phone dialog whose only content is the PIN we typed (plus OK/Cancel/Send buttons). */
    private fun looksLikePinEcho(text: String): Boolean =
        UssdScreens.looksLikePinEcho(text, UssdPinBridge.lastPinDigits)

    /** Follows the carrier session from dialog events so a new dial never lands on an open one. */
    private fun trackUssdLineState(text: String) {
        val now = SystemClock.elapsedRealtime()
        if (text.contains("ussd code running", ignoreCase = true)) {
            ussdRunningSince = now
            return
        }
        ussdRunningSince = 0L
        val mmiError = BalanceParser.looksLikeStackedPhoneUssdModemError(text)
        if (awaitingFinalReceiptSince != 0L && !looksLikeTransferConfirmationPrompt(text)) {
            Log.d(TAG, "USSD AX: session closed after Haa in ${now - awaitingFinalReceiptSince}ms")
            awaitingFinalReceiptSince = 0L
            ussdSessionEndedAt = now
        } else if (mmiError) {
            ussdSessionEndedAt = now
        }
    }

    /** Event-text version of the early finish — prompts only; receipts still go through a real read. */
    private fun tryEarlyFinishFromEventText(text: String): Boolean {
        val w = earlyWatch ?: return false
        if (w.gen != postInjectGen || w.settleScheduled) return false
        val receipt = !w.wasMenuOnly && looksLikeEventReceipt(text)
        if ((!looksLikeInputPrompt(text) && !receipt) || !isEarlyFinishable(w, text)) return false
        if (receipt) {
            Log.d(TAG, "USSD AX: early finish (event receipt) after ${SystemClock.elapsedRealtime() - w.startedAt}ms preview=${text.take(120)}")
            armedInjectWasConfirmation = false
            finishPostInject(text)
            return true
        }
        Log.d(
            TAG,
            "USSD AX: early finish (event) after ${SystemClock.elapsedRealtime() - w.startedAt}ms " +
                "len=${text.length} preview=${text.take(120)}"
        )
        armedInjectWasConfirmation = false
        finishPostInject(text)
        injectPreArmedNext(text)
        return true
    }

    /** Transfer receipt in the phone dialog's own event (e.g. "… ayaad u Dirtay … Tix:…"). */
    private fun looksLikeEventReceipt(text: String): Boolean {
        val t = text.lowercase()
        return (t.contains("tix:") || t.contains("tixraac")) &&
            (t.contains("u dirtay") || t.contains("ayaad u") || t.contains("hadhaag"))
    }

    /** Type the send chain's next input right now, on the prompt we just saw. */
    private fun injectPreArmedNext(screen: String) {
        val p = UssdPinBridge.consumePreArmFor(screen) ?: return
        resetInjectDebouncingForNewSession()
        Log.d(TAG, "USSD AX: pre-armed next input len=${p.input.length} kind=${if (p.isPin) "pin" else "menu"} — typing now")
        val pin = UssdPinBridge.armedPin
        val menuKey = UssdPinBridge.armedMenuKey
        val input = pin ?: menuKey ?: return
        tryInjectArmedInput(pin, menuKey, input)
        // Field not ready yet on this OEM: the next dialog events / kicks retry.
        if (UssdPinBridge.armedPin != null || UssdPinBridge.armedMenuKey != null) scheduleArmedInjectKicks()
    }

    private fun startEarlyPostInjectWatch(gen: Int, wasMenuOnly: Boolean, preBlob: String, injected: String) {
        earlyWatch = EarlyWatch(
            gen = gen,
            wasMenuOnly = wasMenuOnly,
            preSignature = screenSignature(preBlob, injected),
            startedAt = SystemClock.elapsedRealtime()
        )
        requestEarlyCheck(fromPoll = true)
    }

    /**
     * Coalesces AX events and polls into at most one pending check. The spinner shown while the
     * carrier processes a PIN fires a flood of content events and one window walk costs ~250ms on
     * some phones — checking per event starved the main thread (and the fallback ladder) for seconds.
     */
    private fun requestEarlyCheck(fromPoll: Boolean) {
        val w = earlyWatch ?: return
        if (w.gen != postInjectGen) {
            earlyWatch = null
            return
        }
        if (w.settleScheduled || earlyCheckPosted) return
        val pollMs = UssdPinBridge.ussdTimings.axEarlyPollMs
        val now = SystemClock.elapsedRealtime()
        if (fromPoll && (pollMs <= 0L || now - w.startedAt > EARLY_WATCH_MAX_MS)) return
        // Never spend more than about half the main thread on checks.
        // Capped: one slow read while the phone was busy must not push every later check out.
        val gap = maxOf(pollMs, EARLY_MIN_GAP_MS, lastEarlyCheckCostMs.coerceAtMost(EARLY_MAX_GAP_MS))
        val wait = (lastEarlyCheckEndElapsed + gap - now).coerceAtLeast(0L)
        earlyCheckPosted = true
        mainHandler.postDelayed({
            earlyCheckPosted = false
            runEarlyCheck(w)
        }, wait)
    }

    private fun runEarlyCheck(w: EarlyWatch) {
        if (earlyWatch !== w || w.gen != postInjectGen || w.settleScheduled) {
            // Stale check from a previous inject — keep the current watch polling.
            requestEarlyCheck(fromPoll = true)
            return
        }
        val snap = timedEarlyCapture()
        if (!isEarlyFinishable(w, snap)) {
            requestEarlyCheck(fromPoll = true)
            return
        }
        w.candidate = snap
        w.settleScheduled = true
        // An input prompt (menu / amount / PIN / Ma hubtaa) is complete as soon as it shows — hand it
        // over now so the next input is typed without any gap.
        if (looksLikeInputPrompt(snap)) {
            Log.d(
                TAG,
                "USSD AX: early finish (prompt) after ${SystemClock.elapsedRealtime() - w.startedAt}ms " +
                    "(read ${lastEarlyCheckCostMs}ms) len=${snap.length} preview=${snap.take(120)}"
            )
            armedInjectWasConfirmation = false
            finishPostInject(snap)
            injectPreArmedNext(snap)
            return
        }
        // Receipts / balance: short settle so a dialog still filling in (Samsung) is read whole.
        mainHandler.postDelayed({
            if (earlyWatch !== w || w.gen != postInjectGen) return@postDelayed
            val again = timedEarlyCapture()
            val out = if (isEarlyFinishable(w, again)) again else w.candidate
            Log.d(
                TAG,
                "USSD AX: early finish after ${SystemClock.elapsedRealtime() - w.startedAt}ms " +
                    "(read ${lastEarlyCheckCostMs}ms) len=${out.length} preview=${out.take(120)}"
            )
            armedInjectWasConfirmation = false
            finishPostInject(out)
        }, UssdPinBridge.ussdTimings.axEarlySettleMs)
    }

    private fun timedEarlyCapture(): String {
        val t0 = SystemClock.elapsedRealtime()
        val snap = captureEarlyCandidate()
        lastEarlyCheckEndElapsed = SystemClock.elapsedRealtime()
        lastEarlyCheckCostMs = lastEarlyCheckEndElapsed - t0
        return snap
    }

    /**
     * Single walk per window ([capturePhoneOrActiveWindowText] can walk them up to five times).
     * Same preference: ZAAD service menu first, else the best-scored plausible USSD window.
     */
    private fun captureEarlyCandidate(): String {
        val wins = windows ?: return ""
        var zaadMenu = ""
        var zaadWinId = -1
        var best = ""
        var bestWinId = -1
        var bestSc = 69
        for (win in wins) {
            val r = win.root ?: continue
            try {
                val pkg = r.packageName?.toString().orEmpty()
                if (!isUssdDialogPackage(pkg)) continue
                val blob = dumpNodeTexts(r).trim()
                if (blob.isEmpty() || looksLikeIncomingSmsHeadsUp(blob)) continue
                if (blob.length >= 20 && looksLikePostPinServiceMenu(blob)) {
                    if (blob.length > zaadMenu.length) {
                        zaadMenu = blob
                        zaadWinId = win.id
                    }
                    continue
                }
                val sc = ussdBlobPriorityScore(blob)
                if (sc > bestSc || (sc == bestSc && best.isNotEmpty() && preferSameScoreUssdBlobOver(blob, best))) {
                    bestSc = sc
                    best = blob
                    bestWinId = win.id
                }
            } finally {
                r.recycle()
            }
        }
        val winId = if (zaadMenu.isNotEmpty()) zaadWinId else bestWinId
        if (winId != -1) lastUssdWindowId = winId
        return zaadMenu.ifEmpty { best }
    }

    /** New screen is up: real USSD text, not a notification, not the prompt we just answered. */
    private fun isEarlyFinishable(w: EarlyWatch, snap: String): Boolean {
        if (snap.isBlank() || !isPlausibleUssdCapture(snap)) return false
        if (looksLikeNotificationSteal(snap)) return false
        if (!w.wasMenuOnly && looksLikeUssdPinPrompt(snap) && !looksLikePostPinServiceMenu(snap)) return false
        // Require at least one line the previous prompt did not have — typing into the field or the
        // hint disappearing must not count as a new screen.
        return (screenSignature(snap, null) - w.preSignature).isNotEmpty()
    }

    /** SMS heads-up / transfer SMS stole focus mid-session — never a PIN/menu reply. */
    private fun looksLikeNotificationSteal(blob: String): Boolean =
        looksLikeIncomingSmsHeadsUp(blob) ||
            (
                !armedInjectWasConfirmation &&
                    // A flow transfer that ends with Cancel (eDahab) shows its receipt in the USSD
                    // dialog itself — that is the reply, not an SMS covering the screen.
                    !preferCancelOnReceipt &&
                    !blob.contains("hadhaagaaga cusub", ignoreCase = true) &&
                    looksLikeFlashTransferReceipt(blob) &&
                    !looksLikePostPinServiceMenu(blob) &&
                    !blob.contains("hadhaageedu", ignoreCase = true) &&
                    !blob.contains("hadhaagaagu", ignoreCase = true)
                )

    /** One skip-inject completion per armed step — avoids 8+ AX events scheduling duplicate work (main-thread jank). */
    private fun scheduleSkipInjectDelivery(blob: String, ut: UssdRuntimeTimings, fast: Boolean) {
        if (skipInjectDeliveryScheduled) return
        skipInjectDeliveryScheduled = true
        consecutiveFillNoClick = 0
        val delayMs = if (fast) ut.axSkipInjectDeliverFastMs else ut.axSkipInjectDeliverSlowMs
        val capturedGen = skipInjectGen
        mainHandler.postDelayed({
            skipInjectDeliveryScheduled = false
            if (capturedGen != skipInjectGen) return@postDelayed
            val merged = capturePhoneOrActiveWindowText().ifBlank { blob }
            Log.d(TAG, "USSD AX: skip-inject capture len=${merged.length} preview=${merged.take(160)}")
            UssdPinBridge.finishWithCapturedText(merged.ifBlank { null })
        }, delayMs)
    }

    /** True when the focused window is our UI — global BACK would call Activity.onBackPressed and exit. */
    private fun isOurAppFocusedWindow(): Boolean {
        val active = rootInActiveWindow ?: return false
        try {
            return active.packageName?.toString().equals(packageName, ignoreCase = true)
        } finally {
            active.recycle()
        }
    }

    /** True when a system phone/telecom window still shows USSD dialog content (stale session). */
    private fun hasLingeringPhoneUssdWindow(): Boolean {
        for (root in collectCandidateRoots()) {
            try {
                val pkg = root.packageName?.toString().orEmpty()
                // Only phone-stack / SystemUI windows can hold a USSD or MMI dialog — reading our
                // own dashboard (or the launcher) here cost seconds on the main thread before a dial.
                if (!mayHoldUssdOrMmi(pkg)) continue
                val blob = dumpNodeTexts(root)
                if (blob.isBlank()) continue
                val blobLow = blob.lowercase()
                // MMI errors often live in SystemUI (score 0) — still block the next dial.
                if (phoneWindowSortScore(pkg) <= 0 &&
                    !BalanceParser.looksLikeStackedPhoneUssdModemError(blob)
                ) {
                    continue
                }
                if (looksLikeLingeringUssdDialog(blobLow)) return true
            } finally {
                root.recycle()
            }
        }
        return false
    }

    /** Tap OK/Send on the phone USSD layer without requiring our app to lose focus. */
    private fun tryDismissPhoneUssdOverlay(): Boolean {
        var dismissed = false
        for (root in collectCandidateRoots()) {
            try {
                val pkg = root.packageName?.toString().orEmpty()
                val score = phoneWindowSortScore(pkg)
                val blob = if (score <= 0 && mayHoldUssdOrMmi(pkg)) dumpNodeTexts(root) else ""
                val modemErr = score <= 0 && BalanceParser.looksLikeStackedPhoneUssdModemError(blob)
                if (score > 0 || modemErr) {
                    dismissed = clickConfirm(root) || dismissed
                    // Stuck menus / MMI banners often only clear via Cancel.
                    if (!dismissed || modemErr) {
                        dismissed = clickDismissCancel(root) || dismissed
                    }
                }
            } finally {
                root.recycle()
            }
        }
        return dismissed
    }

    /** Tap Cancel (never OK/Send) on the phone USSD layer. */
    private fun tryCancelPhoneUssdOverlay(): Boolean {
        var dismissed = false
        for (root in collectCandidateRoots()) {
            try {
                if (phoneWindowSortScore(root.packageName?.toString().orEmpty()) > 0) {
                    dismissed = clickDismissCancel(root) || dismissed
                }
            } finally {
                root.recycle()
            }
        }
        return dismissed
    }

    private fun clickDismissCancel(root: AccessibilityNodeInfo): Boolean {
        val labels = listOf("cancel", "close", "dismiss", "back", "maya", "ka bax", "kabax")
        return tryClickLabels(root, labels)
    }

    private var lastReadCaptureLogPreview: String = ""

    private fun tickReadCaptureSnapshot() {
        if (!UssdPinBridge.hasReadCapturePending()) return
        val blob = capturePhoneOrActiveWindowText()
        if (blob.isNotBlank()) {
            UssdPinBridge.offerReadCaptureCandidate(blob)
            val preview = blob.take(80).replace('\n', ' ')
            if (preview != lastReadCaptureLogPreview) {
                lastReadCaptureLogPreview = preview
                Log.d(TAG, "USSD AX: read-capture tick len=${blob.length} preview=$preview")
            }
        }
    }

    private fun finalizeReadCaptureSnapshot() {
        if (!UssdPinBridge.hasReadCapturePending()) return
        tickReadCaptureSnapshot()
        UssdPinBridge.finalizeReadUssdTextCaptureFromAccessibility()
    }

    private fun collectCandidateRoots(): List<AccessibilityNodeInfo> {
        val list = ArrayList<AccessibilityNodeInfo>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val wins = windows
            if (wins != null && wins.isNotEmpty()) {
                val scored = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
                for (w in wins) {
                    val r = w.root ?: continue
                    val pkg = r.packageName?.toString().orEmpty()
                    // The window the last USSD screen was read from goes first — the inject then
                    // needs one tree walk instead of searching every window.
                    val sc = if (w.id == lastUssdWindowId) 1_000 else phoneWindowSortScore(pkg)
                    scored.add(sc to r)
                }
                scored.sortByDescending { it.first }
                for ((_, r) in scored) list.add(r)
            }
        }
        if (list.isEmpty()) {
            rootInActiveWindow?.let { list.add(it) }
        }
        return list
    }

    private fun captureBestScoredUssdFromWindows(wins: List<AccessibilityWindowInfo>): Pair<String, Int> {
        var best = ""
        var bestSc = -1
        for (w in wins) {
            val r = w.root ?: continue
            try {
                val pkg = r.packageName?.toString().orEmpty()
                if (!isUssdDialogPackage(pkg)) continue
                val blob = dumpNodeTexts(r).trim()
                if (blob.isEmpty()) continue
                val sc = ussdBlobPriorityScore(blob)
                if (sc <= 0) continue
                val replace = when {
                    sc > bestSc -> true
                    sc < bestSc -> false
                    best.isEmpty() -> true
                    else -> preferSameScoreUssdBlobOver(blob, best)
                }
                if (replace) {
                    bestSc = sc
                    best = blob
                }
            } finally {
                r.recycle()
            }
        }
        return best to bestSc
    }

    /**
     * Scan all windows for ZAAD service picker (ADEEGA / Itus Hadhaaga) without score thresholds.
     * Used when post-PIN capture otherwise only sees the launcher.
     */
    private fun captureZaadServiceMenuText(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return ""
        val wins = windows ?: return ""
        var best = ""
        for (w in wins) {
            val r = w.root ?: continue
            try {
                val pkg = r.packageName?.toString().orEmpty()
                if (!isUssdDialogPackage(pkg)) continue
                val blob = dumpNodeTexts(r).trim()
                if (blob.length < 20) continue
                if (looksLikeIncomingSmsHeadsUp(blob)) continue
                if (looksLikePostPinServiceMenu(blob)) {
                    if (blob.length > best.length) best = blob
                }
            } finally {
                r.recycle()
            }
        }
        return best
    }

    private fun capturePhoneOrActiveWindowText(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val wins = windows
            if (wins != null) {
                // Always prefer a clear ZAAD picker over any scored launcher/chrome dump.
                val zaadMenu = captureZaadServiceMenuText()
                if (zaadMenu.isNotBlank()) {
                    Log.d(
                        TAG,
                        "USSD AX: capture ZAAD menu len=${zaadMenu.length} preview=${zaadMenu.take(120)}"
                    )
                    return zaadMenu
                }
                val (bestAll, scAll) = captureBestScoredUssdFromWindows(wins)
                if (scAll >= 70 && bestAll.isNotEmpty()) {
                    Log.d(
                        TAG,
                        "USSD AX: capture best-window sc=$scAll len=${bestAll.length} preview=${bestAll.take(120)}"
                    )
                    return bestAll
                }
                var bestPhoneBlob = ""
                var bestPhoneScore = -1
                for (w in wins) {
                    val r = w.root ?: continue
                    try {
                        val pkg = r.packageName?.toString().orEmpty()
                        if (isUssdDialogPackage(pkg)) {
                            val blob = dumpNodeTexts(r).trim()
                            if (blob.isEmpty()) continue
                            val score = ussdBlobPriorityScore(blob)
                            if (score > bestPhoneScore || (score == bestPhoneScore && blob.length > bestPhoneBlob.length)) {
                                bestPhoneScore = score
                                bestPhoneBlob = blob
                            }
                        }
                    } finally {
                        r.recycle()
                    }
                }
                val minPhoneSc = if (UssdPinBridge.isFastTransferCapture()) 70 else 80
                if (bestPhoneBlob.isNotEmpty() && bestPhoneScore >= minPhoneSc) return bestPhoneBlob
                // Samsung / OEM: USSD can stay open while focus returns to our app — window may not
                // match [isPhoneStackPackage] but still holds the balance/menu text.
                for (w in wins) {
                    val r = w.root ?: continue
                    try {
                        val pkg = r.packageName?.toString().orEmpty()
                        if (!isUssdDialogPackage(pkg)) continue
                        val blob = dumpNodeTexts(r)
                        if (blobLooksLikeCarrierUssdSnapshot(blob)) {
                            Log.d(TAG, "USSD AX: capture from non-active window pkg=${pkg.take(48)} len=${blob.length}")
                            return blob
                        }
                    } finally {
                        r.recycle()
                    }
                }
                // Balance-only screens often lack "Dooro Adeega" / menu lines — still USSD overlay.
                var lenientBest = ""
                for (w in wins) {
                    val r = w.root ?: continue
                    try {
                        val pkg = r.packageName?.toString().orEmpty()
                        if (!isUssdDialogPackage(pkg)) continue
                        val blob = dumpNodeTexts(r).trim()
                        if (!blobLooksLikeLenientUssdOverlay(blob) || !hasCarrierUssdAnchor(blob)) continue
                        if (blob.length > lenientBest.length) lenientBest = blob
                    } finally {
                        r.recycle()
                    }
                }
                if (lenientBest.isNotEmpty()) {
                    Log.d(TAG, "USSD AX: capture lenient overlay len=${lenientBest.length} preview=${lenientBest.take(120)}")
                    return lenientBest
                }
            }
        }
        val active = rootInActiveWindow ?: return ""
        try {
            val pkg = active.packageName?.toString().orEmpty()
            if (pkg.equals(packageName, ignoreCase = true)) {
                // USSD can remain behind our UI; scan windows again for the richest carrier snapshot.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val wins = windows
                    if (wins != null) {
                        var best = ""
                        var bestSc = -1
                        for (w in wins) {
                            val r = w.root ?: continue
                            try {
                                val p = r.packageName?.toString().orEmpty()
                                if (!isUssdDialogPackage(p)) continue
                                val blob = dumpNodeTexts(r).trim()
                                if (blob.isEmpty()) continue
                                val sc = ussdBlobPriorityScore(blob)
                                if (sc > bestSc || (sc == bestSc && blob.length > best.length)) {
                                    bestSc = sc
                                    best = blob
                                }
                            } finally {
                                r.recycle()
                            }
                        }
                        val minBg = if (UssdPinBridge.isFastTransferCapture()) 70 else 80
                        if (best.isNotEmpty() && bestSc >= minBg && hasCarrierUssdAnchor(best)) {
                            Log.d(TAG, "USSD AX: capture from background while app focused len=${best.length}")
                            return best
                        }
                    }
                }
                Log.w(TAG, "USSD AX: skip capture — active window is our app (focus left USSD dialog)")
                return ""
            }
            if (!isUssdDialogPackage(pkg)) {
                // Messages, wallets, launcher…: never read another app's screen as a USSD reply.
                val wins = windows
                if (wins != null) {
                    val (b2, s2) = captureBestScoredUssdFromWindows(wins)
                    if (s2 >= 70 && b2.isNotEmpty()) return b2
                }
                return ""
            }
            val blob = dumpNodeTexts(active)
            if (blobContainsAppDisclaimerJunk(blob)) return ""
            if (looksLikeNonUssdPhoneChrome(blob) || ussdBlobPriorityScore(blob) < 70) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val wins = windows
                    if (wins != null) {
                        val (b2, s2) = captureBestScoredUssdFromWindows(wins)
                        if (s2 >= 70 && b2.isNotEmpty()) return b2
                    }
                }
                return ""
            }
            return blob
        } finally {
            active.recycle()
        }
    }

    override fun onInterrupt() {
        UssdPinBridge.abortSession()
        UssdPinBridge.abortReadUssdTextCapture()
        injecting = false
        consecutiveFillNoClick = 0
    }

    private fun fillInput(
        root: AccessibilityNodeInfo,
        input: String,
        preferPlainFieldForMenu: Boolean
    ): Boolean {
        // After PIN, focus can remain on the password box while the service menu is visible — send
        // menu digits to a visible non-password EditText first when present.
        val amountOrShortMenuPlain = preferPlainFieldForMenu && (
            (input.all { it.isDigit() } && input.length in 1..12) ||
                input.matches(Regex("""^\d+(\.\d{1,8})?$"""))
            )
        if (amountOrShortMenuPlain) {
            findPlainUssdEditText(root)?.use { target ->
                if (setText(target, input)) {
                    Log.d(TAG, "USSD AX: SET_TEXT on plain USSD EditText (menu/amount)")
                    return true
                }
            }
        }
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focus ->
            try {
                val cn = focus.className?.toString().orEmpty()
                if (focus.isEditable && (cn.contains("EditText") || focus.isPassword)) {
                    if (setText(focus, input)) {
                        Log.d(TAG, "USSD AX: SET_TEXT on focused EditText/password")
                        return true
                    }
                }
            } finally {
                focus.recycle()
            }
        }
        findPinEditText(root)?.use { target ->
            if (setText(target, input)) {
                Log.d(TAG, "USSD AX: SET_TEXT on USSD EditText (class=${target.className})")
                return true
            }
        }
        return false
    }

    /** USSD response / menu input line — not the PIN/password field. */
    private fun findPlainUssdEditText(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cn = node.className?.toString().orEmpty()
        if (node.isEditable && cn.contains("EditText", ignoreCase = true) && !node.isPassword) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                findPlainUssdEditText(c)?.let { return it }
            } finally {
                c.recycle()
            }
        }
        return null
    }

    private inline fun <T> AccessibilityNodeInfo.use(block: (AccessibilityNodeInfo) -> T): T {
        try {
            return block(this)
        } finally {
            recycle()
        }
    }

    private fun setText(node: AccessibilityNodeInfo, pin: String): Boolean {
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pin)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /**
     * Only real [EditText] or password fields — avoid Transsion TextView that reports [isEditable]
     * for floating toolbars / selection handles.
     */
    private fun findPinEditText(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cn = node.className?.toString().orEmpty()
        val isPinField = node.isEditable &&
            (cn.contains("EditText", ignoreCase = true) || node.isPassword)
        if (isPinField) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                findPinEditText(c)?.let { return it }
            } finally {
                c.recycle()
            }
        }
        return null
    }

    private fun clickConfirm(root: AccessibilityNodeInfo): Boolean {
        val labels = listOf(
            "ok", "send", "submit", "confirm", "done", "apply",
            "xaqiij", "dir", "go", "haah", "hagaag", "hagaaq", "diiwaan", "xaqiiji"
        )
        if (tryClickLabels(root, labels)) return true
        if (tryClickByViewId(root)) return true
        if (clickAnyButtonClass(root)) return true
        return false
    }

    private fun tryClickByViewId(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        if (node.isClickable && (
                id.contains("button1") || id.contains("positive") ||
                    id.contains("ok") || id.contains("confirm") || id.contains("send")
                )
        ) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Log.d(TAG, "USSD AX: clicked id=$id")
                return true
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (tryClickByViewId(c)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun clickAnyButtonClass(node: AccessibilityNodeInfo): Boolean {
        val cn = node.className?.toString().orEmpty()
        if (node.isClickable && cn.contains("Button", ignoreCase = true)) {
            val t = node.text?.toString().orEmpty()
            val tLower = t.trim().lowercase()
            val denied = DENIED_BUTTON_TEXTS.any { denied ->
                tLower == denied || (denied.length > 3 && tLower.contains(denied))
            }
            if (!denied && t.length <= 24) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.d(TAG, "USSD AX: clicked Button text=$t class=$cn")
                    return true
                }
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (clickAnyButtonClass(c)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    /**
     * Taps the configured SIM in the phone's SIM picker. Only on a screen that lists this SIM and at
     * least one other SIM of the phone — never inside a USSD dialog.
     */
    private fun tryPickArmedSim(): Boolean {
        val pick = simPick ?: return false
        if (android.os.SystemClock.elapsedRealtime() - pick.armedAtMs > SIM_PICK_WINDOW_MS) {
            simPick = null
            return false
        }
        for (root in collectCandidateRoots()) {
            try {
                val texts = dumpNodeTexts(root).lowercase()
                val targetShown = pick.target.any { texts.contains(it.lowercase()) }
                val otherShown = pick.others.any { texts.contains(it.lowercase()) }
                if (!targetShown || !otherShown) continue
                for (label in pick.target) {
                    if (clickRowWithText(root, label)) {
                        Log.i(TAG, "USSD AX: SIM picker — chose \"$label\"")
                        simPick = null
                        return true
                    }
                }
            } finally {
                root.recycle()
            }
        }
        return false
    }

    /** Clicks the nearest clickable ancestor of a node whose text equals [label] (case ignored). */
    private fun clickRowWithText(node: AccessibilityNodeInfo, label: String): Boolean {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.equals(label, ignoreCase = true)) {
            var n: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
            while (n != null) {
                if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    n.recycle()
                    return true
                }
                val p = n.parent
                n.recycle()
                n = p
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (clickRowWithText(c, label)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun tryClickLabels(node: AccessibilityNodeInfo, labels: List<String>): Boolean {
        val text = node.text?.toString()?.lowercase()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
        if (node.isClickable) {
            if (labels.any { text == it || (it.length > 2 && text.contains(it)) }) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.d(TAG, "USSD AX: clicked label text=$text")
                    return true
                }
            }
            if (labels.any { desc.contains(it) }) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.d(TAG, "USSD AX: clicked desc=$desc")
                    return true
                }
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (tryClickLabels(c, labels)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun dumpNodeTexts(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        appendTexts(node, sb, 0)
        return sb.toString()
    }

    private fun appendTexts(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 20) return
        node.text?.let { if (it.isNotEmpty()) sb.append(it).append('\n') }
        node.contentDescription?.let { if (it.isNotEmpty()) sb.append(it).append('\n') }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                appendTexts(c, sb, depth + 1)
            } finally {
                c.recycle()
            }
        }
    }

    companion object {

        private const val TAG = "SarifAuto"
        private const val EARLY_WATCH_MAX_MS = 4_000L
        private const val EARLY_MIN_GAP_MS = 50L
        private const val FINAL_RECEIPT_MAX_WAIT_MS = 8_000L
        private const val USSD_RUNNING_MAX_WAIT_MS = 12_000L
        private const val POST_SESSION_QUIET_MS = 1_500L

        /** Elapsed time Haa was sent while Telesom's final receipt is still due; 0 = none due. */
        @Volatile private var awaitingFinalReceiptSince = 0L
        /** "USSD code running…" is showing (a request is pending on the network); 0 = not. */
        @Volatile private var ussdRunningSince = 0L
        @Volatile private var ussdSessionEndedAt = 0L

        /** Text of the latest phone USSD dialog event (free to read, no window walk). */
        @Volatile private var lastDialogEventText = ""
        @Volatile private var lastDialogEventAt = 0L

        /**
         * ZAAD answers *806* with "Internal service error" when it is dialed within a few seconds of
         * the previous session's last reply (radio log: errors at 2–5s after the balance session or an
         * error reply). Wait until [minGapMs] has passed since the last phone USSD dialog event.
         */
        suspend fun awaitGapSinceLastUssdReply(minGapMs: Long) {
            val last = lastDialogEventAt
            if (last == 0L) return
            val left = last + minGapMs - SystemClock.elapsedRealtime()
            if (left > 0L) {
                Log.d(TAG, "USSD line: waiting ${left}ms after last carrier reply before transfer dial")
                delay(left)
            }
        }

        /** Latest phone dialog event text if it arrived after [sinceElapsed], else "". */
        fun dialogEventTextSince(sinceElapsed: Long): String =
            if (lastDialogEventAt > sinceElapsed) lastDialogEventText else ""

        /**
         * Send chain found the next prompt itself (post-PIN wait): type the pre-armed next input on
         * it now instead of after the coroutine round trip. Main thread only.
         */
        fun typePreArmedNextOn(screen: String) {
            if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return
            instance?.injectPreArmedNext(screen)
        }

        /**
         * Call before dialing a new USSD opener (before arming its PIN). Waits until the previous
         * carrier session has closed — dialing into a still-open one gives "Connection problem or
         * invalid MMI code" and can leave two requests stacked on the network for ~20s.
         */
        suspend fun awaitUssdLineFree() {
            val t0 = SystemClock.elapsedRealtime()
            val haaAt = awaitingFinalReceiptSince
            if (haaAt != 0L) {
                while (awaitingFinalReceiptSince != 0L &&
                    SystemClock.elapsedRealtime() - haaAt < FINAL_RECEIPT_MAX_WAIT_MS
                ) {
                    delay(100L)
                }
                if (awaitingFinalReceiptSince != 0L) {
                    Log.w(TAG, "USSD line: no final receipt ${FINAL_RECEIPT_MAX_WAIT_MS}ms after Haa — proceeding")
                    awaitingFinalReceiptSince = 0L
                    ussdSessionEndedAt = SystemClock.elapsedRealtime()
                }
            }
            val runAt = ussdRunningSince
            if (runAt != 0L && SystemClock.elapsedRealtime() - runAt < USSD_RUNNING_MAX_WAIT_MS) {
                Log.w(TAG, "USSD line: a request is still running — waiting before dialing")
                while (ussdRunningSince != 0L &&
                    SystemClock.elapsedRealtime() - runAt < USSD_RUNNING_MAX_WAIT_MS
                ) {
                    delay(100L)
                }
                ussdRunningSince = 0L
            }
            val quietLeft = ussdSessionEndedAt + POST_SESSION_QUIET_MS - SystemClock.elapsedRealtime()
            if (quietLeft > 0L) delay(quietLeft)
            val waited = SystemClock.elapsedRealtime() - t0
            if (waited >= 50L) Log.d(TAG, "USSD line: free after ${waited}ms")
        }
        private const val EARLY_MAX_GAP_MS = 200L
        @Volatile
        private var instance: UssdAccessibilityService? = null

        /** Clears inject debounce so PIN→menu transition is not delayed ~400ms+ waiting out streak. */
        fun prepareArmedInjectSession() {
            instance?.resetInjectDebouncingForNewSession()
        }

        /**
         * Immediate USSD window snapshot on the accessibility main thread.
         * Prefer ZAAD menu text when present (post-PIN poll).
         */
        /** Single-walk USSD read (main thread only; falls back to [snapshotPhoneUssdTextNow]). */
        fun quickUssdSnapshot(): String {
            val s = instance ?: return ""
            if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                return snapshotPhoneUssdTextNow(400L)
            }
            return s.captureEarlyCandidate()
        }

        fun snapshotPhoneUssdTextNow(waitMs: Long = 1_200L): String {
            val s = instance ?: return ""
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                val menu = s.captureZaadServiceMenuText()
                if (menu.isNotBlank()) return menu
                return s.capturePhoneOrActiveWindowText()
            }
            val latch = CountDownLatch(1)
            val box = arrayOfNulls<String>(1)
            s.mainHandler.post {
                try {
                    val menu = s.captureZaadServiceMenuText()
                    box[0] = if (menu.isNotBlank()) menu else s.capturePhoneOrActiveWindowText()
                } finally {
                    latch.countDown()
                }
            }
            try {
                // Main thread is often busy after moveTaskToBack — wait long enough.
                if (!latch.await(waitMs.coerceAtLeast(400L), TimeUnit.MILLISECONDS)) {
                    Log.w(TAG, "USSD AX: snapshotPhoneUssdTextNow timed out after ${waitMs}ms")
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return box[0].orEmpty()
        }

        fun forceDismissDialog() {
            val s = instance ?: return
            s.mainHandler.post {
                s.tryDismissPhoneUssdOverlay()
                if (s.isOurAppFocusedWindow()) {
                    Log.w(TAG, "forceDismiss: skip BACK — Suge is focused (would close the app)")
                    return@post
                }
                s.performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }

        /**
         * Closes a lingering USSD overlay (e.g. balance "OK") before dialing a new `*800#` transfer.
         * Skips when our activity has focus — [GLOBAL_ACTION_BACK] would finish the foreground activity.
         */
        fun dismissUssdBeforeNewSession() {
            val s = instance ?: return
            s.mainHandler.post {
                val clicked = s.tryDismissPhoneUssdOverlay()
                if (s.isOurAppFocusedWindow()) {
                    if (clicked) {
                        Log.d(TAG, "dismissUssd: tapped OK on phone USSD while app focused")
                    } else {
                        Log.w(TAG, "dismissUssd: skip BACK — Suge is focused (would close the app)")
                    }
                    return@post
                }
                s.performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }

        /**
         * True when a phone USSD / MMI dialog is still on screen (blocks the next dial).
         */
        fun hasLingeringOverlay(context: Context): Boolean {
            if (!isEnabled(context)) return false
            return instance?.hasLingeringPhoneUssdWindow() == true
        }

        /**
         * Tap OK/Cancel only — no BACK, no app yield. Use after a successful transfer so the
         * client is not bounced out of the flow by aggressive recovery.
         */
        /** Configured SIM to tap if the phone shows its SIM picker right after our dial. */
        class SimPick(val target: List<String>, val others: List<String>, val armedAtMs: Long)

        @Volatile var simPick: SimPick? = null
        private const val SIM_PICK_WINDOW_MS = 8_000L

        fun armSimPick(target: List<String>, others: List<String>) {
            // Single-SIM phone: no picker can appear.
            simPick = if (others.isEmpty()) null
            else SimPick(target, others, android.os.SystemClock.elapsedRealtime())
        }

        /** Set while a portal flow with its own balance check runs: its last screen closes with Cancel. */
        @Volatile var preferCancelOnReceipt: Boolean = false

        /** Last time the carrier was busy (546) or very slow — the next transfer dial pauses briefly. */
        @Volatile var lastCarrierTroubleAt: Long = 0L

        suspend fun dismissReceiptGently(context: Context, gapMs: Long = 180L) {
            if (!isEnabled(context)) return
            withContext(Dispatchers.Main.immediate) {
                val s = instance ?: return@withContext
                if (!s.hasLingeringPhoneUssdWindow()) return@withContext
                if (preferCancelOnReceipt && s.tryCancelPhoneUssdOverlay()) {
                    delay(gapMs)
                    return@withContext
                }
                if (s.tryDismissPhoneUssdOverlay()) delay(gapMs)
            }
        }

        /**
         * Blocks until the phone USSD/MMI overlay is gone (or [timeoutMs] elapses).
         * Prefer this over fire-and-forget [dismissUssdBeforeNewSession] before every new dial.
         */
        suspend fun dismissUntilClear(
            context: Context,
            timeoutMs: Long = 2_800L,
            gapMs: Long = 220L,
        ): Boolean {
            if (!isEnabled(context)) return true
            val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(400L)
            return withContext(Dispatchers.Main.immediate) {
                val s = instance ?: return@withContext true
                var round = 0
                while (SystemClock.elapsedRealtime() < deadline) {
                    if (!s.hasLingeringPhoneUssdWindow()) {
                        if (round > 0) Log.d(TAG, "dismissUntilClear: clear after $round pass(es)")
                        return@withContext true
                    }
                    round++
                    s.tryDismissPhoneUssdOverlay()
                    delay(gapMs)
                    if (!s.hasLingeringPhoneUssdWindow()) return@withContext true
                    if (s.isOurAppFocusedWindow()) {
                        // Yield so phone dialog can take focus; BACK while focused would close Suge.
                        YieldFocusForUssd.yield()
                        delay(gapMs)
                        s.tryDismissPhoneUssdOverlay()
                        delay(gapMs)
                    } else {
                        s.performGlobalAction(GLOBAL_ACTION_BACK)
                        delay(gapMs)
                    }
                }
                val lingering = s.hasLingeringPhoneUssdWindow()
                if (lingering) {
                    Log.w(TAG, "dismissUntilClear: still lingering after ${timeoutMs}ms")
                }
                !lingering
            }
        }

        /**
         * After a failed or missed balance USSD, clear stale dialogs so the next cycle can dial again.
         * Tries OK/Cancel on the phone layer first; uses BACK only when our app is not in the foreground.
         */
        suspend fun recoverStaleUssdSession(
            context: Context,
            backPresses: Int = 2,
            gapMs: Long = 220L,
        ) {
            if (!isEnabled(context)) return
            withContext(Dispatchers.Main.immediate) {
                val s = instance ?: return@withContext
                // Prefer wait-until-clear for stubborn MMI / receipt dialogs.
                dismissUntilClear(context, timeoutMs = maxOf(1_800L, gapMs * 8), gapMs = gapMs)
                if (!s.hasLingeringPhoneUssdWindow()) return@withContext
                val clicked = s.tryDismissPhoneUssdOverlay()
                if (clicked) delay(gapMs)
                repeat(backPresses.coerceIn(1, 3)) { i ->
                    if (s.isOurAppFocusedWindow()) {
                        YieldFocusForUssd.yield()
                        delay(gapMs)
                        s.tryDismissPhoneUssdOverlay()
                        delay(gapMs)
                        if (s.isOurAppFocusedWindow()) {
                            Log.d(TAG, "recoverStaleUssd: stop BACK — Suge focused (press ${i + 1}/$backPresses)")
                            return@repeat
                        }
                    }
                    s.performGlobalAction(GLOBAL_ACTION_BACK)
                    if (i < backPresses - 1) delay(gapMs)
                }
                if (s.hasLingeringPhoneUssdWindow()) {
                    Log.w(TAG, "recoverStaleUssd: USSD still visible — final OK/Cancel pass")
                    if (s.tryDismissPhoneUssdOverlay()) delay(gapMs)
                }
            }
        }

        /**
         * Proactive inject passes — Transsion/OEMs often deliver sparse events; kicks avoid 5–10s waits
         * before typing menu “1”.
         */
        private val armedPollGen = AtomicInteger(0)
        private const val ARMED_POLL_MS = 50L
        private const val ARMED_POLL_MAX_MS = 15_000L

        fun scheduleArmedInjectKicks() {
            val s = instance ?: return
            val ut = UssdPinBridge.ussdTimings
            val runTry: () -> Unit = {
                val pin = UssdPinBridge.armedPin
                val menuKey = UssdPinBridge.armedMenuKey
                val input = pin ?: menuKey
                if (input != null) {
                    s.tryInjectArmedInput(pin, menuKey, input)
                }
            }
            s.mainHandler.post { runTry() }
            for (d in ut.axInjectKickDelaysMs) {
                s.mainHandler.postDelayed({ runTry() }, d)
            }
            // OEMs (Samsung) often send no event when the USSD field appears — check every 50 ms
            // while a step is armed so it is typed the moment its screen is up.
            val gen = armedPollGen.incrementAndGet()
            val started = SystemClock.elapsedRealtime()
            lateinit var poll: Runnable
            poll = Runnable {
                if (gen != armedPollGen.get()) return@Runnable
                if (UssdPinBridge.armedPin == null && UssdPinBridge.armedMenuKey == null) return@Runnable
                if (SystemClock.elapsedRealtime() - started > ARMED_POLL_MAX_MS) return@Runnable
                runTry()
                s.mainHandler.postDelayed(poll, ARMED_POLL_MS)
            }
            s.mainHandler.postDelayed(poll, ARMED_POLL_MS)
        }

        /**
         * Snapshot the phone USSD window a few times then finalize [UssdPinBridge.beginReadUssdTextCapture].
         * No-op if this service is not connected.
         */
        private val readCaptureScheduleGen = AtomicInteger(0)

        fun cancelReadCaptureSchedules() {
            readCaptureScheduleGen.incrementAndGet()
        }

        fun scheduleReadCaptureAssisted() {
            val s = instance ?: return
            val ut = UssdPinBridge.ussdTimings
            val gen = readCaptureScheduleGen.incrementAndGet()
            for (d in ut.axReadCaptureTickMs) {
                s.mainHandler.postDelayed({
                    if (gen != readCaptureScheduleGen.get()) return@postDelayed
                    s.tickReadCaptureSnapshot()
                }, d)
            }
            for (d in ut.axReadCaptureFinalizeMs) {
                s.mainHandler.postDelayed({
                    if (gen != readCaptureScheduleGen.get()) return@postDelayed
                    s.finalizeReadCaptureSnapshot()
                }, d)
            }
        }

        /** Labels on Suge main screen — never auto-click via accessibility. */
        private val DENIED_BUTTON_TEXTS = setOf(
            "start monitor",
            "stop",
            "open accessibility settings"
        )

        fun isEnabled(context: android.content.Context): Boolean {
            val cn = android.content.ComponentName(context, UssdAccessibilityService::class.java)
            val flat = cn.flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            for (part in splitter) {
                if (part.equals(flat, ignoreCase = true)) return true
            }
            return false
        }
    }
}
