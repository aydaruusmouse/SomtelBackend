package com.sarif.auto

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * A transfer automation built on the portal ("USSD flows") — e.g. merchant payment
 * `*805*{RECIPIENT}*{AMOUNT}*{PIN2}#` then PIN1. Compiled into the same one-line-per-step template
 * the built-in bank / phone transfers use, so it runs through the same send engine and the same
 * money-safety rules (receipt-confirmed success, unconfirmed never retried).
 */
data class UssdFlow(
    val key: String,
    val name: String,
    val description: String,
    val steps: List<Step>,
    val needsRecipient: Boolean,
    val recipientLabel: String,
    val needsPin2: Boolean,
    val pin2Label: String,
    /** Types the app's saved Bank PIN (Settings → bank transfer) — a third, separate PIN. */
    val usesBankPin: Boolean = false,
    /** Lower-case phrases that mean Telesom accepted the transfer (on screen). */
    val successWords: List<String>,
    /** Lower-case phrases that mean Telesom refused it — nothing was sent. */
    val failureWords: List<String>,
    /** Lower-case phrases in the outbound 898 receipt SMS. */
    val smsWords: List<String>,
    /**
     * Receipt SMS channels from the portal: sender as the phone shows it (898, eDahab-USD …) and
     * that sender's message format. Empty = the built-in 898 / 222 receipts (or [smsWords]).
     */
    val smsChannels: List<SmsChannel> = emptyList(),
    /** This wallet's balance code (e.g. eDahab `*340*1#`; PIN typed into its popup). Blank = app default. */
    val balanceCode: String = "",
    /** Templates with {BALANCE} that read the dollar balance from the balance / transfer screens. */
    val balanceFormats: List<String> = emptyList(),
    /** Balance screen closes with Cancel (short check) — or OK (long menu check). */
    val balanceFinishCancel: Boolean = true,
    /** Send (and send again) while the balance is at least this; null = app default ($0.50). */
    val minTransfer: java.math.BigDecimal? = null,
    /** merchant / phone / bank — where the money goes (Activity card). */
    val destinationType: String = "",
    /** Success message templates: {AMOUNT} {NAME} {RECIPIENT} {TXN} {BALANCE} {ANY}. */
    val receiptFormats: List<String> = emptyList(),
) {
    /** What a success message said: amount sent, receiver name / number, Tix, balance after. */
    data class ReceiptInfo(
        val amount: java.math.BigDecimal?,
        val name: String?,
        val number: String?,
        val txn: String?,
        val balance: java.math.BigDecimal?,
    )

    private val receiptPatterns: List<CompiledFormat> by lazy {
        receiptFormats.mapNotNull { compileSmsFormat(it) }
    }

    /** Reads [text] (last USSD screen or the SMS after the transfer) with the first matching format. */
    fun parseReceipt(text: String?): ReceiptInfo? {
        if (text.isNullOrBlank()) return null
        val t = normalize(text)
        for (p in receiptPatterns) {
            val m = p.regex.find(t) ?: continue
            fun g(name: String) = p.groups.indexOf(name).takeIf { it >= 0 }
                ?.let { m.groupValues.getOrNull(it + 1)?.trim() }?.takeIf { it.isNotEmpty() }
            return ReceiptInfo(
                amount = g("{AMOUNT}")?.replace(",", "")?.toBigDecimalOrNull(),
                name = g("{NAME}"),
                number = g("{RECIPIENT}"),
                txn = g("{TXN}"),
                balance = g("{BALANCE}")?.replace(",", "")?.toBigDecimalOrNull(),
            )
        }
        return null
    }

    /** "Merchant · HORSEED GENRAL STORE · 723123" for the Activity card. */
    fun destinationLabel(info: ReceiptInfo?, fallbackNumber: String): String {
        val type = when (destinationType) {
            "merchant" -> "Merchant"
            "phone" -> "Phone"
            "bank" -> "Bank"
            else -> name
        }
        return listOfNotNull(
            type.takeIf { it.isNotBlank() },
            info?.name,
            (info?.number ?: fallbackNumber.trim()).takeIf { it.isNotBlank() },
        ).joinToString(" · ")
    }

    private val balancePatterns: List<CompiledFormat> by lazy {
        balanceFormats.mapNotNull { compileSmsFormat(it, required = "{BALANCE}") }
    }

    /** True when this flow brings its own balance check (code + at least one format). */
    val hasOwnBalanceCheck: Boolean get() = balanceCode.isNotBlank() && balancePatterns.isNotEmpty()

    /** The flow sets its own balance steps (Telesom may leave formats empty: built-in reader). */
    val hasOwnBalanceSteps: Boolean get() = balanceCode.isNotBlank()

    val effectiveMinTransfer: java.math.BigDecimal
        get() = minTransfer?.takeIf { it > java.math.BigDecimal.ZERO } ?: java.math.BigDecimal("0.5")

    /** Dollar balance from a screen via the first matching format; null when none matches. */
    fun readBalance(text: String?): java.math.BigDecimal? {
        if (text.isNullOrBlank()) return null
        val t = normalize(text)
        for (p in balancePatterns) {
            val m = p.regex.find(t) ?: continue
            val idx = p.groups.indexOf("{BALANCE}").takeIf { it >= 0 } ?: continue
            return m.groupValues.getOrNull(idx + 1)?.replace(",", "")?.toBigDecimalOrNull() ?: continue
        }
        // No format matched (wording differs a little, e.g. "Hadhaagaagu" vs "Hadhaagaaga"):
        // take a figure labelled as dollars — never the Shilling one.
        if (balancePatterns.isNotEmpty()) {
            for (re in DOLLAR_FALLBACK) {
                re.find(t)?.groupValues?.getOrNull(1)?.replace(",", "")?.toBigDecimalOrNull()?.let { return it }
            }
        }
        return null
    }

    /**
     * Amount to send from [balance]: the configured amount when set and covered, else the whole
     * balance (cents, rounded down). Zero when below [effectiveMinTransfer].
     */
    fun transferAmount(balance: java.math.BigDecimal, configured: String): java.math.BigDecimal {
        val bal = balance.setScale(2, java.math.RoundingMode.DOWN)
        val fixed = configured.trim().toBigDecimalOrNull()?.takeIf { it > java.math.BigDecimal.ZERO && it <= bal }
        val amt = (fixed ?: bal).setScale(2, java.math.RoundingMode.DOWN)
        return if (amt < effectiveMinTransfer) java.math.BigDecimal.ZERO else amt
    }

    /** One receipt channel. [currency] USD → {AMOUNT} is the dollars sent; SLSH → shillings, not compared. */
    data class SmsChannel(val sender: String, val format: String, val currency: String) {
        /** "eDahab-USD, eDahab-SHL" — one channel may list several senders. */
        val senders: List<String> by lazy { sender.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() } }
        /** One format per line; the first that matches is used. */
        internal val patterns: List<CompiledFormat> by lazy {
            format.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { compileSmsFormat(it) }
        }
        val isUsd: Boolean get() = currency.equals("USD", ignoreCase = true)

        fun isSender(address: String?): Boolean {
            if (address.isNullOrBlank()) return false
            val a = address.trim()
            return senders.any { s ->
                if (a.equals(s, ignoreCase = true)) return@any true
                if (!s.all { it.isDigit() }) return@any false
                val digits = a.filter { it.isDigit() }
                // "0898" / "252898" style, never a personal number that happens to end in the code.
                digits == s || (digits.endsWith(s) && digits.length <= s.length + 3)
            }
        }

        class Hit(val format: CompiledFormat, val match: MatchResult)

        fun find(body: String): Hit? {
            val text = normalize(body)
            for (p in patterns) p.regex.find(text)?.let { return Hit(p, it) }
            return null
        }

        fun amount(h: Hit): java.math.BigDecimal? {
            val idx = h.format.groups.indexOf("{AMOUNT}").takeIf { it >= 0 } ?: return null
            return h.match.groupValues.getOrNull(idx + 1)?.replace(",", "")?.toBigDecimalOrNull()
                ?.takeIf { it > java.math.BigDecimal.ZERO }
        }
    }

    /** True when [address] is one of this flow's receipt channels (898 / 222 when none are set). */
    fun isReceiptSender(address: String?): Boolean =
        if (smsChannels.isEmpty()) SmsDepositParser.isTrustedSender(address)
        else smsChannels.any { it.isSender(address) }

    /** Channels whose format matches [body]; only those from [address] when it is given. */
    private fun matching(address: String?, body: String?): List<Pair<SmsChannel, SmsChannel.Hit>> {
        if (body.isNullOrBlank()) return emptyList()
        // The sender must be one of this flow's channels; its own format is tried first, then the
        // others' — eDahab-USD also sends the "… Shilling oo u dhiganta X Dollar" wording.
        if (address != null && smsChannels.none { it.isSender(address) }) return emptyList()
        val ordered = smsChannels.sortedBy { if (address != null && it.isSender(address)) 0 else 1 }
        return ordered.mapNotNull { c -> c.find(body)?.let { c to it } }
    }

    /** One of this flow's own transfer receipts (portal "receipt SMS words"). */
    fun matchesReceipt(body: String?): Boolean = SmsDepositParser.matchesFlowWords(body, smsWords)

    /**
     * Money in: an SMS from one of this flow's trigger channels matching that channel's format
     * ([address] null = sender already checked). Only dollar channels give an amount to send.
     */
    fun depositFrom(body: String?, address: String? = null): SmsDepositParser.ParsedDeposit? {
        val (c, m) = matching(address, body).firstOrNull { it.first.isUsd } ?: return null
        val amount = c.amount(m) ?: return null
        val text = normalize(body!!).trim()
        // Money in only: the transaction id must start with "EF" (EE… = taken from our balance).
        val txn = TXN_ID.find(text)?.groupValues?.get(1)
        // Telesom 898/222 ids are numeric (no prefix) and stay allowed.
        if (txn == null || (txn.first().isLetter() && !txn.startsWith("EF", ignoreCase = true))) {
            android.util.Log.i("SarifSms", "flow deposit ignored: txn=${txn ?: "none"} (not EF)")
            return null
        }
        return SmsDepositParser.ParsedDeposit(
            receivedAmount = amount.setScale(2, java.math.RoundingMode.DOWN),
            // Only a balance stated in dollars ("Hadhaagaaga waa : 0.25 Dollar") is the dollar
            // wallet; a shilling balance on the same kind of SMS is never used.
            balanceAfter = FlowSmsBits.dollarBalanceIn(text),
            tixraacId = txn,
            raw = text,
            counterparty = FlowSmsBits.counterpartyIn(text),
        )
    }

    class CompiledFormat(val regex: Regex, val groups: List<String>)

    /** PIN1 = Service PIN (wallet), PIN2 = Admin PIN (per flow), BANK_PIN = the saved Bank PIN. */
    enum class StepType { DIAL, PIN1, PIN2, BANK_PIN, INPUT, CONFIRM }

    data class Step(val type: StepType, val value: String)

    /** Template lines for [PlaceholderUssd.expandSendSteps] (`{PIN2}` is the engine's `{BANK_PIN}`). */
    fun toTemplate(): String = steps.joinToString("\n") { s ->
        when (s.type) {
            StepType.DIAL, StepType.INPUT -> s.value.replace("{PIN2}", "{BANK_PIN}")
            StepType.PIN1 -> "{PIN}"
            StepType.PIN2, StepType.BANK_PIN -> "{BANK_PIN}"
            StepType.CONFIRM -> "1"
        }
    }

    /** The engine's view of this flow while it runs (see [SendMoneyUssdInteractive.runSendChain]). */
    fun rules(): SendMoneyUssdInteractive.FlowRules =
        SendMoneyUssdInteractive.FlowRules(
            successWords, failureWords, cancelOnFinish = hasOwnBalanceCheck,
            pinSecond = steps.getOrNull(1)?.type.let {
                it == StepType.PIN1 || it == StepType.PIN2 || it == StepType.BANK_PIN
            },
        )

    companion object {
        private val KNOWN_PLACEHOLDERS = setOf("{RECIPIENT}", "{AMOUNT}", "{PIN}", "{PIN2}", "{BANK_PIN}")

        /**
         * Parses one flow from the server. Returns null for anything the send engine can't run
         * safely (same rules the portal enforces): first step dials, second is the popup PIN,
         * known placeholders only, {AMOUNT} somewhere.
         */
        fun fromJson(o: JSONObject): UssdFlow? {
            val key = o.optString("key").trim()
            if (!Regex("""^[a-z0-9][a-z0-9_-]{1,39}$""").matches(key)) return null
            val arr = o.optJSONArray("steps") ?: return null
            val steps = (0 until arr.length()).map { i ->
                val s = arr.optJSONObject(i) ?: return null
                val type = when (s.optString("type")) {
                    "dial" -> StepType.DIAL
                    "pin1" -> StepType.PIN1
                    "pin2" -> StepType.PIN2
                    "bank_pin" -> StepType.BANK_PIN
                    "input" -> StepType.INPUT
                    "confirm" -> StepType.CONFIRM
                    else -> return null
                }
                val value = if (s.isNull("value")) "" else s.optString("value").trim()
                Step(type, value)
            }
            if (steps.size < 2 || steps[0].type != StepType.DIAL) return null
            val pinTypes = setOf(StepType.PIN1, StepType.PIN2, StepType.BANK_PIN)
            // Short: step 2 is the popup PIN. Long menu flow: step 2 is the first menu number, PIN later.
            val longMenu = steps[1].type == StepType.INPUT && steps[1].value.matches(Regex("[0-9]{1,3}")) &&
                steps.any { it.type in pinTypes }
            if (steps[1].type !in pinTypes && !longMenu) return null
            if (steps.drop(1).any { it.type == StepType.DIAL }) return null
            val dial = steps[0].value
            if (!dial.startsWith("*") || !dial.endsWith("#")) return null
            for (s in steps) {
                if ((s.type == StepType.DIAL || s.type == StepType.INPUT) && s.value.isEmpty()) return null
                if (Regex("""\{[^}]*\}""").findAll(s.value).any { it.value !in KNOWN_PLACEHOLDERS }) return null
            }
            if (steps.none { it.value.contains("{AMOUNT}") }) return null
            val usesRecipient = steps.any { it.value.contains("{RECIPIENT}") }
            val usesPin2 = steps.any { it.type == StepType.PIN2 || it.value.contains("{PIN2}") }
            val usesBank = steps.any { it.type == StepType.BANK_PIN || it.value.contains("{BANK_PIN}") }
            // The send engine has one second-PIN slot: Admin PIN or Bank PIN, never both.
            if (usesPin2 && usesBank) return null
            return UssdFlow(
                key = key,
                name = o.optString("name").trim().ifEmpty { key },
                description = if (o.isNull("description")) "" else o.optString("description").trim(),
                steps = steps,
                needsRecipient = usesRecipient,
                recipientLabel = o.optString("recipient_label").trim().ifEmpty { "Recipient" },
                needsPin2 = usesPin2,
                pin2Label = o.optString("pin2_label").trim().ifEmpty { "Admin PIN" },
                usesBankPin = usesBank,
                successWords = words(o.optJSONArray("success_words")),
                failureWords = words(o.optJSONArray("failure_words")),
                // Never let a deposit SMS ("u sariftay") count as a receipt.
                smsWords = words(o.optJSONArray("sms_words")).filterNot { it.contains("sariftay") },
                smsChannels = (0 until (o.optJSONArray("sms_channels")?.length() ?: 0)).mapNotNull { i ->
                    val c = o.optJSONArray("sms_channels")?.optJSONObject(i) ?: return@mapNotNull null
                    val sender = c.optString("sender").trim()
                    val format = c.optString("format").trim()
                    // Same guards as the portal: a real sender, a format with {AMOUNT}, never the deposit SMS.
                    if (sender.isEmpty() || format.lines().none { compileSmsFormat(it.trim()) != null } ||
                        OUTBOUND_WORDS.any { format.lowercase().contains(it) }
                    ) return@mapNotNull null
                    SmsChannel(sender, format, c.optString("currency").trim().uppercase().ifEmpty { "USD" })
                },
                balanceCode = parseBalanceScript(o.optString("balance_code")),
                balanceFinishCancel = o.optString("balance_finish") != "ok",
                balanceFormats = (0 until (o.optJSONArray("balance_formats")?.length() ?: 0)).mapNotNull { i ->
                    o.optJSONArray("balance_formats")?.optString(i)?.trim()?.takeIf { it.contains("{BALANCE}") }
                },
                minTransfer = if (o.isNull("min_transfer")) null
                else o.optString("min_transfer").toBigDecimalOrNull()?.takeIf { it > java.math.BigDecimal.ZERO },
                destinationType = o.optString("destination_type").trim().lowercase(),
                receiptFormats = (0 until (o.optJSONArray("receipt_formats")?.length() ?: 0)).mapNotNull { i ->
                    o.optJSONArray("receipt_formats")?.optString(i)?.trim()?.takeIf { it.contains("{AMOUNT}") }
                },
            )
        }

        fun listFromJson(arr: JSONArray?): List<UssdFlow> =
            (0 until (arr?.length() ?: 0)).mapNotNull { i -> arr?.optJSONObject(i)?.let(::fromJson) }

        /** "Tix: EE261208.0023.99964077" / "Txn Id: EF261001.0938.A04515" / Telesom "Tixraac: 15326537922". */
        private val TXN_ID = Regex("""(?i)\b(?:tixraac|tix|txn\s*id)\s*[:#]?\s*([A-Za-z0-9]+(?:\.[A-Za-z0-9]+){0,2})""")

        /** Our own outgoing-receipt wording: a trigger channel matching it would send in a loop. */
        private val OUTBOUND_WORDS = listOf("u dirtay", "ku shub", "u bixisay")

        /** "0.37 Dollar" / "Dollar: $0.87" — dollar figures on eDahab screens. */
        private val DOLLAR_FALLBACK = listOf(
            Regex("""(?:waa|haray|balance)\s*:?\s*\${'$'}?\s*(\d[\d,]*(?:\.\d+)?)\s*Dollar""", RegexOption.IGNORE_CASE),
            Regex("""Dollar\s*:\s*\${'$'}?\s*(\d[\d,]*(?:\.\d+)?)""", RegexOption.IGNORE_CASE),
        )

        private fun normalize(s: String) = s.replace(' ', ' ')

        /**
         * Template → pattern (same rules as the portal's tester): fixed words matched in order, any
         * case, spacing optional; {AMOUNT}/{BALANCE} capture a number, {RECIPIENT}/{NAME} some text,
         * {ANY} anything. Null for a blank template or one without {AMOUNT}.
         */
        /**
         * Balance script from the portal: short "*340*1#" / "*340*1*{PIN}#", or long one step per line
         * ("*111#", "1", "2", "{PIN}"). Anything else = empty (the app's own check).
         */
        fun parseBalanceScript(raw: String): String {
            val lines = raw.lines().map { it.replace(Regex("""\s+"""), "") }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return ""
            if (!Regex("""^\*[0-9*]*(\{PIN\}[0-9*]*)?#""" + "$").matches(lines[0])) return ""
            if (lines.drop(1).any { !(it in setOf("{PIN}", "{PIN2}", "{BANK_PIN}") || Regex("""^[0-9*#]{1,20}""" + "$").matches(it)) }) return ""
            return lines.joinToString("\n")
        }

        fun compileSmsFormat(template: String, required: String = "{AMOUNT}"): CompiledFormat? {
            val tpl = normalize(template).trim()
            if (tpl.isEmpty() || !tpl.contains(required)) return null
            val tokens = mutableListOf<String>()
            val groups = mutableListOf<String>()
            for (part in tpl.split(Regex("""(?=\{[A-Z]+\})|(?<=\})"""))) {
                when (part) {
                    "{AMOUNT}", "{BALANCE}" -> { tokens += """(\d[\d,]*(?:\.\d+)?)"""; groups += part }
                    "{RECIPIENT}", "{NAME}" -> { tokens += "(.+?)"; groups += part }
                    "{TXN}" -> { tokens += """([A-Za-z0-9][A-Za-z0-9.\-]*)"""; groups += part }
                    "{ANY}" -> tokens += ".*?"
                    else -> part.split(Regex("""\s+""")).filter { it.isNotEmpty() }
                        .forEach { tokens += Regex.escape(it) }
                }
            }
            return runCatching {
                CompiledFormat(Regex(tokens.joinToString("""\s*"""), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), groups)
            }.getOrNull()
        }

        private fun words(arr: JSONArray?): List<String> =
            (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                arr?.optString(i)?.trim()?.lowercase()?.takeIf { it.length >= 3 }
            }.distinct()
    }
}

