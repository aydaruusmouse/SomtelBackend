package com.sarif.auto

import android.content.Context

/**
 * Builds user-facing Activity tab copy: title, where it happened, summary, optional carrier snippet.
 */
object ActivityLogFormatter {

    enum class Stage {
        BALANCE,
        SEND_MONEY,
        SEND_CONFIRM,
        SMS_STARTUP,
        SMS_TRANSFER,
        MONITOR,
    }

    data class Display(
        val title: String,
        val where: String,
        val summary: String,
        val detail: String = "",
    )

    fun transferSuccess(
        context: Context,
        amountPlain: String,
        simLabel: String,
        toPhone: Boolean,
        flowName: String? = null,
    ): Display {
        val amount = DashboardHomeFragment.formatLastBalanceDisplay(amountPlain)
        return Display(
            title = context.getString(R.string.activity_title_transfer_ok),
            where = "",
            summary = if (flowName != null) {
                context.getString(R.string.activity_summary_transfer_ok_flow, amount, flowName)
            } else {
                context.getString(
                    if (toPhone) R.string.activity_summary_transfer_ok_phone
                    else R.string.activity_summary_transfer_ok,
                    amount,
                )
            },
        )
    }

    /** Haa reached Telesom's prompt but no receipt came back — not a success, not retried. */
    fun transferUnconfirmed(
        context: Context,
        amountPlain: String,
        toPhone: Boolean,
        flowName: String? = null,
    ): Display {
        val amount = DashboardHomeFragment.formatLastBalanceDisplay(amountPlain)
        return Display(
            title = context.getString(R.string.activity_title_transfer_unconfirmed),
            where = "",
            summary = if (flowName != null) {
                context.getString(R.string.activity_summary_transfer_unconfirmed_flow, amount, flowName)
            } else {
                context.getString(
                    if (toPhone) R.string.activity_summary_transfer_unconfirmed_phone
                    else R.string.activity_summary_transfer_unconfirmed,
                    amount,
                )
            },
        )
    }

    fun transferConfirmedBySms(
        context: Context,
        amountPlain: String,
        toPhone: Boolean,
        flowName: String? = null,
    ): Display {
        val amount = DashboardHomeFragment.formatLastBalanceDisplay(amountPlain)
        return Display(
            title = context.getString(R.string.activity_title_transfer_ok),
            where = "",
            summary = if (flowName != null) {
                context.getString(R.string.activity_summary_transfer_confirmed_by_sms_flow, amount, flowName)
            } else {
                context.getString(
                    if (toPhone) R.string.activity_summary_transfer_confirmed_by_sms_phone
                    else R.string.activity_summary_transfer_confirmed_by_sms,
                    amount,
                )
            },
        )
    }

    fun transferInsufficient(
        context: Context,
        amountPlain: String,
        simLabel: String,
        carrierSnippet: String,
        ussdCycle: Int,
    ): Display {
        val amount = DashboardHomeFragment.formatLastBalanceDisplay(amountPlain)
        return Display(
            title = context.getString(R.string.activity_title_transfer_failed),
            where = ussdWhere(context, ussdCycle),
            summary = context.getString(R.string.activity_summary_insufficient, amount),
            detail = safeDetail(context, carrierSnippet),
        )
    }

