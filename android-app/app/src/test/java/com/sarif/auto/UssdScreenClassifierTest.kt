package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/**
 * Every screen the balance / send-money flows can see right after the PIN is sent, checked against
 * the classifiers that decide "menu ready", "still on PIN", "receipt", "noise" or "modem error".
 * Screen texts are copied from real Telesom/ZAAD captures (logcat `USSD AX: dialog event …`).
 */
class UssdScreenClassifierTest {

    // --- Real screens ---------------------------------------------------------------------------

    /** Exact dialog event from the phone (event.text items joined with '\n'). */
    private val zaadMenuEvent =
        "ADEEGA SARIFKA\n1. Itus Hadhaaga\n2. Lacag labixid\n3. Lacag Dirid\n4. Maaraynta\n5. Kale\nCancel\nSend"

    /** Same menu flattened into one line, as some OEMs deliver it. */
    private val zaadMenuOneLine =
        "ADEEGA SARIFKA 1. Itus Hadhaaga 2. Lacag labixid 3. Lacag Dirid 4. Maaraynta 5. Kale"

    private val dooroAdeegaMenu = "Dooro Adeega\n1. Itus Hadhaaga\n2. Lacag Dirid\n3. Kaarka"

    private val bankMenu = "Dara-Salaam Bank\n1. Itus hadhaaga\n2. lacag Dhigasho\n3. lacag labixid\nCancel\nSend"

    private val pinPrompt = "<-ZAAD SERVICES- >\nFadlan Geli PIN-kaaga(Enter Your PIN).\nCancel\nSend"

    private val transferReceipt = "Waxaad \$1 ku shubtey bank account-kaaga. Hadhaagaagu waa \$0.5014"

    private val insufficient = "Hadhaagaagu waa 0.0014------4200 OK kuguma filna"

    private val mmiError = "Connection problem or invalid MMI code."

    private val ussdRunning = "USSD code running…"

    private val smsHeadsUp = "898\nExpand\nWaxaad \$5 u sariftay SLSH 42,500. Tixraac 12345"

    private val edahabAppChrome = "eDahab Wallet\nTap to try biometric\nCheck balance"

    private val callScreen = "Ahmed\nVideo call\nVoice call\nMore options"

    // --- Send money: post-PIN "menu ready" gate (source of "-4: post-PIN menu not ready") -------

