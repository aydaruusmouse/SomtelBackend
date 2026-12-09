package com.sarif.auto

import com.sarif.auto.UssdScreens.ArmedInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/**
 * How the accessibility service reads each screen and what it types there, for all three transfer
 * methods (bank *800#, phone-number *806*, portal flow) plus the balance check. Screen texts are the
 * dialog dumps from the Oct 26 1.4.4 phone log (`USSD AX: captured …` / `dialog event …`).
 */
class UssdAccessibilityInputTest {

    private val phone = "com.android.phone"
    private val pin = "1234"
    private val bankPin = "4300"

    // --- Real screens (Oct 26 log) --------------------------------------------------------------

    private val pinPrompt = "<-ZAAD SERVICES- >\nFadlan Geli PIN-kaaga(Enter Your PIN).\nCancel\nSend"
    private val serviceMenu = "ADEEGA SARIFKA\n1. Itus Hadhaaga\n2. Lacag labixid\n3. Lacag Dirid\n" +
        "4. Maaraynta\n5. Dara-Salaam Bank\n10. KaBax\nCancel\nSend"
    private val balanceScreen = "<-ADEEGA SARIFKA- >\nXisaabtaada(2080477-252636388388)\nHadhaageedu waa \$0.5812\nOK"
    private val lacagDiridMenu = "Lacag Dirid\n1. Udir ganacsade\n2. Udir Macmiil\n00. dib u noqo/Back\n10. KaBax\nCancel\nSend"
    private val mobilePrompt = "Fadlan Geli Mobile-ka\nCancel\nSend"
    private val amountPrompt = "Fadlan Geli lacagta\nCancel\nSend"
    private val feePrompt = "Khidmada ma xisaabtada ayaa laga jarayaa?\n1. Haa\n2.Maya\nCancel\nSend"
    private val adminPinPrompt = "Fadlan Geli AdminPIN-kaaga\nCancel\nSend"
    private val flowConfirm = "Mu hubtaa inaad \$0.58 u wareejisid CABDILLAAHI MAXAMED CABDILLAAHI(252636265990)?\n" +
        "1. Haa\n2. Maya\nCancel\nSend"
    private val invalidAdminPin = "Invalid merchant Admin PIN\nOK"
    /** *806* one-shot: the PIN box is on the confirm screen itself. */
    private val oneShotConfirmWithPin = "<--ZAAD SERVICES-- >\nMa hubtaa inaad \$0.58 u dirtid CABDILLAAHI MAXAMED " +
        "CABDILLAAHI (6265990), Fadlan Geli PIN-kaaga\nCancel\nSend"
    private val oneShotReceipt = "<-ADEEGA SARIFKA- >\nTix:16095078700, \$ 0.58 ayaad u dirtay CABDILLAAHI MAXAMED " +
        "CABDILLAAHI(252636265990)\nOK"
    private val ussdRunning = "USSD code running…"

    // Bank (*800# → 5 → 2 → amount → 1 → bank PIN → 1) screens, from the classifier comments.
    private val bankMenu = "Dara-Salaam Bank\n1. Itus hadhaaga\n2. lacag Dhigasho\n3. lacag labixid\nCancel\nSend"
    private val bankInfoPrompt = "Fadlan gali maclumadka\nCancel\nSend"
    private val bankSecretPrompt = "Fadlan Geli Numberkaaga sirta ee Bangiga\nCancel\nSend"
    private val bankConfirm = "Ma hubtaa inaad \$0.58 ku shubtid bank account-kaaga?\n1. Haa\n2. Maya\nCancel\nSend"
    private val bankReceipt = "Waxaad \$0.58 ku shubtey bank account-kaaga. Hadhaagaagu waa \$0.0012\nOK"

    // Things that are on screen but are not the carrier dialog.
    private val smsHeadsUp = "898\nExpand\nTixraac: 16095050549, Waxaad \$0.5 u sariftay SLSH5,475"
    private val mmiError = "Connection problem or invalid MMI code."
    private val launcher = "1:32 PM\nPage 1 of 2\nCamera\nWeather widget"

    private val everyInputScreen = listOf(
        pinPrompt, serviceMenu, lacagDiridMenu, mobilePrompt, amountPrompt, feePrompt, adminPinPrompt,
        flowConfirm, oneShotConfirmWithPin, bankMenu, bankInfoPrompt, bankSecretPrompt, bankConfirm,
    )

    private fun pinOn(blob: String, pkg: String = phone) =
        UssdScreens.decideArmedInput(pkg, blob, pin = pin, menuKey = null, prefAmount = "0.58", bankPinDigits = bankPin)

