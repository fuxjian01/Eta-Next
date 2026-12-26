package io.github.mangi.eta.agent.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapsuleTimingPolicyTest {

    @Test
    fun formatElapsedMinutesAndHours() {
        assertEquals("00:00", CapsuleTimingPolicy.formatElapsed(0L))
        assertEquals("00:09", CapsuleTimingPolicy.formatElapsed(9_999L))
        assertEquals("12:34", CapsuleTimingPolicy.formatElapsed(754_000L))
        assertEquals("1:02:03", CapsuleTimingPolicy.formatElapsed(3_723_000L))
        assertEquals("00:00", CapsuleTimingPolicy.formatElapsed(-5_000L))
    }

    @Test
    fun autoCollapseSecondsCoercedToNeverOrRange() {
        assertEquals(0, CapsuleTimingPolicy.coerceAutoCollapseSeconds(0))
        assertEquals(0, CapsuleTimingPolicy.coerceAutoCollapseSeconds(-1))
        assertEquals(3, CapsuleTimingPolicy.coerceAutoCollapseSeconds(1))
        assertEquals(10, CapsuleTimingPolicy.coerceAutoCollapseSeconds(10))
        assertEquals(60, CapsuleTimingPolicy.coerceAutoCollapseSeconds(61))
    }

    @Test
    fun legacySwitchMigrationRespectsExplicitChoice() {
        // 从未设置：默认 10 秒。
        assertEquals(
            10,
            CapsuleTimingPolicy.resolveAutoCollapseSeconds(
                hasStoredSeconds = false,
                storedSeconds = 10,
                hasLegacySwitch = false,
                legacySwitchEnabled = false,
            ),
        )
        // 旧开关显式关过：从不收缩。
        assertEquals(
            0,
            CapsuleTimingPolicy.resolveAutoCollapseSeconds(
                hasStoredSeconds = false,
                storedSeconds = 10,
                hasLegacySwitch = true,
                legacySwitchEnabled = false,
            ),
        )
        // 旧开关开过：默认 10 秒。
        assertEquals(
            10,
            CapsuleTimingPolicy.resolveAutoCollapseSeconds(
                hasStoredSeconds = false,
                storedSeconds = 10,
                hasLegacySwitch = true,
                legacySwitchEnabled = true,
            ),
        )
        // 已存秒数优先。
        assertEquals(
            45,
            CapsuleTimingPolicy.resolveAutoCollapseSeconds(
                hasStoredSeconds = true,
                storedSeconds = 45,
                hasLegacySwitch = true,
                legacySwitchEnabled = false,
            ),
        )
    }

    @Test
    fun sliderValueRoundsToExactSecondsAndNever() {
        // 用户选 5 秒必须存成 5 秒，吸附浮点误差不能截断成 4 秒。
        assertEquals(5, CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(5f))
        assertEquals(5, CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(4.9999f))
        assertEquals(5, CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(5.4f))
        assertEquals(3, CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(3f))
        assertEquals(60, CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(60f))
        // 最右一档为永不。
        assertEquals(0, CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(61f))
        assertEquals(61f, CapsuleTimingPolicy.autoCollapseSecondsToSliderValue(0))
        assertEquals(5f, CapsuleTimingPolicy.autoCollapseSecondsToSliderValue(5))
        assertEquals(10f, CapsuleTimingPolicy.autoCollapseSecondsToSliderValue(10))
    }

    @Test
    fun idleCollapseDelayFollowsSettingStrictlyAndReactsToChanges() {
        // 设 5 秒：最后一次操作后严格 5 秒收缩。
        assertEquals(5_000L, CapsuleTimingPolicy.idleCollapseDelayMs(5, idleElapsedMs = 0L))
        // 已闲置 4 秒时改成 5 秒：只剩 1 秒，而不是从变更时刻再等满 5 秒。
        assertEquals(1_000L, CapsuleTimingPolicy.idleCollapseDelayMs(5, idleElapsedMs = 4_000L))
        // 已闲置超过新值：立即收缩。
        assertEquals(0L, CapsuleTimingPolicy.idleCollapseDelayMs(5, idleElapsedMs = 6_000L))
        // 改大同样按已闲置时长重算；默认 10 秒、永不收缩分别对应。
        assertEquals(6_000L, CapsuleTimingPolicy.idleCollapseDelayMs(10, idleElapsedMs = 4_000L))
        assertEquals(10_000L, CapsuleTimingPolicy.idleCollapseDelayMs(10, idleElapsedMs = 0L))
        assertNull(CapsuleTimingPolicy.idleCollapseDelayMs(0, idleElapsedMs = 60_000L))
    }
}
