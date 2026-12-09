package com.sarif.auto.domain

import java.math.BigDecimal
import java.math.RoundingMode

object TransferCalculatorUseCase {

    private val TELESOM_MIN_TRANSFER_EXCLUSIVE = BigDecimal("500")

    /** ZAAD / USD (*800#) — below this, skip transfer and keep balance-check loop running. */
    private val MIN_FRACTIONAL_TRANSFER = BigDecimal("0.5")

    /**
     * USD / ZAAD send amount: always floor to cents (never round up).
     * Prevents “kuguma filna” when wallet is e.g. 10.5083 but we would send 10.51.
     */
    fun floorUsdCents(amount: BigDecimal): BigDecimal {
        if (amount <= BigDecimal.ZERO) return BigDecimal.ZERO
        return amount.setScale(2, RoundingMode.DOWN)
    }

    /**
     * Cap a proposed send to the known wallet (both floored to cents).
     * Returns 0 when below the $0.50 minimum.
     */
    fun clampSendAmountToWallet(
        send: BigDecimal,
        wallet: BigDecimal?,
        minTransfer: BigDecimal = MIN_FRACTIONAL_TRANSFER,
    ): BigDecimal {
        var amt = floorUsdCents(send)
        if (wallet != null && wallet > BigDecimal.ZERO) {
            val walletFloored = floorUsdCents(wallet)
            amt = amt.min(walletFloored)
        }
        if (amt < minTransfer) return BigDecimal.ZERO
        return amt
    }

    /** Telesom shows a wallet's last cent rounded up: "$0.01" may really be $0.005. */
    private val ROUNDED_UP_LEFTOVER = BigDecimal("0.01")

    /**
     * SMS mode: what to send for a deposit of [received] when the wallet now shows [walletNow]
     * (null = not known). A leftover under $0.50 rides along ($0.25 + $0.50 → $0.75), except one of
     * $0.01 or less: Telesom refused wallet + deposit ($1.01) and only the deposit ($1.00) went
     * through, an extra failed USSD every time. A gap of $0.50 or more means the wallet figure
     * isn't trustworthy: just the deposit. null = below the $0.50 minimum.
     */
    fun smsSweepAmount(received: BigDecimal, walletNow: BigDecimal?): BigDecimal? {
        val leftover = walletNow?.subtract(received)
        return when {
            walletNow != null && leftover != null && walletNow >= MIN_FRACTIONAL_TRANSFER &&
                leftover < MIN_FRACTIONAL_TRANSFER && leftover > ROUNDED_UP_LEFTOVER -> walletNow
            received >= MIN_FRACTIONAL_TRANSFER -> received
            else -> null
        }
    }

    enum class CurrencyHint {
        SLSH,
        USD,
        UNKNOWN
    }

    /**
     * Parsed from USSD so we only apply the >500 SLSH rule when the session is shilling-based.
     */
    fun currencyHintFromUssd(ussdText: String): CurrencyHint {
        if (ussdText.isBlank()) return CurrencyHint.UNKNOWN
        val t = ussdText.lowercase()
        val hasSlsh = Regex("(?i)slsh\\s*[\\d,]+").containsMatchIn(ussdText) ||
            (t.contains("slsh") && Regex("\\d").containsMatchIn(ussdText))
        val hasUsd = t.contains(" usd") ||
            Regex("(?i)[\\d,\\s]+\\.?\\d*\\s*usd\\b").containsMatchIn(ussdText) ||
            t.contains("$") ||
            t.contains("dollar")
        return when {
            hasUsd && !hasSlsh -> CurrencyHint.USD
            hasSlsh && !hasUsd -> CurrencyHint.SLSH
            else -> CurrencyHint.UNKNOWN
        }
    }

