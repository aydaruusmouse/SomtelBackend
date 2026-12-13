package com.sarif.auto

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.regex.Pattern

object BalanceParser {

    /**
     * Tries to find a monetary amount in USSD response text.
     * Prefers specific balance patterns first, falling back to generic patterns.
     */
    fun parseLargestPositiveAmount(text: String): BigDecimal? {
        if (text.isBlank()) return null
        if (looksLikeInternalUssdSentinel(text)) return null
        if (looksLikeAppNotificationOrStatusNoise(text)) return null
        val normalized = text.replace('\u00a0', ' ')

        // RIL sometimes merges an "Invalid MMI / connection problem" banner with unrelated USSD
        // lines (menu + an old balance fragment). Parsing here drives false "balance already" and
        // skips the recovery path — treat as no amount.
        if (looksLikeStackedPhoneUssdModemError(normalized)) return null

        // Ignore transfer/receive receipts. While they contain the balance, parsing them here
        // tricks the app into abandoning the active USSD session, leaving it hanging on the screen.
        if (isTransferOrReceiveReceipt(normalized)) return null

        // ZAAD "Dooro Adeega" main menu: numbered lines like "2. Lacag Dirid" — no SLSH yet.
        // Generic patterns misread menu indices as amounts (e.g. 2.00) if we don't bail out here.
        if (looksLikeZaadDooroServiceMenuOnlyInternal(normalized)) return null

        if (looksLikeTelesom800RootMenuBeforeZaad(normalized)) return null

        // After a TelephonyManager failure (session busy, etc.) the combined dump can still contain
        // the service menu ("1. … 2. …") but no real balance — generic patterns then pick junk like 2.00.
        if (looksLikeUssdFailureWithoutBalanceLine(normalized)) return null

        val profile = com.sarif.auto.domain.CarrierProfileManager.getActiveProfile()

        val strictHits = mutableListOf<BigDecimal>()
        for (pattern in profile.strictBalanceRegexes) {
            val matcher = pattern.matcher(normalized)
            while (matcher.find()) {
                parseNumber(matcher.group(1))?.let {
                    if (it > BigDecimal.ZERO) strictHits.add(it)
                }
            }
        }
        if (strictHits.isNotEmpty()) {
            // Prefer 2dp for send/display, but never wipe a real sub-cent balance (e.g. $0.001 → $0.00).
            return normalizeParsedBalance(strictHits.maxOrNull()!!)
        }

        val candidates = mutableListOf<BigDecimal>()
        for (pattern in profile.balanceRegexes) {
            val matcher = pattern.matcher(normalized)
            var foundAny = false
            while (matcher.find()) {
                parseNumber(matcher.group(1))?.let {
                    if (it > BigDecimal.ZERO) {
                        candidates.add(it)
                        foundAny = true
                    }
                }
            }
            if (foundAny && candidates.isNotEmpty()) {
                return normalizeParsedBalance(candidates.last())
            }
        }

        return null
    }

    /**
     * Keep up to 2dp when that still leaves a positive amount; otherwise keep finer scale so
     * tiny wallets (e.g. $0.001) are not treated as "balance not parsed".
     */
    private fun normalizeParsedBalance(raw: BigDecimal): BigDecimal {
        val twoDp = raw.setScale(2, RoundingMode.DOWN)
        if (twoDp > BigDecimal.ZERO) return twoDp
        if (raw > BigDecimal.ZERO) {
            return raw.setScale(4, RoundingMode.DOWN).stripTrailingZeros()
        }
        return twoDp
    }

    /**
     * Telesom *800# often shows a **root** menu (e.g. 1 Diwaangeli / 2 Caawimo) before ZAAD’s
     * “Dooro Adeega” screen. Heuristics that treat “line starting with 1” as balance would pick
     * registration here — do not auto-send menu [1] for this text.
     */
    fun looksLikeTelesom800RootMenuBeforeZaad(s: String): Boolean {
        val t = s.lowercase()
        return t.contains("diwaangeli") || t.contains("diwaan geli")
    }