    fun transferFailed(
        context: Context,
        amountPlain: String,
        simLabel: String,
        results: List<UssdResult>,
        ussdCycle: Int,
    ): Display {
        val amount = DashboardHomeFragment.formatLastBalanceDisplay(amountPlain)
        val fail = results.filterIsInstance<UssdResult.Failure>().lastOrNull()
        val lastMsg = results.filterIsInstance<UssdResult.Message>().lastOrNull()?.text.orEmpty()
        val raw = buildRawDetail(fail, lastMsg)
        val cycle = ussdCycle.coerceAtLeast(1)
        val kind = classifyProblem(raw, fail?.code)
        val summary = when (kind) {
            ProblemKind.USER_CANCELLED_USSD ->
                context.getString(R.string.activity_summary_user_cancelled, amount)
            ProblemKind.TIMEOUT ->
                context.getString(R.string.activity_summary_timeout, amount)
            ProblemKind.CARRIER ->
                context.getString(R.string.activity_summary_carrier, amount)
            ProblemKind.INVALID_MENU ->
                context.getString(R.string.activity_summary_transfer_invalid_menu, amount)
            ProblemKind.PERMISSION ->
                context.getString(R.string.activity_summary_permission, amount)
            else ->
                context.getString(R.string.activity_summary_transfer_failed, amount)
        }
        val title = when (kind) {
            ProblemKind.USER_CANCELLED_USSD ->
                context.getString(R.string.activity_title_ussd_cancelled)
            else ->
                context.getString(R.string.activity_title_transfer_failed)
        }
        return Display(
            title = title,
            where = ussdWhere(context, cycle),
            summary = summary,
            detail = exampleLine(context, kind, raw),
        )
    }

    fun balanceError(
        context: Context,
        simLabel: String,
        rawDetail: String,
    ): Display {
        val raw = rawDetail.trim()
        val kind = classifyProblem(raw, null)
        return Display(
            title = when (kind) {
                ProblemKind.USER_CANCELLED_USSD -> context.getString(R.string.activity_title_ussd_cancelled)
                else -> context.getString(R.string.activity_title_balance_failed)
            },
            where = context.getString(R.string.activity_where_balance, simLabel),
            summary = when (kind) {
                ProblemKind.USER_CANCELLED_USSD ->
                    context.getString(R.string.activity_summary_balance_user_cancelled)
                ProblemKind.TIMEOUT ->
                    context.getString(R.string.activity_summary_balance_timeout)
                ProblemKind.CARRIER ->
                    context.getString(R.string.activity_summary_balance_carrier)
                ProblemKind.INVALID_MENU ->
                    context.getString(R.string.activity_summary_balance_invalid_menu)
                ProblemKind.PERMISSION ->
                    context.getString(R.string.activity_summary_balance_permission)
                else ->
                    context.getString(R.string.activity_summary_balance_unreadable)
            },
            detail = exampleLine(context, kind, raw),
        )
    }

    fun stageError(
        context: Context,
        stage: Stage,
        simLabel: String,
        rawDetail: String,
    ): Display {
        val raw = rawDetail.trim()
        val kind = classifyProblem(raw, null)
        val where = when (stage) {
            Stage.SMS_STARTUP -> context.getString(R.string.activity_where_sms_startup, simLabel)
            Stage.SMS_TRANSFER -> context.getString(R.string.activity_where_sms_transfer, simLabel)
            Stage.MONITOR -> context.getString(R.string.activity_where_monitor, simLabel)
            Stage.SEND_MONEY -> context.getString(R.string.activity_where_send_money, simLabel)
            Stage.SEND_CONFIRM -> context.getString(R.string.activity_where_send_confirm, simLabel)
            Stage.BALANCE -> context.getString(R.string.activity_where_balance, simLabel)
        }
        val title = when (kind) {
            ProblemKind.USER_CANCELLED_USSD -> context.getString(R.string.activity_title_ussd_cancelled)
            else -> context.getString(R.string.activity_title_error)
        }
        val summary = when (stage) {
            Stage.MONITOR -> context.getString(R.string.activity_summary_monitor_error)
            Stage.SMS_STARTUP -> context.getString(R.string.activity_summary_sms_startup_error)
            Stage.SMS_TRANSFER -> context.getString(R.string.activity_summary_sms_transfer_error)
            else -> context.getString(R.string.activity_summary_generic_error)
        }
        return Display(
            title = title,
            where = where,
            summary = summary,
            detail = exampleLine(context, kind, raw),
        )
    }

    fun isUserCancelled(context: Context, display: Display): Boolean =
        display.title == context.getString(R.string.activity_title_ussd_cancelled)

