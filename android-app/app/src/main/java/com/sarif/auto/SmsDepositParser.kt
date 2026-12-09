package com.sarif.auto

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.regex.Pattern

/**
 * Parses deposit / credit SMS from short codes 898 / 222 (whichever copy arrives first).
 *
 * Real Telesom / ADEEGA SARIFKA sample:
 * ```
 * [-[-ADEEGA SARIFKA-]-]   Tixraac: 15326537922, Waxaad  $0.4 u sariftay SLSH4,400
 * ```
 *
 * Bank deposit receipt (after a transfer):
 * ```
 * [-ADEEGA SARIFKA-] Waxaad $2 ku shubtey bank account-kaage:…, Hadhaagaagu waa $x.
 * ```
 *
 * Only an exchange credit (`Waxaad $X u sariftay`, same format from 898 and 222) is a deposit.
 * Anything else — `ka heshay` receives, cash-outs, balance-only notices — is never a deposit.
 * Dollars only: every amount needs `$` or `USD`. A shilling (SLSH) figure or a bare number is
 * never read as a deposit — an SMS with no dollar amount is ignored.
 * Ignores outbound send receipts (`ayaad u dirtay`) for deposit triggers;
 * `ku shubtey` is handled separately via [parseBankDepositReceipt].
 */
object SmsDepositParser {

    data class ParsedDeposit(
        val receivedAmount: BigDecimal,
        val balanceAfter: BigDecimal?,
        val tixraacId: String?,
        val raw: String,
        /** Phone in brackets — who the money went to / came from, e.g. "(659227275)". */
        val counterparty: String? = null,
    )

    /**
     * After a successful bank push: update Last balance from [balanceAfter];
     * if that balance is ≥ $0.5 the monitor may enqueue another transfer.
     */
    data class BankDepositReceipt(
        val transferredAmount: BigDecimal?,
        val balanceAfter: BigDecimal,
        val tixraacId: String?,
        val raw: String,
    )

    /** `Tixraac: 15326537922` / `Tixraac 15326537922` */
    private val TIXRAAC = Pattern.compile(
        """(?i)tixraac\s*[:#]?\s*([A-Za-z0-9\-]+)"""
    )
    /** `Waxaad $0.4 u sariftay` / `Waxaad $0.40 u sariftey` */
    private val WAXAAD_SARIFTAY_USD = Pattern.compile(
        """(?i)waxaad\s+\$\s*([\d][\d,\s]*(?:\.\d+)?)\s*u\s+sarift[ae]y"""
    )
    /** `Waxaad 0.4 USD u sariftay` */
    private val WAXAAD_SARIFTAY_USD_WORD = Pattern.compile(
        """(?i)waxaad\s+([\d][\d,\s]*(?:\.\d+)?)\s*usd\s*u\s+sarift[ae]y"""
    )
    /**
     * Opposite-direction format:
     * "Waxaad SLSHxxxx u sariftay $yyyy ..." => cash-out / someone took dollars and gave cash (SLSH).
     * This is NOT a deposit of dollars we should transfer, so we ignore it.
     */
    private val SLSH_THEN_USD_FULL = Pattern.compile(
        """(?i)waxaad\s+slsh\s*[\d][\d,\s]*(?:\.\d+)?\s*u\s+sariftay\s*\$\s*[\d][\d,\s]*(?:\.\d+)?"""
    )
    /** Same cash-out SMS, capturing the dollars that left the wallet: `…u sariftay $2.7420NAME(…)`. */
    private val SLSH_THEN_USD_AMOUNT = Pattern.compile(
        """(?i)waxaad\s+slsh\s*[\d][\d,\s]*(?:\.\d+)?\s*u\s+sariftay\s*\$\s*(\d[\d,]*(?:\.\d+)?)"""
    )
    // Separators are spaces/tabs only: never cross a line break. On a menu such as
    // "1. Itus hadhaaga\n2. lacag Dhigasho" a line-crossing match read the option number "2" as
    // the wallet balance ($2.00), which then inflated SMS-mode transfer amounts.
    private val HARAAGA = Pattern.compile(
        """(?i)haraagaagu[ \t]*[:.,]?[ \t]*(?:waa[ \t]*[:.]?[ \t]*)?\$?[ \t]*([\d][\d, ]*(?:\.\d+)?)"""
    )
    /**
     * Remaining-balance line on SMS / USSD. Real carriers vary spelling:
     * `Hadhaagaagu`, `Hadhaagaaga`, `Hadhaageedu`, `Hadhaaga waa`, …
     */
    private val HADHAAGA = Pattern.compile(
        """(?i)(?:hadhaagaagu|hadhaagaaga|hadhaageedu|hadhaagaagu|hadhaagu|hadhaaga)[ \t]*[:.,]?[ \t]*(?:waa|edu)?[ \t]*[:.]?[ \t]*\$?[ \t]*([\d][\d, ]*(?:\.\d+)?)"""
    )
    /** `$ 0.5 ayaad u dirtay NAME(…)` — phone-number transfer receipt. */
    private val U_DIRTAY_USD = Pattern.compile(
        """(?i)\$\s*([\d][\d,]*(?:\.\d+)?)\s*(?:ayaad\s+)?u\s+dirtay"""
    )
    /** `Waxaad $2 ku shubtey bank account…` */
    private val KU_SHUBTEY_USD = Pattern.compile(
        """(?i)waxaad\s+\$\s*([\d][\d,\s]*(?:\.\d+)?)\s*ku\s+shub"""
    )
    private val FIRST_USD = Pattern.compile("""\$\s*([\d][\d,]*(?:\.\d+)?)""")

