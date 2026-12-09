package com.sarif.auto

import androidx.annotation.StringRes

/**
 * All configurable USSD-related timings (milliseconds unless noted).
 * [SecurePrefs] stores each [key]. Defaults target ~2–3s balance and ~6–8s transfer with main
 * settings interval 1s, step delay 200ms, AX min gap 1500ms. Increase if PIN/capture fails.
 */
object UssdTimingKeys {

    data class Def(
        val key: String,
        @StringRes val labelRes: Int,
        val defaultMs: Long,
        val minMs: Long = 0L,
        /** When true, [minMs] is treated as a floor of 1 for integer fields. */
        val isIntCount: Boolean = false
    )

    /** Order shown in Settings (advanced USSD timings card). */
    val DEFINITIONS: List<Def> = listOf(
        // —— Balance monitor (run cycle) ——
        Def("ussd_t_dismiss_before_ax_balance_ms", R.string.ussd_timing_dismiss_before_ax_balance, 280L, 0L),
        Def("ussd_t_carrier_failure_backoff_ms", R.string.ussd_timing_carrier_failure_backoff, 3_500L, 0L),
        Def("ussd_t_dismiss_after_skip_transfer_ms", R.string.ussd_timing_dismiss_after_skip_transfer, 320L, 0L),
        Def("ussd_t_transfer_pre_delay_min_ms", R.string.ussd_timing_transfer_pre_delay_min, 220L, 0L),
        Def("ussd_t_transfer_pre_delay_cap_ms", R.string.ussd_timing_transfer_pre_delay_cap, 650L, 0L),
        Def("ussd_t_dismiss_before_transfer_ms", R.string.ussd_timing_dismiss_before_transfer, 480L, 0L),
        // —— Telephony ——
        Def("ussd_t_telephony_callback_timeout_ms", R.string.ussd_timing_telephony_callback_timeout, 12_000L, 5_000L),
        // —— Balance interactive ——
        Def("ussd_t_balance_max_extra_steps", R.string.ussd_timing_balance_max_extra_steps, 8L, 1L, isIntCount = true),
        Def("ussd_t_balance_min_delay_before_pin_ms", R.string.ussd_timing_balance_min_delay_before_pin, 450L, 0L),
        Def("ussd_t_balance_pin_retry_after_fail_ms", R.string.ussd_timing_balance_pin_retry_after_fail, 900L, 0L),
        Def("ussd_t_balance_menu_merge_read_timeout_ms", R.string.ussd_timing_balance_menu_merge_read_timeout, 3_200L, 0L),
        Def("ussd_t_balance_pin_after_open_timeout_ms", R.string.ussd_timing_balance_pin_after_open_timeout, 12_000L, 0L),
        Def("ussd_t_balance_opener_read_fallback_timeout_ms", R.string.ussd_timing_balance_opener_read_fallback_timeout, 5_500L, 0L),
        Def("ussd_t_balance_defer_menu_refresh_ms", R.string.ussd_timing_balance_defer_menu_refresh, 150L, 0L),
        Def("ussd_t_balance_read_menu_after_pin_timeout_ms", R.string.ussd_timing_balance_read_menu_after_pin_timeout, 4_500L, 0L),
        Def("ussd_t_balance_ax_pin_step_delay_ms", R.string.ussd_timing_balance_ax_pin_step_delay, 180L, 0L),
        Def("ussd_t_balance_ax_pin_step_timeout_ms", R.string.ussd_timing_balance_ax_pin_step_timeout, 11_000L, 0L),
        Def("ussd_t_balance_post_open_pause_quick_min_ms", R.string.ussd_timing_balance_post_open_quick_min, 120L, 0L),
        Def("ussd_t_balance_post_open_pause_quick_max_ms", R.string.ussd_timing_balance_post_open_quick_max, 280L, 0L),
        Def("ussd_t_balance_menu_one_pre_await_quick_ms", R.string.ussd_timing_balance_menu_one_pre_await_quick, 120L, 0L),
        Def("ussd_t_balance_menu_one_pre_await_slow_ms", R.string.ussd_timing_balance_menu_one_pre_await_slow, 220L, 0L),
        Def("ussd_t_balance_menu_one_retry_long_quick_ms", R.string.ussd_timing_balance_menu_one_retry_long_quick, 180L, 0L),
        Def("ussd_t_balance_menu_one_retry_long_slow_ms", R.string.ussd_timing_balance_menu_one_retry_long_slow, 500L, 0L),
        Def("ussd_t_balance_menu_one_retry_short_quick_ms", R.string.ussd_timing_balance_menu_one_retry_short_quick, 100L, 0L),
        Def("ussd_t_balance_menu_one_retry_short_slow_ms", R.string.ussd_timing_balance_menu_one_retry_short_slow, 160L, 0L),
        Def("ussd_t_balance_menu_one_ax_timeout_first_ms", R.string.ussd_timing_balance_menu_one_ax_timeout_first, 8_000L, 0L),
        Def("ussd_t_balance_menu_one_ax_timeout_retry_ms", R.string.ussd_timing_balance_menu_one_ax_timeout_retry, 6_500L, 0L),
        Def("ussd_t_balance_interactive_step_floor_ms", R.string.ussd_timing_balance_interactive_step_floor, 80L, 30L),
        // —— Send money (AX chain) ——
        Def("ussd_t_send_step_delay_floor_ms", R.string.ussd_timing_send_step_delay_floor, 240L, 30L),
        Def("ussd_t_send_between_step_menu_min_ms", R.string.ussd_timing_send_between_step_menu_min, 120L, 0L),
        Def("ussd_t_send_between_step_menu_max_ms", R.string.ussd_timing_send_between_step_menu_max, 280L, 0L),
        Def("ussd_t_send_opener_pin_delay_fast_ms", R.string.ussd_timing_send_opener_pin_delay_fast, 280L, 0L),
        Def("ussd_t_send_opener_pin_delay_slow_ms", R.string.ussd_timing_send_opener_pin_delay_slow, 400L, 0L),
        Def("ussd_t_send_pin_after_open_timeout_ms", R.string.ussd_timing_send_pin_after_open_timeout, 22_000L, 0L),
        Def("ussd_t_send_ax_follow_timeout_ms", R.string.ussd_timing_send_ax_follow_timeout, 15_000L, 0L),
        Def("ussd_t_send_stale_menu_retry_ms", R.string.ussd_timing_send_stale_menu_retry, 550L, 0L),
        Def("ussd_t_send_arm_delay_non_pin_ms", R.string.ussd_timing_send_arm_delay_non_pin, 85L, 0L),
        Def("ussd_t_send_arm_delay_pin_fast_long_ms", R.string.ussd_timing_send_arm_delay_pin_fast_long, 160L, 0L),
        Def("ussd_t_send_arm_delay_pin_fast_short_ms", R.string.ussd_timing_send_arm_delay_pin_fast_short, 120L, 0L),
        Def("ussd_t_send_arm_delay_pin_slow_ms", R.string.ussd_timing_send_arm_delay_pin_slow, 140L, 0L),
        // —— Accessibility capture / inject ——
        Def("ussd_t_ax_inject_debounce_menu_ms", R.string.ussd_timing_ax_inject_debounce_menu, 40L, 0L),
        Def("ussd_t_ax_inject_debounce_pin_ms", R.string.ussd_timing_ax_inject_debounce_pin, 120L, 0L),
        Def("ussd_t_ax_capture_second_pass_ms", R.string.ussd_timing_ax_capture_second_pass, 280L, 0L),
        Def("ussd_t_ax_capture_delay_after_pin_ms", R.string.ussd_timing_ax_capture_delay_after_pin, 220L, 0L),
        Def("ussd_t_ax_capture_fast_pin_menu_second_ms", R.string.ussd_timing_ax_capture_fast_pin_menu_second, 80L, 0L),
        Def("ussd_t_ax_capture_delay_menu_ms", R.string.ussd_timing_ax_capture_delay_menu, 160L, 0L),
        Def("ussd_t_ax_capture_second_menu_ms", R.string.ussd_timing_ax_capture_second_menu, 180L, 0L),
        Def("ussd_t_ax_capture_third_menu_ms", R.string.ussd_timing_ax_capture_third_menu, 320L, 0L),
        Def("ussd_t_ax_fast_xfer_third_menu_ms", R.string.ussd_timing_ax_fast_xfer_third_menu, 180L, 0L),
        Def("ussd_t_ax_session_max_ms", R.string.ussd_timing_ax_session_max, 12_000L, 5_000L),
        Def("ussd_t_ax_skip_inject_deliver_fast_ms", R.string.ussd_timing_ax_skip_inject_deliver_fast, 90L, 0L),
        Def("ussd_t_ax_skip_inject_deliver_slow_ms", R.string.ussd_timing_ax_skip_inject_deliver_slow, 120L, 0L),
        Def("ussd_t_ax_implausible_retry_base_ms", R.string.ussd_timing_ax_implausible_retry_base, 70L, 0L),
        Def("ussd_t_ax_implausible_retry_step_ms", R.string.ussd_timing_ax_implausible_retry_step, 45L, 0L),
        Def("ussd_t_ax_max_fail_streak", R.string.ussd_timing_ax_max_fail_streak, 5L, 1L, isIntCount = true),
        Def("ussd_t_ax_fast_xfer_menu_capture_first_ms", R.string.ussd_timing_ax_fast_xfer_menu_first, 100L, 0L),
        Def("ussd_t_ax_fast_xfer_menu_capture_second_ms", R.string.ussd_timing_ax_fast_xfer_menu_second, 85L, 0L),
        Def("ussd_t_ax_fast_xfer_after_pin_first_ms", R.string.ussd_timing_ax_fast_xfer_after_pin_first, 150L, 0L),
        Def("ussd_t_ax_fast_xfer_after_pin_second_ms", R.string.ussd_timing_ax_fast_xfer_after_pin_second, 180L, 0L),
        Def("ussd_t_ax_implausible_slow_base_ms", R.string.ussd_timing_ax_implausible_slow_base, 120L, 0L),
        Def("ussd_t_ax_implausible_slow_step_ms", R.string.ussd_timing_ax_implausible_slow_step, 70L, 0L),
        Def("ussd_t_ax_implausible_slow_cap_ms", R.string.ussd_timing_ax_implausible_slow_cap, 500L, 0L),
        Def("ussd_t_ax_implausible_fast_cap_ms", R.string.ussd_timing_ax_implausible_fast_cap, 350L, 0L),
        Def("ussd_t_ax_menu_max_capture_attempts_fast", R.string.ussd_timing_ax_menu_max_attempts_fast, 5L, 1L, isIntCount = true),
        Def("ussd_t_ax_menu_max_capture_attempts_slow", R.string.ussd_timing_ax_menu_max_attempts_slow, 4L, 1L, isIntCount = true),
        // —— Early finish (continue as soon as the next USSD screen shows) ——
        Def("ussd_t_ax_early_settle_ms", R.string.ussd_timing_ax_early_settle, 60L, 0L),
        Def("ussd_t_ax_early_poll_ms", R.string.ussd_timing_ax_early_poll, 80L, 0L),
    )

    const val KEY_AX_INJECT_KICK_DELAYS_MS = "ussd_t_ax_inject_kick_delays_csv"
    const val DEFAULT_AX_INJECT_KICK_DELAYS_MS = "60,140,260,420,650,950"

    const val KEY_AX_READ_CAPTURE_TICK_MS = "ussd_t_ax_read_capture_tick_csv"
    const val DEFAULT_AX_READ_CAPTURE_TICK_MS = "50,120,220,400"

    const val KEY_AX_READ_CAPTURE_FINALIZE_MS = "ussd_t_ax_read_capture_finalize_csv"
    const val DEFAULT_AX_READ_CAPTURE_FINALIZE_MS = "280,500"

    fun defaultForKey(key: String): Long = DEFINITIONS.firstOrNull { it.key == key }?.defaultMs ?: 0L

    fun minForKey(key: String): Long = DEFINITIONS.firstOrNull { it.key == key }?.minMs ?: 0L

    fun isIntCountKey(key: String): Boolean =
        DEFINITIONS.firstOrNull { it.key == key }?.isIntCount == true
}
