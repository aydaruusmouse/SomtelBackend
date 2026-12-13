package com.sarif.auto

/**
 * Screen text → meaning, for everything [UssdAccessibilityService] reads off the phone: which
 * window is the carrier USSD dialog, what prompt it shows (PIN, menu, amount, bank secret,
 * Ma hubtaa), whether a stale dialog still blocks the next dial, and which of two captures is the
 * real reply. Pure functions of the text so every real Telesom/ZAAD screen can be unit-tested.
 */
object UssdScreens {

    /** A dump line that is only what we typed (digits, masked PIN dots, amount). */
    private val TYPED_VALUE_LINE = Regex("""^[\d•●*.,\s]+$""")

    internal fun looksLikeInputPrompt(blob: String): Boolean =
        // Portal flow: a USSD screen with a Send button is asking for the next step, whatever it says.
        (UssdPinBridge.exactFlowSteps && blob.lowercase().let { it.contains("send") && !it.contains("running") }) ||
            looksLikeNumberEntryPrompt(blob) ||
            looksLikeSendSummaryPinPrompt(blob) ||
            looksLikeUssdMenuPrompt(blob) ||
            looksLikePostPinServiceMenu(blob) ||
            looksLikeAmountEntryPrompt(blob) ||
            looksLikeMiscInfoEntryPrompt(blob) ||
            BalanceParser.looksLikeValueEntryPrompt(blob) ||
            looksLikeBankSecretNumberPrompt(blob) ||
            looksLikeUssdPinPrompt(blob)