/** Flows downloaded from the license server, kept for offline use. No secrets in here. */
class UssdFlowStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val version: String get() = prefs.getString(K_VERSION, "").orEmpty()

    fun all(): List<UssdFlow> {
        val raw = prefs.getString(K_FLOWS, null) ?: return emptyList()
        return runCatching { UssdFlow.listFromJson(JSONArray(raw)) }.getOrDefault(emptyList())
    }

    fun find(key: String): UssdFlow? = all().firstOrNull { it.key == key }

    fun save(version: String, flows: JSONArray) {
        prefs.edit().putString(K_VERSION, version).putString(K_FLOWS, flows.toString()).apply()
    }

    companion object {
        private const val PREFS = "sarif_ussd_flows"
        private const val K_VERSION = "version"
        private const val K_FLOWS = "flows"
    }
}

/** Downloads flows when the heartbeat says the portal's list changed, or when Configure opens. */
object UssdFlowSync {
    private const val TAG = "SarifFlows"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** [serverVersion] from the heartbeat reply; null = fetch regardless. */
    fun syncIfChanged(context: Context, serverVersion: String?, onDone: ((Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        if (serverVersion != null && serverVersion == UssdFlowStore(app).version) return
        scope.launch {
            val ok = sync(app)
            onDone?.invoke(ok)
        }
    }

    suspend fun sync(context: Context): Boolean = lock.withLock {
        val prefs = SecurePrefs(context)
        val token = prefs.licenseJwt
        if (token.isNullOrBlank()) return@withLock false
        return@withLock try {
            val json = AuthApi.fetchUssdFlows(BuildConfig.LICENSE_API_BASE_URL, token)
            val flows = json.optJSONArray("flows") ?: JSONArray()
            UssdFlowStore(context).save(json.optString("version"), flows)
            Log.i(TAG, "USSD flows updated: ${UssdFlow.listFromJson(flows).map { it.key }}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "USSD flows not updated: ${e.message}")
            false
        }
    }
}

/** Dollar wallet + counterparty phone read from a flow trigger SMS (eDahab exchange messages). */
internal object FlowSmsBits {
    private val DOLLAR_BALANCE = Regex(
        """(?i)(?:hadhaag\w*\s+waa|balance(?:\s+is)?)\s*:?\s*\$?\s*([\d,]+(?:\.\d+)?)\s*(?:dollar|usd|\$)"""
    )
    private val COUNTERPARTY = Regex("""\((\d{6,15})\)""")

    fun dollarBalanceIn(text: String): java.math.BigDecimal? =
        DOLLAR_BALANCE.find(text)?.groupValues?.get(1)?.replace(",", "")?.toBigDecimalOrNull()

    fun counterpartyIn(text: String): String? = COUNTERPARTY.find(text)?.groupValues?.get(1)
}
