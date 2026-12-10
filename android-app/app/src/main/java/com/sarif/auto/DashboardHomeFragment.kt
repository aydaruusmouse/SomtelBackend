package com.sarif.auto

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.sarif.auto.databinding.FragmentDashboardHomeBinding
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

class DashboardHomeFragment : Fragment() {

    private var _binding: FragmentDashboardHomeBinding? = null
    private val binding get() = _binding!!

    /** Quick report period: a day (default today, last 14 days kept) or null = all-months totals. */
    private var reportDay: LocalDate? = LocalDate.now()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDashboardHomeBinding.inflate(inflater, container, false)
        return PullToRefresh.wrap(binding.root) { refreshMeta(); LicenseRefresher.refreshNowFromUi(requireContext()) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.cardActionMonitor.setOnClickListener {
            (activity as? DashboardActivity)?.performToggleMonitor()
        }
        binding.cardActionSettings.setOnClickListener {
            (activity as? DashboardActivity)?.openSettingsTab()
        }
        binding.cardActionLog.setOnClickListener {
            (activity as? DashboardActivity)?.openActivityTab()
        }
        binding.textMetricTransferCount.setOnLongClickListener {
            confirmClearTransferStats()
            true
        }
        binding.textMetricTransferTotal.setOnLongClickListener {
            confirmClearTransferStats()
            true
        }
        binding.textMetricTransferLast.setOnLongClickListener {
            confirmClearTransferStats()
            true
        }
        binding.textMetricTransferSucceededPct.setOnLongClickListener {
            confirmClearTransferStats()
            true
        }
        binding.textMetricTransferBouncedPct.setOnLongClickListener {
            confirmClearTransferStats()
            true
        }
        binding.textMetricTransferFailedPct.setOnLongClickListener {
            confirmClearTransferStats()
            true
        }
        binding.textReportMonth.setOnClickListener { pickReportPeriod() }
        setupThemeToggle()
        bindDashboardMeta()
    }