    /** Rebuild display for entries saved before structured fields existed. */
    fun legacyDisplay(context: Context, entry: UssdLogEntry): Display {
        if (entry.title.isNotBlank()) {
            return Display(entry.title, entry.where, entry.summary, entry.detail)
        }
        return when (entry.kind) {
            ActivityEntryKind.ERROR -> balanceError(context, entry.simLabel, entry.detail.ifBlank { entry.location })
            ActivityEntryKind.TRANSFER -> {
                if (entry.transferred) {
                    transferSuccess(context, entry.amountPlain, entry.simLabel, toPhone = false)
                } else {
                    Display(
                        title = context.getString(R.string.activity_title_transfer_failed),
                        where = entry.location,
                        summary = context.getString(
                            R.string.activity_summary_transfer_failed,
                            DashboardHomeFragment.formatLastBalanceDisplay(entry.amountPlain),
                        ),
                        detail = scrubStoredDetail(entry.detail),
                    )
                }
            }
        }
    }

    private enum class ProblemKind {
        USER_CANCELLED_USSD,
        TIMEOUT,
        CARRIER,
        INVALID_MENU,
        PERMISSION,
        UNKNOWN,
    }

    private fun classifyProblem(raw: String, code: Int?): ProblemKind {
        val t = raw.lowercase()
        if (BalanceParser.looksLikeInternalUssdSentinel(raw)) {
            return ProblemKind.TIMEOUT
        }
        if (BalanceParser.looksLikeAppNotificationOrStatusNoise(raw) ||
            BalanceParser.looksLikeTransferOrDepositReceipt(raw)
        ) {
            return ProblemKind.UNKNOWN
        }
        if (code == -6 || t.contains("accessibility follow-up timeout")) {
            return ProblemKind.TIMEOUT
        }
        if (t.contains("jobcancellation") ||
            t.contains("standalonecoroutine was cancelled") ||
            t.contains("cancelled") && t.contains("coroutine")
        ) {
            return ProblemKind.USER_CANCELLED_USSD
        }
        if (t.contains("skip capture") && t.contains("active window is our app") ||
            t.contains("focus left ussd") ||
            t.contains("user closed") ||
            t.contains("dialog closed") && t.contains("before")
        ) {
            return ProblemKind.USER_CANCELLED_USSD
        }
        if (t.contains("securityexception") || t.contains("permission denied")) {
            return ProblemKind.PERMISSION
        }
        if (looksLikeInvalidMenu(t)) {
            return ProblemKind.INVALID_MENU
        }
        if (t.contains("connection problem") ||
            t.contains("invalid mmi") ||
            t.contains("modem") ||
            t.contains("fail:-") ||
            t.contains("carrier failure") ||
            t.contains("carrier error")
        ) {
            return ProblemKind.CARRIER
        }
        if (t.contains("timeout") || t.contains("timed out") || code == UssdResult.FAILURE_USSD_TIMEOUT) {
            return ProblemKind.TIMEOUT
        }
        if (t.isBlank() || t == "empty ussd reply" || t == "balance not parsed") {
            return ProblemKind.TIMEOUT
        }
        return ProblemKind.UNKNOWN
    }

    private fun buildRawDetail(fail: UssdResult.Failure?, lastMsg: String): String {
        if (fail != null) {
            return "${fail.code}: ${fail.message.orEmpty()}".trim()
        }
        return lastMsg.replace('\n', ' ').trim()
    }

    private fun exampleLine(context: Context, kind: ProblemKind, raw: String): String {
        val snippet = safeDetail(context, raw)
        val example = when (kind) {
            ProblemKind.USER_CANCELLED_USSD ->
                context.getString(R.string.activity_example_user_cancelled)
            ProblemKind.TIMEOUT ->
                context.getString(R.string.activity_example_timeout)
            ProblemKind.CARRIER ->
                context.getString(R.string.activity_example_carrier)
            ProblemKind.INVALID_MENU ->
                context.getString(R.string.activity_example_invalid_menu)
            ProblemKind.PERMISSION ->
                context.getString(R.string.activity_example_permission)
            ProblemKind.UNKNOWN -> ""
        }
        return when {
            example.isNotBlank() && snippet.isNotBlank() -> "$example\n$snippet"
            example.isNotBlank() -> example
            else -> snippet
        }
    }

