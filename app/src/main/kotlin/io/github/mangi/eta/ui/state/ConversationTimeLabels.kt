package io.github.mangi.eta.ui.state

import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.temporal.ChronoUnit

internal object ConversationTimeLabels {
    fun label(
        timestampMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
        use24HourClock: Boolean = true,
        yesterdayLabel: String = "Yesterday",
        recentLabel: String = "Recent",
    ): String {
        if (timestampMillis <= 0L) return recentLabel

        val zoneId = timeZone.toZoneId()
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val targetDate = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).toLocalDate()
        val dayDelta = ChronoUnit.DAYS.between(targetDate, nowDate).toInt()

        // 具体时间（2.0.3）：今天时分、昨天「昨天 HH:mm」、更早日期+时分、跨年带年份。
        val time = formatPattern(
            if (use24HourClock) "HH:mm" else "h:mm a",
            timestampMillis, locale, timeZone,
        )
        return when {
            dayDelta <= 0 -> time
            dayDelta == 1 -> "$yesterdayLabel $time"
            sameYear(timestampMillis, nowMillis, locale, timeZone) ->
                formatPattern(sameYearPattern(locale), timestampMillis, locale, timeZone) + " " + time
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
                .also { it.timeZone = timeZone }
                .format(Date(timestampMillis)) + " " + time
        }
    }

    /**
     * 侧栏按天分组头（2.1.3）：只显示自然日（昨天/M月d日/跨年日期），
     * 不带时分。原分组头直接用完整 timeLabel（如「昨天 23:36」），每条
     * 对话时间不同就各成一组、分组头与标题下具体时间重复。标题下仍用
     * [label] 显示具体时间，分组头一天只出现一次。
     */
    fun sectionLabel(
        timestampMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
        yesterdayLabel: String = "Yesterday",
        recentLabel: String = "Recent",
    ): String {
        if (timestampMillis <= 0L) return recentLabel
        val zoneId = timeZone.toZoneId()
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val targetDate = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).toLocalDate()
        val dayDelta = ChronoUnit.DAYS.between(targetDate, nowDate).toInt()
        return when {
            dayDelta == 1 -> yesterdayLabel
            sameYear(timestampMillis, nowMillis, locale, timeZone) ->
                formatPattern(sameYearPattern(locale), timestampMillis, locale, timeZone)
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
                .also { it.timeZone = timeZone }
                .format(Date(timestampMillis))
        }
    }

    private fun sameYear(
        timestampMillis: Long,
        nowMillis: Long,
        locale: Locale,
        timeZone: TimeZone,
    ): Boolean {
        val now = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMillis }
        val target = Calendar.getInstance(timeZone, locale).apply { timeInMillis = timestampMillis }
        return now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
    }

    private fun formatPattern(
        pattern: String,
        millis: Long,
        locale: Locale,
        timeZone: TimeZone,
    ): String =
        SimpleDateFormat(pattern, locale).also { it.timeZone = timeZone }.format(Date(millis))

    private fun sameYearPattern(locale: Locale): String = when (locale.language) {
        Locale.CHINESE.language -> "M月d日"
        Locale.JAPANESE.language -> "M月d日"
        Locale.KOREAN.language -> "M월 d일"
        else -> "MMM d"
    }
}
