package com.sarif.auto

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import android.telephony.SubscriptionManager

/**
 * Dual-path SMS listener for deposit short-code [SecurePrefs.SMS_TRIGGER_SENDER]:
 * 1) [Telephony.Sms.Intents.SMS_RECEIVED_ACTION] (manifest + dynamic)
 * 2) Inbox [ContentObserver] fallback (helps on OEMs that delay/drop the broadcast)
 *
 * Inbox reads retry on query/register errors so a transient failure does not drop a deposit.
 */
object SmsListenHelper {

    private const val TAG = "SarifSms"

    private const val INBOX_READ_MAX_ATTEMPTS = 4
    private const val INBOX_READ_RETRY_MS = 750L
    private val PARSE_RETRY_DELAYS_MS = longArrayOf(800L, 1_600L, 3_200L)
    /** Inbox reads only ever need the newest few rows (deposit parts, 222 copy, our receipt). */
    private const val INBOX_ROWS = 5

    private val lastHandledBodyHash = AtomicLong(0L)

    /** Last flow-channel deposit, to drop its copy from the flow's other channel. */
    private var lastFlowDepositSender: String? = null
    private var lastFlowDepositAmount: java.math.BigDecimal? = null
    private var lastFlowDepositAtMs = 0L
    private const val FLOW_DEPOSIT_COPY_WINDOW_MS = 120_000L

    /**
     * True when another channel already reported this same dollar amount in the last 2 minutes
     * (eDahab-USD + eDahab-SHL copies of one deposit). Two real deposits of the same amount that
     * close together are sent once — under-sending, never double-sending.
     */
    private fun isSameDepositFromOtherChannel(from: String, amount: java.math.BigDecimal): Boolean =
        synchronized(dedupeLock) {
            val now = System.currentTimeMillis()
            val copy = lastFlowDepositAmount?.compareTo(amount) == 0 &&
                !from.equals(lastFlowDepositSender, ignoreCase = true) &&
                now - lastFlowDepositAtMs < FLOW_DEPOSIT_COPY_WINDOW_MS
            if (copy) {
                Log.i(TAG, "flow deposit copy from=$from amount=$amount — already handled from $lastFlowDepositSender")
            } else {
                lastFlowDepositSender = from
                lastFlowDepositAmount = amount
                lastFlowDepositAtMs = now
            }
            copy
        }
    private val lastHandledTixraac = AtomicReference<String?>(null)
    private val lastHandledAtMs = AtomicLong(0L)
    /**
     * Inbox queries run here, never on the main thread: on a ~100k-SMS phone each read took ~1s
     * (Oct 26) and the main thread also types PINs and dials — reads queued behind a deposit SMS
     * delayed the transfer dial by 3s and the PIN by 6s.
     */
    private val inboxHandler: Handler by lazy {
        Handler(HandlerThread("sms-inbox").apply { start() }.looper)
    }

    /** The selected admin flow's channel senders; the built-in 898 / 222 only without a flow. */
    private fun isTriggerSender(context: Context, address: String?): Boolean {
        val flow = SecurePrefs(context.applicationContext).activeFlow
        return if (flow == null) SmsDepositParser.isTrustedSender(address) else flow.isReceiptSender(address)
    }

    /** Guards the check-and-set dedupe below — broadcasts arrive on main, inbox rows on [inboxHandler]. */
    private val dedupeLock = Any()

    /** Active inbox watcher while SMS mode is listening (for forced re-reads). */
    @Volatile
    private var activeInboxWatcher: InboxWatcher? = null

    fun hasSmsPermissions(context: Context): Boolean {
        val receive = ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
            PackageManager.PERMISSION_GRANTED
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED
        return receive && read
    }

    /** Cancel inbox re-read retries (AUTO mode, monitor stopped, or SMS listener detached). */
    fun cancelScheduledInboxRereads() {
        inboxHandler.removeCallbacksAndMessages(REREAD_TOKEN)
        inboxHandler.removeCallbacksAndMessages(BALANCE_REREAD_TOKEN)
    }