    /** Lines of a dialog dump minus what we typed (digits, masked PIN, the injected value). */
    internal fun screenSignature(blob: String, injected: String?): Set<String> =
        blob.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != injected && !TYPED_VALUE_LINE.matches(it) }
            .toSet()

    internal fun looksLikeLingeringUssdDialog(blob: String): Boolean {
        if (blob.length < 8) return false
        return blob.contains("hadhaag") ||
            blob.contains("dooro adeega") ||
            blob.contains("itus hadhaaga") ||
            blob.contains("geli pin") ||
            blob.contains("fadlan geli") ||
            blob.contains("connection problem") ||
            blob.contains("invalid mmi") ||
            blob.contains("problem connecting") ||
            blob.contains("session busy") ||
            blob.contains("network error") ||
            // Telesom "Internal service error please try again" — left open it stacks under the
            // next dial and replays its text as if the new request failed too.
            blob.contains("service error") ||
            blob.contains("server error") ||
            blob.contains("please try again") ||
            blob.contains("zaad") ||
            SendMoneyUssdInteractive.isInsufficientBalanceMessage(blob) ||
            Regex("""(?i)slsh\s*[\d,]+""").containsMatchIn(blob)
    }

    internal fun mayHoldUssdOrMmi(pkg: String): Boolean =
        phoneWindowSortScore(pkg) > 0 || pkg.equals("com.android.systemui", ignoreCase = true)

    /** Prefer system phone / telecom layers so we do not pick [BuildConfig.APPLICATION_ID] first. */
    internal fun phoneWindowSortScore(pkg: String): Int {
        val p = pkg.lowercase()
        return when {
            p.contains("android.phone") -> 100
            p.contains("server.telecom") -> 95
            p.contains("incallui") -> 90
            p.contains("smart.caller") -> 85
            p.contains("dialer") -> 80
            p.contains("transsion") && (p.contains("call") || p.contains("phone")) -> 75
            p.contains("mediatek") && p.contains("telephony") -> 70
            else -> 0
        }
    }

    /**
     * USSD runs in the phone stack. Never treat our own UI as USSD: the disclaimer contains
     * the word "USSD", which previously matched and drove "Start monitor" clicks.
     */
    internal fun isLikelyUssdWindow(pkg: String, blob: String): Boolean {
        if (pkg.equals(BuildConfig.APPLICATION_ID, ignoreCase = true)) return false
        // System MMI / connection error (often SystemUI) must be visible to AX while PIN is armed.
        if (BalanceParser.looksLikeStackedPhoneUssdModemError(blob)) return true
        // Third-party wallet app chrome (eDahab, etc.) or a live in-call screen — reject even if
        // the package happens to be the phone/dialer stack (real call in progress).
        if (BalanceParser.looksLikeNonUssdForeignAppCapture(blob)) return false
        // Dialer call log / keypad, status bar, launcher in a phone-stack window: a "1:32 PM" line
        // there reads as menu option 1.
        if (looksLikeNonUssdPhoneChrome(blob)) return false
        // PIN / menu keys are only ever typed into the phone's own USSD dialog — never into another
        // app whose screen happens to mention a PIN or a menu.
        return isUssdDialogPackage(pkg)
    }

    /**
     * Only the phone / telephony stack hosts the carrier USSD dialog. Every other package (Messages,
     * wallet apps, launcher, SystemUI heads-up) is ignored, so its text is never read, typed into or
     * stored.
     */
    internal fun isUssdDialogPackage(pkg: String): Boolean {
        if (isPhoneStackPackage(pkg)) return true
        val p = pkg.lowercase()
        return p.contains("stk") || p.contains("ussd")
    }

    /** USSD copy often uses “gali” (not “geli”), e.g. “Fadlan gali pinka” (bank PIN). */
    internal fun blobHasSomaliEnterVerb(b: String): Boolean =
        b.contains("geli") || b.contains("gali")

    internal fun blobLooksLikeCarrierPinScreen(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("zaad") || b.contains("[-zaad")) return true
        if (looksLikeBankSecretNumberPrompt(blob)) return true
        if (blobHasSomaliEnterVerb(b) && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("enter your pin")) return true
        return false
    }

    /** True when dump is Samsung launcher, Bixby widget strip, dial-pad chrome, or status bar — not USSD. */
    internal fun looksLikeNonUssdPhoneChrome(blob: String): Boolean {
        if (BalanceParser.looksLikeAppNotificationOrStatusNoise(blob)) return true
        // eDahab-style wallet app chrome or a live phone call screen — never the carrier USSD popup.
        if (BalanceParser.looksLikeNonUssdForeignAppCapture(blob)) return true
        val b = blob.lowercase()
        if (b.contains("balance monitor active") || b.contains("sending balance ussd")) return true
        if (b.contains("last reply:") && (b.contains("898") || b.contains("edahab") || b.contains("sariftay"))) {
            return true
        }
        // Android status bar / notification shade: network speed widget is definitive non-USSD signal.
        if (b.contains("kb/s") || b.contains("mb/s")) return true
        // Notification shade identified by "X notification:" label line and no carrier anchor.
        if ((b.contains(" notification:") || b.contains("\nnotification:")) && !hasCarrierUssdAnchor(blob)) return true
        // Status bar dump whose first text line is a clock time (e.g. "1:32 AM") + no carrier words.
        val firstNonEmpty = blob.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (Regex("""^\d{1,2}:\d{2}\s*(?:AM|PM|am|pm)?$""").matches(firstNonEmpty) &&
            !hasCarrierUssdAnchor(blob)) return true
        // Launcher pager without carrier text (USSD never uses this copy).
        if (b.contains("page 1 of 2") && !hasCarrierUssdAnchor(blob)) return true
        if (b.contains("page 1 of 2") && (b.contains("widget") || b.contains("weather") || b.contains("camera"))) {
            return true
        }
        if (b.contains("current weather") && b.contains("forecast")) return true
        if (b.contains("today widget") || b.contains("today, thursday") || b.contains("today, friday")) return true
        if (b.contains("partly cloudy") || b.contains("rain likely tomorrow")) return true
        if (b.contains("more options") && b.contains("voicemail") && b.contains("search")) return true
        if (b.contains("asterisk") && b.contains("wxyz") && b.contains("voicemail")) return true
        return false
    }

    /**
     * Sarif / ZAAD flash receipt in the USSD stack (e.g. “Tixraac… Waxaad … u sariftay SLSH…”).
     * Not an interactive step — must not score above “Fadlan Geli lacagta” or the amount is skipped.
     */
    internal fun looksLikeFlashTransferReceipt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("ayaad u dirtay") || b.contains("ka heshay")) return true
        if (b.contains("waxaad slsh")) return true
        if (b.contains("waxaad") && b.contains("sariftay")) return true
        if (b.contains("tixraac") && (b.contains("sariftay") || b.contains("waxaad"))) return true
        // Bank-to-account deposit / top-up receipt in USSD (same scoring as flash receipt).
        if (b.contains("ku shub") || b.contains("shubtey") || b.contains("shubay") || b.contains("shubtay")) return true
        if (b.contains("bank account") || b.contains("account-kaaga") || b.contains("account kaaga")) return true
        if (Regex("""(?i)waxaad\s*\$""").containsMatchIn(b) && (b.contains("shub") || b.contains("bank"))) return true
        return false
    }

    /**
     * Incoming SMS notification shade / heads-up (e.g. 898 deposit) — not the interactive USSD dialog.
     * Capturing this mid-PIN/menu causes "invalid option" / endless loading.
     */
    internal fun looksLikeIncomingSmsHeadsUp(blob: String): Boolean {
        val t = blob.trim()
        if (t.length < 12) return false
        if (BalanceParser.looksLikeAppNotificationOrStatusNoise(t)) return true
        if (BalanceParser.looksLikeSmsNoiseUssdCapture(t)) return true
        val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return false
        val first = lines.first()
        val hasExpand = t.contains("Expand", ignoreCase = true)
        val shortCodeFirst = first.matches(Regex("""^\d{3,6}$"""))
        if (shortCodeFirst && (hasExpand || looksLikeFlashTransferReceipt(t))) return true
        // Notification dump often prefixes the short code then the SMS body.
        if ((t.startsWith("898") || t.startsWith("222")) &&
            (hasExpand || looksLikeFlashTransferReceipt(t)) &&
            !t.contains("Cancel", ignoreCase = true)
        ) {
            return true
        }
        val b = t.lowercase()
        if (b.contains("edahab") && (hasExpand || looksLikeFlashTransferReceipt(t) || b.contains("sariftay"))) {
            return true
        }
        return false
    }

    /** Somali/Telesom USSD almost always mentions service or money; launcher dumps do not. */
    internal fun hasCarrierUssdAnchor(blob: String): Boolean {
        if (looksLikeFlashTransferReceipt(blob)) return true
        val b = blob.lowercase()
        return b.contains("zaad") || b.contains("sarifka") || b.contains("adeeg") ||
            b.contains("hadhaag") || b.contains("xisaab") || b.contains("dooro") ||
            b.contains("itus hadhaaga") || b.contains("lacag") || b.contains("geli") ||
            b.contains("gali") || b.contains("fadlan") || b.contains("dara-salaam") ||
            b.contains("maclum") || b.contains("macluum") || b.contains("bank") ||
            b.contains("hubtaa") ||
            Regex("""\$[\d,.]+""").containsMatchIn(blob) ||
            Regex("""(?i)slsh\s*[\d,]+""").containsMatchIn(blob)
    }

    /** Prefer dialogs that look like live USSD over stale balance-only dumps when several phone windows exist. */
    internal fun ussdBlobPriorityScore(blob: String): Int {
        if (blob.isBlank()) return 0
        if (blobContainsAppDisclaimerJunk(blob)) return 0
        if (looksLikeNonUssdPhoneChrome(blob)) return 0
        // SMS heads-up must never beat the live USSD dialog (causes invalid menu / MMI).
        if (looksLikeIncomingSmsHeadsUp(blob)) return 0
        // Success receipt must be capturable (focus often returns to our app here). Keep below
        // interactive prompts (95) so "Fadlan Geli lacagta" still wins when both appear in dumps.
        if (looksLikeFlashTransferReceipt(blob)) return 84
        // Terminal "not enough balance" (e.g. Somtel "Hadhaa Kugu Filani Kuuguma Jiro. OK"): short,
        // but must be captured so the send stops at once and the dialog is closed.
        if (SendMoneyUssdInteractive.isInsufficientBalanceMessage(blob)) return 86
        if (looksLikeTransferConfirmationPrompt(blob)) return 88
        if (blobLooksLikeCarrierPinScreen(blob)) return 92
        if (looksLikeAmountEntryPrompt(blob) || looksLikeMiscInfoEntryPrompt(blob) ||
            looksLikeBankSecretNumberPrompt(blob) || BalanceParser.looksLikeValueEntryPrompt(blob) ||
            looksLikeNumberEntryPrompt(blob) || looksLikeSendSummaryPinPrompt(blob) || looksLikeUssdPinPrompt(blob)
        ) {
            return 95
        }
        if (blobLooksLikeCarrierUssdSnapshot(blob)) return 100
        if (blobLooksLikeLenientUssdOverlay(blob) && hasCarrierUssdAnchor(blob)) return 80
        if (blobLooksLikeLenientUssdOverlay(blob)) return 25
        return 5
    }

    internal fun selectBetterUssdCapture(a: String, b: String): String {
        val sa = ussdBlobPriorityScore(a)
        val sb = ussdBlobPriorityScore(b)
        if (sb > sa) return b
        if (sa > sb) return a
        val aErr = BalanceParser.looksLikeStackedPhoneUssdModemError(a)
        val bErr = BalanceParser.looksLikeStackedPhoneUssdModemError(b)
        return when {
            aErr && !bErr -> b
            !aErr && bErr -> a
            a.length != b.length -> if (a.length < b.length) a else b
            else -> a
        }
    }

    /** True if this is real carrier USSD text, not the home screen / widgets. */
    internal fun isPlausibleUssdCapture(blob: String): Boolean {
        if (blob.isBlank()) return false
        if (ussdBlobPriorityScore(blob) >= 70) return true
        // Portal flow: any USSD input screen (text + Send button) is the next step, whatever its
        // wording ("1. Akoonnadayda 2. Akoon Kale" scored low and waited ~2 s of retries).
        if (UssdPinBridge.exactFlowSteps) {
            val b = blob.lowercase()
            val text = b.replace("cancel", "").replace("send", "").replace("ok", "").trim()
            if (b.contains("send") && text.length >= 3 && !looksLikeNonUssdPhoneChrome(blob)) return true
        }
        return false
    }

    /** When two windows score the same, prefer a clean snapshot over RIL error stacks and shorter over longer. */
    internal fun preferSameScoreUssdBlobOver(candidate: String, currentBest: String): Boolean {
        val cErr = BalanceParser.looksLikeStackedPhoneUssdModemError(candidate)
        val bErr = BalanceParser.looksLikeStackedPhoneUssdModemError(currentBest)
        return when {
            cErr && !bErr -> false
            !cErr && bErr -> true
            candidate.length < currentBest.length -> true
            else -> false
        }
    }

    /** True when dumped text is clearly the carrier USSD dialog, not random system chrome. */
    internal fun blobLooksLikeCarrierUssdSnapshot(blob: String): Boolean {
        if (blob.length < 12) return false
        if (blobContainsAppDisclaimerJunk(blob)) return false
        if (looksLikeNonUssdPhoneChrome(blob)) return false
        val b = blob.lowercase()

        if (looksLikeFlashTransferReceipt(blob)) return false

        if (b.contains("dooro") && b.contains("adeega")) return true
        if (b.contains("itus hadhaaga")) return true
        if (b.contains("hadhaageedu") || b.contains("hadhaagaagu")) return true
        if (b.contains("hadhaaga") && Regex("""\d""").containsMatchIn(blob)) return true
        if (b.contains("slsh") || b.contains("[-zaad")) return true
        if (b.contains("lacag dirid") || b.contains("lacag labixid")) return true
        if (looksLikeAmountEntryPrompt(blob)) return true
        if (looksLikeMiscInfoEntryPrompt(blob)) return true
        if (BalanceParser.looksLikeValueEntryPrompt(blob)) return true
        if (looksLikeBankSecretNumberPrompt(blob)) return true
        if (blobHasSomaliEnterVerb(blob) && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("zaad") && b.contains("pin")) return true
        return false
    }

    /**
     * Broader match when the balance screen uses short Somali/English lines without the main menu header.
     */
    internal fun blobLooksLikeLenientUssdOverlay(blob: String): Boolean {
        if (blob.length < 24) return false
        if (blobContainsAppDisclaimerJunk(blob)) return false
        if (looksLikeNonUssdPhoneChrome(blob)) return false
        val b = blob.lowercase()
        
        if (b.contains("ayaad u dirtay") || b.contains("ka heshay") || b.contains("waxaad slsh")) {
            return false
        }
        
        if (b.contains("start monitor") || b.contains("stacked code per step")) return false
        if (b.contains("ussd behavior depends")) return false
        if (Regex("""(?i)slsh\s*[\d,]+|slsh\s*\d""").containsMatchIn(blob)) return true
        if (Regex("""(?i)hadhaag|haraaga|hareeraha|irirsinka|jeeg""").containsMatchIn(blob)) return true
        if (Regex("""(?i)\b(waa|waa\s+)\s*slsh""").containsMatchIn(blob)) return true
        // Numbered menu + Send/Cancel exists on dialer too — require a carrier/menu anchor.
        if (Regex("""(?m)^\s*\d+[\).\-\:]\s+\p{L}""").containsMatchIn(blob) && b.contains("send") && b.contains("cancel")) {
            return hasCarrierUssdAnchor(blob)
        }
        if (b.contains("send") && b.contains("cancel") && blob.length >= 48 &&
            Regex("""\d{2,}""").containsMatchIn(blob)
        ) {
            return hasCarrierUssdAnchor(blob)
        }
        return false
    }

    internal fun blobContainsAppDisclaimerJunk(blob: String): Boolean {
        if (BalanceParser.looksLikeAppNotificationOrStatusNoise(blob)) return true
        val b = blob.lowercase()
        return (b.contains("ussd behavior depends") && b.contains("stacked code per step")) ||
            b.contains("balance monitor active")
    }

    internal fun isPhoneStackPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        if (p.equals(BuildConfig.APPLICATION_ID, ignoreCase = true)) return false
        return p.contains("android.phone") ||
            p.contains("server.telecom") ||
            p.contains("incallui") ||
            p.contains("smart.caller") ||
            (p.contains("dialer") && !p.equals(BuildConfig.APPLICATION_ID, ignoreCase = true)) ||
            (p.contains("transsion") && (p.contains("call") || p.contains("phone"))) ||
            p.contains("telephonyui") ||
            (p.contains("samsung") && (p.contains("phone") || p.contains("call") || p.contains("telecom"))) ||
            (p.contains("sec.android") && (p.contains("phone") || p.contains("call") || p.contains("telephony"))) ||
            p.contains("mediatek") && p.contains("telephony")
    }

    /** True when the armed menu step is the send-money amount (e.g. `0.3`), not a menu index. */
    internal fun isArmedMenuKeySendAmount(menuKey: String, preferredAmount: String?): Boolean {
        val m = menuKey.trim()
        if (m.contains('.') && m.matches(Regex("""^\d+\.\d{1,6}$"""))) return true
        val pref = preferredAmount?.trim()
        if (pref.isNullOrEmpty()) return false
        // Require a decimal on at least one side so `1` (menu) is not treated as amount `1`.
        if (!m.contains('.') && !pref.contains('.')) return false
        return m == pref
    }

    /**
     * Dara-Salaam / bank USSD: “Fadlan Geli Numberkaaga sirta ee Bangiga” (no English “pin” word).
     */
    internal fun looksLikeBankSecretNumberPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("numberkaaga") && b.contains("sirt")) return true
        if (b.contains("bangiga") && b.contains("sirt")) return true
        if (b.contains("bangi") && b.contains("sirt") && b.contains("number")) return true
        // “Numberkaaga … Bangiga” without “sirt” in some carrier builds.
        if (b.contains("numberkaaga") && (b.contains("bangiga") || b.contains("bangi"))) return true
        if (blobHasSomaliEnterVerb(b) && b.contains("account") && (b.contains("bang") || b.contains("bank"))) {
            return true
        }
        // Shorter carrier copy: “geli/gali … bang” without explicit “sirt” (bank BIN still goes here).
        if (blobHasSomaliEnterVerb(b) && (b.contains("bang") || b.contains("bank"))) return true
        return false
    }

    /**
     * Screens where an armed digit string is typed into the USSD field: service PIN, bank secret,
     * or maclumadka / reference (`{BANK_PIN}` e.g. 333999) — those often lack the word “pin”.
     */
    internal fun looksLikeArmedPinEntryScreen(blob: String): Boolean {
        if (looksLikeUssdPinPrompt(blob)) return true
        if (looksLikeMiscInfoEntryPrompt(blob)) return true
        return false
    }

    internal fun looksLikeUssdPinPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("enter your pin")) return true
        // eDahab: "Geli lambarka sirta ah" (enter the secret number). Never its "Xaqiijin: riix 8 …
        // (Ha gelin lambarka sirta …)" screen — that one says NOT to enter the PIN.
        if (b.contains("lambar") && b.contains("sirt") && !b.contains("ha gelin") && !b.contains("riix")) return true
        if (looksLikeBankSecretNumberPrompt(blob)) return true
        if (b.contains("pinka") || b.contains("pinkada") || b.contains("pink-ka")) return true
        // eDahab's last transfer screen: "… ayaad u diraysaa NAME (number). Gel PIN-Kaaga".
        if (b.contains("pin-kaaga") || b.contains("pin kaaga") || Regex("""(^|\s)gel\s+pin""").containsMatchIn(b)) return true
        if (blobHasSomaliEnterVerb(b) && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink"))) return true
        if ((b.contains("zaad") || b.contains("[-zaad")) && b.contains("pin")) return true
        return (b.contains("pin") || b.contains("pink")) &&
            (b.contains("enter") || blobHasSomaliEnterVerb(b) || b.contains("fadlan") || b.contains("your pin"))
    }

    /** Right after PIN submit, carrier shows service list (same lines as menu picker). */
    internal fun looksLikePostPinServiceMenu(blob: String): Boolean =
        BalanceParser.looksLikeZaadPostPinServiceMenu(blob)

    /** “Fadlan Geli lacagta” / enter amount — not a numbered menu but still needs menu-key inject path. */
    internal fun looksLikeAmountEntryPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("pink") || b.contains("pin")) return false
        // "Fadlan dooro lacag: 1.Dollar 2.Shilling" — a currency menu, not the amount screen.
        // "Geli Lambarka aad Lacagta Dirayso" asks for the receiver's number, not the amount.
        if (b.contains("lambar") || b.contains("lamabar") || b.contains("numbar") || b.contains("number") ||
            b.contains("meherad") || b.contains("macmiil")
        ) return false
        if (b.contains("dooro") ||Regex("""(^|\s)[1-9]\s*[.)]\s*\p{L}""").containsMatchIn(b)) return false
        if (blobHasSomaliEnterVerb(b) && b.contains("lacag")) return true
        if (b.contains("fadlan") && b.contains("lacag")) return true
        return false
    }

    /** Screen identity for flow steps: words only (typed digits / amounts don't make a new screen). */
    internal fun flowScreenKey(blob: String): String =
        blob.lowercase().filter { it.isLetter() }

    /**
     * Portal flow: type the step's value on the next new USSD input screen, whatever its wording —
     * the order of the configured steps decides what goes where. Null = not a flow (normal rules).
     */
    internal fun decideFlowStepInput(pkg: String, blob: String, value: String?, lastTypedScreen: String): ArmedInput? {
        if (value.isNullOrEmpty()) return null
        // Flow: follow the configured steps — the screen's wording doesn't matter, only that it is
        // the phone's USSD dialog (never another app).
        if (pkg.equals(BuildConfig.APPLICATION_ID, ignoreCase = true) || !isUssdDialogPackage(pkg)) {
            return ArmedInput.NotHere(screenRead = false)
        }
        val b = blob.lowercase()
        // Still loading, or a carrier/modem error: leave it to the normal handling.
        if (b.contains("running") || BalanceParser.looksLikeStackedPhoneUssdModemError(blob)) return null
        // An input screen has a Send button; a result screen only OK / Cancel.
        if (!b.contains("send")) return ArmedInput.NotHere(screenRead = true)
        val key = flowScreenKey(blob)
        if (key.isEmpty() || key == lastTypedScreen) return ArmedInput.NotHere(screenRead = true)
        return ArmedInput.Type(value, bankPinOnBankSirta = false, note = "flow step (as configured)")
    }

    /**
     * eDahab's last transfer screen: "0.12 Dollar oo khidmadiisu tahay:0 ayaad u diraysaa NAME (number)
     * …" with an input box — the flow's PIN step is typed here.
     */
    internal fun looksLikeSendSummaryPinPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        return b.contains("u diraysaa") || b.contains("khidmad")
    }

    /** "Geli Lambarka aad Lacagta Dirayso" / "Enter number" — the receiver / merchant number screen. */
    internal fun looksLikeNumberEntryPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("pin") || b.contains("sirta")) return false
        val enter = blobHasSomaliEnterVerb(b) || b.contains("geli") || b.contains("gali") || b.contains("enter")
        // eDahab spells it both "Lambarka" and "Lamabarka".
        return enter && (b.contains("lambar") || b.contains("lamabar") || b.contains("numbar") || b.contains("number"))
    }

    /**
     * “Fadlan gali maclumadka” / macluumaad (enter reference or extra info) — often **1** then bank PIN.
     */
    internal fun looksLikeMiscInfoEntryPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("maclum") || b.contains("macluum")) return true
        if (blobHasSomaliEnterVerb(b) && b.contains("xog")) return true
        return false
    }

    /** “Ma hubtaa … 1. Haa / 2. Maya” — final transfer confirm; dialog often closes right after Send. */
    internal fun looksLikeTransferConfirmationPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (!b.contains("hubtaa")) return false
        return b.contains("haa") || b.contains("maya") ||
            Regex("""(?m)^\s*1[\).\-\:]""").containsMatchIn(blob)
    }

    internal fun looksLikeUssdMenuPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (looksLikeTransferConfirmationPrompt(blob)) return true
        if (BalanceParser.looksLikeTelesom800RootMenuBeforeZaad(blob)) return false
        // ZAAD service / balance option screens — these must win even if the node dump still contains
        // “PIN” from the previous step; an early looksLikeUssdPinPrompt-only gate blocked menu “1”
        // and left users stuck on Dooro adeega / Itus hadhaaga.
        if (b.contains("dooro") && b.contains("adeega")) return true
        if (b.contains("itus hadhaaga")) return true
        if (b.contains("lacag dirid")) return true
        if (Regex("""(?m)^\s*1[\).\-\:]""").containsMatchIn(blob)) return true
        if (Regex("""(?m)^\s*2[\).\-\:]""").containsMatchIn(blob)) return true
        if (Regex("""(?i)\b(press|choose|select|dooro|riix)\s*\d+\b""").containsMatchIn(blob)) return true
        if (looksLikeUssdPinPrompt(blob)) return false
        return false
    }

    /** What an armed PIN / menu key does on one window's screen. */
    sealed class ArmedInput {
        /**
         * Not typed on this window. [screenRead]: it was the USSD dialog with an input field, just
         * not one this step answers (the caller still remembers the screen before moving on).
         */
        data class NotHere(val screenRead: Boolean) : ArmedInput()
        /** Bank secret screen with no bank PIN configured: type nothing, deliver the screen. */
        data class Skip(val why: String) : ArmedInput()
        /** Type [text] and press Send. */
        data class Type(val text: String, val bankPinOnBankSirta: Boolean, val note: String? = null) : ArmedInput()
    }

    /**
     * The inject decision for one window: is this the carrier dialog the armed [pin] / [menuKey]
     * belongs on, and what exactly gets typed. [prefAmount] is the send amount (typed on
     * "Fadlan Geli lacagta" whatever the template line says); [bankPinDigits] is typed on the bank
     * secret screen when the template's step lands there early.
     */
    internal fun decideArmedInput(
        pkg: String,
        blob: String,
        pin: String?,
        menuKey: String?,
        prefAmount: String?,
        bankPinDigits: String?,
    ): ArmedInput {
        if (!isLikelyUssdWindow(pkg, blob)) return ArmedInput.NotHere(screenRead = false)
        if (pin != null && !looksLikeArmedPinEntryScreen(blob)) return ArmedInput.NotHere(screenRead = false)
        if (pin == null && menuKey == null) return ArmedInput.NotHere(screenRead = false)
        val bankSirta = looksLikeBankSecretNumberPrompt(blob)
        val substitutingBankPinOnBankSirta = menuKey != null &&
            bankSirta &&
            !bankPinDigits.isNullOrBlank() &&
            menuKey != bankPinDigits &&
            (
                // Amount step landed on bank PIN screen (common when amount is whole "1").
                menuKey == prefAmount ||
                    isArmedMenuKeySendAmount(menuKey, prefAmount) ||
                    // Template "1" (macluumaad / confirm) while bank sirta is already up —
                    // inject bank PIN now instead of skipping and waiting for {BANK_PIN}.
                    (menuKey.length in 1..2 && menuKey.all { it.isDigit() })
                )
        if (pin != null) return ArmedInput.Type(pin, bankPinOnBankSirta = false)
        menuKey!!
        var note: String? = null
        val fillText = when {
            substitutingBankPinOnBankSirta -> {
                note = "bank secret prompt — injecting bank PIN (armed menuKey=$menuKey)"
                bankPinDigits!!
            }
            looksLikeAmountEntryPrompt(blob) && !prefAmount.isNullOrBlank() -> {
                if (prefAmount != menuKey) note = "lacagta screen — inject $prefAmount not template $menuKey"
                prefAmount
            }
            else -> menuKey
        }
        // The bank secret screen ("Fadlan Geli Numberkaaga sirta …") also reads as a free-text value
        // prompt; it must still get the bank PIN or nothing, never the amount / a menu key.
        if (!looksLikeUssdMenuPrompt(blob) && !looksLikeAmountEntryPrompt(blob) &&
            !looksLikeNumberEntryPrompt(blob) && !looksLikeSendSummaryPinPrompt(blob) &&
            !looksLikeMiscInfoEntryPrompt(blob) && !(BalanceParser.looksLikeValueEntryPrompt(blob) && !bankSirta)
        ) {
            if (bankSirta && isArmedMenuKeySendAmount(menuKey, prefAmount) && bankPinDigits.isNullOrBlank()) {
                return ArmedInput.Skip("bank sirta + armed amount $menuKey but bank PIN not configured")
            }
            // Duplicate template "1" on bank sirta with no bank PIN configured — advance only.
            // When bank PIN is configured, substitutingBankPinOnBankSirta injects it (no skip).
            if (bankSirta && menuKey == "1" && !substitutingBankPinOnBankSirta && bankPinDigits.isNullOrBlank()) {
                return ArmedInput.Skip("bank sirta + menuKey=1, no bank PIN configured")
            }
            if (!bankSirta) return ArmedInput.NotHere(screenRead = true)
        }
        return ArmedInput.Type(fillText, substitutingBankPinOnBankSirta, note)
    }

    /** A phone dialog whose only content is the PIN we typed (plus OK/Cancel/Send buttons). */
    internal fun looksLikePinEcho(text: String, pin: String): Boolean {
        if (pin.length < 4 || !text.contains(pin)) return false
        val rest = text.replace(pin, " ").lowercase()
            .replace(Regex("""\b(ok|cancel|send|dismiss|close)\b"""), " ")
            .replace(Regex("""[\s\-*#.:]+"""), "")
        return rest.isEmpty()
    }
}
