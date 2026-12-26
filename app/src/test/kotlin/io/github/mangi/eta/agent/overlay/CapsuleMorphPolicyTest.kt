package io.github.mangi.eta.agent.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleMorphPolicyTest {

    // 屏幕 1080，胶囊窗口 816（272dp @3x），小球窗口 192（64dp @3x）。
    private val screenWidth = 1080
    private val capsuleWidth = 816
    private val ballWidth = 192

    @Test
    fun leftEdgeAnchorsLeftSide() {
        assertEquals(0f, CapsuleMorphPolicy.anchorFraction(0, screenWidth, capsuleWidth), 0.001f)
        // 贴左收缩：小球左边缘与胶囊左边缘重合。
        assertEquals(0, CapsuleMorphPolicy.targetX(0, screenWidth, capsuleWidth, ballWidth))
    }

    @Test
    fun rightEdgeAnchorsRightSide() {
        val capsuleX = screenWidth - capsuleWidth
        assertEquals(1f, CapsuleMorphPolicy.anchorFraction(capsuleX, screenWidth, capsuleWidth), 0.001f)
        // 贴右收缩：小球右边缘与胶囊右边缘（屏幕右边缘）重合。
        val ballX = CapsuleMorphPolicy.targetX(capsuleX, screenWidth, capsuleWidth, ballWidth)
        assertEquals(screenWidth, ballX + ballWidth)
    }

    @Test
    fun centerKeepsCenter() {
        val capsuleX = (screenWidth - capsuleWidth) / 2
        val ballX = CapsuleMorphPolicy.targetX(capsuleX, screenWidth, capsuleWidth, ballWidth)
        assertEquals(capsuleX + capsuleWidth / 2, ballX + ballWidth / 2)
    }

    @Test
    fun collapseExpandRoundTripReturnsToOriginalX() {
        for (capsuleX in listOf(0, 40, 132, 200, screenWidth - capsuleWidth)) {
            val ballX = CapsuleMorphPolicy.targetX(capsuleX, screenWidth, capsuleWidth, ballWidth)
            val restoredX = CapsuleMorphPolicy.targetX(ballX, screenWidth, ballWidth, capsuleWidth)
            assertEquals("capsuleX=$capsuleX", capsuleX, restoredX)
        }
    }

    @Test
    fun draggedBallExpandsFromItsOwnAnchor() {
        // 小球被拖到左边缘后展开：胶囊左边缘贴左，不跳回旧位置。
        assertEquals(0, CapsuleMorphPolicy.targetX(0, screenWidth, ballWidth, capsuleWidth))
        // 小球拖到右边缘后展开：胶囊右边缘贴右。
        val ballX = screenWidth - ballWidth
        val capsuleX = CapsuleMorphPolicy.targetX(ballX, screenWidth, ballWidth, capsuleWidth)
        assertEquals(screenWidth, capsuleX + capsuleWidth)
    }

    @Test
    fun targetYKeepsCenterAndClampsToSafeArea() {
        // 胶囊高 204（68dp @3x），小球高 192（64dp @3x）：中心不动时 y 下移 6。
        assertEquals(506, CapsuleMorphPolicy.targetY(500, 204, 192, minYPx = 100, maxYPx = 2000))
        assertEquals(500, CapsuleMorphPolicy.targetY(506, 192, 204, minYPx = 100, maxYPx = 2000))
        // 贴近顶部/底部安全区时钳位，不越界。
        assertEquals(100, CapsuleMorphPolicy.targetY(90, 204, 192, minYPx = 100, maxYPx = 2000))
        assertEquals(2000, CapsuleMorphPolicy.targetY(2100, 204, 192, minYPx = 100, maxYPx = 2000))
    }

    @Test
    fun scaledDurationMatchesRemainingDistance() {
        assertEquals(420L, CapsuleMorphPolicy.scaledDurationMs(420, 0f, 1f))
        assertEquals(420L, CapsuleMorphPolicy.scaledDurationMs(420, 1f, 0f))
        assertEquals(210L, CapsuleMorphPolicy.scaledDurationMs(420, 0.5f, 0f))
        assertTrue(CapsuleMorphPolicy.scaledDurationMs(420, 0.99f, 1f) >= 1L)
    }

    @Test
    fun contentAlphasCrossFadeWithoutBlankGap() {
        // 两端：胶囊态只有胶囊内容，小球态只有小球内容（图标 + 计时）。
        assertEquals(1f, CapsuleMorphPolicy.capsuleContentAlpha(0f), 0.001f)
        assertEquals(0f, CapsuleMorphPolicy.ballContentAlpha(0f), 0.001f)
        assertEquals(0f, CapsuleMorphPolicy.capsuleContentAlpha(1f), 0.001f)
        assertEquals(1f, CapsuleMorphPolicy.ballContentAlpha(1f), 0.001f)
        assertEquals(1f, CapsuleMorphPolicy.capsuleSurfaceAlpha(0f), 0.001f)
        assertEquals(1f, CapsuleMorphPolicy.ballSurfaceAlpha(1f), 0.001f)
        // 中途两组内容同时可见（交叉淡入淡出），表面也至少有一层接近不透明。
        val mid = 0.5f
        assertTrue(CapsuleMorphPolicy.capsuleContentAlpha(mid) > 0f)
        assertTrue(CapsuleMorphPolicy.ballContentAlpha(mid) > 0f)
        assertTrue(
            CapsuleMorphPolicy.capsuleSurfaceAlpha(mid) +
                CapsuleMorphPolicy.ballSurfaceAlpha(mid) > 0.9f,
        )
        // 单调：胶囊组递减，小球组递增。
        var previousCapsule = 1f
        var previousBall = 0f
        for (step in 1..20) {
            val progress = step / 20f
            val capsule = CapsuleMorphPolicy.capsuleContentAlpha(progress)
            val ball = CapsuleMorphPolicy.ballContentAlpha(progress)
            assertTrue(capsule <= previousCapsule)
            assertTrue(ball >= previousBall)
            previousCapsule = capsule
            previousBall = ball
        }
    }

    @Test
    fun morphAndSuckDurationsAreSlowedDown() {
        // 1.0.18：形变 420 → 560ms，吸入 680 → 1000ms（吸入段约
        // 600ms、弹出段约 400ms，都能看清）。
        assertEquals(560, CapsuleMorphPolicy.MORPH_DURATION_MS)
        assertEquals(1000, SuckInPolicy.SUCK_DURATION_MS)
        assertTrue(SuckInPolicy.SUCK_DURATION_MS * SuckInPolicy.SUCK_END >= 550f)
        assertTrue(
            SuckInPolicy.SUCK_DURATION_MS * (1f - SuckInPolicy.SUCK_END) >= 350f,
        )
    }

    @Test
    fun suckInStretchesThenShrinksAndFades() {
        // 起点原尺寸不透明；吸入中段横向拉长（>1）纵向挤压（<1）并扭转；
        // 吸入结束收缩到近乎消失且完全淡入角落。
        assertEquals(1f, SuckInPolicy.stageScaleX(0f), 0.001f)
        assertEquals(1f, SuckInPolicy.stageScaleY(0f), 0.001f)
        assertEquals(1f, SuckInPolicy.stageAlpha(0f), 0.001f)
        val mid = SuckInPolicy.SUCK_END * 0.45f
        assertTrue(SuckInPolicy.stageScaleX(mid) > 1.05f)
        assertTrue(SuckInPolicy.stageScaleY(mid) < 0.95f)
        assertTrue(SuckInPolicy.stageRotationDegrees(mid) > 3f)
        assertEquals(0f, SuckInPolicy.stageRotationDegrees(0f), 0.001f)
        assertTrue(SuckInPolicy.stageScaleX(SuckInPolicy.SUCK_END) < 0.2f)
        assertTrue(SuckInPolicy.stageScaleY(SuckInPolicy.SUCK_END) < 0.25f)
        assertEquals(0f, SuckInPolicy.stageAlpha(SuckInPolicy.SUCK_END), 0.001f)
        assertEquals(0f, SuckInPolicy.stageAlpha(1f), 0.001f)
    }

    @Test
    fun ballPopsOutWithOvershootAfterSuckIn() {
        // 吸入段小球不出现；弹出段过冲 >1 再回弹落定 1。
        assertEquals(0f, SuckInPolicy.ballPopScale(0f), 0.001f)
        assertEquals(0f, SuckInPolicy.ballPopScale(SuckInPolicy.SUCK_END), 0.001f)
        assertEquals(0f, SuckInPolicy.ballPopAlpha(SuckInPolicy.SUCK_END), 0.001f)
        var peak = 0f
        var p = SuckInPolicy.SUCK_END
        while (p <= 1f) {
            peak = maxOf(peak, SuckInPolicy.ballPopScale(p))
            p += 0.02f
        }
        assertTrue("peak=$peak", peak > 1.05f)
        assertEquals(1f, SuckInPolicy.ballPopScale(1f), 0.001f)
        assertEquals(1f, SuckInPolicy.ballPopAlpha(1f), 0.001f)
    }
}
