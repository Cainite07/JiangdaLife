package cn.mudlife.app.model

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

internal object DeviceHistory {
    fun months(start: YearMonth, end: YearMonth): List<YearMonth> {
        require(!start.isAfter(end))
        return generateSequence(end) { it.minusMonths(1).takeUnless { month -> month.isBefore(start) } }.toList()
    }

}

private fun savedMonth(at: Long) = YearMonth.from(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

// A snapshot from the middle of a month does not cover its remaining days.
internal fun billMonthCovered(month: YearMonth, current: YearMonth, savedAt: Long): Boolean =
    savedAt > 0 && savedMonth(savedAt) >= minOf(month.plusMonths(1), current)

internal fun missingBillMonths(current: YearMonth, historyAt: Long, saved: Map<YearMonth, Long>): List<YearMonth> {
    if (historyAt <= 0) return emptyList()
    val first = savedMonth(historyAt)
    return generateSequence(current.minusMonths(1)) { it.minusMonths(1) }.takeWhile { it >= first }
        .filterNot { billMonthCovered(it, current, saved[it] ?: 0L) }.toList()
}

internal fun billMonthIsFresh(month: YearMonth, current: YearMonth, savedAt: Long, now: Long): Boolean =
    billMonthCovered(month, current, savedAt) && when {
        month >= current -> now - savedAt in 0L until 300_000L
        month == current.minusMonths(1) -> now - savedAt in 0L until 86_400_000L
        else -> true
    }