    /**
     * After a successful transfer in AUTO or SMS mode, poll the inbox for `ku shubtey … Hadhaagaagu`
     * receipts so Last balance matches the carrier SMS (same as SMS-mode post-transfer re-read).
     */
    fun scheduleBalanceReceiptReread(context: Context, reason: String) {
        val app = context.applicationContext
        if (!BalanceMonitorService.isServiceRunning) {
            Log.d(TAG, "scheduleBalanceReceiptReread skipped: monitor stopped ($reason)")
            return
        }
        if (!hasSmsPermissions(app)) {
            Log.d(TAG, "scheduleBalanceReceiptReread skipped: no SMS permissions ($reason)")
            return
        }
        Log.i(TAG, "scheduleBalanceReceiptReread: $reason")
        inboxHandler.removeCallbacksAndMessages(BALANCE_REREAD_TOKEN)
        for ((index, delayMs) in PARSE_RETRY_DELAYS_MS.withIndex()) {
            inboxHandler.postAtTime(
                {
                    Log.i(TAG, "balance receipt inbox read attempt=${index + 1} ($reason)")
                    scanTrustedInboxForBalanceHintsOnce(app)
                },
                BALANCE_REREAD_TOKEN,
                SystemClock.uptimeMillis() + delayMs,
            )
        }
    }

    /**
     * Deposit SMS should run transfers only when the user started the monitor in SMS mode.
     * Never auto-start the service from an incoming 898 message.
     */
    private fun mayHandleDepositSms(context: Context, source: String): Boolean {
        val prefs = SecurePrefs(context)
        if (!prefs.smsTriggerEnabled) {
            Log.d(TAG, "ignore ($source): SMS trigger mode off")
            return false
        }
        if (!BalanceMonitorService.isServiceRunning) {
            Log.d(TAG, "ignore ($source): monitor not running — tap Start on Home for SMS mode")
            return false
        }
        if (!BalanceMonitorService.isSmsDepositHandlingActive()) {
            Log.d(TAG, "ignore ($source): monitor not in SMS listen state")
            return false
        }
        return true
    }

