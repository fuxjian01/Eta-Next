package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.data.model.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ThinkingEffortSliderTest {
    @Test
    fun fractionMapsToNearestStep() {
        assertEquals(0, thinkingEffortIndexForFraction(0f, 5))
        assertEquals(0, thinkingEffortIndexForFraction(0.1f, 5))
        assertEquals(2, thinkingEffortIndexForFraction(0.5f, 5))
        assertEquals(4, thinkingEffortIndexForFraction(1f, 5))
        assertEquals(4, thinkingEffortIndexForFraction(2f, 5))
        assertEquals(0, thinkingEffortIndexForFraction(-1f, 5))
        assertEquals(0, thinkingEffortIndexForFraction(1f, 1))
    }

    @Test
    fun eightEffortsHaveDistinctColorsAndOffIsGray() {
        val colors = ReasoningEffort.entries.map { thinkingEffortColor(it) }
        assertEquals(8, colors.distinct().size)
        // 关闭为实色灰（红绿蓝三通道接近），原子图案走此色、键底色固定不变。
        val off = thinkingEffortColor(ReasoningEffort.OFF)
        assertTrue(off.alpha == 1f)
        assertTrue(abs(off.red - off.green) < 0.05f && abs(off.green - off.blue) < 0.05f)
        // 除关闭外全为 iOS 蓝系（蓝通道高于红通道）。
        ReasoningEffort.entries.drop(1).forEach { effort ->
            val color = thinkingEffortColor(effort)
            assertTrue("$effort 应为蓝系", color.blue > color.red)
        }
        // 中间档层层递进：跟随默认到超高，红通道逐档降低、蓝意逐档加深。
        val progression = ReasoningEffort.entries.subList(1, 7)
            .map { thinkingEffortColor(it).red }
        assertTrue(progression.zipWithNext().all { (a, b) -> a > b })
        // 超高为标准 iOS 蓝，最大为荧光蓝（绿通道高于超高，另有光晕区分）。
        val xhigh = thinkingEffortColor(ReasoningEffort.XHIGH)
        assertTrue(xhigh.red == 0f && abs(xhigh.green - 0x7A / 255f) < 0.01f && xhigh.blue == 1f)
        assertTrue(
            thinkingEffortColor(ReasoningEffort.MAX).green >
                thinkingEffortColor(ReasoningEffort.XHIGH).green,
        )
    }
}
