package com.sarif.auto

import com.sarif.auto.domain.TransferCalculatorUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class MoneyParsingTest {

    @Test
    fun sendAmountIsTruncatedNeverRounded() {
        assertEquals("10.00", PlaceholderUssd.formatSendAmountPlaceholder(TransferCalculatorUseCase.floorUsdCents(BigDecimal("10.0067"))).let { BigDecimal(it).setScale(2).toPlainString() })
        assertEquals(BigDecimal("1.00"), TransferCalculatorUseCase.floorUsdCents(BigDecimal("1.0068")))
        assertEquals(BigDecimal("0.59"), TransferCalculatorUseCase.floorUsdCents(BigDecimal("0.5968")))
        assertEquals("0.59", PlaceholderUssd.formatSendAmountPlaceholder(BigDecimal("0.5968")))
    }

    @Test
    fun smsSweepLeavesARoundedUpCentBehind() {
        val sweep = { received: String, wallet: String? ->
            TransferCalculatorUseCase.smsSweepAmount(BigDecimal(received), wallet?.let(::BigDecimal))
        }
        // Telesom shows $0.01 but holds less: $1.01 was refused every time, $1.00 went through.
        assertEquals(BigDecimal("1.00"), sweep("1.00", "1.01"))
        assertEquals(BigDecimal("10.00"), sweep("10.00", "10.01"))
        assertEquals(BigDecimal("1.50"), sweep("1.50", "1.51"))
        // Real leftovers still ride along with the deposit (1.4.3).
        assertEquals(BigDecimal("1.25"), sweep("1.00", "1.25"))
        assertEquals(BigDecimal("0.75"), sweep("0.50", "0.75"))
        assertEquals(BigDecimal("1.02"), sweep("1.00", "1.02"))
        // No leftover, unknown wallet, or a wallet figure too far off: just the deposit.
        assertEquals(BigDecimal("2.00"), sweep("2.00", "2.00"))
        assertEquals(BigDecimal("2.00"), sweep("2.00", null))
        assertEquals(BigDecimal("1.00"), sweep("1.00", "41.00"))
        // $0.49 + a rounded-up cent is still below the minimum.
        assertNull(sweep("0.49", "0.50"))
        assertEquals(BigDecimal("0.50"), sweep("0.25", "0.50"))
    }

    @Test
    fun belowHalfDollarIsBlocked() {
        assertEquals(BigDecimal.ZERO, TransferCalculatorUseCase.clampSendAmountToWallet(BigDecimal("0.0067"), null))
        assertEquals(BigDecimal.ZERO, TransferCalculatorUseCase.clampSendAmountToWallet(BigDecimal("0.499"), null))
    }

    @Test
    fun sendIsCappedToTruncatedWallet() {
        assertEquals(
            BigDecimal("0.59"),
            TransferCalculatorUseCase.clampSendAmountToWallet(BigDecimal("0.60"), BigDecimal("0.5968")),
        )
    }

    @Test
    fun menuOptionNumberIsNotABalance() {
        // Bank menu shown during every transfer — "2." used to be read as a $2.00 balance.
        val menu = "Dara-Salaam Bank\n1. Itus hadhaaga\n2. lacag Dhigasho\n3. lacag labixid\nCancel\nSend"
        assertNull(SmsDepositParser.parseBalanceAfterOnly(menu))
    }

    @Test
    fun realBalanceLineStillParses() {
        assertEquals(
            BigDecimal("0.50"),
            SmsDepositParser.parseBalanceAfterOnly("Waxaad \$1 ku shubtey bank account-kaaga. Hadhaagaagu waa \$0.5014"),
        )
    }

    @Test
    fun insufficientMessageUsesWalletNotTrailingDigits() {
        val msg = "Hadhaagaagu waa 0.0014------4200 OK kuguma filna"
        assertEquals(BigDecimal("0.0014"), SendMoneyUssdInteractive.parseBalanceFromInsufficientMessage(msg))
    }

    @Test
    fun personalDataIsMasked() {
        val masked = ActivityLogFormatter.maskPersonalData("Hadhaagaagu waa 0.0014------4200 OK user@gmail.com 252636388388")
        assertFalse(masked.contains("4200"))
        assertFalse(masked.contains("252636388388"))
        assertFalse(masked.contains("gmail"))
        assertTrue(masked.contains("0.0014"))
    }
}