    fun processIncomingSms(context: Context, address: String?, body: String?, source: String, detectedSubId: Int = -1) {
        val from = address?.trim().orEmpty()
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return

        val prefs = SecurePrefs(context)
        // Auto mode: SMS heads-up still steals focus from the USSD dialog. Push Suge back
        // so Accessibility keeps reading the carrier menu (not the 898 notification).
        if (BalanceMonitorService.isUssdSessionBusy) {
            Log.i(TAG, "USSD busy — re-yield after SMS heads-up from=$from ($source)")
            YieldFocusForUssd.yield()
        }
        // Outbound receipt ("… ayaad u dirtay …" / "ku shubtey") — lets a one-shot transfer that is
        // still waiting for its USSD reply finish as confirmed. Any mode, before the trigger gates.
        val flow = prefs.activeFlow
        val flowSmsWords = flow?.smsWords.orEmpty()
        // Trigger SMS from one of the flow's channels (e.g. eDahab-USD / eDahab-SHL): money came in.
        val flowDeposit = flow?.depositFrom(text, from)
        // Flow success message by SMS (e.g. eDahab "… ayaad u dirtay: NAME (number) Tix:…").
        if (flowDeposit == null && flow?.parseReceipt(text) != null) {
            BalanceMonitorService.onFlowReceiptSms(text)
        }
        // Our own transfer's receipt (eDahab "… Ayaad u Dirtay …") from a trusted or flow channel:
        // confirms an "unconfirmed" transfer (each receipt once, even when the SMS comes 2-3 times).
        if (flowDeposit == null &&
            (SmsDepositParser.isTrustedSender(from) || flow?.isReceiptSender(from) == true) &&
            SmsDepositParser.isOutboundReceipt(text, flowSmsWords)
        ) {
            BalanceMonitorService.onOutboundReceiptSms(text)
        }
        if (flowDeposit == null && SmsDepositParser.isTrustedSender(from)) {
            if (SmsDepositParser.isOutboundReceipt(text, flowSmsWords)) {
                SendMoneyUssdInteractive.noteOutboundReceiptSms(
                    SmsDepositParser.parseOutboundReceiptAmount(text, flowSmsWords)
                )
            }
        }
        if (!prefs.smsTriggerEnabled) {
            Log.d(TAG, "ignore ($source): SMS trigger off from=$from")
            return
        }
        if (!prefs.mayRunAutomation) {
            Log.w(TAG, "ignore ($source): session/license invalid")
            return
        }
        if (prefs.pin.isBlank()) {
            Log.w(TAG, "ignore ($source): no PIN configured")
            return
        }
        if (!hasSmsPermissions(context)) {
            Log.w(TAG, "ignore ($source): SMS permissions missing")
            return
        }

        // Only the admin flow's SMS channels (sender + format) trigger. The old built-in 898 / 222
        // rule applies only while no flow with channels is selected.
        val builtInSenders = flow == null || flow.smsChannels.isEmpty()
        val trusted = flowDeposit != null || (builtInSenders && SmsDepositParser.isTrustedSender(from))
        Log.i(
            TAG,
            "SMS ($source) from='$from' trusted=$trusted len=${text.length} " +
                "preview=${text.replace('\n', ' ').take(80)}"
        )
        if (!trusted) return
        maybeAutoSaveSimId(context, detectedSubId)

        // A portal flow's own receipt (e.g. merchant payment) is money going out, never a deposit.
        val parsedDeposit = flowDeposit ?: if (SmsDepositParser.matchesFlowWords(text, flowSmsWords)) {
            null
        } else {
            SmsDepositParser.parse(text)
        }
        val bankReceipt = SmsDepositParser.parseBankDepositReceipt(text)
        val balHint = bankReceipt?.balanceAfter
            ?: SmsDepositParser.parseBalanceAfterOnly(text)

        // Not an exchange (`Waxaad $X u sariftay`) SMS: never a transfer. Only the receipt of our own
        // transfer is used, to confirm it; everything else (ka heshay, cash-out, notices) is ignored.
        if (parsedDeposit == null) {
            if (balHint != null && SmsDepositParser.isOutboundReceipt(text, flowSmsWords)) {
                if (!BalanceMonitorService.isServiceRunning) {
                    SecurePrefs(context).lastParsedBalancePlain =
                        balHint.stripTrailingZeros().toPlainString()
                    Log.d(TAG, "balance hint ($source): monitor off — saved Last balance only")
                    return
                }
                val dedupeKey = bankReceipt?.tixraacId
                    ?: SmsDepositParser.extractTixraac(text)
                    ?: "body:${(from + '\u0000' + text).hashCode()}"
                val now = System.currentTimeMillis()
                val duplicate = synchronized(dedupeLock) {
                    if (dedupeKey == lastHandledTixraac.get() &&
                        now - lastHandledAtMs.get() < 15_000L
                    ) {
                        true
                    } else {
                        lastHandledTixraac.set(dedupeKey)
                        lastHandledAtMs.set(now)
                        false
                    }
                }
                if (duplicate) {
                    Log.d(TAG, "dedupe ($source): same balance SMS within 15s key=$dedupeKey")
                    return
                }
                Log.i(
                    TAG,
                    "trusted non-deposit SMS carries balance hint=$balHint — update Last balance" +
                        if (bankReceipt != null) " (ku shubtey receipt)" else ""
                )
                BalanceMonitorService.onSmsBalanceHintCandidate(
                    context.applicationContext,
                    balHint,
                    text,
                )
                return
            }
            Log.d(TAG, "ignore ($source): not an exchange (u sariftay) SMS from=$from")
            if (source == "broadcast" && mayHandleDepositSms(context, source)) {
                scheduleInboxReread(context.applicationContext, reason = "unparsed trusted broadcast")
            }
            return
        }

        // Deposit SMS — only when user started the monitor in SMS mode (never auto-start).
        if (!mayHandleDepositSms(context, source)) {
            return
        }
        // Telesom sends the same deposit from 898 and 222 (either may come first, up to ~6s apart).
        // With a Tixraac, act on whichever copy lands first — the second is dropped by Tixraac here
        // and in the service (24h). Without one the copies can't be matched, so only 898 (never
        // both: that would send the deposit twice).
        val tixraac = parsedDeposit.tixraacId
        val fromTelesom = SmsDepositParser.senderIs(from, SecurePrefs.SMS_TRIGGER_SENDER) ||
            SmsDepositParser.senderIs(from, SecurePrefs.SMS_SENDER_222)
        val accept = when {
            // Flow channels: eDahab sends the same deposit as USD and SHL — act on whichever lands first.
            flowDeposit != null -> !isSameDepositFromOtherChannel(from, flowDeposit.receivedAmount)
            !tixraac.isNullOrBlank() -> fromTelesom
            else -> SmsDepositParser.senderIs(from, SecurePrefs.SMS_TRIGGER_SENDER)
        }
        if (!accept) {
            Log.d(TAG, "ignore deposit ($source): from=$from — no Tixraac, only 898 accepted")
            return
        }
        val now = System.currentTimeMillis()
        val duplicate = synchronized(dedupeLock) {
            if (!tixraac.isNullOrBlank()) {
                if (tixraac == lastHandledTixraac.get() && now - lastHandledAtMs.get() < 15_000L) {
                    true
                } else {
                    lastHandledTixraac.set(tixraac)
                    lastHandledAtMs.set(now)
                    false
                }
            } else {
                val hash = (from + '\u0000' + text).hashCode().toLong()
                if (hash == lastHandledBodyHash.get() && now - lastHandledAtMs.get() < 15_000L) {
                    true
                } else {
                    lastHandledBodyHash.set(hash)
                    lastHandledAtMs.set(now)
                    false
                }
            }
        }
        if (duplicate) {
            Log.d(TAG, "dedupe ($source): same " + (if (tixraac.isNullOrBlank()) "SMS" else "Tixraac=$tixraac") + " within 15s")
            return
        }

        BalanceMonitorService.onSmsDepositCandidate(context.applicationContext, text)
    }