    @Test
    fun sendAcceptsRealZaadMenuFromDialogEvent() {
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(zaadMenuEvent))
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(zaadMenuOneLine))
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(dooroAdeegaMenu))
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(bankMenu))
    }

    @Test
    fun sendAcceptsTerminalReceiptsAsPostPinScreen() {
        // One-shot transfer codes go straight from PIN to the receipt — no menu ever shows.
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(transferReceipt))
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(insufficient))
    }

    @Test
    fun sendRejectsScreensThatAreNotTheMenu() {
        for (s in listOf("", "  ", "PIN_SENT", "pin_sent", pinPrompt, mmiError, ussdRunning, smsHeadsUp,
            edahabAppChrome, callScreen)) {
            assertFalse("should reject: $s", SendMoneyUssdInteractive.isUsablePostPinScreen(s))
        }
    }

    @Test
    fun stillOnPinPromptDetection() {
        assertTrue(SendMoneyUssdInteractive.looksLikeStillOnPinPrompt(pinPrompt))
        assertTrue(SendMoneyUssdInteractive.looksLikeStillOnPinPrompt("Fadlan gali PIN kaaga"))
        assertFalse(SendMoneyUssdInteractive.looksLikeStillOnPinPrompt(zaadMenuEvent))
        assertFalse(SendMoneyUssdInteractive.looksLikeStillOnPinPrompt(dooroAdeegaMenu))
    }

    // --- Balance: post-PIN menu from dialog event (source of "Could not read your wallet balance")

    @Test
    fun balanceTakesZaadMenuFromDialogEvent() {
        assertEquals(zaadMenuEvent, BalanceUssdInteractive.usablePostPinEventText(zaadMenuEvent))
        assertNotNull(BalanceUssdInteractive.usablePostPinEventText(zaadMenuOneLine))
        assertNotNull(BalanceUssdInteractive.usablePostPinEventText(dooroAdeegaMenu))
    }

    @Test
    fun balanceIgnoresNonMenuDialogEvents() {
        for (s in listOf("", pinPrompt, ussdRunning, mmiError, smsHeadsUp)) {
            assertNull("should ignore: $s", BalanceUssdInteractive.usablePostPinEventText(s))
        }
    }

    @Test
    fun balancePinPromptStillDetection() {
        assertTrue(BalanceUssdInteractive.looksLikeBalancePinPromptStill(pinPrompt))
        assertFalse(BalanceUssdInteractive.looksLikeBalancePinPromptStill(zaadMenuEvent))
    }

    // --- Shared BalanceParser signals -----------------------------------------------------------

    @Test
    fun serviceMenuIsRecognisedButNeverParsedAsBalance() {
        assertTrue(BalanceParser.looksLikeZaadPostPinServiceMenu(zaadMenuEvent))
        assertTrue(BalanceParser.looksLikeZaadPostPinServiceMenu(zaadMenuOneLine))
        // "1." / "2." menu indexes must not become $1.00 / $2.00.
        assertNull(BalanceParser.parseLargestPositiveAmount(zaadMenuEvent))
        assertNull(BalanceParser.parseLargestPositiveAmount(dooroAdeegaMenu))
        assertNull(BalanceParser.parseLargestPositiveAmount(bankMenu))
    }

    @Test
    fun realBalanceScreensParse() {
        assertEquals(BigDecimal("12.34"), BalanceParser.parseLargestPositiveAmount("Hadhaagaagu waa \$12.34"))
        assertEquals(BigDecimal("3.00"), BalanceParser.parseLargestPositiveAmount("Hadhaagaaga: \$3"))
        assertEquals(BigDecimal("1250.00"), BalanceParser.parseLargestPositiveAmount("Hadhaageedu waa SLSH1,250"))
        // Sub-cent wallet must still read as a balance, not "unreadable".
        assertEquals(BigDecimal("0.001"), BalanceParser.parseLargestPositiveAmount("Hadhaagaagu waa \$0.001"))
    }

    @Test
    fun noBalanceFromErrorsReceiptsOrSentinels() {
        for (s in listOf("PIN_SENT", "MENU_READY", "OK", mmiError, "$mmiError\n$zaadMenuEvent\nHadhaaga \$9.99",
            smsHeadsUp, "\$3 ayaad u dirtay 63xxxxxxx", "Session busy\n1. Itus Hadhaaga 2. Lacag Dirid")) {
            assertNull("no balance in: $s", BalanceParser.parseLargestPositiveAmount(s))
        }
    }

    @Test
    fun modemErrorsAndHardFailures() {
        assertTrue(BalanceParser.looksLikeStackedPhoneUssdModemError(mmiError))
        assertTrue(BalanceParser.looksLikeStackedPhoneUssdModemError("Problem connecting. MMI code invalid"))
        assertTrue(BalanceParser.isHardFailure("AURTimeout"))
        assertTrue(BalanceParser.isHardFailure("Session busy, try again later"))
        assertFalse(BalanceParser.isHardFailure(zaadMenuEvent))
        assertFalse(BalanceParser.isHardFailure(pinPrompt))
        // A bank's account picker is a menu to answer (Nov 1: the transfer aborted on it).
        val bankAccounts = "Fadlan dooro xisaabta Bangiga\n1. SARRIFLAHA HAADI\n2. SARRIFLAHA HAADI\nCancel\nSend"
        assertFalse(BalanceParser.isHardFailure(bankAccounts))
        assertFalse(BalanceParser.isHardFailure(bankAccounts.replace("\n", " ")))
        // "Choose a valid option" with no choices is still an error.
        assertTrue(BalanceParser.isHardFailure("Fadlan dooro doorasho sax ah"))
        assertTrue(BalanceParser.isHardFailure("Invalid option. Fadlan dooro"))
        // Amounts are not menu options.
        assertFalse(BalanceParser.hasNumberedChoices("Fadlan dooro \$1.71 \$2.50"))
    }

    @Test
    fun noiseAndForeignScreensAreFlagged() {
        assertTrue(BalanceParser.looksLikeSmsNoiseUssdCapture(smsHeadsUp))
        assertTrue(BalanceParser.looksLikeNonUssdForeignAppCapture(edahabAppChrome))
        assertTrue(BalanceParser.looksLikeNonUssdForeignAppCapture(callScreen))
        assertFalse(BalanceParser.looksLikeSmsNoiseUssdCapture(zaadMenuEvent))
        assertFalse(BalanceParser.looksLikeNonUssdForeignAppCapture(zaadMenuEvent))
    }

    // --- Send outcome ---------------------------------------------------------------------------

    @Test
    fun transferOutcomeFromResults() {
        fun msgs(vararg t: String) = t.map { UssdResult.Message(it) }
        assertTrue(SendMoneyUssdInteractive.transferSucceededInResults(msgs(zaadMenuEvent, transferReceipt)))
        assertFalse(SendMoneyUssdInteractive.transferSucceededInResults(msgs(zaadMenuEvent, insufficient)))
        assertFalse(SendMoneyUssdInteractive.transferSucceededInResults(msgs(zaadMenuEvent, mmiError)))
        // Menu only — nothing confirmed.
        assertFalse(SendMoneyUssdInteractive.transferSucceededInResults(msgs(pinPrompt, zaadMenuEvent)))
    }

    @Test
    fun insufficientFundsWalletIsRead() {
        assertTrue(SendMoneyUssdInteractive.isInsufficientBalanceMessage(insufficient))
        assertEquals(BigDecimal("0.0014"), SendMoneyUssdInteractive.parseBalanceFromInsufficientMessage(insufficient))
        assertEquals(BigDecimal("3.00"),
            SendMoneyUssdInteractive.parseBalanceFromInsufficientMessage("Hadhaagaagu waa \$3.00 kuguma filna"))
        // Somtel bounce: no wallet amount in the text.
        val somtel = "Hadhaa Kugu Filan Kuguma Jiro\nOK"
        assertTrue(SendMoneyUssdInteractive.isInsufficientBalanceMessage(somtel))
        val somtel2 = "Hadhaa Kugu Filani Kuuguma Jiro. OK"
        assertTrue(SendMoneyUssdInteractive.isInsufficientBalanceMessage(somtel2))
        assertTrue(UssdScreens.isPlausibleUssdCapture(somtel2))
        assertTrue(UssdScreens.looksLikeLingeringUssdDialog(somtel2.lowercase()))
    }

    // --- Free-text entry prompts (portal flows) ---------------------------------------------------

    /** Real reply to "2" (Udir Macmiil) under Lacag Dirid — asks for the recipient number. */
    private val mobilePrompt = "Fadlan Geli Mobile-ka\nCancel\nSend"

    @Test
    fun recipientNumberPromptIsValueEntry() {
        assertTrue(BalanceParser.looksLikeValueEntryPrompt(mobilePrompt))
        assertTrue(BalanceParser.looksLikeValueEntryPrompt("Fadlan Geli Mobile-ka Cancel Send"))
    }

    @Test
    fun pinMenusAndReceiptsAreNotValueEntry() {
        assertFalse(BalanceParser.looksLikeValueEntryPrompt(pinPrompt))
        assertFalse(BalanceParser.looksLikeValueEntryPrompt(zaadMenuEvent))
        assertFalse(BalanceParser.looksLikeValueEntryPrompt(transferReceipt))
        assertFalse(BalanceParser.looksLikeValueEntryPrompt("Lacag Dirid\n1. Udir ganacsade\n2. Udir Macmiil\n10. KaBax"))
        assertFalse(BalanceParser.looksLikeValueEntryPrompt("1. Diwaangeli\n2. Caawimo"))
    }

    @Test
    fun eDahabSecretNumberPromptIsPinScreen() {
        assertTrue(UssdScreens.looksLikeUssdPinPrompt("Geli lambarka sirta ah Cancel Send"))
        assertTrue(UssdScreens.looksLikeArmedPinEntryScreen("<-eDahab Service- > Geli lambarka sirta ah"))
        // "Press 8 to continue (do not enter your secret number)" is not where the PIN goes.
        assertFalse(UssdScreens.looksLikeUssdPinPrompt(
            "<-eDahab Service- > Xaqiijin: riix 8 si aad u sii wadato. (Ha gelin lambarka sirta ah)"
        ))
    }

    @Test
    fun eDahabTooManyRequestsIsCarrierFailure() {
        assertTrue(BalanceParser.isHardFailure(
            "<-eDahab Service- > Codsiyo badan ayaa laga diray lambarkaaga. Fadlan isku day 6 daqiiqo kadib"
        ))
    }
}
