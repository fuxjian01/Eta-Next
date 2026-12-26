package io.github.mangi.eta.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ReasoningEffortSliderTest {

    // 轨道宽 340px、滑块半径 14px：段位中心 x = 14 + i/(n-1) * 312。
    private val widthPx = 340
    private val thumbRadiusPx = 14f

    @Test
    fun segmentCentersMapToTheirIndex() {
        val optionCount = 8
        for (index in 0 until optionCount) {
            val centerX = thumbRadiusPx +
                index.toFloat() / (optionCount - 1) * (widthPx - thumbRadiusPx * 2)
            assertEquals(
                index,
                ReasoningEffortSliderPolicy.indexFor(
                    centerX, widthPx, thumbRadiusPx, optionCount,
                ),
            )
        }
    }

    @Test
    fun tapsOutsideTrackClampToFirstAndLastSegment() {
        assertEquals(
            0,
            ReasoningEffortSliderPolicy.indexFor(-50f, widthPx, thumbRadiusPx, 8),
        )
        assertEquals(
            0,
            ReasoningEffortSliderPolicy.indexFor(0f, widthPx, thumbRadiusPx, 8),
        )
        assertEquals(
            7,
            ReasoningEffortSliderPolicy.indexFor(
                widthPx.toFloat(), widthPx, thumbRadiusPx, 8,
            ),
        )
        assertEquals(
            7,
            ReasoningEffortSliderPolicy.indexFor(
                widthPx + 80f, widthPx, thumbRadiusPx, 8,
            ),
        )
    }

    @Test
    fun midpointBetweenSegmentsSnapsToNearest() {
        // 5 段：中心依次在 14 / 92 / 170 / 248 / 326，中点 131 吸附到第 2 段（下标 1 或 2 边界）。
        assertEquals(
            1,
            ReasoningEffortSliderPolicy.indexFor(130f, widthPx, thumbRadiusPx, 5),
        )
        assertEquals(
            2,
            ReasoningEffortSliderPolicy.indexFor(132f, widthPx, thumbRadiusPx, 5),
        )
        assertEquals(
            2,
            ReasoningEffortSliderPolicy.indexFor(170f, widthPx, thumbRadiusPx, 5),
        )
    }

    @Test
    fun fractionIsClampedAndSingleOptionStaysAtZero() {
        assertEquals(
            0f,
            ReasoningEffortSliderPolicy.fractionFor(-10f, widthPx, thumbRadiusPx),
            0.001f,
        )
        assertEquals(
            0.5f,
            ReasoningEffortSliderPolicy.fractionFor(170f, widthPx, thumbRadiusPx),
            0.001f,
        )
        assertEquals(
            1f,
            ReasoningEffortSliderPolicy.fractionFor(999f, widthPx, thumbRadiusPx),
            0.001f,
        )
        assertEquals(
            0,
            ReasoningEffortSliderPolicy.indexFor(170f, widthPx, thumbRadiusPx, 1),
        )
    }
}