    /** Telesom short codes we read: 898 (deposits + receipts) and 222 (deposits). */
    fun isTrustedSender(address: String?): Boolean =
        senderIs(address, SecurePrefs.SMS_TRIGGER_SENDER) || senderIs(address, SecurePrefs.SMS_SENDER_222)

    fun senderIs(address: String?, code: String): Boolean {
        if (address.isNullOrBlank()) return false
        val digits = address.filter { it.isDigit() }
        if (digits == code || address.trim().equals(code, ignoreCase = true)) return true
        if (code == SecurePrefs.SMS_TRIGGER_SENDER) {
            // 898 historically: also "0898" or MSISDN-style "...898".
            return digits.endsWith(code)
        }
        // 222: only short forms ("0222", "252222") — a personal number ending in 222 is not Telesom.
        return digits.endsWith(code) && digits.length <= code.length + 3
    }

    /**
     * Amount on an outbound transfer receipt from 898:
     * `$ 0.5 ayaad u dirtay NAME(…)` (phone) or `Waxaad $2 ku shubtey bank account…` (bank).
     */
    fun parseOutboundReceiptAmount(body: String?, flowWords: List<String> = emptyList()): BigDecimal? {
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00a0', ' ').trim()
        return matchAmount(U_DIRTAY_USD, text) ?: matchAmount(KU_SHUBTEY_USD, text)
            // Portal-flow receipt (wording unknown to the app): first dollar amount in it.
            ?: if (matchesFlowWords(text, flowWords)) matchAmount(FIRST_USD, text) else null
    }

    /**
     * Outbound transfer receipt: "u dirtay" (phone) / "ku shub" (bank), or one of the chosen portal
     * flow's receipt words. Never a deposit trigger.
     */
    fun isOutboundReceipt(body: String?, flowWords: List<String> = emptyList()): Boolean {
        if (body.isNullOrBlank()) return false
        val low = body.lowercase()
        return low.contains("u dirtay") || low.contains("ku shub") || matchesFlowWords(body, flowWords)
    }

    fun matchesFlowWords(body: String?, flowWords: List<String>): Boolean {
        if (body.isNullOrBlank() || flowWords.isEmpty()) return false
        val low = body.replace('\u00a0', ' ').lowercase()
        return flowWords.any { low.contains(it) }
    }

    /**
     * Cash-out (`Waxaad SLSH55,250 u sariftay $5NAME(…)`): a customer bought dollars, so this many
     * USD **left** the wallet. Never a transfer trigger; Last balance must go down by it.
     * Exact amount (not floored) so repeated subtractions don't leave phantom cents behind.
     */
    fun parseCashOutUsd(body: String?): BigDecimal? {
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00a0', ' ').trim()
        val m = SLSH_THEN_USD_AMOUNT.matcher(text)
        if (!m.find()) return null
        return parseNumber(m.group(1))?.takeIf { it > BigDecimal.ZERO }
    }

