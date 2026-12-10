package com.sarif.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class UssdFlowTest {

    private fun merchantJson(steps: String = """[{"type":"dial","value":"*805*{RECIPIENT}*{AMOUNT}*{PIN2}#"},{"type":"pin1","value":null}]""") =
        JSONObject(
            """{"key":"merchant","name":"Merchant payment","description":null,"steps":$steps,
            "recipient_label":"Merchant number","pin2_label":"PIN2",
            "success_words":["Ayaad u bixisay"],"failure_words":[],"sms_words":["u bixisay","u sariftay"]}"""
        )

    @Test
    fun parsesMerchantFlowAndCompilesTemplate() {
        val flow = UssdFlow.fromJson(merchantJson())
        assertNotNull(flow)
        flow!!
        assertEquals("*805*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#\n{PIN}", flow.toTemplate())
        assertTrue(flow.needsRecipient)
        assertTrue(flow.needsPin2)
        assertEquals("Merchant number", flow.recipientLabel)
        assertEquals(listOf("ayaad u bixisay"), flow.successWords)
        // A deposit-SMS phrase can never be a receipt word.
        assertEquals(listOf("u bixisay"), flow.smsWords)
    }

    @Test
    fun merchantTemplateExpandsLikeThePhoneOneShot() {
        val flow = UssdFlow.fromJson(merchantJson())!!
        val steps = PlaceholderUssd.expandSendStepsWithAutoPin(
            flow.toTemplate(), pin = "1234", recipient = "123456", amount = BigDecimal("2.27"), bankPin = "5678",
        )
        // Decimal amount in a dialed code uses * (ZAAD), PIN1 typed in the popup next.
        assertEquals(listOf("*805*123456*2*27*5678#", "1234"), steps)
        assertTrue(PlaceholderUssd.isAxPopupPinSendOpener("*805*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#"))
    }

    @Test
    fun builtInOpenersUnchanged() {
        assertTrue(PlaceholderUssd.isAxPopupPinSendOpener("*800#"))
        assertTrue(PlaceholderUssd.isStackedSendMoneyOpener("*806*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#"))
        assertFalse(PlaceholderUssd.isStackedSendMoneyOpener("*800#"))
        assertFalse(PlaceholderUssd.isStackedSendMoneyOpener("*222#"))
        assertEquals(
            listOf("*800#", "1234", "5", "2", "1.50", "1"),
            PlaceholderUssd.expandSendSteps("*800#\n{PIN}\n5\n2\n{AMOUNT}\n1", "1234", "", BigDecimal("1.5")),
        )
    }

    @Test
    fun rejectsFlowsTheEngineCannotRunSafely() {
        // PIN before the dial.
        assertNull(UssdFlow.fromJson(merchantJson("""[{"type":"pin1"},{"type":"dial","value":"*805*{AMOUNT}#"}]""")))
        // No popup PIN right after the dial.
        assertNull(UssdFlow.fromJson(merchantJson("""[{"type":"dial","value":"*805*{AMOUNT}#"},{"type":"input","value":"1"}]""")))
        // Unknown placeholder.
        assertNull(UssdFlow.fromJson(merchantJson("""[{"type":"dial","value":"*805*{MONEY}#"},{"type":"pin1"}]""")))
        // No amount anywhere.
        assertNull(UssdFlow.fromJson(merchantJson("""[{"type":"dial","value":"*805*1#"},{"type":"pin1"}]""")))
        // Second dial.
        assertNull(
            UssdFlow.fromJson(
                merchantJson("""[{"type":"dial","value":"*805*{AMOUNT}#"},{"type":"pin1"},{"type":"dial","value":"*1#"}]""")
            )
        )
        // Bad / reserved-looking key is skipped, the rest of the list still loads.
        val list = UssdFlow.listFromJson(JSONArray().put(JSONObject("""{"key":"Bad Key","steps":[]}""")).put(merchantJson()))
        assertEquals(listOf("merchant"), list.map { it.key })
    }

    @Test
    fun menuFlowWithConfirmAndInputs() {
        val flow = UssdFlow.fromJson(
            merchantJson(
                """[{"type":"dial","value":"*800#"},{"type":"pin1"},{"type":"input","value":"7"},
                {"type":"input","value":"{RECIPIENT}"},{"type":"input","value":"{AMOUNT}"},{"type":"confirm"},{"type":"pin2"}]"""
            )
        )!!
        assertEquals("*800#\n{PIN}\n7\n{RECIPIENT}\n{AMOUNT}\n1\n{BANK_PIN}", flow.toTemplate())
        assertEquals(
            listOf("*800#", "1234", "7", "63000000", "2.27", "1", "99"),
            PlaceholderUssd.expandSendSteps(flow.toTemplate(), "1234", "63000000", BigDecimal("2.27"), "99"),
        )
    }

    @Test
    fun flowReceiptSmsIsOutboundNotDeposit() {
        val words = listOf("u bixisay")
        val sms = "\$ 5.01 ayaad u bixisay SHOP(123456) Tar:22/10/26, Hadhaagaaga:\$ 0"
        assertTrue(SmsDepositParser.isOutboundReceipt(sms, words))
        assertFalse(SmsDepositParser.isOutboundReceipt(sms))
        assertEquals(BigDecimal("5.01"), SmsDepositParser.parseOutboundReceiptAmount(sms, words))
        assertNull(SmsDepositParser.parseOutboundReceiptAmount(sms))
    }

    /** eDahab balance check: *340*1#, PIN, then "Dollar: $0.87" — the Shilling figure is never the balance. */
    @Test
    fun eDahabBalanceCheckReadsDollarsAndMinimum() {
        val flow = UssdFlow.fromJson(
            merchantJson()
                .put("balance_code", " *340*1# ")
                .put("balance_formats", JSONArray().put("Dollar: \${BALANCE}").put("Hadhaagaaga waa : {BALANCE} Dollar"))
                .put("min_transfer", "0.10")
        )!!
        assertTrue(flow.hasOwnBalanceCheck)
        assertEquals("*340*1#", flow.balanceCode)
        assertTrue(flow.rules().cancelOnFinish)
        val screen = "<-eDahab Service- >\nHaadhaagagu Waa\nDollar: \$0.87\nShilling: 2,005,120\nUSD Frozen: \$0.00\nSHL Frozen: 0\nWac *101# oo kushubo internet iyo ku hadal"
        assertEquals(BigDecimal("0.87"), flow.readBalance(screen))
        assertEquals(BigDecimal("9.87"), flow.readBalance("Hadhaagaaga waa : 9.87 Dollar. Tar: 08-12-2026"))
        assertNull(flow.readBalance("Fadlan geli PIN-kaaga"))

        assertEquals(BigDecimal("0.87"), flow.transferAmount(BigDecimal("0.87"), ""))
        assertEquals(BigDecimal("0.10"), flow.transferAmount(BigDecimal("0.10"), ""))
        assertEquals(BigDecimal.ZERO, flow.transferAmount(BigDecimal("0.09"), ""))
        assertEquals(BigDecimal("0.50"), flow.transferAmount(BigDecimal("0.87"), "0.5"))
        // Configured amount bigger than the wallet → send what is there.
        assertEquals(BigDecimal("0.87"), flow.transferAmount(BigDecimal("0.879"), "5"))
    }

    @Test
    fun flowWithoutBalanceCodeKeepsAppDefaults() {
        val flow = UssdFlow.fromJson(merchantJson().put("balance_formats", JSONArray().put("Dollar: \${BALANCE}")))!!
        assertFalse(flow.hasOwnBalanceCheck)
        assertFalse(flow.rules().cancelOnFinish)
        assertEquals(BigDecimal("0.5"), flow.effectiveMinTransfer)
    }

    private fun ch(sender: String, format: String, currency: String = "USD") =
        JSONObject().put("sender", sender).put("currency", currency).put("format", format)

    /** Portal defaults (license-server/config/ussd_flows.php) as SMS-mode triggers, against real SMS. */
    private fun defaultTriggerFlow() = UssdFlow.fromJson(
        merchantJson().put(
            "sms_channels",
            JSONArray()
                .put(ch("eDahab-USD", "Waxaad lacag dhan {AMOUNT} Dollar oo u dhiganta {ANY} Shilling u sarriftay {RECIPIENT}. Hadhaagaaga waa : {BALANCE} Dollar"))
                .put(ch("eDahab-SHL", "Waxaad lacag dhan {ANY} Shilling oo u dhiganta {AMOUNT} Dollar u sarriftay {RECIPIENT}. Hadhaagaaga waa : {BALANCE} Shilling"))
                .put(ch("898", "Waxaad \${AMOUNT} u sariftay"))
                .put(ch("222", "Waxaad \${AMOUNT} u sariftay")),
        )
    )!!

    @Test
    fun eDahabTriggerSmsGivesDollarAmountAndTix() {
        val flow = defaultTriggerFlow()
        val usd = "Tix: EE261208.0023.99964077.Waxaad lacag dhan 9.6 Dollar oo u dhiganta 105,120 Shilling u sarriftay DAHAB FRUITS  (657070295) . Hadhaagaaga waa : 9.87 Dollar. Tar: 08-12-2026 00:23 AM [eDahab Service-Dollar]  La soo dag App-ka DahabPlus https://onelink.to/dahabpluss"
        val shl = "Tix: EF261208.1644.99922886.Waxaad lacag dhan 547,500 Shilling oo u dhiganta 50 Dollar u sarriftay Deeqa Cabdi ismaaciil (654446845) . Hadhaagaaga waa : 439,387.7 Shilling. Tar: 08-12-2026 16:44 PM [eDahab Service-Shilling]. La soo dag App-ka DahabPlus https://onelink.to/dahabpluss"

        // EE… = money taken from us, never a deposit; only EF… triggers.
        assertNull(flow.depositFrom(usd, "eDahab-USD"))
        val d1 = flow.depositFrom(usd.replace("EE261208", "EF261208"), "eDahab-USD")!!
        assertEquals(BigDecimal("9.60"), d1.receivedAmount)
        assertEquals("EF261208.0023.99964077", d1.tixraacId)
        // Dollar wallet stated on the SMS is read (deposit: wallet 9.87 >= amount 9.60).
        assertEquals(BigDecimal("9.87"), d1.balanceAfter)
        assertEquals("657070295", d1.counterparty)

        val d2 = flow.depositFrom(shl, "eDahab-SHL")!!
        assertEquals(BigDecimal("50.00"), d2.receivedAmount)
        assertEquals("EF261208.1644.99922886", d2.tixraacId)
        // Shilling balance is never taken as the dollar wallet.
        assertNull(d2.balanceAfter)

        // eDahab sometimes sends either wording from either sender: any of the flow's
        // own senders may use any of its formats. Unknown senders never trigger.
        assertEquals(BigDecimal("9.60"), flow.depositFrom(usd.replace("EE261208", "EF261208"), "eDahab-SHL")!!.receivedAmount)
        assertNull(flow.depositFrom(usd, "252634000111"))
        assertTrue(flow.isReceiptSender("edahab-usd"))
    }

    @Test
    fun telesomDepositDefaultsTrigger() {
        val flow = defaultTriggerFlow()
        val tele = "[-[-ADEEGA SARIFKA-]-]   Tixraac: 15326537922, Waxaad  \$0.4 u sariftay SLSH4,400"
        assertEquals(BigDecimal("0.40"), flow.depositFrom(tele, "898")!!.receivedAmount)
        assertEquals("15326537922", flow.depositFrom(tele, "222")!!.tixraacId)
        // Our own transfer receipt never triggers a send.
        assertNull(flow.depositFrom("[-ADEEGA SARIFKA-] Tix:1600000000, \$ 0.5 ayaad u dirtay NAME(252630000000)", "898"))
    }

    @Test
    fun triggerChannelsWithReceiptWordingAreDropped() {
        val flow = UssdFlow.fromJson(
            merchantJson().put("sms_channels", JSONArray()
                .put(ch("898", "\${AMOUNT} ayaad u dirtay {RECIPIENT}"))
                .put(ch("898", "Waxaad \${AMOUNT} ku shubtey bank account"))
                .put(ch("eDahab-SHL", "SLSH{AMOUNT} u sarriftay", currency = "SLSH")))
        )!!
        assertEquals(1, flow.smsChannels.size)
        // SLSH channels never give an amount to send.
        assertNull(flow.depositFrom("SLSH 45,000 u sarriftay X", "eDahab-SHL"))
    }

    @Test
    fun noChannelsMeansTelesomDefaults() {
        val flow = UssdFlow.fromJson(merchantJson())!!
        assertTrue(flow.isReceiptSender("898"))
        assertTrue(flow.isReceiptSender("222"))
        assertFalse(flow.isReceiptSender("eDahab-USD"))
        assertNull(flow.depositFrom("[-[-ADEEGA SARIFKA-]-]   Tixraac: 15326537922, Waxaad  \$0.4 u sariftay SLSH4,400", "898"))
        assertNull(UssdFlow.compileSmsFormat("ayaad u dirtay"))
    }

    @Test
    fun bankPinStepIsSeparateFromAdminPin() {
        val bank = UssdFlow.fromJson(merchantJson("""[{"type":"dial","value":"*113*{AMOUNT}#"},{"type":"bank_pin"}]"""))!!
        assertTrue(bank.usesBankPin)
        assertFalse(bank.needsPin2)
        assertEquals("*113*{AMOUNT}#\n{BANK_PIN}", bank.toTemplate())

        val admin = UssdFlow.fromJson(merchantJson("""[{"type":"dial","value":"*113*{AMOUNT}#"},{"type":"pin2"}]"""))!!
        assertTrue(admin.needsPin2)
        assertFalse(admin.usesBankPin)
        assertEquals("Admin PIN", UssdFlow.fromJson(merchantJson().put("pin2_label", ""))!!.pin2Label)

        // Both second PINs in one flow can't run (one second-PIN slot): skipped.
        assertNull(UssdFlow.fromJson(merchantJson("""[{"type":"dial","value":"*113*{AMOUNT}*{PIN2}#"},{"type":"bank_pin"}]""")))
    }

    @Test
    fun balanceScriptKeepsLongStepsAndInlinePin() {
        assertEquals("*111#\n1\n2\n{PIN}", UssdFlow.parseBalanceScript("*111#\n1\n 2 \n{PIN}"))
        assertEquals("*340*1*{PIN}#", UssdFlow.parseBalanceScript("*340*1*{PIN}#"))
        assertEquals("", UssdFlow.parseBalanceScript("*111#\nhello"))
    }

    @Test
    fun readsSomtelLongBalanceScreen() {
        val f = UssdFlow.compileSmsFormat("Hadhaagaagu waa: {BALANCE} Dollar", required = "{BALANCE}")!!
        val screen = "Hadhaagaagu waa:  0.37 Dollar. Lacagta kaa xaniban : ${"$"}  0 Tar:  09/12/2026 OK"
        assertEquals("0.37", f.regex.find(screen)?.groupValues?.get(1))
    }

    @Test
    fun dollarFallbackWhenNoFormatMatches() {
        val json = merchantJson().apply {
            put("balance_code", "*111#")
            put("balance_formats", org.json.JSONArray(listOf("Hadhaagaaga waa : {BALANCE} Dollar")))
        }
        val flow = UssdFlow.fromJson(json)!!
        val screen = "Hadhaagaagu waa:  0.37 Dollar. Lacagta kaa xaniban : ${"$"}  0 Tar:  09/12/2026 OK"
        assertEquals(java.math.BigDecimal("0.37"), flow.readBalance(screen))
        assertEquals(java.math.BigDecimal("0.87"), flow.readBalance("Haadhaagagu Waa\nDollar: ${"$"}0.87\nShilling: 2,005,120"))
    }

    @Test
    fun readsEdahabSuccessMessage() {
        val json = merchantJson().apply {
            put("destination_type", "merchant")
            put("receipt_formats", org.json.JSONArray(listOf(
                "{AMOUNT} Dollar ayaad u dirtay: {NAME} ({RECIPIENT}) Tix:{TXN} Hadhaagaaga Cusub waa:{BALANCE}")))
        }
        val flow = UssdFlow.fromJson(json)!!
        val info = flow.parseReceipt("0.37 Dollar ayaad u dirtay: HORSEED GENRAL STORE YICIBYABOOH (723123) Tix:PP261209.0105.99961068 Hadhaagaaga Cusub waa:0 Dollar")!!
        assertEquals(java.math.BigDecimal("0.37"), info.amount)
        assertEquals("HORSEED GENRAL STORE YICIBYABOOH", info.name)
        assertEquals("723123", info.number)
        assertEquals("PP261209.0105.99961068", info.txn)
        assertEquals("Merchant · HORSEED GENRAL STORE YICIBYABOOH · 723123", flow.destinationLabel(info, ""))
    }

    @Test
    fun oneChannelWithTwoSendersAndTwoFormats() {
        val c = UssdFlow.SmsChannel(
            "eDahab-USD, eDahab-SHL",
            "Waxaad lacag dhan {ANY} Shilling oo u dhiganta {AMOUNT} Dollar u sarriftay {RECIPIENT}. Hadhaagaaga waa : {BALANCE} Shilling\n" +
                "Waxaad lacag dhan {AMOUNT} Dollar oo u dhiganta {ANY} Shilling u sarriftay {RECIPIENT}. Hadhaagaaga waa : {BALANCE} Dollar",
            "USD",
        )
        assertTrue(c.isSender("eDahab-SHL"))
        assertTrue(c.isSender("edahab-usd"))
        assertTrue(!c.isSender("252634000111"))
        val shl = "Tix: EF261209.0216.52776986.Waxaad lacag dhan 1,314 Shilling oo u dhiganta 0.12 Dollar u sarriftay KHAALID  (659227275) . Hadhaagaaga waa : 2,003,806.03 Shilling. Tar: 09-12-2026"
        val usd = "Tix: EE261208.0023.99964077.Waxaad lacag dhan 9.6 Dollar oo u dhiganta 105,120 Shilling u sarriftay DAHAB FRUITS  (657070295) . Hadhaagaaga waa : 9.87 Dollar."
        assertEquals(BigDecimal("0.12"), c.amount(c.find(shl)!!))
        assertEquals(BigDecimal("9.6"), c.amount(c.find(usd)!!))

        val en = UssdFlow.SmsChannel(
            "eDahab-USD, eDahab-SHL",
            "You have exchanged {ANY} Shilling equal to {AMOUNT} Dollar to {ANY}.Your Balance : {BALANCE} Shilling",
            "USD",
        )
        val english = "Txn Id: EF261001.0938.A04515, You have exchanged 77,000 Shilling equal to 7 Dollar to Hamse Ahmed Jama Mohamed 659559666.Your Balance : 624,961.53 Shilling. Date: 01-10-2026[-eDahab-Service-Shilling]"
        assertEquals(BigDecimal("7"), en.amount(en.find(english)!!))
    }

    @Test
    fun flowStepsAreTypedInOrderWhateverTheWording() {
        val phone = "com.android.phone"
        val s1 = "Fadlan dooro :  1.Lacag u Dir Macmiil 2.Lacag u Dir Meherad Cancel Send"
        val s2 = "Qor wax kasta oo cusub  Cancel Send"
        val d1 = UssdScreens.decideFlowStepInput(phone, s1, "1", "")
        assertTrue(d1.toString(), d1 is UssdScreens.ArmedInput.Type && d1.text == "1")
        val typedOn = UssdScreens.flowScreenKey(s1)
        // Same screen again (still showing after the step was typed): wait for the next one.
        assertTrue(UssdScreens.decideFlowStepInput(phone, s1 + " 1", "659227275", typedOn) is UssdScreens.ArmedInput.NotHere)
        // A new screen with any wording gets the next configured value.
        val d2 = UssdScreens.decideFlowStepInput(phone, s2, "659227275", typedOn)
        assertTrue(d2.toString(), d2 is UssdScreens.ArmedInput.Type && d2.text == "659227275")
        // A result screen (OK only) is never typed on.
        assertTrue(UssdScreens.decideFlowStepInput(phone, "0.12 Dollar ayaad u Dirtay OK", "1122", typedOn) is UssdScreens.ArmedInput.NotHere)
    }

    @Test
    fun currencyMenuIsNotTheAmountScreen() {
        assertTrue(!UssdScreens.looksLikeAmountEntryPrompt("Fadlan dooro lacag: 1.Dollar 2.Shilling Cancel Send"))
        assertTrue(UssdScreens.looksLikeAmountEntryPrompt("Fadlan geli lacagta"))
        assertTrue(!UssdScreens.looksLikeAmountEntryPrompt("Gelià Lambarka aad Lacagta Dirayso  Taabo 00 Si aad dib ugu laabato Cancel Send"))
        assertTrue(UssdScreens.looksLikeNumberEntryPrompt("Gelià Lambarka aad Lacagta Dirayso  Taabo 00 Si aad dib ugu laabato Cancel Send"))
        val d = UssdScreens.decideArmedInput(
            pkg = "com.android.phone",
            blob = "Gelià Lambarka aad Lacagta Dirayso  Taabo 00 Si aad dib ugu laabato Cancel Send",
            pin = null, menuKey = "723213", prefAmount = null, bankPinDigits = null,
        )
        assertTrue(d.toString(), d is UssdScreens.ArmedInput.Type && d.text == "723213")
        val pin = UssdScreens.decideArmedInput(
            pkg = "com.android.phone",
            blob = "0.12 Dollar oo khidmadiisu tahay:0 ayaad u diraysaa KHAALID MAXAMED CABDILAHI CABDIRAXMAN (659227275) Cancel Send",
            pin = null, menuKey = "1122", prefAmount = null, bankPinDigits = null,
        )
        assertTrue(pin.toString(), pin is UssdScreens.ArmedInput.Type && pin.text == "1122")
        val summary = "0.12 Dollar oo khidmadiisu tahay:0 ayaad u diraysaa KHAALID MAXAMED CABDILAHI CABDIRAXMAN,(659227275).\n Gel PIN-Kaaga\n\nTaabo 00 Si aad dib ugu laabato Cancel Send"
        assertTrue(UssdScreens.looksLikeArmedPinEntryScreen(summary))
        assertTrue("score=" + UssdScreens.ussdBlobPriorityScore(summary), UssdScreens.isPlausibleUssdCapture(summary))
        assertTrue(UssdScreens.looksLikeInputPrompt(summary))
        val pinTyped = UssdScreens.decideArmedInput(
            pkg = "com.android.phone", blob = summary,
            pin = "1122", menuKey = null, prefAmount = null, bankPinDigits = null,
        )
        assertTrue(pinTyped.toString(), pinTyped is UssdScreens.ArmedInput.Type && pinTyped.text == "1122")
        val macmiil ="Geli Lamabarka Macmiilka  Taabo 00 Si aad dib ugu laabato Cancel Send"
        assertTrue(SendMoneyUssdInteractive.isUsablePostPinScreen(macmiil))
        val num = UssdScreens.decideArmedInput(
            pkg = "com.android.phone", blob = macmiil,
            pin = null, menuKey = "659227275", prefAmount = null, bankPinDigits = null,
        )
        assertTrue(num.toString(), num is UssdScreens.ArmedInput.Type && num.text == "659227275")
    }

    @Test
    fun edahabUsdSenderWithShillingFirstWordingIsADeposit() {
        val json = merchantJson().apply {
            put("sms_channels", org.json.JSONArray().apply {
                put(org.json.JSONObject(mapOf("sender" to "eDahab-USD", "currency" to "USD",
                    "format" to "Waxaad lacag dhan {AMOUNT} Dollar oo u dhiganta {ANY} Shilling u sarriftay {RECIPIENT}. Hadhaagaaga waa : {BALANCE} Dollar")))
                put(org.json.JSONObject(mapOf("sender" to "eDahab-SHL", "currency" to "USD",
                    "format" to "Waxaad lacag dhan {ANY} Shilling oo u dhiganta {AMOUNT} Dollar u sarriftay {RECIPIENT}. Hadhaagaaga waa : {BALANCE} Shilling")))
            })
        }
        val flow = UssdFlow.fromJson(json)!!
        val sms = "Tix: EF261209.0216.52776986.Waxaad lacag dhan 1,314 Shilling oo u dhiganta 0.12 Dollar u sarriftay KHAALID MAXAMED CABDILAHI CABDIRAXMAN  (659227275) . Hadhaagaaga waa : 2,003,806.03 Shilling. Tar: 09-12-2026 02:16 AM [eDahab Service-Shilling]"
        assertEquals(java.math.BigDecimal("0.12"), flow.depositFrom(sms, "eDahab-USD")?.receivedAmount)
        assertNull(flow.depositFrom(sms, "Unknown"))
    }
}
