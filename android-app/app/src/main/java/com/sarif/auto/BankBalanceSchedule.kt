package com.sarif.auto

/**
 * Bank balance check interval — stored as milliseconds, edited as value + unit in Configure.
 */
object BankBalanceSchedule {

    enum class Unit {
        SECONDS,
        MINUTES,
        HOURS,
    }

    const val DEFAULT_INTERVAL_MS = 6L * 3_600_000L

    /** Minimum 2 seconds between checks (testing); use minutes/hours in production. */
    const val MIN_INTERVAL_MS = 2_000L

    /** Maximum 168 hours (one week). */
    const val MAX_INTERVAL_MS = 168L * 3_600_000L

    fun coerceIntervalMs(ms: Long): Long = ms.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    fun toMs(value: Long, unit: Unit): Long {
        val raw = when (unit) {
            Unit.SECONDS -> value * 1_000L
            Unit.MINUTES -> value * 60_000L
            Unit.HOURS -> value * 3_600_000L
        }
        return coerceIntervalMs(raw)
    }

    /** Picks the largest unit that divides evenly (prefers hours, then minutes, else seconds). */
    fun splitForDisplay(ms: Long): Pair<Long, Unit> {
        val coerced = coerceIntervalMs(ms)
        if (coerced % 3_600_000L == 0L) {
            return coerced / 3_600_000L to Unit.HOURS
        }
        if (coerced % 60_000L == 0L) {
            return coerced / 60_000L to Unit.MINUTES
        }
        return coerced / 1_000L to Unit.SECONDS
    }

    /** How often the background loop wakes to see if a check is due. */
    fun pollIntervalMs(scheduleMs: Long): Long {
        val interval = coerceIntervalMs(scheduleMs)
        val half = interval / 2
        return when {
            interval <= 60_000L -> maxOf(1_000L, half)
            interval <= 3_600_000L -> minOf(15_000L, maxOf(1_000L, half))
            else -> 60_000L
        }
    }
}