    /**
     * Resolves the amount to be used for the {AMOUNT} placeholder during transfer.
     * @param configuredSendAmount The explicitly configured amount, if any.
     * @param balanceJustParsed The balance parsed from the current USSD session.
     * @param lastParsedBalance The last known parsed balance from preferences.
     * @param transferReserve The amount to reserve/keep in the wallet.
     * @param ussdContext The raw text from the USSD session to infer currency.
     * @param skipTelesomSlshMinimum When true (e.g. balance checked with *800# / *888#), any
     * positive amount after reserve may transfer; the *222#-style **> 500** SLSH rule is not applied.
     */
    fun resolveTransferAmountForSend(
        configuredSendAmount: String,
        balanceJustParsed: BigDecimal,
        lastParsedBalance: String,
        transferReserve: String,
        ussdContext: String = "",
        skipTelesomSlshMinimum: Boolean = false
    ): BigDecimal {
        val hint = currencyHintFromUssd(ussdContext)
        val configured = configuredSendAmount.trim()
        val reserve = transferReserve.toBigDecimalOrNull()?.coerceAtLeast(BigDecimal.ZERO)
            ?: BigDecimal("100") // DEFAULT_TRANSFER_RESERVE

        if (balanceJustParsed > BigDecimal.ZERO) {
            val sweep = applyTelesomTransferRules(balanceJustParsed, reserve, hint, skipTelesomSlshMinimum)
            if (configured.isNotEmpty()) {
                val bd = configured.toBigDecimalOrNull()
                if (bd != null && bd > BigDecimal.ZERO) {
                    // Tiny “fixed” values (e.g. 4) are often stale; if balance-derived sweep is larger,
                    // prefer sweep (covers small USD wallets as well as SLSH).
                    val ignoreTinyFixed =
                        bd < BigDecimal.TEN &&
                            sweep > BigDecimal.ZERO &&
                            sweep > bd
                    // Configured amount can’t fit the wallet (e.g. balance $1 but field still says 4).
                    val configuredExceedsSweep =
                        sweep > BigDecimal.ZERO && bd > sweep
                    if (!ignoreTinyFixed && !configuredExceedsSweep) {
                        if (!skipTelesomSlshMinimum && hint != CurrencyHint.USD &&
                            bd <= TELESOM_MIN_TRANSFER_EXCLUSIVE
                        ) {
                            return BigDecimal.ZERO
                        }
                        return finalizeTransferAmount(wholeUnitsDown(bd, hint), hint, skipTelesomSlshMinimum)
                    }
                }
            }
            return finalizeTransferAmount(wholeUnitsDown(sweep, hint), hint, skipTelesomSlshMinimum)
        }

        if (configured.isNotEmpty()) {
            val bd = configured.toBigDecimalOrNull()
            if (bd != null && bd > BigDecimal.ZERO) {
                if (!skipTelesomSlshMinimum && hint != CurrencyHint.USD &&
                    bd <= TELESOM_MIN_TRANSFER_EXCLUSIVE
                ) {
                    return BigDecimal.ZERO
                }
                return finalizeTransferAmount(wholeUnitsDown(bd, hint), hint, skipTelesomSlshMinimum)
            }
        }

        val last = lastParsedBalance.toBigDecimalOrNull()
        if (last != null && last > BigDecimal.ZERO) {
            val lastHint = currencyHintFromUssd("")
            return finalizeTransferAmount(
                wholeUnitsDown(
                    applyTelesomTransferRules(
                        last,
                        reserve,
                        lastHint,
                        skipTelesomSlshMinimum
                    ),
                    lastHint
                ),
                lastHint,
                skipTelesomSlshMinimum
            )
        }

        return BigDecimal.ZERO
    }

    /**
     * *800# / *888# and USD wallets: do not attempt transfers below [MIN_FRACTIONAL_TRANSFER]
     * (carrier rejects tiny amounts; caller should skip send and re-check balance).
     */
    private fun finalizeTransferAmount(
        amt: BigDecimal,
        hint: CurrencyHint,
        skipTelesomSlshMinimum: Boolean
    ): BigDecimal {
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (!usesFractionalMinimum(hint, skipTelesomSlshMinimum, amt)) return amt
        return if (amt < MIN_FRACTIONAL_TRANSFER) BigDecimal.ZERO else amt
    }