    private fun keyOn(
        blob: String,
        key: String,
        amount: String? = "0.58",
        bank: String? = bankPin,
        pkg: String = phone,
    ) = UssdScreens.decideArmedInput(pkg, blob, pin = null, menuKey = key, prefAmount = amount, bankPinDigits = bank)

    private fun assertTypes(expected: String, d: ArmedInput) {
        assertTrue("expected to type $expected, got $d", d is ArmedInput.Type)
        assertEquals(expected, (d as ArmedInput.Type).text)
    }

    private fun assertNotTyped(d: ArmedInput) {
        assertTrue("must not type here, got $d", d !is ArmedInput.Type)
    }

    // --- Which window is the carrier dialog -----------------------------------------------------

    @Test
    fun onlyThePhoneStackHostsTheDialog() {
        for (pkg in listOf("com.android.phone", "com.samsung.android.incallui", "com.android.server.telecom",
            "com.samsung.android.app.telephonyui", "com.android.stk")) {
            assertTrue(pkg, UssdScreens.isLikelyUssdWindow(pkg, pinPrompt))
        }
        // Our own app, Messages and the launcher never get a PIN — whatever their text says.
        for (pkg in listOf(BuildConfig.APPLICATION_ID, "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "com.sec.android.app.launcher", "com.android.systemui")) {
            assertFalse(pkg, UssdScreens.isLikelyUssdWindow(pkg, pinPrompt))
        }
        // The modem's MMI error can sit in SystemUI and must still be seen while a PIN is armed.
        assertTrue(UssdScreens.isLikelyUssdWindow("com.android.systemui", mmiError))
        assertFalse(UssdScreens.isLikelyUssdWindow(BuildConfig.APPLICATION_ID, mmiError))
    }

    @Test
    fun phoneWindowsAreSearchedFirst() {
        assertTrue(UssdScreens.phoneWindowSortScore("com.android.phone") >
            UssdScreens.phoneWindowSortScore("com.android.systemui"))
        assertEquals(0, UssdScreens.phoneWindowSortScore(BuildConfig.APPLICATION_ID))
        assertTrue(UssdScreens.mayHoldUssdOrMmi("com.android.systemui"))
        assertFalse(UssdScreens.mayHoldUssdOrMmi("com.sec.android.app.launcher"))
    }

    // --- PIN screens ----------------------------------------------------------------------------

    @Test
    fun everyPinScreenIsRecognised() {
        for (s in listOf(pinPrompt, oneShotConfirmWithPin, adminPinPrompt, bankSecretPrompt,
            "Fadlan gali pinka", "Enter your PIN")) {
            assertTrue("PIN screen: $s", UssdScreens.looksLikeUssdPinPrompt(s))
            assertTrue("armed PIN goes on: $s", UssdScreens.looksLikeArmedPinEntryScreen(s))
        }
    }

    @Test
    fun menusAmountsAndReceiptsAreNotPinScreens() {
        for (s in listOf(serviceMenu, lacagDiridMenu, mobilePrompt, amountPrompt, feePrompt, flowConfirm,
            bankMenu, bankConfirm, balanceScreen, bankReceipt, oneShotReceipt, ussdRunning)) {
            assertFalse("not a PIN screen: $s", UssdScreens.looksLikeUssdPinPrompt(s))
        }
    }

    // --- What gets typed: bank transfer (*800#) -------------------------------------------------

    @Test
    fun bankTransferEveryStepTypesTheRightInput() {
        assertTypes(pin, pinOn(pinPrompt))
        assertTypes("5", keyOn(serviceMenu, "5"))
        assertTypes("2", keyOn(bankMenu, "2"))
        assertTypes("0.58", keyOn(amountPrompt, "0.58"))
        assertTypes("1", keyOn(bankInfoPrompt, "1"))
        assertTypes(bankPin, keyOn(bankSecretPrompt, bankPin))
        assertTypes("1", keyOn(bankConfirm, "1"))
    }

    @Test
    fun amountScreenAlwaysGetsTheSendAmount() {
        // Template line says "0" (integer {AMOUNT}) but the real amount is 0.58.
        assertTypes("0.58", keyOn(amountPrompt, "0"))
        // No preferred amount known: the template value is typed as-is.
        assertTypes("7", keyOn(amountPrompt, "7", amount = null))
    }

    @Test
    fun stepThatLandsOnTheBankSecretScreenTypesTheBankPin() {
        // Amount or a "1" arrives while "Numberkaaga sirta" is already up: bank PIN goes in.
        val d = keyOn(bankSecretPrompt, "0.58")
        assertTypes(bankPin, d)
        assertTrue((d as ArmedInput.Type).bankPinOnBankSirta)
        assertTypes(bankPin, keyOn(bankSecretPrompt, "1"))
    }

    @Test
    fun bankSecretScreenWithoutBankPinIsSkippedNotGuessed() {
        assertTrue(keyOn(bankSecretPrompt, "0.58", bank = null) is ArmedInput.Skip)
        assertTrue(keyOn(bankSecretPrompt, "1", bank = "") is ArmedInput.Skip)
    }

    // --- What gets typed: phone-number transfer (*806* one-shot) --------------------------------

    @Test
    fun phoneTransferPinGoesOnTheConfirmScreen() {
        assertTypes(pin, pinOn(oneShotConfirmWithPin))
        // Until the PIN is typed this screen is the PIN prompt — no menu key may go here.
        assertTrue(SendMoneyUssdInteractive.looksLikeStillOnPinPrompt(oneShotConfirmWithPin))
        assertTrue(SendMoneyUssdInteractive.transferSucceededInResults(listOf(UssdResult.Message(oneShotReceipt))))
    }

    @Test
    fun phoneTransferStepsExpandWithPinOutOfTheCode() {
        val steps = PlaceholderUssd.expandSendStepsWithAutoPin(
            SecurePrefs.DEFAULT_SEND_STEPS_PHONE, pin = pin, recipient = "6265990",
            amount = BigDecimal("0.58"), bankPin = bankPin,
        )
        // Fractional amount uses * in the dialed code; the popup PIN is typed, not dialed.
        assertEquals(listOf("*806*6265990*0*58*$bankPin#", pin), steps)
    }

    // --- What gets typed: portal flow (*800# → 3 → 2 → number → amount → 1 → admin PIN → 1) -----

    @Test
    fun flowEveryStepTypesTheRightInput() {
        assertTypes(pin, pinOn(pinPrompt))
        assertTypes("3", keyOn(serviceMenu, "3"))
        assertTypes("2", keyOn(lacagDiridMenu, "2"))
        assertTypes("6265990", keyOn(mobilePrompt, "6265990"))
        assertTypes("0.58", keyOn(amountPrompt, "0.58"))
        assertTypes("1", keyOn(feePrompt, "1"))
        assertTypes(bankPin, UssdScreens.decideArmedInput(phone, adminPinPrompt, bankPin, null, "0.58", bankPin))
        assertTypes("1", keyOn(flowConfirm, "1"))
    }

    @Test
    fun refusedPinIsNeverASuccess() {
        assertFalse(SendMoneyUssdInteractive.transferSucceededInResults(listOf(UssdResult.Message(invalidAdminPin))))
        assertFalse(SendMoneyUssdInteractive.isUsablePostPinScreen(invalidAdminPin) &&
            SendMoneyUssdInteractive.transferSucceededInResults(listOf(UssdResult.Message(invalidAdminPin))))
    }

    // --- Safety: input never lands on the wrong screen ------------------------------------------

    @Test
    fun pinIsNeverTypedOutsideAPinScreen() {
        for (s in listOf(serviceMenu, lacagDiridMenu, amountPrompt, feePrompt, flowConfirm, bankMenu,
            bankConfirm, balanceScreen, bankReceipt, oneShotReceipt, ussdRunning, smsHeadsUp, launcher)) {
            assertNotTyped(pinOn(s))
        }
        // Not even on a real PIN screen when the window belongs to another app.
        assertNotTyped(pinOn(pinPrompt, pkg = BuildConfig.APPLICATION_ID))
        assertNotTyped(pinOn(pinPrompt, pkg = "com.google.android.apps.messaging"))
    }

    @Test
    fun menuKeyIsNeverTypedIntoAPinBox() {
        for (s in listOf(pinPrompt, oneShotConfirmWithPin, adminPinPrompt)) {
            assertNotTyped(keyOn(s, "1"))
            assertNotTyped(keyOn(s, "3"))
        }
    }

    @Test
    fun menuKeyIsNeverTypedOnReceiptsOrOtherApps() {
        for (s in listOf(balanceScreen, bankReceipt, oneShotReceipt, ussdRunning, launcher)) {
            assertNotTyped(keyOn(s, "1"))
        }
        assertNotTyped(keyOn(serviceMenu, "1", pkg = BuildConfig.APPLICATION_ID))
        // Dialer call log in a phone-stack window: "1:32 PM" is not menu option 1.
        assertNotTyped(keyOn("1:32 PM\nMore options\nVoicemail\nSearch\nRecents", "1", pkg = "com.samsung.android.dialer"))
        assertNotTyped(keyOn(smsHeadsUp, "1", pkg = "com.android.systemui"))
    }

    // --- Reading the reply after Send -----------------------------------------------------------

    @Test
    fun everyInputScreenEndsTheWaitAtOnce() {
        // looksLikeInputPrompt + plausible capture = "next screen is up, type the next step now".
        for (s in everyInputScreen) {
            assertTrue("input prompt: $s", UssdScreens.looksLikeInputPrompt(s))
            assertTrue("plausible capture: $s", UssdScreens.isPlausibleUssdCapture(s))
        }
    }

    @Test
    fun receiptsAndBalanceAreReadableReplies() {
        for (s in listOf(balanceScreen, bankReceipt, oneShotReceipt)) {
            assertTrue("plausible capture: $s", UssdScreens.isPlausibleUssdCapture(s))
        }
    }

    @Test
    fun junkIsNeverTakenAsTheCarrierReply() {
        for (s in listOf("", launcher, smsHeadsUp, "Balance monitor active", "9:41\n5G\n120 KB/s")) {
            assertFalse("not a reply: $s", UssdScreens.isPlausibleUssdCapture(s))
        }
        assertTrue(UssdScreens.looksLikeIncomingSmsHeadsUp(smsHeadsUp))
        assertFalse(UssdScreens.looksLikeIncomingSmsHeadsUp(amountPrompt))
    }

    @Test
    fun liveDialogBeatsJunkWhenTwoWindowsAreRead() {
        for (live in everyInputScreen) {
            assertEquals(live, UssdScreens.selectBetterUssdCapture(live, smsHeadsUp))
            assertEquals(live, UssdScreens.selectBetterUssdCapture(launcher, live))
            assertEquals(live, UssdScreens.selectBetterUssdCapture(live, ""))
        }
        // An input prompt outranks a receipt that is still in another window.
        assertEquals(amountPrompt, UssdScreens.selectBetterUssdCapture(oneShotReceipt, amountPrompt))
    }

    @Test
    fun confirmScreensInBothSpellings() {
        for (s in listOf(flowConfirm, bankConfirm)) {
            assertTrue(s, UssdScreens.looksLikeTransferConfirmationPrompt(s))
            assertTrue(s, UssdScreens.looksLikeUssdMenuPrompt(s))
        }
        assertFalse(UssdScreens.looksLikeTransferConfirmationPrompt(serviceMenu))
        assertFalse(UssdScreens.looksLikeTransferConfirmationPrompt(oneShotReceipt))
    }

    @Test
    fun typedDigitsDoNotCountAsANewScreen() {
        val before = UssdScreens.screenSignature(amountPrompt, null)
        val typed = UssdScreens.screenSignature("Fadlan Geli lacagta\n0.58\nCancel\nSend", "0.58")
        assertEquals(before, typed)
        val masked = UssdScreens.screenSignature("$pinPrompt\n••••", null)
        assertEquals(UssdScreens.screenSignature(pinPrompt, null), masked)
        assertTrue((UssdScreens.screenSignature(serviceMenu, null) - before).isNotEmpty())
    }

    @Test
    fun pinEchoPopupIsRecognisedAndNothingElse() {
        assertTrue(UssdScreens.looksLikePinEcho("1234\nOK", "1234"))
        assertTrue(UssdScreens.looksLikePinEcho("1234 Cancel Send", "1234"))
        assertFalse(UssdScreens.looksLikePinEcho("$pinPrompt\n1234", "1234"))
        assertFalse(UssdScreens.looksLikePinEcho("1234\nOK", ""))
        assertFalse(UssdScreens.looksLikePinEcho(balanceScreen, "1234"))
    }

    // --- Stale dialogs that would block the next dial -------------------------------------------

    @Test
    fun leftoverDialogsBlockTheNextDial() {
        for (s in listOf(balanceScreen, pinPrompt, serviceMenu, mmiError, bankReceipt,
            "Internal service error please try again", "Session busy")) {
            assertTrue("lingering: $s", UssdScreens.looksLikeLingeringUssdDialog(s.lowercase()))
        }
    }

    @Test
    fun ordinaryScreensDoNotBlockTheDial() {
        for (s in listOf("", "ok", launcher, "Nasiye App\nStart monitor\nLast balance")) {
            assertFalse("not lingering: $s", UssdScreens.looksLikeLingeringUssdDialog(s.lowercase()))
        }
    }

    // --- Balance check ---------------------------------------------------------------------------

    @Test
    fun balanceCheckTypesPinThenItusHadhaaga() {
        assertTypes(pin, pinOn(pinPrompt))
        assertTypes("1", keyOn(serviceMenu, "1"))
        // Wallet is floored to cents (sends are whole cents): $0.5812 → 0.58, as in the log.
        assertEquals(0, BigDecimal("0.58").compareTo(BalanceParser.parseLargestPositiveAmount(balanceScreen)))
    }
}