    fun extractTixraac(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00a0', ' ').trim()
        val m = TIXRAAC.matcher(text)
        if (!m.find()) return null
        return m.group(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun parse(body: String?): ParsedDeposit? {
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00a0', ' ').trim()
        val low = text.lowercase()

        // If SMS is the "SLSH -> $ (cash-out)" direction, do not auto-trigger transfers.
        // We only transfer on the "received $ -> sariftay SLSH" direction.
        if (SLSH_THEN_USD_FULL.matcher(text).find()) return null

        // Outbound money-send / bank-deposit receipts — not a deposit trigger.
        // Bank receipts are handled by [parseBankDepositReceipt].
        if (low.contains("ayaad u dirtay") || Regex("""(?i)\bu\s+dirtay\b""").containsMatchIn(text)) {
            return null
        }
        if (isKuShubteyReceipt(low, text)) {
            return null
        }
        if (low.contains("bank account") && (low.contains("shub") || low.contains("dhigat"))) {
            return null
        }

        val balanceAfter = matchAmount(HARAAGA, text) ?: matchAmount(HADHAAGA, text)
        val tixraacId = extractTixraac(text)

        // Primary: ADEEGA SARIFKA / currency-exchange credit.
        // Only `$X` / `X USD` before "u sariftay" (dollars received). `$` after it is a cash-out.
        val sariftayUsd = matchAmount(WAXAAD_SARIFTAY_USD, text)
            ?: matchAmount(WAXAAD_SARIFTAY_USD_WORD, text)
        if (sariftayUsd != null) {
            return ParsedDeposit(
                receivedAmount = sariftayUsd,
                balanceAfter = balanceAfter,
                tixraacId = tixraacId,
                raw = text,
            )
        }
        return null
    }

    /**
     * Bank-push confirmation from 898, e.g.
     * `Waxaad $2 ku shubtey bank account-kaage:…, Hadhaagaagu waa $x.`
     * [balanceAfter] may be $0 when the wallet was emptied.
     */
    fun parseBankDepositReceipt(body: String?): BankDepositReceipt? {
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00a0', ' ').trim()
        val low = text.lowercase()
        if (!isKuShubteyReceipt(low, text)) return null
        val balanceAfter = matchAmountAllowZero(HARAAGA, text)
            ?: matchAmountAllowZero(HADHAAGA, text)
            ?: return null
        if (balanceAfter < BigDecimal.ZERO) return null
        return BankDepositReceipt(
            transferredAmount = matchAmount(KU_SHUBTEY_USD, text),
            balanceAfter = balanceAfter,
            tixraacId = extractTixraac(text),
            raw = text,
        )
    }

    /**
     * Balance-only hint from trusted SMS (e.g. bank receipt/outbound notice):
     * "... Hadhaagaagu waa $x". Returns null if no usable balance line exists.
     * Allows $0 (empty wallet after a full transfer).
     */
    fun parseBalanceAfterOnly(body: String?): BigDecimal? {
        parseBankDepositReceipt(body)?.balanceAfter?.let { return it }
        if (body.isNullOrBlank()) return null
        val text = body.replace('\u00a0', ' ').trim()
        return matchAmountAllowZero(HARAAGA, text) ?: matchAmountAllowZero(HADHAAGA, text)
    }

    private fun isKuShubteyReceipt(low: String, text: String): Boolean {
        if (low.contains("ku shubtey") || low.contains("ku shubay") || low.contains("ku shubtay") ||
            low.contains("ku shub ") || Regex("""(?i)\bshubtey\b""").containsMatchIn(text) ||
            Regex("""(?i)ku\s*shub""").containsMatchIn(text)
        ) {
            return true
        }
        // Bank-account push wording without exact "ku shubtey" spelling.
        if (low.contains("bank account") && (low.contains("shub") || low.contains("dhigat"))) {
            return true
        }
        return false
    }

    private fun matchAmount(pattern: Pattern, text: String): BigDecimal? {
        val m = pattern.matcher(text)
        if (!m.find()) return null
        val raw = (1..m.groupCount()).firstNotNullOfOrNull { m.group(it) }
        return parseNumber(raw)?.takeIf { it > BigDecimal.ZERO }
            ?.setScale(2, RoundingMode.DOWN)
    }

    /** Like [matchAmount] but keeps $0.00 (needed for emptied-wallet receipts). */
    private fun matchAmountAllowZero(pattern: Pattern, text: String): BigDecimal? {
        val m = pattern.matcher(text)
        if (!m.find()) return null
        return parseNumber(m.group(1))
            ?.takeIf { it >= BigDecimal.ZERO }
            ?.setScale(2, RoundingMode.DOWN)
    }

    private fun parseNumber(raw: String?): BigDecimal? {
        if (raw.isNullOrBlank()) return null
        val s = raw.replace(" ", "").replace(",", "")
        return try {
            BigDecimal(s)
        } catch (_: Exception) {
            null
        }
    }
}
