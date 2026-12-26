package io.github.mangi.eta.ui.state

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationTimeLabelsTest {
    private val timeZone = TimeZone.getTimeZone("Asia/Shanghai")
    private val locale = Locale.CHINA

    @Test
    fun labelUsesClockTimeForToday() {
        val now = millis(2026, Calendar.JULY, 4, 19, 32)
        val timestamp = millis(2026, Calendar.JULY, 4, 9, 5)

        assertEquals("09:05", label(timestamp, now))
    }

    @Test
    fun labelUsesRelativeDayForRecentHistory() {
        val now = millis(2026, Calendar.JULY, 4, 19, 32)

        assertEquals("昨天 23:59", label(millis(2026, Calendar.JULY, 3, 23, 59), now))
        assertEquals("6月29日 08:00", label(millis(2026, Calendar.JUNE, 29, 8, 0), now))
    }

    @Test
    fun labelUsesDateForOlderHistory() {
        val now = millis(2026, Calendar.JULY, 4, 19, 32)

        assertEquals("6月20日 08:00", label(millis(2026, Calendar.JUNE, 20, 8, 0), now))
        assertEquals("2025年12月31日 08:00", label(millis(2025, Calendar.DECEMBER, 31, 8, 0), now))
    }

    @Test
    fun labelFallsBackForInvalidTimestamp() {
        assertEquals("最近", label(0L, millis(2026, Calendar.JULY, 4, 19, 32)))
    }

    @Test
    fun labelSupportsEnglishAndTwelveHourClock() {
        val now = millis(2026, Calendar.JULY, 4, 19, 32)

        assertEquals(
            "9:05 AM",
            ConversationTimeLabels.label(
                timestampMillis = millis(2026, Calendar.JULY, 4, 9, 5),
                nowMillis = now,
                locale = Locale.US,
                timeZone = timeZone,
                use24HourClock = false,
            ),
        )
        assertEquals(
            "Yesterday 11:59 PM",
            ConversationTimeLabels.label(
                timestampMillis = millis(2026, Calendar.JULY, 3, 23, 59),
                nowMillis = now,
                locale = Locale.US,
                timeZone = timeZone,
                use24HourClock = false,
            ),
        )
    }

    @Test
    fun relativeDaysRemainCorrectAcrossDaylightSavingChanges() {
        val losAngeles = TimeZone.getTimeZone("America/Los_Angeles")
        val now = millis(2026, Calendar.MARCH, 9, 0, 30, losAngeles, Locale.US)
        val yesterday = millis(2026, Calendar.MARCH, 8, 0, 30, losAngeles, Locale.US)

        assertEquals(
            "Yesterday 00:30",
            ConversationTimeLabels.label(
                timestampMillis = yesterday,
                nowMillis = now,
                locale = Locale.US,
                timeZone = losAngeles,
            ),
        )
    }

    @Test
    fun sectionLabelUsesNaturalDayWithoutClockTime() {
        val now = millis(2026, Calendar.JULY, 4, 19, 32)
        // 同日不同时分的对话分组头必须一致，一天只出现一个分组头（2.1.3）。
        assertEquals("昨天", sectionLabel(millis(2026, Calendar.JULY, 3, 23, 36), now))
        assertEquals("昨天", sectionLabel(millis(2026, Calendar.JULY, 3, 9, 5), now))
        assertEquals("6月20日", sectionLabel(millis(2026, Calendar.JUNE, 20, 8, 0), now))
        assertEquals("6月20日", sectionLabel(millis(2026, Calendar.JUNE, 20, 22, 15), now))
    }

    private fun sectionLabel(timestamp: Long, now: Long): String =
        ConversationTimeLabels.sectionLabel(
            timestampMillis = timestamp,
            nowMillis = now,
            locale = locale,
            timeZone = timeZone,
            yesterdayLabel = "昨天",
            recentLabel = "最近",
        )

    private fun label(timestamp: Long, now: Long): String =
        ConversationTimeLabels.label(
            timestampMillis = timestamp,
            nowMillis = now,
            locale = locale,
            timeZone = timeZone,
            use24HourClock = true,
            yesterdayLabel = "昨天",
            recentLabel = "最近",
        )

    private fun millis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = millis(year, month, day, hour, minute, timeZone, locale)

    private fun millis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: TimeZone,
        valueLocale: Locale,
    ): Long =
        Calendar.getInstance(zone, valueLocale).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }.timeInMillis
}