    private fun usesFractionalMinimum(
        hint: CurrencyHint,
        skipTelesomSlshMinimum: Boolean,
        amt: BigDecimal
    ): Boolean {
        if (skipTelesomSlshMinimum || hint == CurrencyHint.USD) return true
        return hint == CurrencyHint.UNKNOWN && amt < BigDecimal.ONE
    }

    /**
     * For **USD** (or UNKNOWN fractional) wallets, always keep two decimal places so that e.g.
     * $1.75 is transferred as $1.75 and not split into $1 then $0.75 on the next cycle.
     * For **SLSH** wallets, truncate to whole shillings as before.
     */
    private fun wholeUnitsDown(amt: BigDecimal, hint: CurrencyHint): BigDecimal {
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (hint == CurrencyHint.USD || hint == CurrencyHint.UNKNOWN) {
            return amt.setScale(2, RoundingMode.DOWN)
        }
        return amt.setScale(0, RoundingMode.DOWN)
    }

    /**
     * Leave [reserve] in wallet. For **SLSH**, enforce Telesom **> 500** and no full sweep where
     * applicable. For **USD**, only enforce positive amount after reserve.
     */
    private fun applyTelesomTransferRules(
        balance: BigDecimal,
        reserve: BigDecimal,
        currency: CurrencyHint,
        skipSlshMinimum: Boolean
    ): BigDecimal {
        // SLSH wallets are whole-shilling; USD / *800# ZAAD wallet lines use $ and cents — do not floor
        // balance to 0 before subtracting reserve or "reserve >= balance" never fires for sub-$1 wallets.
        val fractional = currency == CurrencyHint.USD || skipSlshMinimum
        val balW = if (fractional) {
            balance.setScale(6, RoundingMode.DOWN)
        } else {
            balance.setScale(0, RoundingMode.DOWN)
        }
        val resW = if (fractional) {
            reserve.setScale(6, RoundingMode.DOWN)
        } else {
            reserve.setScale(0, RoundingMode.DOWN)
        }
        var amt = balW.subtract(resW).stripTrailingZeros()
        if (skipSlshMinimum && amt <= BigDecimal.ZERO && balance > BigDecimal.ZERO && resW >= balW) {
            // *800# / *888#: default reserve (e.g. 100) often exceeds the whole wallet — send all of it.
            amt = balW
        }
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (currency == CurrencyHint.USD || skipSlshMinimum) {
            return applyFractionalUsdWalletBand(balance, amt)
        }
        // SLSH + UNKNOWN: Telesom shilling minimum (>500)
        val balWhole = balance.setScale(0, RoundingMode.DOWN)
        if (amt <= TELESOM_MIN_TRANSFER_EXCLUSIVE && balWhole > TELESOM_MIN_TRANSFER_EXCLUSIVE) {
            val bumped = TELESOM_MIN_TRANSFER_EXCLUSIVE.add(BigDecimal.ONE) // 501
            val maxSend = balWhole.subtract(BigDecimal.ONE).max(BigDecimal.ZERO)
            if (bumped <= maxSend) amt = bumped.min(maxSend)
        }
        if (amt <= BigDecimal.ZERO) return BigDecimal.ZERO
        if (amt <= TELESOM_MIN_TRANSFER_EXCLUSIVE) return BigDecimal.ZERO
        return amt
    }

    /**
     * *800# / USD: balance must be at least [MIN_FRACTIONAL_TRANSFER] ($0.50) to attempt a transfer.
     * Amounts at or above $0.50 send the available sweep (full wallet after reserve rules).
     * Below $0.50 — skip transfer.
     */
    private fun applyFractionalUsdWalletBand(balance: BigDecimal, sweepAmt: BigDecimal): BigDecimal {
        val bal = balance.setScale(2, RoundingMode.DOWN)
        if (bal < MIN_FRACTIONAL_TRANSFER) return BigDecimal.ZERO
        val capped = sweepAmt.min(bal).setScale(2, RoundingMode.DOWN)
        return if (capped < MIN_FRACTIONAL_TRANSFER) BigDecimal.ZERO else capped
    }
}