    /**
     * Free-text entry screen such as “Fadlan Geli Mobile-ka” (recipient number) or a merchant /
     * account prompt — short, asks to enter something, no numbered options and no PIN.
     * Portal-built flows reach these screens with values the built-in classifiers never named.
     */
    fun looksLikeValueEntryPrompt(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.length > 200) return false
        val b = t.lowercase()
        if (b.contains("pin")) return false
        if (looksLikeTelesom800RootMenuBeforeZaad(t)) return false
        if (Regex("""(?m)^\s*[1-9][).\-:]""").containsMatchIn(t)) return false
        return Regex("""(?<!\p{L})(geli|gali|enter)(?!\p{L})""").containsMatchIn(b)
    }

    /** Telesom ZAAD main picker after PIN: must press "1" (Itus Hadhaaga) — not a balance screen yet. */
    fun looksLikeZaadDooroServiceMenuOnly(s: String): Boolean = looksLikeZaadDooroServiceMenuOnlyInternal(s)

    /**
     * Broader post-PIN service menu (Dooro Adeega / Itus Hadhaaga / Lacag Dirid).
     * Used by Accessibility capture and send-money polling so slow menus are not missed.
     */
    fun looksLikeZaadPostPinServiceMenu(s: String): Boolean {
        if (looksLikeZaadDooroServiceMenuOnlyInternal(s)) return true
        val b = s.lowercase()
        if (b.contains("dooro") && b.contains("adeega")) return true
        if (b.contains("adeega sarifka")) return true
        if (b.contains("itus hadhaaga") || b.contains("itus hadhaag")) return true
        if (b.contains("lacag dirid") || b.contains("dir lacag")) return true
        if (b.contains("ka bixi") && b.contains("lacag")) return true
        // Numbered ZAAD picker without exact “Dooro Adeega” spelling (OEM truncates AX dump).
        if (looksLikeNumberedZaadMenu(s)) return true
        return false
    }

    /**
     * Soft signal that a live USSD service picker is on screen (numbered options),
     * even when OCR/AX missed the Somali title line.
     */
    fun looksLikeNumberedZaadMenu(s: String): Boolean {
        val t = s.trim()
        if (t.length < 12) return false
        val b = t.lowercase()
        if (b.contains("pin") && (b.contains("geli") || b.contains("enter") || b.contains("fadlan")) &&
            !b.contains("dooro") && !Regex("""(?m)^\s*[1-9](?:[).\-]|:(?!\d{2}))""").containsMatchIn(t)
        ) {
            return false
        }
        // Exclude clock-time lines like "1:32 AM" — colon followed by two digits is HH:MM, not a menu index.
        val numbered = Regex("""(?m)^\s*[1-9](?:[).\-]|:(?!\d{2}\b))\s*\S+""").findAll(t).count()
        if (numbered >= 2) return true
        if (numbered >= 1 && (
                b.contains("hadhaag") || b.contains("adeeg") || b.contains("lacag") ||
                    b.contains("zaad") || b.contains("eeg") || b.contains("xawaalad")
                )
        ) {
            return true
        }
        return false
    }

    fun sanitizeUssdLinesForBalanceParse(text: String): String {
        if (text.isBlank()) return text
        val kept = text.lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !looksLikeInternalUssdSentinel(line) &&
                    !looksLikeAppNotificationOrStatusNoise(line) &&
                    !looksLikeSmsNoiseUssdCapture(line) &&
                    !isTransferOrReceiveReceipt(line) &&
                    !looksLikeStackedPhoneUssdModemError(line)
            }
        return if (kept.isEmpty()) text else kept.joinToString("\n")
    }

    /** PIN_SENT / MENU_READY — internal AX placeholders, not carrier balance text. */
    fun looksLikeInternalUssdSentinel(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (t.equals("PIN_SENT", ignoreCase = true)) return true
        if (t.equals("MENU_READY", ignoreCase = true)) return true
        if (t.equals("OK", ignoreCase = true) && t.length <= 3) return true
        return false
    }

    /**
     * Foreground-service notification text, status lines, or SMS heads-up merged into AX dumps.
     * Must not be parsed as balance or logged as a USSD reply failure.
     */
    fun looksLikeAppNotificationOrStatusNoise(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val b = t.lowercase()
        if (b.contains("balance monitor") && b.contains("sending balance ussd")) return true
        if (b.contains("sequential ussd loop") || b.contains("listening for deposit sms")) return true
        if (b.contains("last reply:") || b.contains("sms startup")) return true
        if (b.contains("sms mode") && b.contains("checking balance")) return true
        if (looksLikeSmsNoiseUssdCapture(t)) return true
        // eDahab / ZAAD SMS notification shade (Expand …) — not the live USSD dialog.
        if (b.contains("expand") && (b.contains("edahab") || b.contains("898") || b.contains("222"))) {
            return true
        }
        // eDahab SMS text — but not a numbered USSD menu that merely lists "Tixraac" / "Furo eDahab"
        // (DBI *777#: "6.Tixraac Kooban … 9.Furo eDahab").
        if (b.contains("edahab") && (b.contains("sariftay") || b.contains("tixraac") || b.contains("shilling")) &&
            !Regex("""(?s)(^|\s)1\.\s*\S.*\s2\.\s*\S""").containsMatchIn(b)
        ) {
            return true
        }
        // Android status bar / notification shade dump — network speed widget never appears in USSD dialogs.
        if (b.contains("kb/s") || b.contains("mb/s")) return true
        // Notification shade: "WhatsApp notification:", "SMS notification:", etc.
        if (b.contains(" notification:") || b.startsWith("notification:")) return true
        return false
    }

    /**
     * True when capture is only a transfer/deposit receipt (898 / eDahab / ZAAD) — not a balance screen.
     */
    fun looksLikeTransferOrDepositReceipt(text: String): Boolean = isTransferOrReceiveReceipt(text)

    /**
     * A third-party wallet/banking app's own screen (e.g. the eDahab app's biometric PIN prompt
     * or account list) — not the carrier's native USSD dialog. Carrier USSD never shows a
     * biometric-unlock prompt or a per-account "check balance" row list, so seeing that copy means
     * accessibility briefly scanned that app's foreground window instead of the USSD popup.
     */
    fun looksLikeThirdPartyWalletAppChrome(text: String): Boolean {
        val b = text.lowercase()
        if (b.contains("tap to try biometric")) return true
        if (b.contains("edahab wallet")) return true
        if (b.contains("check balance") && b.contains("wallet")) return true
        // DBI's own USSD menu ("<DBI > 1.Eeg Hadhaaga 2.Lacag dhigasho … DBI Account…") is the real
        // carrier dialog, not the DBI app: only treat "dbi account" as app chrome without a numbered menu.
        if (b.contains("dbi account") && !b.contains("<dbi") &&
            !Regex("""(?s)\b1\.\s*\S.*\b2\.\s*\S""").containsMatchIn(b)
        ) return true
        return false
    }

    /**
     * Live phone-call UI (InCallUI / Dialer) captured mid-session — a real call is active
     * (Video call / Voice call buttons, contact name, "more options"). Carrier USSD dialogs never
     * contain call-control copy, so this means the phone-stack window scan picked up the in-call
     * screen instead of the USSD popup.
     */
    fun looksLikeActiveCallScreen(text: String): Boolean {
        val b = text.lowercase()
        if (b.contains("video call") && b.contains("voice call")) return true
        if (b.contains("voice call") && b.contains("more options")) return true
        return false
    }

    /**
     * Any foreign-app screen (third-party wallet chrome or a live call UI) mistaken for the
     * carrier's USSD dialog. Callers must treat this the same as noise: never inject menu keys
     * against it and never record it as a real USSD step.
     */
    fun looksLikeNonUssdForeignAppCapture(text: String): Boolean =
        looksLikeThirdPartyWalletAppChrome(text) || looksLikeActiveCallScreen(text)

    /** Skip flooding Activity tab when AX captured SMS/notification noise or internal sentinels. */
    fun shouldSkipBalanceActivityLog(rawDetail: String): Boolean {
        val t = rawDetail.trim()
        if (t.isEmpty() || t.equals("empty USSD reply", ignoreCase = true)) return false
        if (looksLikeInternalUssdSentinel(t)) return true
        if (looksLikeAppNotificationOrStatusNoise(t)) return true
        if (isTransferOrReceiveReceipt(t)) return true
        if (looksLikeZaadPostPinServiceMenu(t) && !hasBalanceLine(t)) return true
        return false
    }

    private fun hasBalanceLine(s: String): Boolean {
        val b = s.lowercase()
        return Regex("""(?i)hadhaage?|haraaga|slsh\s*[\d,]+|balance\s*[:\-]?\s*\d""").containsMatchIn(b) &&
            !isTransferOrReceiveReceipt(s)
    }

    /** SMS heads-up / transfer receipt overlay mistaken for USSD during post-PIN poll. */
    fun looksLikeSmsNoiseUssdCapture(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val first = lines.firstOrNull().orEmpty()
        if (first.matches(Regex("""^\d{3,6}$""")) &&
            (t.contains("Expand", ignoreCase = true) ||
                (t.contains("tixraac", ignoreCase = true) && t.contains("sariftay", ignoreCase = true)))
        ) {
            return true
        }
        if ((t.startsWith("898") || t.startsWith("222")) &&
            t.contains("sariftay", ignoreCase = true) &&
            !t.contains("Cancel", ignoreCase = true)
        ) {
            return true
        }
        val b = t.lowercase()
        if (b.contains("edahab") && (b.contains("expand") || b.contains("sariftay") || b.contains("tixraac"))) {
            return true
        }
        return false
    }

    private fun looksLikeZaadDooroServiceMenuOnlyInternal(s: String): Boolean {
        val t = s.lowercase()
        if (!t.contains("dooro") || !t.contains("adeega")) return false
        if (Regex("""(?i)slsh\s*[\d,]+""").containsMatchIn(s)) return false
        return true
    }

    /**
     * True when logs show an API/modem failure but no carrier balance line (SLSH / Hadhaaga…).
     * Prevents treating menu noise or IME junk as balance.
     */
    fun looksLikeUssdFailureWithoutBalanceLine(s: String): Boolean {
        val low = s.lowercase()
        val hasFail = low.contains("fail:-") ||
            low.contains("failurecode") ||
            low.contains("session busy") ||
            low.contains("wrong format") ||
            low.contains("service error") ||
            low.contains("invalid menu") ||
            low.contains("invalid option") ||
            low.contains("select valid") ||
            low.contains("valid option") ||
            low.contains("fadlan dooro")
        if (!hasFail) return false
        return !Regex("""(?i)slsh\s*[\d,]+|hadhaageedu|hadhaagaagu|hadhaagu\s+.*\d""").containsMatchIn(s)
    }

    /**
     * True when the text is a transfer or receive receipt.
     * Parsing balance from these during an active USSD session will hijack the session.
     */
    private fun isTransferOrReceiveReceipt(s: String): Boolean {
        val low = s.lowercase()
        if (low.contains("ayaad u dirtay") || low.contains("ka heshay") || low.contains("waxaad slsh")) {
            return true
        }
        if (low.contains("waxaad") && low.contains("sariftay")) return true
        if (low.contains("tixraac") && (low.contains("sariftay") || low.contains("waxaad"))) return true
        // eDahab / exchange confirmation — "lacag dhan X Shilling oo u dhiganta Y Dollar U sariftay"
        if (low.contains("u sariftay") && (low.contains("shilling") || low.contains("dhiganta"))) return true
        if (low.contains("oo u dhiganta") && low.contains("dollar") && low.contains("sariftay")) return true
        return false
    }

    /**
     * True when the phone/RIL layer reports an invalid MMI or connection problem. Often appears
     * stacked in one accessibility dump with unrelated carrier text; do not parse amounts from it.
     */
    fun looksLikeStackedPhoneUssdModemError(s: String): Boolean {
        val t = s.lowercase()
        return t.contains("connection problem") ||
            t.contains("invalid mmi") ||
            t.contains("problem connecting") ||
            t.contains("problem or invalid mmi") ||
            (t.contains("mmi code") && (t.contains("invalid") || t.contains("connection")))
    }

    /**
     * One representative line for a failed balance check, instead of every intermediate USSD
     * step glued together. A balance attempt can pass through a real menu screen, a transient
     * modem error, and a stale leftover menu before giving up; joining them all into one string
     * (e.g. "Connection problem or invalid mmi code Adeeg Sarifka 1- Itus Hadhaagaaga") reads as
     * gibberish. Prefer the modem-error line when one occurred (that is the actual carrier
     * problem); otherwise fall back to the last non-noise message.
     */
    fun pickBalanceFailureDetail(results: List<UssdResult>, fallback: String): String {
        val messages = results.filterIsInstance<UssdResult.Message>().map { it.text }
        messages.lastOrNull { looksLikeStackedPhoneUssdModemError(it) }
            ?.let { return it.replace('\n', ' ').trim() }
        messages.lastOrNull { it.isNotBlank() && !looksLikeAppNotificationOrStatusNoise(it) }
            ?.let { return it.replace('\n', ' ').trim() }
        return fallback
    }

    /**
     * True when the text indicates a terminal carrier/modem error that should abort the session.
     */
    fun isHardFailure(text: String): Boolean {
        val t = text.lowercase()
        if (t.isBlank()) return false
        return looksLikeStackedPhoneUssdModemError(t) ||
            t.contains("aurtimeout") ||
            t.contains("aur timeout") ||
            t.contains("internal server error") ||
            t.contains("internal service error") ||
            t.contains("server error") ||
            t.contains("service error") ||
            t.contains("session busy") ||
            // eDahab: "Codsiyo badan ayaa laga diray lambarkaaga. Fadlan isku day …" (too many requests).
            t.contains("codsiyo badan") ||
            // Somtel: "Error occurred (546).Please try after some time." — carrier busy, retry later.
            (t.contains("error occurred") && t.contains("try after")) ||
            t.contains("try after some time") ||
            t.contains("network error") ||
            t.contains("try again later") ||
            t.contains("ussd_return_failure") ||
            t.contains("invalid menu") ||
            t.contains("invalid option") ||
            t.contains("select valid") ||
            t.contains("valid option") ||
            // "Fadlan dooro" alone is Telesom's "choose a valid option" error; followed by numbered
            // choices it is a menu, e.g. a bank's "Fadlan dooro xisaabta Bangiga 1. … 2. …".
            (t.contains("fadlan dooro") && !hasNumberedChoices(t))
    }

    /** Two or more "1. Text" style options: a menu to answer, not an error. */
    fun hasNumberedChoices(text: String): Boolean =
        Regex("""(?<![\d.$])\d{1,2}\s*[.)]\s*[A-Za-z]""").findAll(text).count() >= 2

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