    private fun ussdWhere(context: Context, cycle: Int): String =
        context.getString(R.string.activity_where_ussd, cycle.coerceAtLeast(1))

    private fun looksLikeInvalidMenu(low: String): Boolean =
        low.contains("invalid menu") ||
            low.contains("invalid option") ||
            low.contains("select valid") ||
            low.contains("valid option")

    /**
     * Never store raw carrier or screen text: it can hold account numbers, names, or another app's
     * screen (a mis-captured Messages window). Known carrier replies become a fixed phrase (only the
     * wallet balance is kept, truncated to cents); the app's own failure codes pass through with
     * personal data masked; anything else is dropped.
     */
    private fun safeDetail(context: Context, raw: String): String {
        val t = raw.replace('\n', ' ').trim()
        if (t.isEmpty()) return ""
        val low = t.lowercase()
        if (SendMoneyUssdInteractive.isInsufficientBalanceMessage(t)) {
            val bal = SendMoneyUssdInteractive.parseBalanceFromInsufficientMessage(t)
                ?.let { com.sarif.auto.domain.TransferCalculatorUseCase.floorUsdCents(it) }
            return if (bal != null) {
                context.getString(
                    R.string.activity_detail_insufficient_balance,
                    "$" + bal.setScale(2, java.math.RoundingMode.DOWN).toPlainString(),
                )
            } else {
                context.getString(R.string.activity_detail_insufficient)
            }
        }
        if (BalanceParser.looksLikeStackedPhoneUssdModemError(t)) {
            return context.getString(R.string.activity_detail_mmi)
        }
        if (looksLikeInvalidMenu(low)) return context.getString(R.string.activity_detail_invalid_menu)
        val ownFailure = OWN_FAILURE_MARKERS.any { low.contains(it) } && !EMAIL.containsMatchIn(t)
        return if (ownFailure) maskPersonalData(t).take(120) else ""
    }

    /** App-generated failure texts (exception / sentinel messages) that are safe to show masked. */
    private val OWN_FAILURE_MARKERS = listOf(
        "timeout", "timed out", "cancelled", "permission", "securityexception",
        "failed to launch", "not ready", "empty ussd reply", "balance not parsed",
        "non-ussd", "pin_sent",
    )

    private val EMAIL = Regex("""[\w.+-]+@[\w-]+\.[\w.]+""")
    /** 3+ digit runs (account / phone / ID numbers), except money like $12.50 or 0.0014. */
    private val LONG_DIGITS = Regex("""(?<![\d.$])\d{3,}(?![.\d])""")

    fun maskPersonalData(text: String): String =
        text.replace(EMAIL, "•••").replace(LONG_DIGITS, "•••")

    private val RECEIPT_TIX = Regex("""(?i)\bTix(?:raac)?\s*[:.]?\s*(\d{6,})""")

    /** Transaction ref on Telesom's final receipt ("… Tix:16008377968, $ 0.5 ayaad u dirtay …"). */
    fun extractReceiptTix(results: List<UssdResult>): String? =
        results.asReversed().firstNotNullOfOrNull { r ->
            (r as? UssdResult.Message)?.text?.let { RECEIPT_TIX.find(it)?.groupValues?.get(1) }
        }

    /** Applied to entries saved before carrier text was filtered (see [UssdLogStore.loadRecent]). */
    fun scrubStoredDetail(detail: String): String {
        if (detail.isBlank()) return detail
        if (EMAIL.containsMatchIn(detail)) return ""
        return maskPersonalData(detail)
    }
}
