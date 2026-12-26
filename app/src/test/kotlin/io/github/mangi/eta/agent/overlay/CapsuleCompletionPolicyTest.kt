package io.github.mangi.eta.agent.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleCompletionPolicyTest {

    @Test
    fun onlyFinishedWithVisibleCapsuleEntersCompletionBall() {
        assertTrue(
            CapsuleCompletionPolicy.shouldEnterCompletionBall(
                AgentOverlayPhase.FINISHED,
                capsuleVisible = true,
            ),
        )
        // 胶囊不在场（流体云/Next 前台抑制）不强行弹出完成小球。
        assertFalse(
            CapsuleCompletionPolicy.shouldEnterCompletionBall(
                AgentOverlayPhase.FINISHED,
                capsuleVisible = false,
            ),
        )
        // 失败保持原停留+结果卡路径，不进完成小球；执行中/暂停同样不进。
        assertFalse(
            CapsuleCompletionPolicy.shouldEnterCompletionBall(
                AgentOverlayPhase.FAILED,
                capsuleVisible = true,
            ),
        )
        assertFalse(
            CapsuleCompletionPolicy.shouldEnterCompletionBall(
                AgentOverlayPhase.RUNNING,
                capsuleVisible = true,
            ),
        )
        assertFalse(
            CapsuleCompletionPolicy.shouldEnterCompletionBall(
                AgentOverlayPhase.PAUSED,
                capsuleVisible = true,
            ),
        )
    }

    @Test
    fun ballTapReturnsToConversationOnlyWhenFinished() {
        assertEquals(
            CapsuleCompletionPolicy.BallTapAction.RETURN_TO_CONVERSATION,
            CapsuleCompletionPolicy.ballTapAction(AgentOverlayPhase.FINISHED),
        )
        assertEquals(
            CapsuleCompletionPolicy.BallTapAction.EXPAND_CAPSULE,
            CapsuleCompletionPolicy.ballTapAction(AgentOverlayPhase.RUNNING),
        )
        assertEquals(
            CapsuleCompletionPolicy.BallTapAction.EXPAND_CAPSULE,
            CapsuleCompletionPolicy.ballTapAction(AgentOverlayPhase.PAUSED),
        )
        assertEquals(
            CapsuleCompletionPolicy.BallTapAction.EXPAND_CAPSULE,
            CapsuleCompletionPolicy.ballTapAction(AgentOverlayPhase.FAILED),
        )
    }

    @Test
    fun checkBadgeOnlyWhenFinishedAndBreathingStops() {
        assertTrue(CapsuleCompletionPolicy.shouldShowCheckBadge(AgentOverlayPhase.FINISHED))
        assertFalse(CapsuleCompletionPolicy.shouldShowCheckBadge(AgentOverlayPhase.RUNNING))
        assertFalse(CapsuleCompletionPolicy.shouldShowCheckBadge(AgentOverlayPhase.PAUSED))
        // 失败不加红叉，也不显示绿勾。
        assertFalse(CapsuleCompletionPolicy.shouldShowCheckBadge(AgentOverlayPhase.FAILED))

        assertTrue(CapsuleCompletionPolicy.shouldBreathe(AgentOverlayPhase.RUNNING, dismissing = false))
        assertTrue(CapsuleCompletionPolicy.shouldBreathe(AgentOverlayPhase.PAUSED, dismissing = false))
        assertFalse(CapsuleCompletionPolicy.shouldBreathe(AgentOverlayPhase.FINISHED, dismissing = false))
        assertFalse(CapsuleCompletionPolicy.shouldBreathe(AgentOverlayPhase.FAILED, dismissing = false))
        assertFalse(CapsuleCompletionPolicy.shouldBreathe(AgentOverlayPhase.RUNNING, dismissing = true))
    }

    @Test
    fun completionBallDwellsTenSecondsFailureKeepsOriginalDwell() {
        assertEquals(10_000L, CapsuleCompletionPolicy.dwellMs(AgentOverlayPhase.FINISHED))
        assertEquals(10_000L, CapsuleTimingPolicy.COMPLETION_BALL_DWELL_MS)
        assertEquals(1_800L, CapsuleCompletionPolicy.dwellMs(AgentOverlayPhase.FAILED))
        // 1.6.4 设置停留 0–10 秒：0 立即消失、逐秒生效、超界钳位。
        assertEquals(0L, CapsuleCompletionPolicy.dwellMs(AgentOverlayPhase.FINISHED, 0))
        assertEquals(3_000L, CapsuleCompletionPolicy.dwellMs(AgentOverlayPhase.FINISHED, 3))
        assertEquals(10_000L, CapsuleCompletionPolicy.dwellMs(AgentOverlayPhase.FINISHED, 99))
        assertEquals(0, CapsuleTimingPolicy.sliderValueToCompletionBallDwellSeconds(0.4f))
        assertEquals(1, CapsuleTimingPolicy.sliderValueToCompletionBallDwellSeconds(0.6f))
        assertEquals(10, CapsuleTimingPolicy.sliderValueToCompletionBallDwellSeconds(10f))
    }

    @Test
    fun newTaskPreemptsOnlyCompletionBallWithEligibleRun() {
        assertTrue(
            CapsuleCompletionPolicy.shouldPreemptCompletionBall(
                completionBallPending = true,
                hasEligibleNewRun = true,
            ),
        )
        assertFalse(
            CapsuleCompletionPolicy.shouldPreemptCompletionBall(
                completionBallPending = true,
                hasEligibleNewRun = false,
            ),
        )
        // 失败停留不被新任务抢占。
        assertFalse(
            CapsuleCompletionPolicy.shouldPreemptCompletionBall(
                completionBallPending = false,
                hasEligibleNewRun = true,
            ),
        )
    }

    @Test
    fun topRightBallPositionRespectsCutoutInsetAndEdgeMargin() {
        val position = CapsuleCompletionPolicy.topRightBallPosition(
            screenWidthPx = 1_080,
            screenHeightPx = 2_400,
            topInsetPx = 100,
            bottomInsetPx = 60,
            ballWidthPx = 192,
            ballHeightPx = 192,
            edgeMarginPx = 36,
        )
        // 右边缘留 36 边距；顶部在状态栏/挖孔 inset 之下再留 36。
        assertEquals(1_080 - 192 - 36, position.xPx)
        assertEquals(100 + 36, position.yPx)
        assertEquals(OverlayDockEdge.NONE, position.dockEdge)
    }

    @Test
    fun topRightBallPositionClampsOnNarrowShortScreens() {
        val position = CapsuleCompletionPolicy.topRightBallPosition(
            screenWidthPx = 200,
            screenHeightPx = 300,
            topInsetPx = 80,
            bottomInsetPx = 40,
            ballWidthPx = 192,
            ballHeightPx = 192,
            edgeMarginPx = 36,
        )
        // 屏宽只比小球宽 8：边距钳位到不越出左边缘。
        assertEquals(0, position.xPx)
        // 屏高不足以容纳 inset+边距+小球：贴住顶部安全区下限，不钻进状态栏。
        assertEquals(80, position.yPx)

        val negative = CapsuleCompletionPolicy.topRightBallPosition(
            screenWidthPx = 1_080,
            screenHeightPx = 2_400,
            topInsetPx = -10,
            bottomInsetPx = 0,
            ballWidthPx = 192,
            ballHeightPx = 192,
            edgeMarginPx = -5,
        )
        assertEquals(1_080 - 192, negative.xPx)
        assertEquals(0, negative.yPx)
    }

    @Test
    fun morphOriginKeepsCurrentWindowAtCurrentProgress() {
        // 进度 0（胶囊/舞台/贴边耳）：起点即当前窗口。
        assertEquals(300, CapsuleCompletionPolicy.morphOriginPx(300, 852, fraction = 0f))
        // 进度 0.5：反解起点使插值中点恰为当前坐标，改道不跳变。
        val origin = CapsuleCompletionPolicy.morphOriginPx(500, 852, fraction = 0.5f)
        assertEquals(148, origin)
        assertEquals(500, (origin + 852) / 2)
        // 进度 1（已落定小球走位置动画）：原样返回。
        assertEquals(300, CapsuleCompletionPolicy.morphOriginPx(300, 852, fraction = 1f))
    }
}