    fun processSmsReceivedIntent(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val detectedSubId = extractSubIdFromSmsIntent(intent)
        val messages = try {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        } catch (e: Exception) {
            Log.e(TAG, "SMS_RECEIVED parse error — re-read inbox: ${e.message}", e)
            scheduleInboxReread(context.applicationContext, reason = "broadcast parse error")
            return
        }
        if (messages.isNullOrEmpty()) {
            Log.w(TAG, "SMS_RECEIVED with no PDUs — re-read inbox")
            scheduleInboxReread(context.applicationContext, reason = "empty broadcast PDUs")
            return
        }
        val bySender = linkedMapOf<String, StringBuilder>()
        for (msg in messages) {
            val from = msg.displayOriginatingAddress?.trim().orEmpty()
            val body = msg.messageBody ?: continue
            bySender.getOrPut(from) { StringBuilder() }.append(body)
        }
        if (bySender.isEmpty()) {
            Log.w(TAG, "SMS_RECEIVED PDUs had no body — re-read inbox")
            scheduleInboxReread(context.applicationContext, reason = "empty broadcast bodies")
            return
        }
        // Handle the SMS on the SMS thread, not the main thread: the USSD Accessibility watcher runs
        // on main, and a burst of duplicate SMS there delayed reading the next USSD screen by seconds.
        val app = context.applicationContext
        val work = bySender.map { (from, body) -> from to body.toString() }
        inboxHandler.post {
            for ((from, body) in work) {
                // If OEM batches two complete 898 SMS into one broadcast, split on Tixraac/ADEEGA.
                for (piece in splitMergedTrustedBodies(body)) {
                    processIncomingSms(app, from, piece, "broadcast", detectedSubId)
                }
            }
        }
    }

