package com.sarif.auto

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext
import java.math.BigDecimal
import java.util.ArrayDeque

class BalanceMonitorService : Service() {

    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + serviceJob)
    private var loopJob: Job? = null
    private var smsTransferJob: Job? = null
    private var smsStartupJob: Job? = null
    private var smsListenRetryJob: Job? = null
    private var smsListeningReady = false
    private var deferredPendingSmsBody: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var smsDynamicReceiver: SmsListenHelper.DynamicReceiver? = null
    private var smsInboxWatcher: SmsListenHelper.InboxWatcher? = null
    private val smsPendingLock = Any()
    private val smsPendingQueue = ArrayDeque<SmsPendingTransferStore.Item>()
    /** Recently seen `Tixraac` ids so broadcast + inbox do not double-enqueue. */
    private val smsSeenTixraac = LinkedHashMap<String, Long>()
    private val seenTixPrefs by lazy { applicationContext.getSharedPreferences("sarif_seen_tix", MODE_PRIVATE) }

    /** Restore deposits already handled (24 h) — a restart must never re-send a late duplicate SMS. */
    @Volatile private var seenTixLoaded = false

    private fun loadSeenTixraacLocked() {
        seenTixLoaded = true
        val raw = seenTixPrefs.getString("map", null) ?: return
        runCatching {
            val o = org.json.JSONObject(raw)
            for (k in o.keys()) smsSeenTixraac.putIfAbsent(k, o.getLong(k))
        }
    }

    private fun saveSeenTixraacLocked() {
        val o = org.json.JSONObject()
        smsSeenTixraac.entries.toList().takeLast(500).forEach { o.put(it.key, it.value) }
        seenTixPrefs.edit().putString("map", o.toString()).apply()
    }
    private lateinit var smsPendingStore: SmsPendingTransferStore
    /** Exclusive USSD dial/capture — SMS must wait, never abort an in-flight balance/transfer. */
    private val ussdSessionMutex = Mutex()
    @Volatile
    private var ussdSessionBusy = false
    private var lastActivityErrorFingerprint = ""
    private var lastActivityErrorAtMs = 0L
    /** Set when a transfer succeeds; cleared when carrier receipt SMS is seen within the window. */
    /** Consecutive balance checks the carrier rejected (MMI / invalid menu / network error). */
    private var balanceCarrierFailStreak = 0
    @Volatile private var transferSmsConfirmDeadlineMs = 0L
    @Volatile private var transferSmsConfirmAmount: java.math.BigDecimal? = null
    /** The armed transfer ended without Telesom's receipt; the SMS is what records it as sent. */
    @Volatile private var transferSmsConfirmPending = false

    /**
     * SMS mode: an unconfirmed transfer is waiting for its own 898 receipt. Unlike
     * [transferSmsConfirmPending], a newer transfer's success does not clear it — only that
     * receipt does. If it never comes, [unconfirmedBalanceCheckJob] re-reads the real wallet.
     */
    @Volatile private var unconfirmedReceiptOutstanding = false
    private var unconfirmedBalanceCheckJob: Job? = null

    /**
     * Transfers still waiting for their 898 receipt SMS, oldest first. Each outbound receipt is
     * matched to exactly one item, so a receipt that belongs to an on-screen-confirmed transfer
     * can never flip a different "not confirmed" entry to success.
     */
    private data class AwaitingReceipt(
        val amount: BigDecimal,
        val atMs: Long,
        /** Activity entry to rewrite when confirmed; null when it was already logged as success. */
        val pendingEntryId: Long?,
        /** Sent to a phone number (vs. bank) — decides the confirmed wording. */
        val toPhone: Boolean,
        /** Portal flow name ("Merchant payment") — wording for flow transfers; null for bank / phone. */
        val flowName: String? = null,
    )
    private val awaitingReceipts = ArrayDeque<AwaitingReceipt>()

    /**
     * Outbound receipts that arrived while nothing was awaiting them — 898 can beat the end of the
     * USSD flow (seen: receipt 3s before the transfer was marked unconfirmed).
     */
    private data class EarlyReceipt(val amount: BigDecimal?, val atMs: Long)
    private val earlyReceipts = ArrayDeque<EarlyReceipt>()
    private val awaitingReceiptsLock = Any()
    /** Timestamp of last auto-mode transfer failure — drives quick retry in startLoop(). */
    @Volatile private var lastAutoTransferFailedAtMs = 0L
    /** Set after a flow transfer whose last screen still shows ≥ its minimum: next cycle starts soon. */
    @Volatile private var resendSoonRequested = false
    /**
     * Auto USSD: wallet read from the last success receipt (still ≥ the minimum). The next cycle sends
     * it straight away — no balance check, no loop wait.
     */
    @Volatile private var directTransferBalance: BigDecimal? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = SecurePrefs(this)
        prefs.ensureBuiltInUssdTimingsOnly()
        prefs.ensureStableUssdTimingsV3()
        prefs.ensureBuiltinUssdScripts()
        prefs.ensureCleanSendScriptV3()
        if (!prefs.mayRunAutomation) {
            Log.w(TAG, "onStartCommand: session/license invalid, not starting")
            stopAutomation(this)
            return START_NOT_STICKY
        }
        if (prefs.pin.isBlank()) {
            Log.w(TAG, "onStartCommand: no PIN, stopping")
            stopSelf()
            return START_NOT_STICKY
        }

        // Auto-detect ZAAD SIM from inbox if user has not configured one.
        if (prefs.subscriptionId < 0) {
            SmsListenHelper.detectSimFromInboxIfNeeded(this)
        }
        val turningOn = !isServiceRunning
        isServiceRunning = true
        if (turningOn) MonitorAlerts.on(this)
        // Active days = days the monitor was on (not license/dashboard opens).
        UsageStatsStore(applicationContext).recordDayActive()
        DeviceHeartbeat.startLoop(applicationContext)
        val simLine = simSummaryForLog(prefs.subscriptionId)
        val modeLabel = if (prefs.smsTriggerEnabled) "sms-trigger" else "balance-loop"
        Log.i(
            TAG,
            "onStartCommand: foreground + $modeLabel ($simLine, interval=${prefs.loopIntervalSeconds}s, " +
                "axMinGapMs=${prefs.axUssdMinCycleGapMs}, axPinPref=${prefs.useAccessibilityUssdPin})"
        )
        if (prefs.smsTriggerEnabled) {
            if (!SmsListenHelper.hasSmsPermissions(this)) {
                Log.e(TAG, "onStartCommand: SMS permissions missing — cannot listen")
                startAsForeground(getString(R.string.notify_text_sms_no_permission))
                stopSelf()
                return START_NOT_STICKY
            }
            stopLoop()
            val pendingSms = intent?.getStringExtra(EXTRA_PENDING_SMS_BODY)?.trim().orEmpty()
            if (smsListeningReady) {
                startAsForeground(getString(R.string.notify_text_sms_listener))
                if (pendingSms.isNotEmpty()) {
                    Log.i(TAG, "onStartCommand: SMS already listening — queue deposit len=${pendingSms.length}")
                    mainHandler.post { handleSmsDepositBody(pendingSms) }
                }
                return START_STICKY
            }
            if (pendingSms.isNotEmpty()) {
                deferredPendingSmsBody = pendingSms
                Log.i(TAG, "onStartCommand: defer deposit SMS until after initial balance len=${pendingSms.length}")
            }
            startAsForeground(getString(R.string.notify_text_sms_startup_balance))
            lastAppliedMonitorConfigKey = "${prefs.smsTriggerEnabled}|${prefs.subscriptionId}"
            beginSmsModeStartup()
            return START_STICKY
        }
        smsStartupJob?.cancel()
        smsStartupJob = null
        smsListeningReady = false
        deferredPendingSmsBody = null
        stopSmsListening()
        clearPendingSmsTransfers()
        smsTransferJob?.cancel()
        smsTransferJob = null
        mainHandler.removeCallbacks(smsKickRunnable)
        startAsForeground(getString(R.string.notify_text))
        lastAppliedMonitorConfigKey = "${prefs.smsTriggerEnabled}|${prefs.subscriptionId}"
        startLoop(prefs)
        return START_STICKY
    }

    /**
     * SMS mode: check balance until a usable amount is parsed (retry only on USSD/parse failure).
     * If funds are enough (≥ $0.50), transfer once; if not, still save Last balance and stop
     * balance checks — then listen for 898 SMS only (no further USSD balance loops).
     */
    private fun beginSmsModeStartup() {
        if (smsStartupJob?.isActive == true) {
            Log.d(TAG, "beginSmsModeStartup: already running")
            return
        }
        smsStartupJob = scope.launch(Dispatchers.Default) {
            var attempt = 0
            var balanceKnown = false
            while (isActive) {
                val live = SecurePrefs(applicationContext)
                if (!live.smsTriggerEnabled || !live.mayRunAutomation) {
                    Log.w(TAG, "SMS startup: stopped (SMS off or license invalid)")
                    break
                }
                attempt++
                Log.i(TAG, "SMS startup: balance attempt=$attempt")
                postNotificationUpdate(
                    getString(R.string.notify_status_sms_startup_attempt, attempt.toString())
                )
                val outcome = try {
                    runSmsStartupBalance(live, live.subscriptionId)
                } catch (t: Throwable) {
                    Log.e(TAG, "SMS startup: cycle error on attempt=$attempt", t)
                    logActivityError(
                        stage = ActivityLogFormatter.Stage.SMS_STARTUP,
                        rawDetail = t.message?.trim().orEmpty().ifBlank { t.javaClass.simpleName },
                        subId = live.subscriptionId,
                    )
                    recoverStaleUssdAfterMissedBalance(live, "sms-startup cycle error")
                    SmsStartupOutcome.ParseFailed
                }
                when (outcome) {
                    SmsStartupOutcome.ParseFailed -> {
                        if (!isActive) break
                        SmsListenHelper.scanRecentInboxBalanceHintsNow(applicationContext)
                        // A deposit SMS is already waiting: its amount is all the transfer needs.
                        // Stop the start-up balance retries and send it now.
                        val depositWaiting = synchronized(smsPendingLock) { smsPendingQueue.isNotEmpty() } ||
                            !deferredPendingSmsBody.isNullOrBlank()
                        if (depositWaiting) {
                            Log.w(TAG, "SMS startup: deposit SMS waiting — stop balance retries (attempt=$attempt), transfer now")
                            balanceKnown = true
                            break
                        }
                        if (attempt >= MAX_SMS_STARTUP_BALANCE_ATTEMPTS) {
                            val lastBal = SecurePrefs(applicationContext).lastParsedBalancePlain
                            Log.w(
                                TAG,
                                "SMS startup: balance USSD failed after $attempt tries — " +
                                    "enabling SMS listen (lastBalance=${lastBal.ifBlank { "unknown" }})"
                            )
                            if (lastBal.isBlank()) {
                                logActivityError(
                                    stage = ActivityLogFormatter.Stage.SMS_STARTUP,
                                    rawDetail = "Balance USSD failed after $attempt attempts — listening for deposit SMS",
                                    subId = live.subscriptionId,
                                )
                            }
                            balanceKnown = true
                            break
                        }
                        val waitMs = smsStartupRetryWaitMs(live)
                        Log.w(TAG, "SMS startup: balance failed attempt=$attempt — retry in ${waitMs}ms")
                        postNotificationUpdate(
                            getString(R.string.notify_status_sms_startup_retry, attempt.toString())
                        )
                        delay(waitMs)
                    }
                    SmsStartupOutcome.InsufficientFunds,
                    SmsStartupOutcome.Transferred -> {
                        balanceKnown = true
                        Log.i(
                            TAG,
                            "SMS startup: balance known outcome=$outcome attempt=$attempt — " +
                                "enabling SMS listen (no more balance checks)"
                        )
                        break
                    }
                }
            }
            if (!isActive || !balanceKnown) {
                Log.w(TAG, "SMS startup: not listening (active=$isActive balanceKnown=$balanceKnown)")
                return@launch
            }
            if (!SecurePrefs(applicationContext).smsTriggerEnabled) {
                Log.w(TAG, "SMS startup: SMS trigger turned off after success — abort listen")
                return@launch
            }
            mainHandler.post {
                if (serviceJob.isCancelled) return@post
                // Mark ready before attach so SMS arriving during register is accepted.
                smsListeningReady = true
                startSmsListening()
                postNotificationUpdate(getString(R.string.notify_text_sms_listener))
                val deferred = deferredPendingSmsBody
                deferredPendingSmsBody = null
                if (!deferred.isNullOrBlank()) {
                    Log.i(TAG, "SMS startup: processing deferred deposit SMS")
                    handleSmsDepositBody(deferred)
                }
            }
        }
    }

    private enum class SmsStartupOutcome {
        /** Could not read a positive balance — retry USSD. */
        ParseFailed,
        /** Balance saved; below transfer minimum — wait for SMS only. */
        InsufficientFunds,
        /** Balance saved and one transfer completed (or attempted path finished). */
        Transferred,
    }

    /**
     * One SMS-startup balance USSD: always updates Last balance when parsed.
     * Transfers only when amount ≥ $0.50; otherwise returns [SmsStartupOutcome.InsufficientFunds]
     * so the service goes straight to SMS listening (no further balance checks).
     */
    private suspend fun runSmsStartupBalance(prefs: SecurePrefs, subId: Int): SmsStartupOutcome {
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
        val ut = UssdPinBridge.ussdTimings
        if (prefs.mayRunAutomation) {
            UsageStatsStore(applicationContext).recordDayActive()
        }
        val pin = prefs.pin
        val recipient = prefs.recipientMsisdn
        val opener = openerLine(prefs)
        val openerSteps = PlaceholderUssd.expandBalanceSteps(
            prefs.activeBalanceSteps,
            pin,
            recipient
        )
        Log.i(TAG, "runSmsStartupBalance: balance via ${balanceSourceForLog(prefs)}")
        if (openerSteps.isEmpty()) {
            Log.w(TAG, "runSmsStartupBalance: no balance steps")
            return SmsStartupOutcome.ParseFailed
        }

        return ussdSessionMutex.withLock {
            broadcastUssdBusy(true)
            try {
                val axBalance = prefs.useAccessibilityUssdPin &&
                    UssdAccessibilityService.isEnabled(applicationContext)
                if (axBalance) {
                    UssdAccessibilityService.recoverStaleUssdSession(applicationContext)
                    delay(ut.dismissBeforeAxBalanceMs)
                }
                postNotificationUpdate(getString(R.string.notify_status_balance))
                val executor = UssdExecutor(this, subId)
                val balanceResults = try {
                    BalanceUssdInteractive.runUntilBalanceParsed(
                        this@BalanceMonitorService,
                        executor,
                        prefs.activeBalanceSteps,
                        pin,
                        recipient,
                        prefs.stepDelayMs,
                        onEachStep = null
                    )
                } catch (e: SecurityException) {
                    Log.e(TAG, "runSmsStartupBalance: SecurityException", e)
                    postNotificationUpdate(getString(R.string.notify_status_denied))
                    logActivityError(
                        stage = ActivityLogFormatter.Stage.BALANCE,
                        rawDetail = e.message?.trim().orEmpty().ifBlank { "SecurityException" },
                        subId = subId,
                    )
                    recoverStaleUssdAfterMissedBalance(prefs, "sms-startup SecurityException")
                    return@withLock SmsStartupOutcome.ParseFailed
                }

                val combined = balanceResults.joinToString("\n") { r ->
                    when (r) {
                        is UssdResult.Message -> r.text
                        is UssdResult.Failure -> "FAIL:${r.code}:${r.message}"
                    }
                }
                val snippet = combined.replace("\n", " ").trim().take(NOTIFY_SNIPPET_MAX)
                postNotificationReplyDuringUssd(snippet)

                val parsedBalance = parseBalanceFromUssdResults(balanceResults, combined)
                if (parsedBalance == null) {
                    val parseReason = if (combined.isBlank()) "empty USSD reply" else "balance not parsed"
                    recoverStaleUssdAfterMissedBalance(prefs, parseReason)
                    val failureDetail = BalanceParser.pickBalanceFailureDetail(
                        balanceResults,
                        combined.replace('\n', ' ').trim().ifBlank { parseReason },
                    )
                    if (!BalanceParser.shouldSkipBalanceActivityLog(failureDetail)) {
                        logActivityError(
                            stage = ActivityLogFormatter.Stage.BALANCE,
                            rawDetail = failureDetail,
                            subId = subId,
                        )
                    }
                    if (BalanceParser.looksLikeUssdFailureWithoutBalanceLine(combined)) {
                        scope.launch { com.sarif.auto.domain.UssdStateObserver.emitBackoff(true) }
                        delay(ut.carrierFailureBackoffMs)
                        scope.launch { com.sarif.auto.domain.UssdStateObserver.emitBackoff(false) }
                    }
                    Log.d(TAG, "runSmsStartupBalance: balance not parsed — will retry")
                    postNotificationUpdate(getString(R.string.notify_status_retry_balance))
                    delay(prefs.stepDelayMs)
                    return@withLock SmsStartupOutcome.ParseFailed
                }

                // Always refresh Last balance on a successful parse.
                prefs.lastParsedBalancePlain = parsedBalance.stripTrailingZeros().toPlainString()
                broadcastParsedBalance(parsedBalance)
                postNotificationUpdate(
                    getString(R.string.notify_status_parsed, parsedBalance.toPlainString())
                )

                val firstBalanceLine = openerSteps.firstOrNull().orEmpty()
                val ownBalanceFlow = prefs.activeFlow?.takeIf { it.hasOwnBalanceCheck }
                closeFlowBalanceScreen(prefs, ownBalanceFlow)
                val skipTelesomSlshMinimum = firstBalanceLine.contains("*800") ||
                    firstBalanceLine.contains("*888") || ownBalanceFlow != null
                val pendingTransferAmount = if (ownBalanceFlow != null) {
                    // Flow's own rule: whole dollar balance (or the configured amount) while ≥ its minimum.
                    ownBalanceFlow.transferAmount(parsedBalance, prefs.sendTransferAmountPlain)
                } else
                    com.sarif.auto.domain.TransferCalculatorUseCase.resolveTransferAmountForSend(
                        configuredSendAmount = prefs.sendTransferAmountPlain,
                        balanceJustParsed = parsedBalance,
                        lastParsedBalance = prefs.lastParsedBalancePlain,
                        transferReserve = prefs.transferReservePlain,
                        ussdContext = combined,
                        skipTelesomSlshMinimum = skipTelesomSlshMinimum
                    )

                if (pendingTransferAmount <= BigDecimal.ZERO) {
                    Log.i(
                        TAG,
                        "runSmsStartupBalance: balance=$parsedBalance below transfer min — " +
                            "Last balance updated; skipping transfer; waiting for SMS only"
                    )
                    if (skipTelesomSlshMinimum &&
                        prefs.useAccessibilityUssdPin &&
                        UssdAccessibilityService.isEnabled(this)
                    ) {
                        UssdAccessibilityService.recoverStaleUssdSession(applicationContext)
                        delay(ut.dismissAfterSkipTransferMs)
                    }
                    postNotificationUpdate(
                        getString(
                            R.string.notify_status_sms_startup_wait_sms,
                            parsedBalance.toPlainString(),
                        )
                    )
                    delay(prefs.stepDelayMs)
                    return@withLock SmsStartupOutcome.InsufficientFunds
                }

                Log.i(
                    TAG,
                    "runSmsStartupBalance: balance=$parsedBalance enough → transfer $pendingTransferAmount"
                )
                UssdPinBridge.abortSession()
                UssdPinBridge.abortReadUssdTextCapture()
                // *800# with Accessibility: executeTransfer closes the balance dialog and waits only
                // as long as that takes — no fixed pause on top (it made the transfer start late).
                val fastHandoff = skipTelesomSlshMinimum &&
                    prefs.useAccessibilityUssdPin &&
                    UssdAccessibilityService.isEnabled(this@BalanceMonitorService)
                val preTransferDelay = if (fastHandoff) {
                    0L
                } else if (skipTelesomSlshMinimum) {
                    kotlin.math.max(
                        ut.transferPreDelayMinMs,
                        kotlin.math.min(prefs.stepDelayMs, ut.transferPreDelayCapMs)
                    )
                } else {
                    prefs.stepDelayMs
                }
                delay(preTransferDelay)
                val transferOutcome = executeTransfer(
                    prefs = prefs,
                    subId = subId,
                    pendingTransferAmount = pendingTransferAmount,
                    skipTelesomSlshMinimum = skipTelesomSlshMinimum,
                    opener = opener,
                    balanceResultsSize = balanceResults.size,
                    ut = ut,
                )
                delay(prefs.stepDelayMs)
                return@withLock when (transferOutcome) {
                    TransferOutcome.Success -> {
                        postNotificationUpdate(getString(R.string.notify_status_cycle_done))
                        SmsStartupOutcome.Transferred
                    }
                    TransferOutcome.InsufficientFunds -> SmsStartupOutcome.InsufficientFunds
                    TransferOutcome.TransientFailure -> SmsStartupOutcome.ParseFailed
                    // Treated as done so startup does not retry it (a retry could send twice).
                    TransferOutcome.Unconfirmed -> SmsStartupOutcome.Transferred
                }
            } finally {
                UssdPinBridge.abortSession()
                UssdPinBridge.clearSendMoneySessionHints()
                UssdPinBridge.abortReadUssdTextCapture()
                broadcastUssdBusy(false)
            }
        }.also { outcome ->
            if (outcome != SmsStartupOutcome.ParseFailed) {
                val hasQueued = synchronized(smsPendingLock) { smsPendingQueue.isNotEmpty() }
                if (smsListeningReady || hasQueued) {
                    kickSmsTransferWorker()
                }
            }
        }
    }

    private fun smsStartupRetryWaitMs(prefs: SecurePrefs): Long {
        val intervalMs = prefs.loopIntervalSeconds * 1000L
        return if (prefs.useAccessibilityUssdPin &&
            UssdAccessibilityService.isEnabled(applicationContext)
        ) {
            maxOf(intervalMs, prefs.axUssdMinCycleGapMs)
        } else {
            intervalMs.coerceAtLeast(2_000L)
        }
    }

    private fun startSmsListening() {
        stopSmsListening()
        if (!::smsPendingStore.isInitialized) {
            smsPendingStore = SmsPendingTransferStore(applicationContext)
        }
        synchronized(smsPendingLock) {
            smsPendingQueue.clear()
            smsPendingQueue.addAll(smsPendingStore.load())
            val now = System.currentTimeMillis()
            loadSeenTixraacLocked()
            for (item in smsPendingQueue) {
                val tix = item.tixraacId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                smsSeenTixraac.putIfAbsent(tix, item.enqueuedAtMs)
            }
            pruneSeenTixraacLocked(now)
        }
        pruneSmsQueueAgainstKnownBalance()
        attachSmsListeners(attempt = 1)
        kickSmsTransferWorker()
    }

    /**
     * Registers broadcast + inbox watchers. Retries if either path fails to attach
     * (OEM race / provider not ready) so SMS mode keeps listening after the first balance.
     */
    private fun attachSmsListeners(attempt: Int) {
        if (!SecurePrefs(applicationContext).smsTriggerEnabled) return

        if (smsDynamicReceiver == null) {
            val dyn = SmsListenHelper.DynamicReceiver()
            if (SmsListenHelper.registerDynamicReceiver(this, dyn)) {
                smsDynamicReceiver = dyn
            }
        }
        if (smsInboxWatcher == null) {
            val inbox = SmsListenHelper.InboxWatcher(applicationContext)
            if (inbox.start()) {
                smsInboxWatcher = inbox
            }
        }

        val dynOk = smsDynamicReceiver != null
        val inboxOk = smsInboxWatcher != null
        Log.i(
            TAG,
            "SMS listening attach attempt=$attempt dynamic=$dynOk inbox=$inboxOk " +
                "pending=${smsPendingQueue.size}"
        )

        if (dynOk && inboxOk) {
            smsListenRetryJob?.cancel()
            smsListenRetryJob = null
            // Catch any deposit that landed while startup balance was running.
            SmsListenHelper.scheduleInboxReread(applicationContext, reason = "listen ready")
            return
        }

        if (attempt >= SMS_LISTEN_ATTACH_MAX_ATTEMPTS) {
            Log.e(
                TAG,
                "SMS listening: attach incomplete after $attempt tries " +
                    "(dynamic=$dynOk inbox=$inboxOk) — keep what we have"
            )
            if (dynOk || inboxOk) {
                SmsListenHelper.scheduleInboxReread(applicationContext, reason = "partial listen")
            }
            return
        }

        val waitMs = 1_500L * attempt
        Log.w(TAG, "SMS listening: re-call attach in ${waitMs}ms (missing path)")
        smsListenRetryJob?.cancel()
        smsListenRetryJob = scope.launch {
            delay(waitMs)
            if (serviceJob.isCancelled) return@launch
            if (!SecurePrefs(applicationContext).smsTriggerEnabled) return@launch
            mainHandler.post {
                if (serviceJob.isCancelled) return@post
                if (!SecurePrefs(applicationContext).smsTriggerEnabled) return@post
                attachSmsListeners(attempt + 1)
            }
        }
    }

    /**
     * Removes queued SMS transfers the wallet cannot pay right now.
     * Uses [SecurePrefs.lastParsedBalancePlain] from the latest balance check / SMS hint.
     */
    private fun pruneSmsQueueAgainstKnownBalance() {
        if (!::smsPendingStore.isInitialized) {
            smsPendingStore = SmsPendingTransferStore(applicationContext)
        }
        val bal = SecurePrefs(this).lastParsedBalancePlain.toBigDecimalOrNull() ?: return
        val minTransfer = smsMinTransfer()
        synchronized(smsPendingLock) {
            if (smsPendingQueue.isEmpty()) return
            val before = smsPendingQueue.size
            if (bal < minTransfer) {
                Log.w(
                    TAG,
                    "pruneSmsQueue: balance=$bal < $minTransfer — clearing $before queued SMS transfer(s)"
                )
                smsPendingQueue.clear()
                persistSmsPendingLocked()
                return
            }
            val iter = smsPendingQueue.iterator()
            var removed = 0
            while (iter.hasNext()) {
                val item = iter.next()
                if (item.amount > bal) {
                    Log.w(
                        TAG,
                        "pruneSmsQueue: drop amount=${item.amount} (balance=$bal too low)"
                    )
                    iter.remove()
                    removed++
                }
            }
            if (removed > 0 || before != smsPendingQueue.size) {
                persistSmsPendingLocked()
                Log.i(TAG, "pruneSmsQueue: removed=$removed remaining=${smsPendingQueue.size}")
            }
        }
    }

    private fun stopSmsListening() {
        smsListenRetryJob?.cancel()
        smsListenRetryJob = null
        SmsListenHelper.cancelScheduledInboxRereads()
        SmsListenHelper.unregisterDynamicReceiver(this, smsDynamicReceiver)
        smsDynamicReceiver = null
        smsInboxWatcher?.stop()
        smsInboxWatcher = null
    }

    private fun clearPendingSmsTransfers() {
        synchronized(smsPendingLock) {
            smsPendingQueue.clear()
        }
        if (::smsPendingStore.isInitialized) {
            smsPendingStore.clear()
        }
    }

    private fun startAsForeground(contentText: String) {
        createChannel()
        val notification = buildMonitorNotification(contentText)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildMonitorNotification(contentText: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, DashboardActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notify_title))
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    private fun broadcastParsedBalance(amount: BigDecimal) {
        val plain = amount.stripTrailingZeros().toPlainString()
        // Persist first so Home can refresh from prefs even if the UI collector is paused.
        SecurePrefs(this).lastParsedBalancePlain = plain
        scope.launch {
            com.sarif.auto.domain.UssdStateObserver.emitBalance(plain)
        }
    }

    /**
     * Last balance from a deposit SMS:
     * - `Hadhaagaagu` / `Haraagaagu` is the real remaining wallet — replace.
     * - Otherwise add this SMS amount (a single deposit, or two arriving together).
     *   Adding avoids the second SMS overwriting the first and pruning the queue.
     */
    private fun applySmsDepositLastBalance(received: BigDecimal, balanceAfter: BigDecimal?) {
        if (balanceAfter != null && balanceAfter > BigDecimal.ZERO) {
            broadcastParsedBalance(balanceAfter)
            Log.i(TAG, "Last balance=$balanceAfter from Hadhaaga/Haraaga line")
            return
        }
        if (received <= BigDecimal.ZERO) return
        val current = SecurePrefs(this).lastParsedBalancePlain.toBigDecimalOrNull()
            ?.takeIf { it > BigDecimal.ZERO }
            ?: BigDecimal.ZERO
        val summed = current.add(received)
        // Floor to cents when recording (never round up, e.g. dust 0.0007 + 7.82 → record 7.82,
        // not 7.83). Keep sub-cent precision only if the floored total is $0.00 so a dust-only
        // wallet isn't mistaken for empty.
        val floored = com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(summed)
        val updated = if (floored > BigDecimal.ZERO) floored else summed
        broadcastParsedBalance(updated)
        Log.i(TAG, "Last balance += $received → $updated (deposit SMS)")
    }

    private fun broadcastUssdBusy(busy: Boolean) {
        ussdSessionBusy = busy
        scope.launch {
            com.sarif.auto.domain.UssdStateObserver.emitBusy(busy)
        }
    }

    /** "SIM <physical slot>" — a subscription id (e.g. 3) is not the slot the user sees. */
    private fun activitySimLabel(subId: Int): String {
        if (subId < 0) return getString(R.string.activity_sim_default)
        val slot = activeSubscriptionInfo(subId)?.simSlotIndex
        return if (slot != null && slot >= 0) {
            getString(R.string.activity_sim_n, slot + 1)
        } else {
            getString(R.string.activity_sim_missing)
        }
    }

    private fun activeSubscriptionInfo(subId: Int): android.telephony.SubscriptionInfo? {
        if (subId < 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val sm = getSystemService(SubscriptionManager::class.java) ?: return null
        return try {
            sm.activeSubscriptionInfoList?.firstOrNull { it.subscriptionId == subId }
        } catch (_: SecurityException) {
            null
        }
    }

    /**
     * Reference numbers for the transfer being logged ("Tixraac <deposit> · Tix <receipt>") —
     * shown on its Activity card and searchable there. Set by the SMS worker / [executeTransfer].
     */
    @Volatile private var currentTransferTix = ""

    /** Flow transfer's "Merchant · name · number" from its success message; empty = default label. */
    @Volatile private var currentTransferTo = ""

    /** Last flow transfer logged without a receiver name (entry id, time) — the receipt SMS can add it. */
    @Volatile private var lastFlowTransferEntry: Pair<Long, Long>? = null

    private fun addTransferTix(txn: String) {
        val tag = "Tix $txn"
        if (!currentTransferTix.contains(txn)) {
            currentTransferTix = listOf(currentTransferTix, tag).filter { it.isNotBlank() }.joinToString(" · ")
        }
    }

    /** The receipt SMS after a flow transfer: fill in receiver name / number / Tix on its Activity card. */
    fun enrichFlowTransferFromSms(body: String) {
        val (entryId, atMs) = lastFlowTransferEntry ?: return
        if (System.currentTimeMillis() - atMs > FLOW_RECEIPT_SMS_WINDOW_MS) return
        val prefs = SecurePrefs(applicationContext)
        val flow = prefs.activeFlow ?: return
        val info = flow.parseReceipt(body) ?: return
        lastFlowTransferEntry = null
        UssdLogStore(applicationContext).update(entryId) { e ->
            e.copy(
                to = flow.destinationLabel(info, prefs.flowRecipient(flow.key)),
                tix = info.txn?.takeIf { !e.tix.contains(it) }
                    ?.let { listOf(e.tix, "Tix $it").filter { t -> t.isNotBlank() }.joinToString(" · ") } ?: e.tix,
            )
        }
        Log.i(TAG, "flow receipt SMS: Activity card updated with receiver")
    }

    /** "063…" for a number, "Merchant transfer · 457375" for a flow, "Bank" for Transfer to bank. */
    private fun transferDestinationLabel(prefs: SecurePrefs): String = when (prefs.transferMethod) {
        SecurePrefs.TransferMethod.PHONE -> prefs.recipientMsisdn.trim()
        SecurePrefs.TransferMethod.FLOW -> listOfNotNull(
            prefs.activeFlow?.name?.trim()?.takeIf { it.isNotEmpty() },
            prefs.flowRecipient(prefs.transferFlowKey).trim().takeIf { it.isNotEmpty() },
        ).joinToString(" · ")
        SecurePrefs.TransferMethod.BANK -> getString(R.string.activity_to_bank)
    }

    private fun logActivity(
        kind: ActivityEntryKind,
        transferred: Boolean,
        amountPlain: String,
        display: ActivityLogFormatter.Display,
        subId: Int,
        pendingConfirmation: Boolean = false,
    ): Long {
        val id = System.nanoTime()
        UssdLogStore(applicationContext).append(
            UssdLogEntry(
                id = id,
                timeMs = System.currentTimeMillis(),
                kind = kind,
                transferred = transferred,
                amountPlain = amountPlain,
                location = display.where,
                simLabel = activitySimLabel(subId),
                detail = display.detail.take(500),
                title = display.title,
                where = display.where,
                summary = display.summary,
                pendingConfirmation = pendingConfirmation,
                tix = if (kind == ActivityEntryKind.TRANSFER) currentTransferTix else "",
                to = if (kind == ActivityEntryKind.TRANSFER) {
                    currentTransferTo.ifEmpty { transferDestinationLabel(SecurePrefs(applicationContext)) }
                } else "",
            )
        )
        scope.launch {
            com.sarif.auto.domain.UssdStateObserver.emitActivityChanged()
        }
        if (kind == ActivityEntryKind.ERROR) {
            DeviceEventQueue(applicationContext).add("error", message = display.title.ifBlank { display.summary })
        } else {
            DeviceEventQueue(applicationContext).add(
                "transfer",
                amount = amountPlain.filter { it.isDigit() || it == '.' },
                status = when {
                    pendingConfirmation -> "unconfirmed"
                    transferred -> "sent"
                    else -> "failed"
                },
                message = display.title,
            )
        }
        DeviceHeartbeat.kick(applicationContext)
        return id
    }

    private fun logTransferActivity(
        transferred: Boolean,
        amount: BigDecimal,
        display: ActivityLogFormatter.Display,
        subId: Int,
        pendingConfirmation: Boolean = false,
    ): Long = logActivity(
        kind = ActivityEntryKind.TRANSFER,
        transferred = transferred,
        amountPlain = PlaceholderUssd.formatSendAmountPlaceholder(amount),
        display = display,
        subId = subId,
        pendingConfirmation = pendingConfirmation,
    )

    private fun sameCents(a: BigDecimal, b: BigDecimal): Boolean =
        com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(a)
            .compareTo(com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(b)) == 0

    /**
     * Register a finished transfer as waiting for its 898 receipt. If that receipt already came in
     * after [dialStartedAtMs], it is consumed now. Returns true when the transfer is confirmed.
     */
    private fun expectReceiptSms(
        amount: BigDecimal,
        pendingEntryId: Long?,
        toPhone: Boolean,
        flowName: String?,
        dialStartedAtMs: Long,
        subId: Int,
    ): Boolean {
        val item = AwaitingReceipt(amount, System.currentTimeMillis(), pendingEntryId, toPhone, flowName)
        val early = synchronized(awaitingReceiptsLock) {
            earlyReceipts.removeAll { item.atMs - it.atMs > EARLY_RECEIPT_KEEP_MS }
            val hit = earlyReceipts.firstOrNull {
                it.atMs >= dialStartedAtMs && (it.amount == null || sameCents(it.amount, amount))
            }
            if (hit != null) {
                earlyReceipts.remove(hit)
            } else {
                awaitingReceipts.addLast(item)
                while (awaitingReceipts.size > MAX_AWAITING_RECEIPTS) awaitingReceipts.removeFirst()
            }
            hit
        } ?: return false
        Log.i(TAG, "898 receipt arrived before the USSD flow finished — $$amount confirmed")
        confirmAwaitedTransfer(item, subId)
        return true
    }

    /**
     * An outbound 898 receipt arrived (possibly long after the transfer). Consume the oldest
     * awaiting transfer with the same amount; if that one was logged "not confirmed", rewrite
     * its Activity entry to success and count it in the stats.
     */
    /** Receipt SMS already used (by its Tix, else its text) — the same SMS arrives 2-3 times. */
    private val usedReceiptKeys = LinkedHashMap<String, Long>()

    /** Resolve an outbound receipt SMS against waiting transfers — each receipt only once. */
    fun resolveReceiptSmsOnce(body: String) {
        val now = System.currentTimeMillis()
        val key = Regex("""Tix[:\s]*([A-Za-z]{2}\d{6}\.\d{4}\.\d+)""").find(body)?.groupValues?.get(1)
            ?: body.replace(Regex("""\s+"""), " ").trim()
        synchronized(usedReceiptKeys) {
            usedReceiptKeys.entries.removeAll { now - it.value > 60 * 60_000L }
            if (usedReceiptKeys.containsKey(key)) return
            usedReceiptKeys[key] = now
        }
        val prefs = SecurePrefs(applicationContext)
        val words = prefs.activeFlow?.smsWords.orEmpty()
        val amount = SmsDepositParser.parseOutboundReceiptAmount(body, words)
        Log.i(TAG, "outbound receipt SMS amount=$amount — matching waiting transfers")
        // The receipt states the wallet left after the send ("Hadhaagaagu waa : 0 Dollar"): use it
        // as Last balance, including 0. Skip a Shilling balance — Last balance is in dollars.
        val after = SmsDepositParser.parseBalanceAfterOnly(body)
        val shilling = Regex("""(?i)(hadhaaga\w*|haraaga\w*|balance)\s*(waa|is)?\s*:?\s*[\d.,]+\s*shil""").containsMatchIn(body)
        if (after != null && after >= BigDecimal.ZERO && !shilling) {
            broadcastParsedBalance(after)
            Log.i(TAG, "Last balance=$after from outbound receipt SMS")
        }
        resolveReceiptSms(amount, prefs.subscriptionId)
    }

    private fun resolveReceiptSms(smsAmount: BigDecimal?, subId: Int) {
        val now = System.currentTimeMillis()
        val matched = synchronized(awaitingReceiptsLock) {
            awaitingReceipts.removeAll { now - it.atMs > LATE_RECEIPT_WINDOW_MS }
            val hit = awaitingReceipts.firstOrNull { smsAmount == null || sameCents(it.amount, smsAmount) }
            if (hit != null) {
                awaitingReceipts.remove(hit)
            } else {
                // The transfer it belongs to may still be finishing its USSD flow.
                earlyReceipts.addLast(EarlyReceipt(smsAmount, now))
                while (earlyReceipts.size > MAX_AWAITING_RECEIPTS) earlyReceipts.removeFirst()
            }
            hit
        } ?: return
        confirmAwaitedTransfer(matched, subId)
    }

    /** Receipt matched [matched]: if it was logged "not confirmed", flip that entry to success. */
    private fun confirmAwaitedTransfer(matched: AwaitingReceipt, subId: Int) {
        val entryId = matched.pendingEntryId ?: return
        unconfirmedReceiptOutstanding = false
        if (transferSmsConfirmPending) {
            // Lift the auto-mode hold that waits for this SMS.
            transferSmsConfirmPending = false
            transferSmsConfirmDeadlineMs = 0L
            transferSmsConfirmAmount = null
        }
        Log.i(TAG, "Late 898 receipt confirmed earlier unconfirmed transfer of $${matched.amount}")
        DailySummaryStore(applicationContext).resolveUnconfirmed(matched.atMs)
        UsageStatsStore(applicationContext).recordTransferSuccess(matched.amount, matched.atMs)
        scope.launch { com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged() }
        val display = ActivityLogFormatter.transferConfirmedBySms(
            this,
            PlaceholderUssd.formatSendAmountPlaceholder(matched.amount),
            toPhone = matched.toPhone,
            flowName = matched.flowName,
        )
        val updated = UssdLogStore(applicationContext).update(entryId) {
            it.copy(
                transferred = true,
                pendingConfirmation = false,
                title = display.title,
                where = display.where,
                location = display.where,
                summary = display.summary,
                detail = "",
            )
        }
        if (updated) {
            scope.launch { com.sarif.auto.domain.UssdStateObserver.emitActivityChanged() }
            DeviceEventQueue(applicationContext).add(
                "transfer_confirmed",
                amount = matched.amount.toPlainString(),
                status = "sent",
                message = display.title,
            )
            DeviceHeartbeat.kick(applicationContext)
        } else {
            // Entry already rotated out of the log — record the confirmation as a new line.
            logTransferActivity(transferred = true, amount = matched.amount, display = display, subId = subId)
        }
    }

    private fun logActivityError(
        stage: ActivityLogFormatter.Stage,
        rawDetail: String,
        subId: Int,
    ) {
        val normalized = rawDetail.trim()
        if (BalanceParser.shouldSkipBalanceActivityLog(normalized)) {
            Log.d(TAG, "logActivityError: skip noise ($stage)")
            return
        }
        val fingerprint = "${stage.name}|${normalized.take(120)}"
        val now = System.currentTimeMillis()
        if (fingerprint == lastActivityErrorFingerprint && now - lastActivityErrorAtMs < 45_000L) {
            Log.d(TAG, "logActivityError: dedupe $fingerprint")
            return
        }
        lastActivityErrorFingerprint = fingerprint
        lastActivityErrorAtMs = now
        val sim = activitySimLabel(subId)
        val display = when (stage) {
            ActivityLogFormatter.Stage.BALANCE ->
                ActivityLogFormatter.balanceError(this, sim, rawDetail)
            else ->
                ActivityLogFormatter.stageError(this, stage, sim, rawDetail)
        }
        logActivity(
            kind = ActivityEntryKind.ERROR,
            transferred = false,
            amountPlain = "",
            display = display,
            subId = subId,
        )
    }

    /** Flow balance screen: short check taps Cancel, long menu check taps OK. */
    private suspend fun closeFlowBalanceScreen(prefs: SecurePrefs, flow: UssdFlow?) {
        if (flow == null || !prefs.useAccessibilityUssdPin || !UssdAccessibilityService.isEnabled(this)) return
        UssdAccessibilityService.preferCancelOnReceipt = flow.balanceFinishCancel
        try {
            UssdAccessibilityService.dismissReceiptGently(applicationContext)
        } finally {
            UssdAccessibilityService.preferCancelOnReceipt = false
        }
    }

    /**
     * Cap [send] at the known wallet. The minimum is the active flow's own (e.g. eDahab $0.10);
     * Telesom's built-in rule is $0.50.
     */
    private fun clampToWallet(send: BigDecimal, wallet: BigDecimal?): BigDecimal {
        val flowMin = SecurePrefs(applicationContext).activeFlow
            ?.takeIf { it.hasOwnBalanceCheck }?.effectiveMinTransfer
        return if (flowMin != null) {
            com.sarif.auto.domain.TransferCalculatorUseCase.clampSendAmountToWallet(send, wallet, flowMin)
        } else {
            com.sarif.auto.domain.TransferCalculatorUseCase.clampSendAmountToWallet(send, wallet)
        }
    }

    /** "flow SomtelLong (somtel-merchant-long) long: *111# → 1 → 2 → PIN" — which balance check runs. */
    private fun balanceSourceForLog(prefs: SecurePrefs): String {
        val f = prefs.activeFlow?.takeIf { it.hasOwnBalanceSteps }
        val code = (f?.balanceCode ?: prefs.balanceUssdSteps).lines().map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(" → ") { if (it.all(Char::isDigit) && it.length >= 4) "PIN" else it.replace("{PIN}", "PIN") }
        return if (f != null) "flow ${f.name} (${f.key}) ${if (f.balanceFinishCancel) "short" else "long"}: $code"
        else "built-in (method=${prefs.transferMethod}, flow=${prefs.transferFlowKey.ifEmpty { "-" }}): $code"
    }

    private fun openerLine(prefs: SecurePrefs): String {
        val lines = prefs.activeBalanceSteps.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.firstOrNull() ?: SecurePrefs.DEFAULT_BALANCE_STEPS
    }

    /**
     * Prefer combined USSD dump; if menu heuristics block it, parse the latest message alone
     * (e.g. "Hadhaageedu waa $0.001" after ADEEGA menu lines).
     */
    private fun parseBalanceFromUssdResults(
        results: List<UssdResult>,
        combined: String,
    ): BigDecimal? {
        // A flow with its own balance check reads only with its formats: the largest number on an
        // eDahab screen is the Shilling figure, never the dollars to send.
        SecurePrefs(this).activeFlow?.takeIf { it.hasOwnBalanceCheck }?.let { flow ->
            for (r in results.asReversed()) {
                flow.readBalance((r as? UssdResult.Message)?.text)?.let { return it }
            }
            return flow.readBalance(combined)
        }
        val cleanedCombined = BalanceParser.sanitizeUssdLinesForBalanceParse(combined)
        BalanceParser.parseLargestPositiveAmount(cleanedCombined)?.let { return it }
        for (r in results.asReversed()) {
            val text = (r as? UssdResult.Message)?.text ?: continue
            if (text.isBlank()) continue
            if (BalanceParser.shouldSkipBalanceActivityLog(text)) continue
            val cleaned = BalanceParser.sanitizeUssdLinesForBalanceParse(text)
            BalanceParser.parseLargestPositiveAmount(cleaned)?.let { return it }
        }
        return null
    }

    private fun postNotificationReplyDuringUssd(snippet: String) {
        if (ussdSessionBusy) {
            // Raw USSD/SMS in the foreground notification is read into AX dumps on some phones.
            postNotificationUpdate(getString(R.string.notify_status_balance))
        } else {
            postNotificationUpdate(
                // Masked: account / ID numbers from the carrier reply never reach the notification.
                getString(
                    R.string.notify_status_reply,
                    ActivityLogFormatter.maskPersonalData(snippet).ifEmpty { "—" },
                )
            )
        }
    }

    private fun postNotificationUpdate(contentText: String) {
        mainHandler.post {
            if (serviceJob.isCancelled) return@post
            try {
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildMonitorNotification(contentText))
            } catch (_: Exception) {
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notify_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notify_channel_desc)
            setSound(null, null)
            enableVibration(false)
        }
        // The old channel made a sound on every status update; Android keeps a channel's sound once made.
        try { nm.deleteNotificationChannel("sarif_balance_monitor_v2") } catch (_: Exception) {}
        nm.createNotificationChannel(ch)
    }

    private fun simSummaryForLog(subId: Int): String {
        if (subId < 0) {
            return "subId=-1 (default TelephonyManager — pick a SIM in Configuration if you have two)"
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return "subId=$subId"
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return "subId=$subId (no READ_PHONE_STATE for carrier label)"
        }
        val sm = getSystemService(SubscriptionManager::class.java) ?: return "subId=$subId"
        val info = sm.activeSubscriptionInfoList?.firstOrNull { it.subscriptionId == subId }
            ?: return "subId=$subId (not in active list)"
        val carrier = info.carrierName?.toString()?.trim().orEmpty()
        val carrierBit = if (carrier.isNotEmpty()) " $carrier" else ""
        return "subId=$subId slot=${info.simSlotIndex}$carrierBit"
    }

    private fun startLoop(prefs: SecurePrefs) {
        loopJob?.cancel()
        loopJob = scope.launch(Dispatchers.Default) {
            val subId = prefs.subscriptionId
            val appCtx = applicationContext
            while (isActive) {
                if (!SecurePrefs(appCtx).mayRunAutomation) {
                    Log.i(TAG, "loop: session/license invalid, stopping monitor")
                    stopSelf()
                    break
                }
                try {
                    runCycle(prefs, subId)
                } catch (t: Throwable) {
                    Log.e(TAG, "runCycle: unexpected error — continuing balance loop", t)
                    postNotificationUpdate(getString(R.string.notify_status_cycle_error))
                    logActivityError(
                        stage = ActivityLogFormatter.Stage.MONITOR,
                        rawDetail = t.message?.trim().orEmpty().ifBlank { t.javaClass.simpleName },
                        subId = subId,
                    )
                    recoverStaleUssdAfterMissedBalance(prefs, "unexpected cycle error")
                }
                val intervalMs = prefs.loopIntervalSeconds * 1000L
                // After a transfer failure, do a quick retry instead of waiting the full interval.
                val failedMs = lastAutoTransferFailedAtMs
                val quickRetryMs = if (!prefs.smsTriggerEnabled &&
                    failedMs > 0L &&
                    System.currentTimeMillis() - failedMs < intervalMs
                ) {
                    lastAutoTransferFailedAtMs = 0L
                    val backoff = UssdPinBridge.ussdTimings.carrierFailureBackoffMs.coerceIn(5_000L, 20_000L)
                    Log.i(TAG, "loop: transfer failed — quick retry in ${backoff}ms (normal interval=${intervalMs}ms)")
                    backoff
                } else {
                    -1L
                }
                // System *222# + Accessibility PIN: a new MMI too soon often returns
                // "Connection problem or invalid MMI code" / USSD timeout on the next cycle.
                val resendSoon = resendSoonRequested && !prefs.smsTriggerEnabled
                resendSoonRequested = false
                val waitMs = when {
                    directTransferBalance != null && !prefs.smsTriggerEnabled -> DIRECT_TRANSFER_GAP_MS
                    quickRetryMs > 0L -> quickRetryMs
                    resendSoon -> RESEND_SOON_MS
                    prefs.useAccessibilityUssdPin && UssdAccessibilityService.isEnabled(appCtx) ->
                        maxOf(intervalMs, prefs.axUssdMinCycleGapMs)
                    else -> intervalMs
                }
                if (waitMs > intervalMs) {
                    Log.d(
                        TAG,
                        "loop: wait ${waitMs}ms before next balance (interval was ${intervalMs}ms, AX USSD cooldown)"
                    )
                }
                delay(waitMs)
            }
        }
    }

    /** Dismiss stale USSD so the next *800# / *222# dial is not blocked by an old dialog. */
    private suspend fun recoverStaleUssdAfterMissedBalance(prefs: SecurePrefs, reason: String) {
        if (!prefs.useAccessibilityUssdPin ||
            !UssdAccessibilityService.isEnabled(applicationContext)
        ) {
            return
        }
        UssdPinBridge.abortSession()
        UssdPinBridge.abortReadUssdTextCapture()
        Log.i(TAG, "recoverStaleUssdAfterMissedBalance: $reason")
        UssdAccessibilityService.recoverStaleUssdSession(applicationContext)
        delay(UssdPinBridge.ussdTimings.dismissAfterSkipTransferMs)
    }

    /**
     * One balance check; transfers if enough funds.
     * @return true when a usable balance was parsed (transfer may still be skipped if amount is 0).
     */
    private suspend fun runCycle(prefs: SecurePrefs, subId: Int): Boolean {
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
        val ut = UssdPinBridge.ussdTimings
        if (prefs.mayRunAutomation) {
            UsageStatsStore(applicationContext).recordDayActive()
        }
        val pin = prefs.pin
        val recipient = prefs.recipientMsisdn
        val opener = openerLine(prefs)

        val openerSteps = PlaceholderUssd.expandBalanceSteps(
            prefs.activeBalanceSteps,
            pin,
            recipient
        )

        if (openerSteps.isEmpty()) {
            Log.w(TAG, "runCycle: no balance steps, skip")
            return false
        }

        return ussdSessionMutex.withLock {
            broadcastUssdBusy(true)
            try {
                // Last success receipt already told us the wallet: send it now, skip the balance USSD.
                val direct = directTransferBalance
                directTransferBalance = null
                if (direct != null && !prefs.smsTriggerEnabled) {
                    val flowD = prefs.activeFlow?.takeIf { it.hasOwnBalanceCheck }
                    val amountD = if (flowD != null) {
                        flowD.transferAmount(direct, prefs.sendTransferAmountPlain)
                    } else {
                        com.sarif.auto.domain.TransferCalculatorUseCase.resolveTransferAmountForSend(
                            configuredSendAmount = prefs.sendTransferAmountPlain,
                            balanceJustParsed = direct,
                            lastParsedBalance = prefs.lastParsedBalancePlain,
                            transferReserve = prefs.transferReservePlain,
                            ussdContext = "",
                            skipTelesomSlshMinimum = true,
                        )
                    }
                    if (amountD > BigDecimal.ZERO) {
                        Log.i(TAG, "runCycle: direct transfer $amountD from receipt balance $direct (balance check skipped)")
                        UssdAccessibilityService.dismissUntilClear(applicationContext, timeoutMs = 1_500L)
                        val outD = executeTransfer(
                            prefs = prefs,
                            subId = subId,
                            pendingTransferAmount = amountD,
                            skipTelesomSlshMinimum = true,
                            opener = opener,
                            balanceResultsSize = 0,
                            ut = ut,
                            skipPreDismiss = true,
                        )
                        when (outD) {
                            TransferOutcome.Success -> armTransferSmsConfirmation(amountD)
                            TransferOutcome.TransientFailure -> lastAutoTransferFailedAtMs = System.currentTimeMillis()
                            else -> Unit
                        }
                        return@withLock true
                    }
                }
                val axBalance = prefs.useAccessibilityUssdPin &&
                    UssdAccessibilityService.isEnabled(applicationContext)
                if (axBalance) {
                    Log.d(TAG, "runCycle: clear stale USSD before balance opener (cycle hygiene)")
                    UssdAccessibilityService.recoverStaleUssdSession(applicationContext)
                    delay(ut.dismissBeforeAxBalanceMs)
                }
                Log.d(
                    TAG,
                    "runCycle: balance opener lines=${openerSteps.size} subId=$subId " +
                        simSummaryForLog(subId).let { "($it)" } +
                        " (interactive PIN/menu)"
                )
                Log.i(TAG, "runCycle: balance via ${balanceSourceForLog(prefs)}")
                if (subId >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    ContextCompat.checkSelfPermission(this@BalanceMonitorService, Manifest.permission.READ_PHONE_STATE) ==
                    PackageManager.PERMISSION_GRANTED &&
                    activeSubscriptionInfo(subId) == null
                ) {
                    // Saved SIM was removed/swapped: dialing would fall through to another SIM and its
                    // carrier answers "Invalid menu" / MMI. Stop and ask for a SIM pick instead.
                    Log.w(TAG, "runCycle: selected SIM subId=$subId is not active — skip dial")
                    postNotificationUpdate(getString(R.string.notify_status_sim_missing))
                    delay(BALANCE_FAIL_BACKOFF_CAP_MS)
                    return@withLock false
                }
                if (subId < 0) {
                    Log.w(
                        TAG,
                        "runCycle: SIM is Default — on dual-SIM phones set \"SIM for USSD\" in Configuration " +
                            "to avoid Connection problem / invalid MMI"
                    )
                }
                postNotificationUpdate(getString(R.string.notify_status_balance))

                val executor = UssdExecutor(this, subId)
                val balanceResults = try {
                    BalanceUssdInteractive.runUntilBalanceParsed(
                        this@BalanceMonitorService,
                        executor,
                        prefs.activeBalanceSteps,
                        pin,
                        recipient,
                        prefs.stepDelayMs,
                        onEachStep = null
                    )
                } catch (e: SecurityException) {
                    Log.e(TAG, "balance sendChain SecurityException", e)
                    postNotificationUpdate(getString(R.string.notify_status_denied))
                    logActivityError(
                        stage = ActivityLogFormatter.Stage.BALANCE,
                        rawDetail = e.message?.trim().orEmpty().ifBlank { "SecurityException" },
                        subId = subId,
                    )
                    recoverStaleUssdAfterMissedBalance(prefs, "balance SecurityException")
                    return@withLock false
                }

                val combined = balanceResults.joinToString("\n") { r ->
                    when (r) {
                        is UssdResult.Message -> r.text
                        is UssdResult.Failure -> "FAIL:${r.code}:${r.message}"
                    }
                }

                val snippet = combined.replace("\n", " ").trim().take(NOTIFY_SNIPPET_MAX)
                postNotificationReplyDuringUssd(snippet)

                // --- Phase 1: parse balance (no transfer yet) ---
                val parsedBalance = parseBalanceFromUssdResults(balanceResults, combined)
                if (parsedBalance == null) {
                    val parseReason = if (combined.isBlank()) "empty USSD reply" else "balance not parsed"
                    recoverStaleUssdAfterMissedBalance(prefs, parseReason)
                    val failureDetail = BalanceParser.pickBalanceFailureDetail(
                        balanceResults,
                        combined.replace('\n', ' ').trim().ifBlank { parseReason },
                    )
                    if (!BalanceParser.shouldSkipBalanceActivityLog(failureDetail)) {
                        logActivityError(
                            stage = ActivityLogFormatter.Stage.BALANCE,
                            rawDetail = failureDetail,
                            subId = subId,
                        )
                    }
                    if (BalanceParser.looksLikeUssdFailureWithoutBalanceLine(combined) ||
                        BalanceParser.isHardFailure(combined)
                    ) {
                        // Exponential backoff (3.5s → 7s → 14s → 28s → 56s cap) so a stuck carrier
                        // or wrong SIM is not hammered every second; the stuck dialog was closed above.
                        balanceCarrierFailStreak++
                        val backoff = (ut.carrierFailureBackoffMs *
                            (1L shl (balanceCarrierFailStreak - 1).coerceIn(0, 4)))
                            .coerceAtMost(BALANCE_FAIL_BACKOFF_CAP_MS)
                        Log.w(
                            TAG,
                            "runCycle: carrier failure #$balanceCarrierFailStreak " +
                                "(${simSummaryForLog(subId)}) — backoff ${backoff}ms"
                        )
                        if (balanceCarrierFailStreak >= BALANCE_FAIL_ALERT_STREAK) {
                            postNotificationUpdate(
                                getString(R.string.notify_status_balance_failing, activitySimLabel(subId))
                            )
                        }
                        scope.launch { com.sarif.auto.domain.UssdStateObserver.emitBackoff(true) }
                        delay(backoff)
                        scope.launch { com.sarif.auto.domain.UssdStateObserver.emitBackoff(false) }
                    }
                    Log.d(TAG, "runCycle: balance not > 0 — skip transfer, next loop checks balance again")
                    postNotificationUpdate(getString(R.string.notify_status_retry_balance))
                    delay(prefs.stepDelayMs)
                    return@withLock false
                }

                balanceCarrierFailStreak = 0
                prefs.lastParsedBalancePlain = parsedBalance.stripTrailingZeros().toPlainString()
                broadcastParsedBalance(parsedBalance)
                postNotificationUpdate(getString(R.string.notify_status_parsed, parsedBalance.toPlainString()))

                // --- Phase 2: compute transfer amount once for this cycle (stored locally until send) ---
                val firstBalanceLine = openerSteps.firstOrNull().orEmpty()
                val ownBalanceFlow = prefs.activeFlow?.takeIf { it.hasOwnBalanceCheck }
                closeFlowBalanceScreen(prefs, ownBalanceFlow)
                val skipTelesomSlshMinimum = firstBalanceLine.contains("*800") ||
                    firstBalanceLine.contains("*888") || ownBalanceFlow != null
                val pendingTransferAmount = if (ownBalanceFlow != null) {
                    // Flow's own rule: whole dollar balance (or the configured amount) while ≥ its minimum.
                    ownBalanceFlow.transferAmount(parsedBalance, prefs.sendTransferAmountPlain)
                } else
                    com.sarif.auto.domain.TransferCalculatorUseCase.resolveTransferAmountForSend(
                        configuredSendAmount = prefs.sendTransferAmountPlain,
                        balanceJustParsed = parsedBalance,
                        lastParsedBalance = prefs.lastParsedBalancePlain,
                        transferReserve = prefs.transferReservePlain,
                        ussdContext = combined,
                        skipTelesomSlshMinimum = skipTelesomSlshMinimum
                    )
                if (pendingTransferAmount <= BigDecimal.ZERO) {
                    Log.w(
                        TAG,
                        "runCycle: transfer amount is 0 or balance below $0.50 — skip transfer, " +
                            "next loop checks balance (balance=$parsedBalance, reserve=${prefs.transferReservePlain}, " +
                            "configuredSend=${prefs.sendTransferAmountPlain})."
                    )
                    // *800# / *888# balance often leaves "OK" on screen; next *800# + PIN stalls if we do not dismiss.
                    if (skipTelesomSlshMinimum &&
                        prefs.useAccessibilityUssdPin &&
                        UssdAccessibilityService.isEnabled(this)
                    ) {
                        Log.d(TAG, "runCycle: clear lingering USSD after skipped transfer (next cycle clean)")
                        UssdAccessibilityService.recoverStaleUssdSession(applicationContext)
                        delay(ut.dismissAfterSkipTransferMs)
                    }
                    delay(prefs.stepDelayMs)
                    return@withLock true
                }

                Log.d(
                    TAG,
                    "runCycle: balance=$parsedBalance pendingTransferAmount=$pendingTransferAmount → transfer phase"
                )
                // Pause using only [SecurePrefs.stepDelayMs]. If *220* is often ignored right after
                // balance USSD, increase step delay in settings (a fixed extra seconds was confusing
                // and could block the transfer phase on some devices).
                UssdPinBridge.abortSession()
                UssdPinBridge.abortReadUssdTextCapture()
                // *800# with Accessibility: executeTransfer closes the balance dialog and waits only
                // as long as that takes — no fixed pause on top (it made the transfer start late).
                val fastHandoff = skipTelesomSlshMinimum &&
                    prefs.useAccessibilityUssdPin &&
                    UssdAccessibilityService.isEnabled(this@BalanceMonitorService)
                val preTransferDelay = if (fastHandoff) {
                    0L
                } else if (skipTelesomSlshMinimum) {
                    kotlin.math.max(
                        ut.transferPreDelayMinMs,
                        kotlin.math.min(prefs.stepDelayMs, ut.transferPreDelayCapMs)
                    )
                } else {
                    prefs.stepDelayMs
                }
                delay(preTransferDelay)

                // An earlier transfer is still unconfirmed: its money may not be deducted yet, so a
                // fresh balance can still show it — sending now could send it twice. Hold until the
                // 898 SMS confirms or the window closes.
                if (transferSmsConfirmPending &&
                    System.currentTimeMillis() < transferSmsConfirmDeadlineMs
                ) {
                    Log.w(TAG, "runCycle: previous transfer unconfirmed — holding transfer of $pendingTransferAmount")
                    postNotificationUpdate(getString(R.string.notify_status_transfer_hold))
                    delay(prefs.stepDelayMs)
                    return@withLock true
                }
                // --- Phase 3: send money using only pendingTransferAmount from phase 2 ---
                val cycleOutcome = executeTransfer(
                    prefs = prefs,
                    subId = subId,
                    pendingTransferAmount = pendingTransferAmount,
                    skipTelesomSlshMinimum = skipTelesomSlshMinimum,
                    opener = opener,
                    balanceResultsSize = balanceResults.size,
                    ut = ut,
                )
                when (cycleOutcome) {
                    TransferOutcome.Success -> armTransferSmsConfirmation(pendingTransferAmount)
                    TransferOutcome.TransientFailure -> lastAutoTransferFailedAtMs = System.currentTimeMillis()
                    else -> Unit
                }

                postNotificationUpdate(getString(R.string.notify_status_cycle_done))
                delay(prefs.stepDelayMs)
                return@withLock true
            } finally {
                UssdPinBridge.abortSession()
                UssdPinBridge.clearSendMoneySessionHints()
                UssdPinBridge.abortReadUssdTextCapture()
                broadcastUssdBusy(false)
            }
        }.also {
            // SMS that arrived mid-cycle stays queued; start dialing only after this session ends.
            val hasQueued = synchronized(smsPendingLock) { smsPendingQueue.isNotEmpty() }
            if (smsListeningReady || hasQueued) {
                kickSmsTransferWorker()
            }
        }
    }

    /**
     * SMS trigger path: parse deposit amount from an 898 body and enqueue transfer USSD
     * (retries on MMI / stuck / soft failure until success while the monitor is running).
     * If balance/transfer USSD is already in flight, only enqueue — never abort that session.
     */
    /** SMS-mode minimum: the active flow's (e.g. $0.10) or the app default $0.50. */
    private fun smsMinTransfer(): BigDecimal =
        SecurePrefs(this).activeFlow?.takeIf { it.minTransfer != null }?.effectiveMinTransfer ?: BigDecimal("0.5")

    private fun handleSmsDepositBody(body: String) {
        val prefs = SecurePrefs(this)
        if (!prefs.smsTriggerEnabled || !prefs.mayRunAutomation) {
            Log.w(TAG, "handleSmsDepositBody: SMS mode off or license invalid — ignore")
            return
        }
        if (!::smsPendingStore.isInitialized) {
            smsPendingStore = SmsPendingTransferStore(applicationContext)
        }
        // A flow's trigger channel (e.g. eDahab-USD / eDahab-SHL) first, then the Telesom deposit SMS.
        val flowDeposit = prefs.activeFlow?.depositFrom(body)
        val parsed = flowDeposit ?: SmsDepositParser.parse(body)
        if (parsed == null) {
            Log.d(TAG, "handleSmsDepositBody: no deposit amount in SMS")
            postNotificationUpdate(getString(R.string.notify_status_sms_ignored))
            return
        }
        val received = parsed.receivedAmount
        val tixraac = parsed.tixraacId
        val minTransfer = smsMinTransfer()
        if (smsTixraacAlreadyKnown(tixraac)) {
            Log.d(TAG, "handleSmsDepositBody: already-seen tixraac=$tixraac — skip Last balance + queue")
            return
        }
        // eDahab sends the same "… u sarriftay NAME (PHONE)" text for money in and money out; the Tix
        // prefix tells them apart: "EF…" = received, "EE…" = taken from our balance (maybe sent by
        // hand). Money out while the app is running: recorded as bounced — no deposit, no transfer,
        // Last balance unchanged. (This handler only runs while SMS automation is on.)
        if (flowDeposit != null && tixraac?.trim()?.uppercase()?.startsWith("EE") == true) {
            Log.w(TAG, "handleSmsDepositBody: money OUT tix=$tixraac amount=$received — record bounced, no transfer")
            markSmsTixraacSeen(tixraac)
            cancelQueuedTransferForBounce(received)
            // B: a transfer that just failed "insufficient" for this same money already counted the bounce.
            val recentFail = lastInsufficientAmount
            val alreadyCounted = recentFail != null && recentFail.compareTo(received) == 0 &&
                System.currentTimeMillis() - lastInsufficientAtMs < BOUNCE_PAIR_WINDOW_MS
            if (alreadyCounted) {
                lastInsufficientAmount = null
                Log.i(TAG, "handleSmsDepositBody: bounce already counted by the failed transfer — not counted twice")
            } else {
                UsageStatsStore(applicationContext).recordTransferBounced()
            }
            scope.launch { com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged() }
            logTransferActivity(
                transferred = false,
                amount = received,
                display = ActivityLogFormatter.transferInsufficient(
                    this,
                    PlaceholderUssd.formatSendAmountPlaceholder(received),
                    activitySimLabel(prefs.subscriptionId),
                    parsed.raw.take(160),
                    ussdCycle = 0,
                ),
                subId = prefs.subscriptionId,
            )
            return
        }
        // SMS: Last balance = old balance + this amount. Only a USSD balance read sets it outright.
        applySmsDepositLastBalance(received, if (flowDeposit != null) null else parsed.balanceAfter)
        DailySummaryStore(applicationContext).recordDeposit(received)

        // SMS mode sweeps the wallet: leftover dust (e.g. $0.25 < $0.5) + this deposit
        // (e.g. $0.50) → transfer the updated Last balance ($0.75), not only the SMS amount.
        // Only dust is swept: a gap ≥ $0.50 means Last balance is not trustworthy (cash-outs,
        // a failed send, a deposit already in flight) — send just this SMS amount.
        // Oct 15: an inflated Last balance turned a $1 deposit into a $40 send attempt.
        // A $0.01 leftover stays behind: Telesom rounds it up, so $1.01 was always refused.
        val walletNow = SecurePrefs(this).lastParsedBalancePlain.toBigDecimalOrNull()
            ?.takeIf { it > BigDecimal.ZERO }
        val transferAmount = if (flowDeposit != null) {
            // Flow channel: send the SMS's dollar amount while it is at least the flow's minimum.
            received.takeIf { it >= minTransfer }
        } else {
            val rawTransfer = com.sarif.auto.domain.TransferCalculatorUseCase.smsSweepAmount(received, walletNow)
            // Floor to cents and never exceed known wallet (additive SMS totals can drift above Hadhaaga).
            rawTransfer?.let {
                clampToWallet(it, walletNow)
            }?.takeIf { it > BigDecimal.ZERO }
        }
        if (transferAmount == null) {
            Log.w(
                TAG,
                "handleSmsDepositBody: sms=$received wallet=$walletNow below min $minTransfer — skip transfer"
            )
            postNotificationUpdate(
                getString(
                    R.string.notify_status_sms_amount_skipped,
                    (walletNow?.takeIf { it < minTransfer } ?: received).toPlainString(),
                )
            )
            markSmsTixraacSeen(tixraac)
            return
        }

        Log.i(
            TAG,
            "handleSmsDepositBody: smsAmount=$received transferAmount=$transferAmount " +
                "wallet=$walletNow tixraac=$tixraac enqueue (raw=${parsed.raw.take(100)})"
        )
        val enqueued = enqueueSmsTransfer(transferAmount, tixraac)
        if (!enqueued) {
            Log.d(
                TAG,
                "handleSmsDepositBody: already queued/seen tixraac=$tixraac amount=$transferAmount"
            )
            return
        }

        val busy = ussdSessionBusy || smsStartupJob?.isActive == true
        if (busy) {
            Log.i(
                TAG,
                "handleSmsDepositBody: USSD in progress — queued amount=$transferAmount tixraac=$tixraac; " +
                    "will transfer after current session (no interrupt)"
            )
            postNotificationUpdate(
                getString(R.string.notify_status_sms_queued_busy, transferAmount.toPlainString())
            )
            // System SMS UI can steal focus from the carrier dialog; push dashboard back.
            YieldFocusForUssd.yield()
            return
        }

        val queuedAmt = synchronized(smsPendingLock) {
            smsPendingQueue.lastOrNull { it.attempts == 0 }?.amount
        } ?: transferAmount
        postNotificationUpdate(
            getString(R.string.notify_status_sms_trigger, queuedAmt.toPlainString())
        )
        // Brief coalesce so two nearly-simultaneous deposits can sum before dialing.
        scheduleKickSmsTransferWorker()
    }

    /**
     * Receipt of our own transfer (`ku shubtey` / `u dirtay` / flow words) that carries
     * `Hadhaagaagu waa $x`: confirms the transfer and updates Last balance. Never starts a
     * transfer of its own — only exchange (`u sariftay`) SMS money is ever sent.
     */
    private fun handleSmsBalanceHint(balance: BigDecimal, body: String? = null) {
        if (balance < BigDecimal.ZERO) return
        val prefs = SecurePrefs(this)
        broadcastParsedBalance(balance)
        Log.i(TAG, "handleSmsBalanceHint: updated Last balance=$balance from trusted SMS")

        // Carrier sends a receipt SMS ("Waxaad $X u sariftay …") after a transfer succeeds.
        // If we are within the confirmation window, log it so the user knows the carrier confirmed.
        val confirmDeadline = transferSmsConfirmDeadlineMs
        val confirmAmount = transferSmsConfirmAmount
        // Outbound receipts only: "ku shubtey" (bank) / "u dirtay" (number) / the portal flow's words.
        // "u sariftay" is the incoming exchange/deposit SMS and must never confirm a transfer.
        val flow = prefs.activeFlow
        val flowSmsWords = flow?.smsWords.orEmpty()
        val flowReceipt = flow?.matchesReceipt(body) == true
        val outbound = flowReceipt || SmsDepositParser.isOutboundReceipt(body, flowSmsWords)
        if (confirmDeadline > 0L && System.currentTimeMillis() < confirmDeadline &&
            confirmAmount != null && body != null
        ) {
            val smsAmount = SmsDepositParser.parseOutboundReceiptAmount(body, flowSmsWords)
            val amountMatches = smsAmount == null ||
                com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(smsAmount)
                    .compareTo(com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(confirmAmount)) == 0
            if (outbound && amountMatches) {
                transferSmsConfirmDeadlineMs = 0L
                transferSmsConfirmAmount = null
                transferSmsConfirmPending = false
                Log.i(TAG, "Carrier SMS confirmed transfer: $$confirmAmount — receipt received from 898")
                postNotificationUpdate(
                    getString(R.string.notify_status_sms_confirmed, confirmAmount.toPlainString())
                )
            }
        }

        if (outbound && body != null) {
            // Activity log / stats: works even when the SMS lands after the hold window closed.
            resolveReceiptSmsOnce(body)
        }

        if (!prefs.smsTriggerEnabled || !prefs.mayRunAutomation) return
        if (!::smsPendingStore.isInitialized) {
            smsPendingStore = SmsPendingTransferStore(applicationContext)
        }
        // Continue any queued exchange deposits; never re-transfer the remaining balance.
        pruneSmsQueueAgainstKnownBalance()
        val hasQueued = synchronized(smsPendingLock) { smsPendingQueue.isNotEmpty() }
        if (!hasQueued) return
        Log.i(
            TAG,
            "handleSmsBalanceHint: queue not empty — balance updated; continuing pending deposits"
        )
        if (!ussdSessionBusy && smsStartupJob?.isActive != true) {
            kickSmsTransferWorker()
        } else {
            YieldFocusForUssd.yield()
        }
    }

    /**
     * @return false if this SMS was already queued / recently completed (same Tixraac).
     *
     * If a transfer has not started yet (`!ussdSessionBusy` and head still `attempts == 0`),
     * new deposit amounts are **summed** into that waiting item instead of separate FIFO entries.
     */
    private fun enqueueSmsTransfer(amount: BigDecimal, tixraacId: String? = null): Boolean {
        val floored = com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(amount)
        if (floored < smsMinTransfer()) {
            Log.d(TAG, "enqueueSmsTransfer: skip amount=$amount (below the flow minimum ${smsMinTransfer()} after floor)")
            return false
        }
        synchronized(smsPendingLock) {
            val now = System.currentTimeMillis()
            pruneSeenTixraacLocked(now)
            val tix = tixraacId?.trim()?.takeIf { it.isNotEmpty() }
            if (tix != null) {
                if (smsSeenTixraac.containsKey(tix)) {
                    Log.d(TAG, "enqueueSmsTransfer: skip already-seen tixraac=$tix")
                    return false
                }
                if (smsPendingQueue.any { queueItemHasTixraac(it, tix) }) {
                    Log.d(TAG, "enqueueSmsTransfer: skip already-queued tixraac=$tix")
                    return false
                }
            } else {
                Log.d(TAG, "enqueueSmsTransfer: no tixraac for amount=$floored")
            }

            // Deposits that arrive together go out as ONE transfer: sum into the newest item that has
            // not been dialed yet (attempts == 0). The worker bumps attempts under this lock before it
            // dials, so an item being sent right now is never changed.
            run {
                val idx = smsPendingQueue.indexOfLast { it.attempts == 0 }
                if (idx >= 0) {
                    val list = smsPendingQueue.toMutableList()
                    val head = list[idx]
                    val mergedTix = mergeTixraacIds(head.tixraacId, tix)
                    val mergedAmt = com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(
                        head.amount.add(floored)
                    )
                    val merged = head.copy(
                        amount = mergedAmt,
                        tixraacId = mergedTix,
                    )
                    list[idx] = merged
                    smsPendingQueue.clear()
                    smsPendingQueue.addAll(list)
                    if (tix != null) { smsSeenTixraac[tix] = now; saveSeenTixraacLocked() }
                    smsPendingStore.save(smsPendingQueue.toList())
                    Log.i(
                        TAG,
                        "enqueueSmsTransfer: SUMMED +$floored → total=${merged.amount} " +
                            "tixraac=$mergedTix queueSize=${smsPendingQueue.size} (transfer not started yet)"
                    )
                    return true
                }
            }

            smsPendingQueue.addLast(
                SmsPendingTransferStore.Item(
                    amount = floored,
                    enqueuedAtMs = now,
                    attempts = 0,
                    tixraacId = tix,
                )
            )
            if (tix != null) {
                smsSeenTixraac[tix] = now
                saveSeenTixraacLocked()
            }
            smsPendingStore.save(smsPendingQueue.toList())
            Log.i(
                TAG,
                "enqueueSmsTransfer: amount=$floored tixraac=$tix queueSize=${smsPendingQueue.size}"
            )
            return true
        }
    }

    private fun queueItemHasTixraac(item: SmsPendingTransferStore.Item, tix: String): Boolean {
        val raw = item.tixraacId?.trim().orEmpty()
        if (raw.isEmpty()) return false
        if (raw == tix) return true
        return raw.split('+').any { it.trim() == tix }
    }

    private fun mergeTixraacIds(existing: String?, incoming: String?): String? {
        val parts = linkedSetOf<String>()
        existing?.split('+')?.map { it.trim() }?.filter { it.isNotEmpty() }?.let { parts.addAll(it) }
        incoming?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("+")
    }

    private fun markSmsTixraacSeen(tixraacId: String?) {
        val tix = tixraacId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(smsPendingLock) {
            smsSeenTixraac[tix] = System.currentTimeMillis()
            saveSeenTixraacLocked()
            pruneSeenTixraacLocked(System.currentTimeMillis())
        }
    }

    private fun smsTixraacAlreadyKnown(tixraacId: String?): Boolean {
        val tix = tixraacId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        synchronized(smsPendingLock) {
            pruneSeenTixraacLocked(System.currentTimeMillis())
            if (smsSeenTixraac.containsKey(tix)) return true
            return smsPendingQueue.any { queueItemHasTixraac(it, tix) }
        }
    }

    private fun pruneSeenTixraacLocked(now: Long) {
        // Every seen-check goes through here: load the saved list first. The startup balance check
        // reads recent inbox SMS before SMS listening starts — without this, already-sent deposits
        // were queued again after a monitor restart.
        if (!seenTixLoaded) loadSeenTixraacLocked()
        val iter = smsSeenTixraac.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (now - e.value > SMS_TIXRAAC_SEEN_MS) iter.remove()
        }
    }

    private fun persistSmsPendingLocked() {
        if (::smsPendingStore.isInitialized) {
            smsPendingStore.save(smsPendingQueue.toList())
        }
    }

    /**
     * Delay dialing briefly so two deposit SMS that arrive together can be summed first.
     * Safe to call repeatedly — resets the coalesce timer.
     */
    private fun scheduleKickSmsTransferWorker() {
        mainHandler.removeCallbacks(smsKickRunnable)
        mainHandler.postDelayed(smsKickRunnable, SMS_SUM_COALESCE_MS)
    }

    private val smsKickRunnable = Runnable {
        kickSmsTransferWorker()
    }

    private fun kickSmsTransferWorker() {
        mainHandler.removeCallbacks(smsKickRunnable)
        if (smsTransferJob?.isActive == true) return
        val prefs = SecurePrefs(this)
        if (!prefs.smsTriggerEnabled || !prefs.mayRunAutomation) return
        // During SMS startup balance/transfer, only queue — worker starts after listen (or after runCycle).
        if (smsStartupJob?.isActive == true && !smsListeningReady) {
            Log.d(TAG, "kickSmsTransferWorker: defer until SMS startup finishes")
            return
        }
        smsTransferJob = scope.launch(Dispatchers.Default) {
            UssdPinBridge.applyRuntimeUssdTimings(prefs)
            if (prefs.mayRunAutomation) {
                // Off the dial path — the transfer must not wait on stats storage.
                scope.launch(Dispatchers.IO) { UsageStatsStore(applicationContext).recordDayActive() }
            }
            val minTransfer = smsMinTransfer()
            while (isActive) {
                pruneSmsQueueAgainstKnownBalance()
                val item = synchronized(smsPendingLock) { smsPendingQueue.firstOrNull() } ?: break
                val knownBal = SecurePrefs(applicationContext).lastParsedBalancePlain.toBigDecimalOrNull()
                val dialAmount = clampToWallet(
                    item.amount,
                    knownBal,
                )
                if (dialAmount <= BigDecimal.ZERO) {
                    Log.w(
                        TAG,
                        "smsTransferWorker: skip dial amount=${item.amount} knownBalance=$knownBal — drop queue item"
                    )
                    dropSmsQueueItem(item, reason = "balance too low")
                    postNotificationUpdate(
                        getString(
                            R.string.notify_status_sms_amount_skipped,
                            item.amount.toPlainString(),
                        )
                    )
                    continue
                }
                if (dialAmount < item.amount) {
                    Log.i(
                        TAG,
                        "smsTransferWorker: cap amount ${item.amount} → $dialAmount (wallet=$knownBal)"
                    )
                    synchronized(smsPendingLock) {
                        val head = smsPendingQueue.firstOrNull()
                        if (head != null && head.enqueuedAtMs == item.enqueuedAtMs) {
                            smsPendingQueue.removeFirst()
                            smsPendingQueue.addFirst(head.copy(amount = dialAmount))
                            persistSmsPendingLocked()
                        }
                    }
                }
                val ut = UssdPinBridge.ussdTimings
                var outcome = TransferOutcome.TransientFailure
                var liveItem = item.copy(amount = dialAmount)
                // Mark busy before dialing so late SMS append as FIFO instead of summing into this item.
                ussdSessionMutex.withLock {
                    broadcastUssdBusy(true)
                    try {
                        // Re-read head after coalesce / any last-moment sum under the lock.
                        liveItem = synchronized(smsPendingLock) {
                            val head = smsPendingQueue.firstOrNull() ?: return@synchronized liveItem
                            val capped = clampToWallet(
                                    head.amount,
                                    SecurePrefs(applicationContext).lastParsedBalancePlain
                                        .toBigDecimalOrNull(),
                                ).takeIf { it > BigDecimal.ZERO } ?: head.amount
                            val updated = if (capped < head.amount) {
                                head.copy(amount = capped).also {
                                    smsPendingQueue.removeFirst()
                                    smsPendingQueue.addFirst(it)
                                }
                            } else {
                                head
                            }
                            updated.attempts = updated.attempts + 1
                            persistSmsPendingLocked()
                            updated
                        }
                        val attempt = liveItem.attempts
                        val amountToSend = liveItem.amount
                        smsInFlightAmount = amountToSend
                        Log.i(
                            TAG,
                            "smsTransferWorker: attempt=$attempt amount=$amountToSend " +
                                "tixraac=${liveItem.tixraacId} queue=${smsPendingQueue.size} " +
                                "sinceQueued=${System.currentTimeMillis() - liveItem.enqueuedAtMs}ms"
                        )
                        postNotificationUpdate(
                            getString(
                                R.string.notify_status_sms_retry,
                                amountToSend.toPlainString(),
                                attempt.toString(),
                            )
                        )
                        UssdPinBridge.abortSession()
                        UssdPinBridge.abortReadUssdTextCapture()
                        val cleanupStart = android.os.SystemClock.elapsedRealtime()
                        val hadOverlay = UssdAccessibilityService.hasLingeringOverlay(applicationContext)
                        // Nothing on screen → dial at once; only clean up a dialog that is really there.
                        if (hadOverlay) {
                            UssdAccessibilityService.recoverStaleUssdSession(
                                applicationContext,
                                backPresses = 2,
                                gapMs = 200L,
                            )
                        }
                        Log.d(
                            TAG,
                            "smsTransferWorker: pre-dial cleanup took " +
                                "${android.os.SystemClock.elapsedRealtime() - cleanupStart}ms"
                        )
                        // recoverStaleUssdSession already confirmed/cleared any lingering dialog above —
                        // settle for the window transition only when one was actually dismissed.
                        if (hadOverlay) delay(150L)
                        currentTransferTix = liveItem.tixraacId?.let { "Tixraac $it" }.orEmpty()
                        outcome = executeTransfer(
                            prefs = prefs,
                            subId = prefs.subscriptionId,
                            pendingTransferAmount = amountToSend,
                            skipTelesomSlshMinimum = true,
                            opener = openerLine(prefs),
                            balanceResultsSize = 0,
                            ut = ut,
                            // Already dismissed + waited it out a few lines above — dialing now.
                            skipPreDismiss = true,
                            retryable = true,
                        )
                    } catch (t: Throwable) {
                        Log.e(TAG, "smsTransferWorker: attempt failed", t)
                        logActivityError(
                            stage = ActivityLogFormatter.Stage.SMS_TRANSFER,
                            rawDetail = t.message?.trim().orEmpty().ifBlank { t.javaClass.simpleName },
                            subId = prefs.subscriptionId,
                        )
                        outcome = TransferOutcome.TransientFailure
                    } finally {
                        currentTransferTix = ""
                        UssdPinBridge.abortSession()
                        UssdPinBridge.clearSendMoneySessionHints()
                        UssdPinBridge.abortReadUssdTextCapture()
                        broadcastUssdBusy(false)
                    }
                }

                when (outcome) {
                    TransferOutcome.Success -> {
                        // enqueuedAtMs ≈ deposit SMS arrival (queued within ~0.1s of it).
                        val speedMs = System.currentTimeMillis() - liveItem.enqueuedAtMs
                        DailySummaryStore(applicationContext).recordSpeed(speedMs)
                        Log.i(TAG, "smsTransferWorker: SMS → sent in ${speedMs}ms")
                        scope.launch { com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged() }
                        dropSmsQueueItem(liveItem, reason = "success")
                        Log.i(
                            TAG,
                            "smsTransferWorker: success amount=${liveItem.amount} remaining=${smsPendingQueue.size}"
                        )
                        armTransferSmsConfirmation(liveItem.amount)
                        postNotificationUpdate(getString(R.string.notify_text_sms_listener))
                        // Receipt SMS (`ku shubtey … Hadhaagaagu waa $x`) often lands while the
                        // dialer/USSD UI is still closing — re-read inbox so Last balance updates.
                        SmsListenHelper.scheduleBalanceReceiptReread(
                            applicationContext,
                            reason = "after SMS transfer success",
                        )
                        continue
                    }
                    TransferOutcome.Unconfirmed -> {
                        // Idempotency: this deposit may already have been sent. Drop it from the
                        // queue (its Tixraac stays "seen") so it is never dialed a second time.
                        dropSmsQueueItem(liveItem, reason = "unconfirmed — not retried")
                        continue
                    }
                    TransferOutcome.InsufficientFunds -> {
                        val reportedBal = SecurePrefs(applicationContext).lastParsedBalancePlain
                            .toBigDecimalOrNull()
                        val capped = clampToWallet(liveItem.amount, reportedBal)
                        if (capped > BigDecimal.ZERO && capped < liveItem.amount) {
                            Log.w(
                                TAG,
                                "smsTransferWorker: insufficient for ${liveItem.amount} — " +
                                    "retry once with capped=$capped (carrier wallet=$reportedBal)"
                            )
                            synchronized(smsPendingLock) {
                                val head = smsPendingQueue.firstOrNull()
                                if (head != null) {
                                    smsPendingQueue.removeFirst()
                                    smsPendingQueue.addFirst(
                                        head.copy(
                                            amount = capped,
                                            attempts = 0,
                                        )
                                    )
                                    persistSmsPendingLocked()
                                }
                            }
                            postNotificationUpdate(
                                getString(
                                    R.string.notify_status_sms_retry,
                                    capped.toPlainString(),
                                    "1",
                                )
                            )
                            delay(800L)
                            continue
                        }
                        Log.w(
                            TAG,
                            "smsTransferWorker: insufficient funds for amount=${liveItem.amount} — drop (no more retries)"
                        )
                        dropSmsQueueItem(liveItem, reason = "insufficient funds")
                        // C: Somtel says the money is not there — read the real balance for Last balance.
                        val left = quickBalanceCheck(prefs, prefs.subscriptionId)
                        // Part of the money was taken meanwhile (e.g. a sale out of the same wallet):
                        // send what is really there now instead of waiting for the next deposit.
                        if (left != null && left >= smsMinTransfer() &&
                            synchronized(smsPendingLock) { smsPendingQueue.isEmpty() }
                        ) {
                            Log.i(TAG, "smsTransferWorker: wallet still has $left after insufficient — send it now")
                            enqueueSmsTransfer(left, tixraacId = null)
                            continue
                        }
                        postNotificationUpdate(
                            getString(
                                R.string.notify_status_sms_insufficient,
                                liveItem.amount.toPlainString(),
                            )
                        )
                        continue
                    }
                    TransferOutcome.TransientFailure -> {
                        synchronized(smsPendingLock) {
                            persistSmsPendingLocked()
                        }
                        // No background re-dial of the same transfer: read the balance first. If the
                        // money already left (or never arrived) do not send it again; otherwise send
                        // what the wallet really holds, right away.
                        val wallet = if (liveItem.attempts < 3) quickBalanceCheck(prefs, prefs.subscriptionId) else null
                        if (wallet != null) {
                            val min = smsMinTransfer()
                            val send = clampToWallet(liveItem.amount, wallet)
                            if (wallet < min || send < min) {
                                Log.w(
                                    TAG,
                                    "smsTransferWorker: after failure wallet=$wallet < min $min — " +
                                        "drop amount=${liveItem.amount} (already sent or no money)"
                                )
                                dropSmsQueueItem(liveItem, reason = "balance below minimum after failure")
                                // Given up after failed attempts: counted as one failed transfer.
                                UsageStatsStore(applicationContext).recordTransferFailed()
                                scope.launch { com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged() }
                                continue
                            }
                            synchronized(smsPendingLock) {
                                val head = smsPendingQueue.firstOrNull()
                                if (head != null && head.enqueuedAtMs == liveItem.enqueuedAtMs && send < head.amount) {
                                    smsPendingQueue.removeFirst()
                                    smsPendingQueue.addFirst(head.copy(amount = send))
                                    persistSmsPendingLocked()
                                }
                            }
                            Log.i(TAG, "smsTransferWorker: after failure wallet=$wallet — retry now with $send")
                            continue
                        }
                        runCatching {
                            UssdAccessibilityService.recoverStaleUssdSession(
                                applicationContext,
                                backPresses = 2,
                                gapMs = 250L,
                            )
                        }
                        val backoff = smsRetryBackoffMs(liveItem.attempts, ut.carrierFailureBackoffMs)
                        Log.w(
                            TAG,
                            "smsTransferWorker: failed amount=${liveItem.amount} attempt=${liveItem.attempts} — retry in ${backoff}ms"
                        )
                        postNotificationUpdate(
                            getString(
                                R.string.notify_status_sms_retry_wait,
                                liveItem.amount.toPlainString(),
                                (backoff / 1000L).toString(),
                            )
                        )
                        delay(backoff)
                    }
                }
            }
        }
    }

    @Volatile private var smsInFlightAmount: BigDecimal? = null
    @Volatile private var lastEeBounceAmount: BigDecimal? = null
    @Volatile private var lastEeBounceAtMs = 0L
    @Volatile private var lastInsufficientAmount: BigDecimal? = null
    @Volatile private var lastInsufficientAtMs = 0L

    /**
     * A: money-out (EE) SMS for [amount] — the deposit bounced back. A transfer for it still waiting in
     * the queue would only fail "insufficient", so remove it (or take the amount off a merged one).
     * If the transfer is already being dialed it can't be stopped; remember the bounce so it is not
     * counted twice (B).
     */
    private fun cancelQueuedTransferForBounce(amount: BigDecimal) {
        lastEeBounceAmount = amount
        lastEeBounceAtMs = System.currentTimeMillis()
        synchronized(smsPendingLock) {
            val inFlight = ussdSessionMutex.isLocked && smsInFlightAmount != null
            // Newest first; skip the head while it is being dialed.
            val items = smsPendingQueue.toMutableList()
            for (i in items.indices.reversed()) {
                if (i == 0 && inFlight) continue
                val item = items[i]
                if (item.attempts != 0) continue
                val changed = when {
                    item.amount.compareTo(amount) == 0 -> {
                        items.removeAt(i)
                        Log.w(TAG, "bounce: removed queued transfer amount=$amount tixraac=${item.tixraacId}")
                        true
                    }
                    item.amount > amount -> {
                        items[i] = item.copy(amount = item.amount - amount)
                        Log.w(TAG, "bounce: queued transfer ${item.amount} → ${item.amount - amount}")
                        true
                    }
                    else -> false
                }
                if (changed) {
                    smsPendingQueue.clear()
                    smsPendingQueue.addAll(items)
                    persistSmsPendingLocked()
                    return
                }
            }
        }
        Log.i(TAG, "bounce: no waiting transfer for $amount (already dialing or none)")
    }

    /**
     * One balance USSD only (no transfer): after a transfer failed past the PIN we must know whether the
     * money left before sending again. Updates Last balance. null when the balance could not be read.
     */
    private suspend fun quickBalanceCheck(prefs: SecurePrefs, subId: Int): BigDecimal? {
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
        return ussdSessionMutex.withLock {
            broadcastUssdBusy(true)
            try {
                UssdAccessibilityService.dismissUntilClear(applicationContext, timeoutMs = 1_500L)
                val results = BalanceUssdInteractive.runUntilBalanceParsed(
                    this@BalanceMonitorService,
                    UssdExecutor(this, subId),
                    prefs.activeBalanceSteps,
                    prefs.pin,
                    prefs.recipientMsisdn,
                    prefs.stepDelayMs,
                    onEachStep = null,
                )
                val combined = results.joinToString("\n") { r ->
                    when (r) {
                        is UssdResult.Message -> r.text
                        is UssdResult.Failure -> "FAIL:${r.code}:${r.message}"
                    }
                }
                val bal = parseBalanceFromUssdResults(results, combined)
                closeFlowBalanceScreen(prefs, prefs.activeFlow?.takeIf { it.hasOwnBalanceCheck })
                UssdAccessibilityService.dismissUntilClear(applicationContext, timeoutMs = 1_500L)
                if (bal != null) broadcastParsedBalance(bal)
                Log.i(TAG, "quickBalanceCheck: balance=$bal")
                bal
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.w(TAG, "quickBalanceCheck failed: ${t.message}")
                null
            } finally {
                UssdPinBridge.abortSession()
                UssdPinBridge.abortReadUssdTextCapture()
                broadcastUssdBusy(false)
            }
        }
    }

    private fun dropSmsQueueItem(item: SmsPendingTransferStore.Item, reason: String) {
        synchronized(smsPendingLock) {
            fun sameItem(x: SmsPendingTransferStore.Item): Boolean {
                if (!item.tixraacId.isNullOrBlank() && !x.tixraacId.isNullOrBlank()) {
                    if (x.tixraacId == item.tixraacId) return true
                    // Merged ids "a+b" vs live item reference
                    if (queueItemHasTixraac(x, item.tixraacId!!) ||
                        queueItemHasTixraac(item, x.tixraacId!!)
                    ) {
                        return true
                    }
                }
                return x.enqueuedAtMs == item.enqueuedAtMs &&
                    x.amount.compareTo(item.amount) == 0
            }
            if (smsPendingQueue.isNotEmpty() && sameItem(smsPendingQueue.first())) {
                smsPendingQueue.removeFirst()
            } else {
                val iter = smsPendingQueue.iterator()
                while (iter.hasNext()) {
                    if (sameItem(iter.next())) {
                        iter.remove()
                        break
                    }
                }
            }
            persistSmsPendingLocked()
            Log.i(
                TAG,
                "dropSmsQueueItem: reason=$reason amount=${item.amount} tixraac=${item.tixraacId} " +
                    "remaining=${smsPendingQueue.size}"
            )
        }
    }

    /**
     * SMS mode only (auto mode re-checks the balance every cycle anyway). Oct 20: phone transfers
     * went "not confirmed" when Telesom's last screen was slow; if the money did not actually move
     * it sat in the wallet until the user restarted the monitor (the startup balance check swept it).
     * Now, once [UNCONFIRMED_SMS_WINDOW_MS] passes without the 898 receipt, do the same *800#
     * check and sweep: by then Telesom has finished, so the balance shows what is really left —
     * a transfer that went through is not in it and is never sent again.
     */
    private fun scheduleUnconfirmedBalanceCheck() {
        if (!SecurePrefs(this).smsTriggerEnabled) return
        unconfirmedReceiptOutstanding = true
        // Already waiting: it reads the newest deadline. (Its own sweep can land here — never cancel it.)
        if (unconfirmedBalanceCheckJob?.isActive == true) return
        unconfirmedBalanceCheckJob = scope.launch(Dispatchers.Default) {
            while (isActive && unconfirmedReceiptOutstanding) {
                while (isActive && unconfirmedReceiptOutstanding &&
                    System.currentTimeMillis() < transferSmsConfirmDeadlineMs
                ) {
                    delay(2_000L)
                }
                if (!unconfirmedReceiptOutstanding) break
                // Let queued deposits go first; they hold the USSD session anyway.
                while (isActive && (smsTransferJob?.isActive == true || smsStartupJob?.isActive == true)) {
                    delay(2_000L)
                }
                if (!unconfirmedReceiptOutstanding) break
                val live = SecurePrefs(applicationContext)
                if (!live.smsTriggerEnabled || !live.mayRunAutomation || !smsListeningReady) break
                unconfirmedReceiptOutstanding = false
                transferSmsConfirmPending = false
                Log.w(TAG, "No 898 receipt for the unconfirmed transfer — checking balance to sweep what is left")
                var outcome = SmsStartupOutcome.ParseFailed
                for (attempt in 1..MAX_UNCONFIRMED_CHECK_ATTEMPTS) {
                    outcome = try {
                        runSmsStartupBalance(live, live.subscriptionId)
                    } catch (t: Throwable) {
                        Log.e(TAG, "unconfirmed balance check failed attempt=$attempt", t)
                        SmsStartupOutcome.ParseFailed
                    }
                    if (outcome != SmsStartupOutcome.ParseFailed) break
                    delay(smsStartupRetryWaitMs(live))
                }
                Log.i(TAG, "unconfirmed balance check done outcome=$outcome")
                // A sweep that again went unconfirmed set unconfirmedReceiptOutstanding → loop waits again.
            }
        }
    }

    private fun armTransferSmsConfirmation(amount: java.math.BigDecimal, unconfirmed: Boolean = false) {
        val windowMs = if (unconfirmed) UNCONFIRMED_SMS_WINDOW_MS else 35_000L
        transferSmsConfirmDeadlineMs = System.currentTimeMillis() + windowMs
        transferSmsConfirmAmount = amount
        transferSmsConfirmPending = unconfirmed
        Log.i(TAG, "SMS confirmation window armed for $$amount (${windowMs / 1000}s, unconfirmed=$unconfirmed)")
    }

    private fun smsRetryBackoffMs(attempt: Int, carrierBackoff: Long): Long {
        val base = maxOf(3_000L, carrierBackoff)
        val exp = (base * (1L shl (attempt - 1).coerceIn(0, 4))).coerceAtMost(60_000L)
        return if (attempt >= SMS_RETRY_SOFT_CAP) maxOf(exp, 120_000L) else exp
    }

    private enum class TransferOutcome {
        Success,
        InsufficientFunds,
        TransientFailure,
        /** Haa may have gone through but Telesom never confirmed — never retried; SMS decides. */
        Unconfirmed,
    }

    /** Parse remaining wallet from any USSD step in the send chain (not only the last message). */
    private fun balanceFromTransferResults(results: List<UssdResult>): BigDecimal? {
        SecurePrefs(this).activeFlow?.takeIf { it.hasOwnBalanceCheck }?.let { flow ->
            for (r in results.asReversed().filterIsInstance<UssdResult.Message>()) {
                flow.readBalance(r.text)?.let { return it }
            }
        }
        for (r in results.asReversed().filterIsInstance<UssdResult.Message>()) {
            val text = r.text.trim()
            if (text.isBlank() || text.equals("OK", ignoreCase = true)) continue
            // Only a real receipt carries the wallet balance. Menus ("1. Itus hadhaaga / 2. …")
            // and the Ma hubtaa prompt must never be read as a balance.
            val low = text.lowercase()
            val isReceipt = low.contains("shub") || low.contains("dirtay") || SendMoneyUssdInteractive.isInsufficientBalanceMessage(low)
            if (!isReceipt || BalanceParser.looksLikeZaadPostPinServiceMenu(text) ||
                low.contains("hubtaa")
            ) {
                continue
            }
            SmsDepositParser.parseBankDepositReceipt(text)?.balanceAfter?.let { return it }
            SmsDepositParser.parseBalanceAfterOnly(text)?.let { return it }
        }
        return null
    }

    /**
     * Refresh dashboard Last balance after a successful transfer (AUTO or SMS mode).
     * Uses USSD receipt text when present; otherwise wallet − transfer amount; then polls 898 SMS.
     */
    private fun applyLastBalanceAfterSuccessfulTransfer(
        results: List<UssdResult>,
        pendingTransferAmount: BigDecimal,
    ) {
        var newBal = balanceFromTransferResults(results)
        val fromReceipt = newBal != null
        if (newBal == null) {
            val before = SecurePrefs(this).lastParsedBalancePlain.toBigDecimalOrNull()
            if (before != null && before >= pendingTransferAmount) {
                newBal = before.subtract(pendingTransferAmount).max(BigDecimal.ZERO)
                Log.i(
                    TAG,
                    "executeTransfer: Last balance=$newBal estimated ($before − $pendingTransferAmount)"
                )
            }
        } else {
            Log.i(TAG, "executeTransfer: Last balance=$newBal from transfer USSD receipt")
        }
        if (newBal != null && newBal >= BigDecimal.ZERO) {
            broadcastParsedBalance(newBal)
        }
        // Flow with its own balance check: money still left on the last screen → send again right away
        // (next cycle re-checks the balance first) instead of waiting the full loop interval.
        val flow = SecurePrefs(this).activeFlow?.takeIf { it.hasOwnBalanceCheck }
        if (flow != null && newBal != null && newBal >= flow.effectiveMinTransfer) {
            Log.i(TAG, "executeTransfer: balance $newBal ≥ ${flow.effectiveMinTransfer} on last screen — send again soon")
            resendSoonRequested = true
        }
        val prefsNow = SecurePrefs(this)
        val minNow = flow?.effectiveMinTransfer ?: smsMinTransfer()
        if (fromReceipt && newBal != null && newBal >= minNow && !prefsNow.smsTriggerEnabled) {
            Log.i(TAG, "executeTransfer: receipt balance $newBal ≥ $minNow — transfer again now (no balance check)")
            directTransferBalance = newBal
        } else {
            directTransferBalance = null
        }
        SmsListenHelper.scheduleBalanceReceiptReread(
            applicationContext,
            reason = "after transfer success",
        )
    }

    /** @return outcome of the transfer USSD chain. */
    private suspend fun executeTransfer(
        prefs: SecurePrefs,
        subId: Int,
        pendingTransferAmount: BigDecimal,
        skipTelesomSlshMinimum: Boolean,
        opener: String,
        balanceResultsSize: Int,
        ut: UssdRuntimeTimings,
        /**
         * Caller already dismissed any stale USSD overlay and waited it out (e.g. the SMS
         * transfer worker, right before this call) — skip doing it again so an SMS-triggered
         * transfer dials immediately instead of paying the dismiss/settle delay twice.
         */
        skipPreDismiss: Boolean = false,
        /** SMS queue will retry this deposit: a failed attempt is logged as an error, not a failed transfer. */
        retryable: Boolean = false,
    ): TransferOutcome {
        val pin = prefs.pin
        val recipient = prefs.activeRecipient
        val executor = UssdExecutor(this, subId)
        val toPhone = prefs.transferMethod == SecurePrefs.TransferMethod.PHONE
        val flow = prefs.activeFlow
        val flowName = flow?.name
        // A receipt SMS older than this cannot belong to this transfer.
        val dialStartedAtMs = System.currentTimeMillis()
        val walletHint = prefs.lastParsedBalancePlain.toBigDecimalOrNull()
        val sendAmount = clampToWallet(
            pendingTransferAmount,
            walletHint,
        )
        if (sendAmount <= BigDecimal.ZERO) {
            Log.w(
                TAG,
                "executeTransfer: amount $pendingTransferAmount exceeds wallet $walletHint — skip"
            )
            return TransferOutcome.InsufficientFunds
        }
        prefs.activeTransferProblem?.let { problem ->
            // Placeholder "xxxxxxx" recipient, missing PIN2, or a flow deleted on the portal —
            // never dial it; nothing is sent.
            Log.w(TAG, "executeTransfer: transfer method not ready (${prefs.transferMethod}) — not dialing")
            postNotificationUpdate(getString(problem))
            logActivityError(
                stage = ActivityLogFormatter.Stage.SEND_MONEY,
                rawDetail = getString(problem),
                subId = subId,
            )
            return TransferOutcome.TransientFailure
        }
        if (sendAmount < pendingTransferAmount) {
            Log.i(
                TAG,
                "executeTransfer: cap send $pendingTransferAmount → $sendAmount (wallet=$walletHint)"
            )
        }
        val sendSteps = PlaceholderUssd.expandSendStepsWithAutoPin(
            prefs.activeSendMoneySteps,
            pin,
            recipient,
            sendAmount,
            prefs.activeTransferPin2
        )
        UssdPinBridge.setSendChainPreferredAmountDigits(
            PlaceholderUssd.formatSendAmountPlaceholder(sendAmount)
        )
        UssdPinBridge.setSendChainBankPinDigits(
            prefs.activeTransferPin2.filter { it.isDigit() }.takeIf { it.isNotEmpty() }
        )
        if (sendSteps.isEmpty()) {
            Log.w(TAG, "executeTransfer: no send steps")
            return TransferOutcome.TransientFailure
        }
        val firstSendForDismiss = sendSteps.firstOrNull()?.trim().orEmpty()
        if (!skipPreDismiss &&
            firstSendForDismiss.isNotEmpty() &&
            (
                PlaceholderUssd.isAxPopupPinSendOpener(firstSendForDismiss) ||
                    skipTelesomSlshMinimum
                )
        ) {
            Log.d(TAG, "executeTransfer: clear lingering USSD overlay before transfer")
            // Close the balance dialog as soon as it goes (checked every 100 ms), then dial. Same
            // settle as the SMS transfer worker: 150 ms, and only when a dialog was really open.
            // The send chain still waits for the carrier line itself (awaitUssdLineFree).
            val handoffStart = android.os.SystemClock.elapsedRealtime()
            val hadOverlay = UssdAccessibilityService.hasLingeringOverlay(applicationContext)
            if (hadOverlay) {
                val cleared = UssdAccessibilityService.dismissUntilClear(
                    applicationContext,
                    timeoutMs = HANDOFF_DISMISS_TIMEOUT_MS,
                    gapMs = HANDOFF_DISMISS_GAP_MS,
                )
                if (!cleared) {
                    // Stubborn dialog: the full recovery (BACK presses) and the old settle.
                    UssdAccessibilityService.recoverStaleUssdSession(applicationContext)
                    delay(ut.dismissBeforeTransferMs)
                } else {
                    delay(HANDOFF_SETTLE_MS)
                }
            }
            Log.d(
                TAG,
                "executeTransfer: balance→transfer handoff " +
                    "${android.os.SystemClock.elapsedRealtime() - handoffStart}ms (dialog open=$hadOverlay)"
            )
        }
        postNotificationUpdate(getString(R.string.notify_status_sending))
        val sendOpener = sendSteps.firstOrNull().orEmpty()
        val firstSendTrimmed = sendSteps.firstOrNull()?.trim().orEmpty()
        val assumeAxMenuFollowUps = skipTelesomSlshMinimum &&
            firstSendTrimmed.isNotEmpty() &&
            !PlaceholderUssd.isAxPopupPinSendOpener(firstSendTrimmed) &&
            SendMoneyUssdInteractive.isBareInSessionSendStep(firstSendTrimmed)
        try {
            val sendOutcome = SendMoneyUssdInteractive.runSendChain(
                this@BalanceMonitorService,
                executor,
                sendSteps,
                prefs,
                initialStepIndex = balanceResultsSize,
                onEachStep = null,
                assumeAccessibilityMenuFollowUps = assumeAxMenuFollowUps,
                flowRules = flow?.rules(),
            )
            ActivityLogFormatter.extractReceiptTix(sendOutcome.results)?.let { tix ->
                currentTransferTix = listOf(currentTransferTix, "Tix $tix").filter { it.isNotBlank() }
                    .joinToString(" · ")
            }
            if (sendOutcome.insufficientFunds) {
                val lastMsg = sendOutcome.results.filterIsInstance<UssdResult.Message>().lastOrNull()?.text
                val reportedBal = lastMsg?.let {
                    SendMoneyUssdInteractive.parseBalanceFromInsufficientMessage(it)
                }
                if (reportedBal != null && reportedBal >= BigDecimal.ZERO) {
                    broadcastParsedBalance(reportedBal)
                    Log.i(TAG, "executeTransfer: insufficient — updated Last balance=$reportedBal")
                }
                // B: the money-out (EE) SMS for this deposit already counted the bounce.
                val ee = lastEeBounceAmount
                if (ee != null && ee.compareTo(sendAmount) == 0 &&
                    System.currentTimeMillis() - lastEeBounceAtMs < BOUNCE_PAIR_WINDOW_MS
                ) {
                    lastEeBounceAmount = null
                    Log.i(TAG, "executeTransfer: insufficient after EE bounce — not counted twice")
                } else {
                    UsageStatsStore(applicationContext).recordTransferBounced()
                    lastInsufficientAmount = sendAmount
                    lastInsufficientAtMs = System.currentTimeMillis()
                }
                scope.launch {
                    com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged()
                }
                logTransferActivity(
                    transferred = false,
                    amount = sendAmount,
                    display = ActivityLogFormatter.transferInsufficient(
                        this@BalanceMonitorService,
                        PlaceholderUssd.formatSendAmountPlaceholder(sendAmount),
                        activitySimLabel(subId),
                        lastMsg?.replace('\n', ' ')?.trim().orEmpty(),
                        ussdCycle = balanceResultsSize + sendOutcome.results.size.coerceAtLeast(1),
                    ),
                    subId = subId,
                )
                Log.w(
                    TAG,
                    "executeTransfer: insufficient funds amount=$sendAmount " +
                        "last=${lastMsg?.take(80)?.replace('\n', ' ')?.let(ActivityLogFormatter::maskPersonalData)}"
                )
                // Close the "not enough balance … OK" dialog (Somtel leaves it up until OK is pressed).
                if (UssdAccessibilityService.isEnabled(applicationContext)) {
                    val cleared = UssdAccessibilityService.dismissUntilClear(applicationContext)
                    Log.i(TAG, "executeTransfer: insufficient dialog dismissed=$cleared")
                }
                // The wallet holds less than we thought (exchanges or other sends spent it), so the
                // stored Last balance is stale. Reset it; the next balance read or deposit SMS sets it again.
                broadcastParsedBalance(BigDecimal.ZERO)
                Log.w(TAG, "executeTransfer: Last balance reset to 0 after insufficient-funds reply")
                return TransferOutcome.InsufficientFunds
            }
            if (sendOutcome.confirmationUnknown) {
                // Haa reached the carrier prompt but no receipt came back: the money may have moved.
                // Never log success and never retry — the 898 SMS confirms it (see handleSmsBalanceHint).
                val pendingId = logTransferActivity(
                    transferred = false,
                    amount = sendAmount,
                    display = ActivityLogFormatter.transferUnconfirmed(
                        this@BalanceMonitorService,
                        PlaceholderUssd.formatSendAmountPlaceholder(sendAmount),
                        toPhone = toPhone,
                        flowName = flowName,
                    ),
                    subId = subId,
                    pendingConfirmation = true,
                )
                // Before expectReceiptSms: an early receipt resolves this right away.
                DailySummaryStore(applicationContext).recordUnconfirmed()
                val confirmedAlready = expectReceiptSms(
                    sendAmount,
                    pendingEntryId = pendingId,
                    toPhone = toPhone,
                    flowName = flowName,
                    dialStartedAtMs = dialStartedAtMs,
                    subId = subId,
                )
                if (confirmedAlready) {
                    postNotificationUpdate(
                        getString(R.string.notify_status_sms_confirmed, sendAmount.toPlainString())
                    )
                } else {
                    armTransferSmsConfirmation(sendAmount, unconfirmed = true)
                    scheduleUnconfirmedBalanceCheck()
                    postNotificationUpdate(
                        getString(R.string.notify_status_transfer_unconfirmed, sendAmount.toPlainString())
                    )
                }
                Log.w(TAG, "executeTransfer: amount=$sendAmount not confirmed — not retried, waiting for 898 SMS")
                return TransferOutcome.Unconfirmed
            }
            if (sendOutcome.transferSucceeded) {
                // If the user stopped/cancelled the monitor while the chain was running,
                // do not record transfer stats on a now-obsolete execution.
                if (!coroutineContext.isActive) return TransferOutcome.TransientFailure
                applyLastBalanceAfterSuccessfulTransfer(sendOutcome.results, sendAmount)
                // Stats off the transfer path — the next queued transfer may dial meanwhile.
                scope.launch(Dispatchers.IO) {
                    UsageStatsStore(applicationContext).recordTransferSuccess(sendAmount)
                    com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged()
                }
                // Flow success message: who received it (name, merchant / phone number) and its Tix.
                val receipt = flow?.let { f ->
                    sendOutcome.results.asReversed()
                        .firstNotNullOfOrNull { f.parseReceipt((it as? UssdResult.Message)?.text) }
                }
                if (flow != null) {
                    currentTransferTo = flow.destinationLabel(receipt, prefs.flowRecipient(flow.key))
                    receipt?.txn?.let { addTransferTix(it) }
                }
                val successEntryId = logTransferActivity(
                    transferred = true,
                    amount = sendAmount,
                    display = ActivityLogFormatter.transferSuccess(
                        this@BalanceMonitorService,
                        PlaceholderUssd.formatSendAmountPlaceholder(sendAmount),
                        activitySimLabel(subId),
                        toPhone = toPhone,
                        flowName = flowName,
                    ),
                    subId = subId,
                )
                currentTransferTo = ""
                // No name on screen: the receipt SMS that follows may still fill it in.
                if (flow != null && receipt?.name == null) {
                    lastFlowTransferEntry = successEntryId to System.currentTimeMillis()
                }
                // Its own 898 receipt must be consumed by this transfer, not by an unconfirmed one.
                expectReceiptSms(
                    sendAmount,
                    pendingEntryId = null,
                    toPhone = toPhone,
                    flowName = flowName,
                    dialStartedAtMs = dialStartedAtMs,
                    subId = subId,
                )
                Log.i(TAG, "executeTransfer: transfer recorded amount=$sendAmount")
                return TransferOutcome.Success
            }
            val lastMsg = sendOutcome.results.filterIsInstance<UssdResult.Message>().lastOrNull()?.text
            // Reliability: if we didn't manage to confirm the post-PIN menu (or got empty captures),
            // clear the stale USSD state so the next retry can progress.
            Log.w(TAG, "executeTransfer: send chain not successful — recovering USSD before retry")
            UssdAccessibilityService.recoverStaleUssdSession(
                applicationContext,
                backPresses = 2,
                gapMs = 250L,
            )
            delay(ut.dismissBeforeTransferMs.coerceAtLeast(400L))
            if (retryable) {
                // Not final: the queue retries it. Counted once, only if it is finally given up.
                logActivityError(
                    stage = ActivityLogFormatter.Stage.SEND_MONEY,
                    rawDetail = lastMsg?.trim().orEmpty().ifBlank { "USSD session failed — retrying" },
                    subId = subId,
                )
                Log.w(TAG, "executeTransfer: attempt not successful amount=$sendAmount — will retry (not counted as failed)")
                return TransferOutcome.TransientFailure
            }
            UsageStatsStore(applicationContext).recordTransferFailed()
            scope.launch {
                com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged()
            }
            logTransferActivity(
                transferred = false,
                amount = sendAmount,
                display = ActivityLogFormatter.transferFailed(
                    this@BalanceMonitorService,
                    PlaceholderUssd.formatSendAmountPlaceholder(sendAmount),
                    activitySimLabel(subId),
                    sendOutcome.results,
                    ussdCycle = balanceResultsSize + sendOutcome.results.size.coerceAtLeast(1),
                ),
                subId = subId,
            )
            Log.w(
                TAG,
                "executeTransfer: not successful amount=$sendAmount " +
                    "last=${lastMsg?.take(80)?.replace('\n', ' ')?.let(ActivityLogFormatter::maskPersonalData)}"
            )
            return TransferOutcome.TransientFailure
        } catch (_: SecurityException) {
            postNotificationUpdate(getString(R.string.notify_status_denied))
            UsageStatsStore(applicationContext).recordTransferFailed()
            scope.launch {
                com.sarif.auto.domain.UssdStateObserver.emitTransferStatsChanged()
            }
            logTransferActivity(
                transferred = false,
                amount = sendAmount,
                display = ActivityLogFormatter.transferFailed(
                    this@BalanceMonitorService,
                    PlaceholderUssd.formatSendAmountPlaceholder(sendAmount),
                    activitySimLabel(subId),
                    listOf(
                        UssdResult.Failure(
                            UssdResult.FAILURE_USSD_LAUNCH,
                            "permission denied"
                        )
                    ),
                    ussdCycle = balanceResultsSize + 1,
                ),
                subId = subId,
            )
            recoverStaleUssdAfterMissedBalance(prefs, "transfer SecurityException")
            return TransferOutcome.TransientFailure
        } finally {
            if (prefs.useAccessibilityUssdPin &&
                UssdAccessibilityService.isEnabled(applicationContext)
            ) {
                Log.d(TAG, "executeTransfer: clear transfer receipt / final USSD without closing app")
                UssdAccessibilityService.dismissReceiptGently(applicationContext)
                UssdExecutor.markSessionEnded()
                // Receipt already closed (Cancel tapped) → no settle; the next transfer may dial now.
                if (UssdAccessibilityService.hasLingeringOverlay(applicationContext)) {
                    delay(ut.dismissAfterSkipTransferMs)
                }
            }
        }
    }

    private fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
    }

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        val wasCurrent = runningInstance === this
        if (wasCurrent) {
            runningInstance = null
            isServiceRunning = false
            lastAppliedMonitorConfigKey = null
            DeviceHeartbeat.stopLoop(applicationContext)
            MonitorAlerts.off(applicationContext)
        }
        smsListeningReady = false
        deferredPendingSmsBody = null
        smsStartupJob?.cancel()
        smsStartupJob = null
        stopSmsListening()
        if (wasCurrent) {
            broadcastUssdBusy(false)
        }
        UssdPinBridge.abortSession()
        mainHandler.removeCallbacks(smsKickRunnable)
        smsTransferJob?.cancel()
        smsTransferJob = null
        unconfirmedBalanceCheckJob?.cancel()
        unconfirmedBalanceCheckJob = null
        stopLoop()
        scope.cancel()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val BOUNCE_PAIR_WINDOW_MS = 120_000L
        /** Gap before the next send when the last screen still shows money (lets the USSD line clear). */
        private const val RESEND_SOON_MS = 4_000L
        /** Gap before sending the balance a success receipt showed (dialog close + carrier settle). */
        private const val DIRECT_TRANSFER_GAP_MS = 600L

        private const val TAG = "SarifAuto"

        @Volatile
        var isServiceRunning: Boolean = false

        /** True while a balance/transfer USSD session holds the mutex (auto or SMS mode). */
        val isUssdSessionBusy: Boolean
            get() = runningInstance?.ussdSessionBusy == true

        @Volatile
        private var runningInstance: BalanceMonitorService? = null

        /** A flow success message arrived by SMS — add its receiver to the last transfer's card. */
        fun onOutboundReceiptSms(body: String) {
            val svc = runningInstance ?: return
            svc.mainHandler.post { svc.resolveReceiptSmsOnce(body) }
        }

        fun onFlowReceiptSms(body: String) {
            val svc = runningInstance ?: return
            svc.mainHandler.post { svc.enrichFlowTransferFromSms(body) }
        }

        @Volatile
        private var lastAppliedMonitorConfigKey: String? = null

        /** Bumped so devices that created the channel as LOW importance get a visible default again. */
        private const val CHANNEL_ID = "sarif_balance_monitor_v3"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFY_SNIPPET_MAX = 220
        private const val BALANCE_FAIL_BACKOFF_CAP_MS = 60_000L
        /** Balance dialog → transfer dial: how often to check the dialog closed, how long to try, settle after. */
        private const val HANDOFF_DISMISS_GAP_MS = 100L
        private const val HANDOFF_DISMISS_TIMEOUT_MS = 1_500L
        private const val HANDOFF_SETTLE_MS = 150L
        /** A flow's receipt SMS later than this after the transfer is not used for its receiver. */
        private const val FLOW_RECEIPT_SMS_WINDOW_MS = 5 * 60_000L

        /** How long an unconfirmed transfer waits for Telesom's 898 receipt SMS. */
        private const val UNCONFIRMED_SMS_WINDOW_MS = 180_000L
        /** Balance reads tried after an unconfirmed transfer's window closes with no receipt. */
        private const val MAX_UNCONFIRMED_CHECK_ATTEMPTS = 3
        /** How long a late 898 receipt can still correct a "not confirmed" Activity entry. */
        private const val LATE_RECEIPT_WINDOW_MS = 6 * 60 * 60 * 1000L
        private const val MAX_AWAITING_RECEIPTS = 30
        /** How long an unmatched receipt waits for its transfer's USSD flow to finish. */
        private const val EARLY_RECEIPT_KEEP_MS = 10 * 60 * 1000L
        /** After this many carrier failures in a row, tell the user to check the SIM / menu. */
        private const val BALANCE_FAIL_ALERT_STREAK = 4
        const val EXTRA_PENDING_SMS_BODY = "pending_sms_body"
        /** Remember processed `Tixraac` ids so the same SMS is not re-queued from inbox. */
        private const val SMS_TIXRAAC_SEEN_MS = 24 * 60 * 60 * 1000L
        /** Trigger the transfer as soon as the balance is captured; still lets a same-tick split SMS sum first. */
        private const val SMS_SUM_COALESCE_MS = 0L
        /** After this many failures, wait ~2 minutes between retries so the modem can recover. */
        private const val SMS_RETRY_SOFT_CAP = 5
        /** Retries for attaching SMS broadcast / inbox listeners after first balance. */
        private const val SMS_LISTEN_ATTACH_MAX_ATTEMPTS = 5
        /** USSD balance attempts on SMS-mode startup before listening for deposit SMS anyway. */
        private const val MAX_SMS_STARTUP_BALANCE_ATTEMPTS = 8

        /** True while SMS-mode deposit handling is active (startup balance or listening). */
        fun isSmsDepositHandlingActive(): Boolean {
            val inst = runningInstance ?: return false
            if (!isServiceRunning) return false
            if (!SecurePrefs(inst).smsTriggerEnabled) return false
            return inst.smsListeningReady || inst.smsStartupJob?.isActive == true
        }

        /**
         * Re-read monitor mode from settings while the service is already running
         * (e.g. user switched AUTO ↔ SMS in Configure).
         */
        fun reconfigureFromSettings(context: Context) {
            if (!isServiceRunning) return
            val prefs = SecurePrefs(context.applicationContext)
            val key = "${prefs.smsTriggerEnabled}|${prefs.subscriptionId}"
            if (key == lastAppliedMonitorConfigKey) {
                Log.d(TAG, "reconfigureFromSettings: unchanged — skip restart")
                return
            }
            lastAppliedMonitorConfigKey = key
            val app = context.applicationContext
            val i = Intent(app, BalanceMonitorService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(i)
                } else {
                    @Suppress("DEPRECATION")
                    app.startService(i)
                }
                Log.i(TAG, "reconfigureFromSettings: requested mode refresh")
            } catch (e: Exception) {
                Log.w(TAG, "reconfigureFromSettings failed: ${e.message}")
            }
        }

        fun start(context: Context) {
            val i = Intent(context, BalanceMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                @Suppress("DEPRECATION")
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            // Flip the flag first so Home UI can show stopped before onDestroy runs.
            isServiceRunning = false
            context.stopService(Intent(context, BalanceMonitorService::class.java))
        }

        /** Stops the monitor and aborts any in-flight USSD inject/capture. */
        fun stopAutomation(context: Context) {
            // User stop / logout / invalid license: do not bring it back after a reboot.
            SecurePrefs(context).monitorShouldRun = false
            UssdPinBridge.abortSession()
            UssdPinBridge.clearSendMoneySessionHints()
            UssdPinBridge.abortReadUssdTextCapture()
            if (isServiceRunning || runningInstance != null) {
                Log.i(TAG, "stopAutomation: stopping balance monitor")
                stop(context)
            } else {
                isServiceRunning = false
            }
        }

        /** Called when a deposit SMS arrives while the monitor is running in SMS mode. */
        fun onSmsDepositCandidate(appContext: Context, body: String) {
            val svc = runningInstance
            if (svc == null || !isServiceRunning) {
                Log.d(TAG, "onSmsDepositCandidate: monitor not running — ignored")
                return
            }
            if (!SecurePrefs(appContext).smsTriggerEnabled) {
                Log.d(TAG, "onSmsDepositCandidate: AUTO mode — ignored")
                return
            }
            // Ahead of anything already queued on main: the deposit decides when the transfer dials.
            svc.mainHandler.postAtFrontOfQueue {
                svc.handleSmsDepositBody(body)
            }
        }

        /**
         * App self-update must wait while this is true: a USSD session, SMS startup check,
         * transfer worker, queued deposit or the post-transfer 898 receipt hold is in progress.
         */
        fun isBusyForUpdate(): Boolean {
            val svc = runningInstance ?: return false
            if (svc.ussdSessionBusy || svc.transferSmsConfirmPending) return true
            if (svc.smsStartupJob?.isActive == true || svc.smsTransferJob?.isActive == true) return true
            return synchronized(svc.smsPendingLock) { svc.smsPendingQueue.isNotEmpty() }
        }

        /**
         * Balance-only trusted SMS hint (e.g. `ku shubtey ... Hadhaagaagu waa $x`).
         * [body] is optional and used for Tixraac / body-hash dedupe and re-transfer.
         */
        fun onSmsBalanceHintCandidate(
            appContext: Context,
            balance: BigDecimal,
            body: String? = null,
        ) {
            if (balance < BigDecimal.ZERO) return
            val svc = runningInstance
            if (svc == null) {
                // Service may not be running; still keep dashboard Last balance fresh.
                SecurePrefs(appContext).lastParsedBalancePlain =
                    balance.stripTrailingZeros().toPlainString()
                return
            }
            svc.mainHandler.post {
                svc.handleSmsBalanceHint(balance, body)
            }
        }
    }
}
