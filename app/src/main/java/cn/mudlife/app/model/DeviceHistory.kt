package cn.mudlife.app.model

import java.time.YearMonth

internal object DeviceHistory {
    fun months(start: YearMonth, end: YearMonth): List<YearMonth> {
        require(!start.isAfter(end))
        return generateSequence(end) { it.minusMonths(1).takeUnless { month -> month.isBefore(start) } }.toList()
    }

}

internal fun billMonthIsFresh(month: YearMonth, current: YearMonth, savedAt: Long, now: Long): Boolean =
    savedAt > 0 && when {
        month >= current -> now - savedAt in 0L until 300_000L
        month == current.minusMonths(1) -> now - savedAt in 0L until 86_400_000L
        else -> true
    }