    /** Extract SIM subscription ID from SMS_RECEIVED broadcast extras (API 22+). */
    private fun extractSubIdFromSmsIntent(intent: Intent): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            val si = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
            if (si >= 0) return si
        }
        return intent.getIntExtra("subscription", -1)
    }

    /**
     * If the user has not chosen a SIM (subId=-1) and a trusted 898 SMS just arrived carrying
     * a known subId, save it and restart the monitor so USSD dials on the correct slot.
     */
    private fun maybeAutoSaveSimId(context: Context, subId: Int) {
        if (subId < 0) return
        val prefs = SecurePrefs(context)
        if (prefs.subscriptionId >= 0) return
        prefs.subscriptionId = subId
        Log.i(TAG, "SIM auto-detect: saved subId=$subId from trusted 898 SMS — restarting monitor")
        BalanceMonitorService.reconfigureFromSettings(context)
    }

    /**
     * Scan the SMS inbox for recent 898 rows and read their [sub_id] column to auto-configure
     * the SIM subscription. Called at monitor startup when the user has not set a SIM manually.
     */
    fun detectSimFromInboxIfNeeded(context: Context) {
        val prefs = SecurePrefs(context)
        if (prefs.subscriptionId >= 0) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            context.contentResolver.query(
                Uri.parse("content://sms/inbox"),
                arrayOf("_id", "address", "sub_id"),
                null, null, "_id DESC",
            )?.use { c ->
                var n = 0
                while (c.moveToNext() && n < 25) {
                    n++
                    val address = c.getString(1)?.trim().orEmpty()
                    if (!isTriggerSender(context, address)) continue
                    val subIdCol = c.getColumnIndex("sub_id")
                    if (subIdCol < 0) break
                    val subId = c.getInt(subIdCol)
                    if (subId < 0) continue
                    prefs.subscriptionId = subId
                    Log.i(TAG, "SIM auto-detect (inbox): saved subId=$subId from recent 898 inbox SMS")
                    return
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "detectSimFromInboxIfNeeded: ${e.message}")
        }
    }

    /**
     * When two ADEEGA SMS are concatenated in one PDU batch, split so each Tixraac is handled.
     */
    private fun splitMergedTrustedBodies(combined: String): List<String> {
        val text = combined.trim()
        if (text.isEmpty()) return emptyList()
        val starts = Regex("""(?i)(?:\[\s*-+\s*adeega|tixraac\s*[:#]?)""")
            .findAll(text)
            .map { it.range.first }
            .toList()
        if (starts.size <= 1) return listOf(text)
        // Only split when each segment looks like its own message (has Waxaad / balance line).
        val pieces = mutableListOf<String>()
        for (i in starts.indices) {
            val start = starts[i]
            val end = starts.getOrNull(i + 1) ?: text.length
            val piece = text.substring(start, end).trim()
            if (piece.isNotEmpty()) pieces.add(piece)
        }
        return if (pieces.size >= 2) pieces else listOf(text)
    }

    /**
     * Re-query the inbox with retries after a read/parse failure.
     * Safe to call often; work is coalesced on the main handler.
     */
    fun scheduleInboxReread(context: Context, reason: String) {
        val app = context.applicationContext
        if (!SecurePrefs(app).smsTriggerEnabled || !BalanceMonitorService.isServiceRunning) {
            Log.d(TAG, "scheduleInboxReread skipped: SMS mode off or monitor stopped ($reason)")
            return
        }
        Log.i(TAG, "scheduleInboxReread: $reason")
        inboxHandler.removeCallbacksAndMessages(REREAD_TOKEN)
        for ((index, delayMs) in PARSE_RETRY_DELAYS_MS.withIndex()) {
            inboxHandler.postAtTime(
                {
                    val watcher = activeInboxWatcher
                    if (watcher != null) {
                        Log.i(TAG, "inbox re-read attempt=${index + 1} ($reason)")
                        watcher.scanNewInboxRowsWithRetry()
                    } else {
                        // Listener not attached yet — one-shot query of recent 898 rows.
                        Log.i(TAG, "inbox re-read (one-shot) attempt=${index + 1} ($reason)")
                        scanTrustedInboxOnce(app)
                    }
                },
                REREAD_TOKEN,
                SystemClock.uptimeMillis() + delayMs,
            )
        }
    }

    private fun scanTrustedInboxOnce(appContext: Context) {
        if (!SecurePrefs(appContext).smsTriggerEnabled || !BalanceMonitorService.isServiceRunning) {
            return
        }
        scanRecentTrustedInboxRows(appContext, "inbox-oneshot")
    }

    /** One-shot inbox scan for `Hadhaagaagu` balance hints (898 SMS). */
    fun scanRecentInboxBalanceHintsNow(context: Context) {
        val app = context.applicationContext
        inboxHandler.post { scanTrustedInboxForBalanceHintsOnce(app) }
    }

    private fun scanTrustedInboxForBalanceHintsOnce(appContext: Context) {
        if (!BalanceMonitorService.isServiceRunning) return
        scanRecentTrustedInboxRows(appContext, "inbox-balance-hint")
    }

    private fun scanRecentTrustedInboxRows(appContext: Context, source: String) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "scanRecentTrustedInboxRows: READ_SMS missing")
            return
        }
        try {
            appContext.contentResolver.query(
                Uri.parse("content://sms/inbox"),
                arrayOf("_id", "address", "body", "date"),
                null,
                null,
                "_id DESC LIMIT $INBOX_ROWS",
            )?.use { c ->
                var n = 0
                val cutoff = System.currentTimeMillis() - 120_000L
                while (c.moveToNext() && n < INBOX_ROWS) {
                    val address = c.getString(1)?.trim().orEmpty()
                    val body = c.getString(2)?.trim().orEmpty()
                    val date = if (c.columnCount > 3) c.getLong(3) else System.currentTimeMillis()
                    n++
                    if (date < cutoff) continue
                    if (!isTriggerSender(appContext, address)) continue
                    processIncomingSms(appContext, address, body, source)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "scanRecentTrustedInboxRows failed: ${e.message}")
        }
    }

    /** Dynamically registered receiver — more reliable while a foreground service is alive. */
    class DynamicReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            Log.i(TAG, "DynamicReceiver onReceive action=${intent?.action}")
            processSmsReceivedIntent(context, intent)
        }
    }

    fun registerDynamicReceiver(context: Context, receiver: DynamicReceiver): Boolean {
        return try {
            val filter = IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                priority = IntentFilter.SYSTEM_HIGH_PRIORITY
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            Log.i(TAG, "dynamic SMS_RECEIVED receiver registered")
            true
        } catch (e: Exception) {
            Log.e(TAG, "dynamic receiver register failed: ${e.message}", e)
            false
        }
    }

    fun unregisterDynamicReceiver(context: Context, receiver: DynamicReceiver?) {
        if (receiver == null) return
        try {
            context.unregisterReceiver(receiver)
            Log.i(TAG, "dynamic SMS_RECEIVED receiver unregistered")
        } catch (_: Exception) {
        }
    }

    /**
     * Watches the SMS inbox for new rows from the trusted short code (fallback path).
     */
    class InboxWatcher(
        private val appContext: Context,
        private val handler: Handler = inboxHandler,
    ) : ContentObserver(handler) {

        private var lastSeenId: Long = -1L
        private var registered = false

        fun start(): Boolean {
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_SMS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "InboxWatcher: READ_SMS not granted")
                return false
            }
            if (!seedLastSeenIdOnce()) {
                Log.w(TAG, "InboxWatcher: seed failed — retry seed async, still register")
                handler.postDelayed({ retrySeed(attempt = 1) }, INBOX_READ_RETRY_MS)
            }
            return try {
                appContext.contentResolver.registerContentObserver(
                    Uri.parse("content://sms"),
                    true,
                    this,
                )
                registered = true
                activeInboxWatcher = this
                Log.i(TAG, "InboxWatcher registered lastSeenId=$lastSeenId")
                true
            } catch (e: Exception) {
                Log.e(TAG, "InboxWatcher register failed: ${e.message}", e)
                registered = false
                false
            }
        }

        fun stop() {
            handler.removeCallbacksAndMessages(null)
            if (activeInboxWatcher === this) {
                activeInboxWatcher = null
            }
            if (!registered) return
            try {
                appContext.contentResolver.unregisterContentObserver(this)
                Log.i(TAG, "InboxWatcher unregistered")
            } catch (_: Exception) {
            }
            registered = false
        }

        override fun onChange(selfChange: Boolean) {
            onChange(selfChange, null)
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            scanNewInboxRowsWithRetry()
        }

        fun scanNewInboxRowsWithRetry(attempt: Int = 1) {
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_SMS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val ok = runCatching { scanNewInboxRowsOnce() }
                .onFailure { e ->
                    Log.w(TAG, "InboxWatcher scan error attempt=$attempt: ${e.message}")
                }
                .isSuccess
            if (!ok && attempt < INBOX_READ_MAX_ATTEMPTS) {
                val delay = INBOX_READ_RETRY_MS * attempt
                Log.i(TAG, "InboxWatcher re-call read attempt=${attempt + 1} in ${delay}ms")
                handler.postDelayed({ scanNewInboxRowsWithRetry(attempt + 1) }, delay)
            }
        }

        private fun seedLastSeenIdOnce(): Boolean {
            val seeded = queryLatest(limit = 1) { id, _, _ ->
                lastSeenId = id
            }
            if (seeded) {
                Log.i(TAG, "InboxWatcher seed ok lastSeenId=$lastSeenId")
            }
            return seeded
        }

        private fun retrySeed(attempt: Int) {
            if (!registered) return
            if (seedLastSeenIdOnce()) return
            if (attempt >= INBOX_READ_MAX_ATTEMPTS) {
                Log.w(TAG, "InboxWatcher seed exhausted — next scan may re-check recent rows")
                return
            }
            Log.w(TAG, "InboxWatcher seed retry ${attempt + 1}/$INBOX_READ_MAX_ATTEMPTS")
            handler.postDelayed(
                { retrySeed(attempt + 1) },
                INBOX_READ_RETRY_MS * (attempt + 1),
            )
        }

        private fun scanNewInboxRowsOnce() {
            val rows = mutableListOf<Triple<Long, String, String>>()
            val queried = queryLatest(limit = INBOX_ROWS) { id, address, body ->
                if (id > lastSeenId) {
                    rows.add(Triple(id, address, body))
                }
            }
            if (!queried) {
                throw IllegalStateException("inbox query returned null/failed")
            }
            if (rows.isEmpty()) return
            rows.sortBy { it.first }
            for ((id, address, body) in rows) {
                lastSeenId = maxOf(lastSeenId, id)
                processIncomingSms(appContext, address, body, "inbox")
            }
        }

        /**
         * @return true when the provider answered (even with 0 rows); false on permission/provider error.
         */
        private fun queryLatest(
            limit: Int = 1,
            block: (id: Long, address: String, body: String) -> Unit,
        ): Boolean {
            return try {
                val cursor = appContext.contentResolver.query(
                    Uri.parse("content://sms/inbox"),
                    arrayOf("_id", "address", "body"),
                    null,
                    null,
                    "_id DESC LIMIT $limit",
                )
                if (cursor == null) {
                    Log.w(TAG, "InboxWatcher query returned null")
                    return false
                }
                cursor.use { c ->
                    var n = 0
                    while (c.moveToNext() && n < limit) {
                        val id = c.getLong(0)
                        val address = c.getString(1)?.trim().orEmpty()
                        val body = c.getString(2)?.trim().orEmpty()
                        block(id, address, body)
                        n++
                    }
                }
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "InboxWatcher query denied: ${e.message}")
                false
            } catch (e: Exception) {
                Log.w(TAG, "InboxWatcher query failed: ${e.message}")
                false
            }
        }
    }

    private val REREAD_TOKEN = Any()
    private val BALANCE_REREAD_TOKEN = Any()
}
