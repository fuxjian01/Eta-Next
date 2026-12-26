package io.github.mangi.eta.ui.components.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentChatInputBarScaleTest {

    @Test
    fun maxScalingStillFitsActionRowWithoutOverlap() {
        // 最大档组合：显示缩放最大 screenWidthDp≈320、界面缩放 1.20、字体 1.30。
        val scale = inputActionScale(screenWidthDp = 320, interfaceScale = 1.20f, fontScale = 1.30f)
        assertTrue(scale < 0.75f)
        // 整行固有宽（左 +/技能/思考胶囊 + 右魔法棒/用量/语音/发送）约 372dp，
        // 缩放后必须放进真实可用宽（320/1.20-24≈242dp）。
        val availableDp = 320f / 1.20f - 24f
        assertTrue("scaled row ${372f * scale} <= available $availableDp", 372f * scale <= availableDp + 0.5f)
        // 正常档不缩小。
        assertEquals(1f, inputActionScale(screenWidthDp = 412, interfaceScale = 1f, fontScale = 1f), 0.001f)
        // 极端窄屏有下限，不缩到不可点。
        assertTrue(inputActionScale(screenWidthDp = 240, interfaceScale = 1.20f, fontScale = 1.30f) >= 0.58f)
    }

    @Test
    fun widthAllocationNeverOverlaps() {
        // 思考胶囊固有宽过大时左侧收缩，右侧图标组完整，左右 bounds 零重叠。
        val (left, right) = allocateInputActionWidths(
            availableWidth = 700,
            leftIntrinsicWidth = 520,
            rightIntrinsicWidth = 380,
        )
        assertEquals(320, left)
        assertEquals(380, right)
        assertTrue(left + right <= 700)
        val (left2, right2) = allocateInputActionWidths(300, 520, 380)
        assertEquals(0, left2)
        assertEquals(300, right2)
        assertTrue(left2 + right2 <= 300)
    }
}