    /**
     * Calendar for the report day (back as far as [DailySummaryStore] keeps days); "Month" shows
     * the month totals instead.
     */
    private fun pickReportPeriod() {
        val today = LocalDate.now()
        val shown = reportDay ?: today
        val dialog = android.app.DatePickerDialog(
            requireContext(),
            { _, y, m, d ->
                reportDay = LocalDate.of(y, m + 1, d)
                bindDashboardMeta()
            },
            shown.year, shown.monthValue - 1, shown.dayOfMonth,
        )
        val zone = java.time.ZoneId.systemDefault()
        dialog.datePicker.maxDate = today.atStartOfDay(zone).toInstant().toEpochMilli()
        dialog.datePicker.minDate = today.minusDays(DailySummaryStore.KEEP_DAYS - 1)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        dialog.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, getString(R.string.dashboard_report_month_button)) { _, _ ->
            reportDay = null
            bindDashboardMeta()
        }
        dialog.show()
    }

    private fun dayLabel(d: LocalDate): String {
        val today = LocalDate.now()
        return when (d) {
            today -> getString(R.string.dashboard_report_today)
            today.minusDays(1) -> getString(R.string.dashboard_report_yesterday)
            else -> d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
        }
    }

    private fun monthLabel(): String =
        YearMonth.now().month.getDisplayName(TextStyle.FULL, Locale.getDefault())

    private fun setupThemeToggle() {
        refreshThemeToggleIcon()
        binding.textProfileAvatar.text = ProfileSheet.initial(SecurePrefs(requireContext()))
        binding.textProfileAvatar.setOnClickListener { (activity as? DashboardActivity)?.let { ProfileSheet.show(it, binding.textProfileAvatar) } }
        binding.buttonThemeToggle.setOnClickListener {
            ThemeHelper.toggleDarkLight(requireContext())
            activity?.recreate()
        }
    }

    private fun refreshThemeToggleIcon() {
        val dark = ThemeHelper.isDarkMode(requireContext())
        // Light → moon (switch to dark); dark → sun (switch to light).
        binding.buttonThemeToggle.setImageResource(
            if (dark) R.drawable.ic_theme_sun else R.drawable.ic_theme_moon
        )
        binding.buttonThemeToggle.contentDescription = getString(
            if (dark) R.string.label_theme_to_light_cd else R.string.label_theme_to_dark_cd
        )
    }

    /** "Avg SMS → sent": deposit SMS to confirmed transfer (SMS mode only), for the report day. */
    private fun bindSpeedStat() {
        val date = reportDay ?: LocalDate.now()
        val day = DailySummaryStore(requireContext()).day(date)
        binding.textMetricSpeedLabel.text = getString(R.string.dashboard_metric_speed_for, dayLabel(date))
        val deposits = if (reportDay != null) {
            getString(R.string.dashboard_day_deposits, day.deposits, formatLastBalanceDisplay(day.depositSum.toPlainString()))
        } else null
        if (day.speedCount == 0) {
            binding.textMetricSpeed.text = getString(R.string.dashboard_metric_speed_none)
            binding.textMetricSpeedDetail.text = deposits ?: getString(R.string.dashboard_metric_speed_detail_none)
        } else {
            binding.textMetricSpeed.text = DailySummary.formatSeconds(day.avgSpeedMs)
            val speed = getString(
                R.string.dashboard_metric_speed_detail,
                day.speedCount,
                DailySummary.formatSeconds(day.fastestMs),
            )
            binding.textMetricSpeedDetail.text = listOfNotNull(deposits, speed).joinToString(" · ")
        }
    }

    private fun confirmClearTransferStats() {
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.dashboard_reset_transfers_title)
            .setMessage(R.string.dashboard_reset_transfers_message)
            .setPositiveButton(R.string.dashboard_reset_transfers_confirm) { _, _ ->
                UsageStatsStore(requireContext()).resetTransferTotals()
                bindDashboardMeta()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshMeta()
    }

    fun refreshMeta() {
        if (_binding != null) {
            bindDashboardMeta()
        }
    }

    private fun bindDashboardMeta() {
        val prefs = SecurePrefs(requireContext())
        binding.textGreeting.text = getString(R.string.dashboard_greeting)
        binding.textWelcome.text = getString(R.string.dashboard_welcome_back)
        binding.textMetricCycle.text = if (prefs.smsTriggerEnabled) {
            getString(R.string.dashboard_cycle_sms_mode)
        } else {
            getString(R.string.dashboard_cycle_auto_mode)
        }
        binding.textMetricLicense.setText(
            if (prefs.isLicenseActivated) R.string.value_license_active
            else R.string.value_license_inactive
        )
        binding.textMetricLicense.setTextColor(
            ContextCompat.getColor(
                requireContext(),
                if (prefs.isLicenseActivated) R.color.sarif_success else R.color.sarif_error
            )
        )
        binding.progressMetricLicense.progress = if (prefs.isLicenseActivated) 100 else 38
        binding.textMetricLicense.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), LicenseActivity::class.java))
        }
        bindLicenseWarning()
        val expiresAt = prefs.licenseExpiresAtMs
        binding.textMetricLicenseExpires.text = formatLicenseRemaining(expiresAt)
        binding.textMetricLicenseExpires.setTextColor(
            ContextCompat.getColor(requireContext(), R.color.sarif_license_remaining)
        )

        binding.textReportMonth.text = getString(
            R.string.dashboard_report_period_pick,
            reportDay?.let { dayLabel(it) } ?: monthLabel(),
        )
        bindSpeedStat()

        val usage = UsageStatsStore(requireContext())
        val stats = reportDay?.let { dayStats(it, usage) } ?: usage.dashboardTransferStats()
        binding.textMetricTransferCount.text =
            getString(R.string.dashboard_transfer_count_value, stats.transferCount)
        binding.textMetricTransferTotal.text = if (stats.transferCount > 0) {
            formatLastBalanceDisplay(stats.transferSum.stripTrailingZeros().toPlainString())
        } else {
            getString(R.string.dashboard_transfer_amount_placeholder)
        }
        binding.textMetricTransferLast.text = stats.lastTransferAmount
            ?.stripTrailingZeros()
            ?.toPlainString()
            ?.let { formatLastBalanceDisplay(it) }
            ?: getString(R.string.dashboard_transfer_amount_placeholder)
        binding.textMetricTransferSucceededPct.text =
            getString(R.string.dashboard_transfer_percent_value, stats.succeededPercent)
        binding.textMetricTransferBouncedPct.text =
            getString(R.string.dashboard_transfer_percent_value, stats.bouncedPercent)
        binding.textMetricTransferFailedPct.text =
            getString(R.string.dashboard_transfer_percent_value, stats.failedPercent)

        val lastBal = prefs.lastParsedBalancePlain.trim()
        if (lastBal.isNotEmpty()) {
            setBalanceLabel(formatLastBalanceDisplay(lastBal))
        } else {
            setBalanceLabel(getString(R.string.dashboard_balance_amount_placeholder))
        }
    }

    /** The six report tiles for one day; "last transfer" stays the latest overall. */
    private fun dayStats(date: LocalDate, usage: UsageStatsStore): UsageStatsStore.DashboardTransferStats {
        val d = DailySummaryStore(requireContext()).day(date)
        val all = usage.dashboardTransferStats()
        return UsageStatsStore.DashboardTransferStats(
            transferCount = d.sent,
            transferSum = d.sentSum,
            lastTransferAmount = all.lastTransferAmount,
            lastTransferAtMs = all.lastTransferAtMs,
            bouncedCount = d.bounced,
            failedCount = d.failed,
        )
    }

    private fun formatLicenseRemaining(expiresAtMs: Long): String {
        if (expiresAtMs <= 0L) {
            return getString(R.string.value_not_available)
        }
        val remainingMs = expiresAtMs - System.currentTimeMillis()
        if (remainingMs <= 0L) {
            return getString(R.string.dashboard_license_expired)
        }
        val days = TimeUnit.MILLISECONDS.toDays(remainingMs)
        val hours = TimeUnit.MILLISECONDS.toHours(remainingMs) % 24
        val minutes = TimeUnit.MILLISECONDS.toMinutes(remainingMs) % 60
        return when {
            days > 0L -> getString(
                R.string.dashboard_license_left_days_hours,
                days.toInt(),
                hours.toInt()
            )
            hours > 0L -> getString(
                R.string.dashboard_license_left_hours_mins,
                hours.toInt(),
                minutes.toInt()
            )
            else -> getString(
                R.string.dashboard_license_left_mins,
                minutes.coerceAtLeast(1L).toInt()
            )
        }
    }

    private fun updateBalanceCheckedLabel(prefs: SecurePrefs = SecurePrefs(requireContext())) {
        val at = prefs.lastParsedBalanceAtMs
        binding.textBalanceLabel.text = if (at > 0L) {
            getString(R.string.dashboard_balance_label_ago, formatCheckedAgo(at))
        } else {
            getString(R.string.dashboard_balance_label)
        }
    }

    private fun formatCheckedAgo(atMs: Long): String {
        val elapsed = (System.currentTimeMillis() - atMs).coerceAtLeast(0L)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(elapsed)
        val hours = TimeUnit.MILLISECONDS.toHours(elapsed)
        val days = TimeUnit.MILLISECONDS.toDays(elapsed)
        return when {
            minutes < 1L -> getString(R.string.dashboard_balance_ago_just_now)
            minutes < 60L -> getString(R.string.dashboard_balance_ago_minutes, minutes.toInt())
            hours < 24L -> getString(R.string.dashboard_balance_ago_hours, hours.toInt())
            else -> getString(R.string.dashboard_balance_ago_days, days.toInt())
        }
    }

    fun setMonitorRunning(running: Boolean) {
        if (_binding == null) return
        // Running → pause icon + Stop; stopped → play icon + Play.
        val iconRes = if (running) R.drawable.ic_action_pause else R.drawable.ic_action_play
        binding.iconActionMonitor.setImageResource(iconRes)
        binding.textActionMonitor.setText(
            if (running) R.string.dashboard_action_monitor_stop
            else R.string.dashboard_action_monitor_play
        )
        binding.cardActionMonitor.contentDescription = if (running) {
            getString(R.string.btn_stop_serving)
        } else {
            getString(R.string.btn_start_serving)
        }
        binding.textMetricMonitor.setText(
            if (running) R.string.dashboard_status_running else R.string.dashboard_status_idle
        )
        binding.progressMetricMonitor.progress = if (running) 100 else 32
    }

    fun setBalanceLabel(text: CharSequence) {
        if (_binding == null) return
        binding.textMetricBalance.text = text
        updateBalanceCheckedLabel()
        val hasAmount = text.any { it.isDigit() }
        binding.progressMetricBalance.progress = if (hasAmount) 88 else 24
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        fun formatLastBalanceDisplay(raw: String): String {
            val t = raw.trim()
            if (t.isEmpty()) return "—"
            val numRaw = t.removePrefix("$").replace(",", "").trim()
            val amount = numRaw.toBigDecimalOrNull()
            if (amount != null) {
                // Floor to 2dp so UI never shows more than we can send (10.5083 → 10.50).
                val floored = amount.setScale(2, java.math.RoundingMode.DOWN)
                val formatted = NumberFormat.getNumberInstance(Locale.US).apply {
                    minimumFractionDigits = 0
                    maximumFractionDigits = 2
                    isGroupingUsed = true
                }.format(floored)
                return "$$formatted"
            }
            return if (t.startsWith("$")) t else "$$t"
        }
    }

    /** "⚠ Expired — sending stops in 3 day(s)  [Renew]" under the greeting; hidden while all is well. */
    private fun bindLicenseWarning() {
        val ctx = context ?: return
        val status = BillingStatus.current(ctx)
        val show = status.level != BillingStatus.Level.OK
        binding.rowLicenseWarning.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            binding.textLicenseWarning.text = "⚠ " + status.text
            binding.btnLicenseRenew.setOnClickListener {
                startActivity(android.content.Intent(ctx, LicenseActivity::class.java))
            }
            // Expired: open the Renew page by itself once a day.
            if (status.level == BillingStatus.Level.GRACE || status.level == BillingStatus.Level.STOPPED) {
                val sp = ctx.getSharedPreferences("sarif_license_reminder", android.content.Context.MODE_PRIVATE)
                val today = java.time.LocalDate.now().toString()
                if (sp.getString("autoOpenDay", null) != today) {
                    sp.edit().putString("autoOpenDay", today).apply()
                    startActivity(android.content.Intent(ctx, LicenseActivity::class.java))
                }
            }
            LicenseExpiryReminder.check(ctx)
        }
        // Keep the portal's reminder settings fresh (twice a day at most).
        if (BillingStatus.settingsAgeMs(ctx) > 12 * 60 * 60 * 1000L) {
            viewLifecycleOwner.lifecycleScope.launch {
                runCatching { BillingApi.load(SecurePrefs(ctx)) }.getOrNull()?.let {
                    BillingStatus.saveSettings(ctx, it.settings)
                    LicenseExpiryReminder.schedule(ctx)
                }
            }
        }
    }
}
