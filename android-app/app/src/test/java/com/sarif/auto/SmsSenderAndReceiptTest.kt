package com.sarif.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Formats seen on a live device (names / numbers masked). */
class SmsSenderAndReceiptTest {

    private val phoneReceipt =
        "[-ADEEGA SARIFKA-] Tix:1600000000, \$ 0.5 ayaad u dirtay NAME NAME(252630000000) " +
            "Tar:15/10/26 11:40:36, Hadhaagaaga:\$ 0"
    private val deposit =
        "[-[-ADEEGA SARIFKA-]-] \n Tixraac: 1600000000, Waxaad  \$0.5 u sariftay SLSH5,475NAME(252630000000)."

    @Test
    fun phoneReceiptAmountAndBalanceParse() {
        assertEquals(0, BigDecimal("0.5").compareTo(SmsDepositParser.parseOutboundReceiptAmount(phoneReceipt)))
        assertEquals(0, BigDecimal.ZERO.compareTo(SmsDepositParser.parseBalanceAfterOnly(phoneReceipt)))
        // Outbound receipt must never be read as a new deposit.
        assertNull(SmsDepositParser.parse(phoneReceipt))
    }

    @Test
    fun bankReceiptAmountParses() {
        val bank = "[-ADEEGA SARIFKA-] Waxaad \$2 ku shubtey bank account-kaage:123, Hadhaagaagu waa \$0.1."
        assertEquals(0, BigDecimal("2").compareTo(SmsDepositParser.parseOutboundReceiptAmount(bank)))
    }

    @Test
    fun depositParsesFromEitherSender() {
        val parsed = SmsDepositParser.parse(deposit)
        assertNotNull(parsed)
        assertEquals(0, BigDecimal("0.5").compareTo(parsed!!.receivedAmount))
    }

    @Test
    fun senderMatching() {
        assertTrue(SmsDepositParser.isTrustedSender("898"))
        assertTrue(SmsDepositParser.isTrustedSender("222"))
        assertTrue(SmsDepositParser.senderIs("222", SecurePrefs.SMS_SENDER_222))
        assertFalse(SmsDepositParser.senderIs("898", SecurePrefs.SMS_SENDER_222))
        assertFalse(SmsDepositParser.senderIs("222", SecurePrefs.SMS_TRIGGER_SENDER))
        // A personal number that merely ends in 222 is not Telesom.
        assertFalse(SmsDepositParser.isTrustedSender("+252634561222"))
    }

    @Test
    fun cashOutIsNotADepositButReducesWallet() {
        val cashOut =
            "[-[-ADEEGA SARIFKA-]-] \n Tixraac: 1601158151, Waxaad SLSH30,300 u sariftay \$2.7420NAME NAME(252630000000)."
        assertNull(SmsDepositParser.parse(cashOut))
        assertEquals(0, BigDecimal("2.7420").compareTo(SmsDepositParser.parseCashOutUsd(cashOut)))
        assertEquals("1601158151", SmsDepositParser.extractTixraac(cashOut))
        val whole = "Tixraac: 1601090526, Waxaad SLSH55,250 u sariftay \$5NAME(252630000000)."
        assertEquals(0, BigDecimal("5").compareTo(SmsDepositParser.parseCashOutUsd(whole)))
        // A normal deposit is never mistaken for a cash-out.
        assertNull(SmsDepositParser.parseCashOutUsd(deposit))
    }

    @Test
    fun onlyExchangeSmsIsADeposit() {
        // Money received from a person, or a header-only notice, is never sent on.
        assertNull(SmsDepositParser.parse("Waxaad \$2 ka heshay NAME"))
        assertNull(SmsDepositParser.parse("Waxaad 3 USD ka heshay NAME"))
        assertNull(SmsDepositParser.parse("[-ADEEGA SARIFKA-] Tixraac: 1600000002, Waxaad \$330.07 NAME"))
        assertNull(SmsDepositParser.parse("Hadhaagaagu waa \$330.07"))
        // Both spellings of the exchange credit, same format from 898 and 222.
        assertEquals(0, BigDecimal("1.25").compareTo(SmsDepositParser.parse("Waxaad \$1.25 u sariftey SLSH13,700NAME")!!.receivedAmount))
        assertEquals(0, BigDecimal("0.5").compareTo(SmsDepositParser.parse(deposit)!!.receivedAmount))
    }

    @Test
    fun shillingAmountsAreNeverReadAsDollars() {
        assertNull(SmsDepositParser.parse("[-[-ADEEGA SARIFKA-]-] Tixraac: 1600000001, Waxaad SLSH4,500 u sariftay NAME."))
        assertNull(SmsDepositParser.parse("Waxaad SLSH 5,000 ka heshay NAME"))
        assertNull(SmsDepositParser.parse("Waxaad 5000 ka heshay NAME"))
        // Deposit: dollars, never the SLSH figure that follows.
        assertEquals(0, BigDecimal("0.5").compareTo(SmsDepositParser.parse(deposit)!!.receivedAmount))
    }
}
