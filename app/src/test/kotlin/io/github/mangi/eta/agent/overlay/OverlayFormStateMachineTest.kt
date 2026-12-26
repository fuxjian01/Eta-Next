package io.github.mangi.eta.agent.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayFormStateMachineTest {

    private fun transition(
        form: OverlayForm,
        event: OverlayFormEvent,
        vdActive: Boolean = true,
        stageAtMin: Boolean = false,
    ) = OverlayFormStateMachine.transition(form, event, vdActive, stageAtMin)

    @Test
    fun initialFormIsStageForVirtualDisplayAndCapsuleOtherwise() {
        // 虚拟屏任务初始就是虚拟屏形态，不再先胶囊；非虚拟屏初始胶囊。
        assertEquals(
            OverlayForm.STAGE,
            OverlayFormStateMachine.initialForm(virtualDisplayActive = true),
        )
        assertEquals(
            OverlayForm.CAPSULE,
            OverlayFormStateMachine.initialForm(virtualDisplayActive = false),
        )
    }

    @Test
    fun ballTapBecomesStageForVirtualDisplayAndCapsuleOtherwise() {
        // 虚拟屏任务小球单击直接变虚拟屏（1.0.18），不再先变胶囊。
        val vd = transition(OverlayForm.BALL, OverlayFormEvent.TAP_BALL, vdActive = true)
        assertEquals(OverlayForm.STAGE, vd.next)
        assertEquals(OverlayFormEffect.ENTER_STAGE, vd.effect)
        assertTrue(vd.morph)
        // 普通任务小球单击变胶囊回顶部中心（既有行为）。
        val plain = transition(OverlayForm.BALL, OverlayFormEvent.TAP_BALL, vdActive = false)
        assertEquals(OverlayForm.CAPSULE, plain.next)
        assertEquals(OverlayFormEffect.MOVE_TOP_CENTER, plain.effect)
        assertTrue(plain.morph)
    }

    @Test
    fun stageDragToTopCenterBecomesCapsuleSnappedTopCenter() {
        for (form in listOf(OverlayForm.STAGE, OverlayForm.STAGE_ENLARGED)) {
            val t = transition(form, OverlayFormEvent.DRAG_STAGE_TO_TOP_CENTER)
            assertEquals(form.name, OverlayForm.CAPSULE, t.next)
            assertEquals(OverlayFormEffect.SNAP_CAPSULE_TOP_CENTER, t.effect)
            assertTrue(t.morph)
        }
    }

    @Test
    fun capsulePullDownBecomesStageAndReleaseInTopCenterStaysCapsule() {
        // 胶囊下拉变虚拟屏（仅 VD）。
        val pull = transition(
            OverlayForm.CAPSULE, OverlayFormEvent.DRAG_CAPSULE_PULL_DOWN, vdActive = true,
        )
        assertEquals(OverlayForm.STAGE, pull.next)
        assertEquals(OverlayFormEffect.ENTER_STAGE, pull.effect)
        val pullNoVd = transition(
            OverlayForm.CAPSULE, OverlayFormEvent.DRAG_CAPSULE_PULL_DOWN, vdActive = false,
        )
        assertEquals(OverlayForm.CAPSULE, pullNoVd.next)
        assertEquals(OverlayFormEffect.NONE, pullNoVd.effect)
        // 顶部中心保留区内松手吸附回顶部中心，保持胶囊不形变。
        val home = transition(OverlayForm.CAPSULE, OverlayFormEvent.DRAG_RELEASE_IN_TOP_CENTER)
        assertEquals(OverlayForm.CAPSULE, home.next)
        assertEquals(OverlayFormEffect.SNAP_CAPSULE_TOP_CENTER, home.effect)
        assertFalse(home.morph)
    }

    @Test
    fun nonVirtualDisplayCycleCapsuleIdleBallTapCapsule() {
        // 普通任务：初始胶囊 → 按设定秒数闲置变小球 → 小球单击变胶囊。
        var form = OverlayFormStateMachine.initialForm(virtualDisplayActive = false)
        assertEquals(OverlayForm.CAPSULE, form)
        form = transition(form, OverlayFormEvent.IDLE_TIMEOUT, vdActive = false).next
        assertEquals(OverlayForm.BALL, form)
        val tap = transition(form, OverlayFormEvent.TAP_BALL, vdActive = false)
        assertEquals(OverlayForm.CAPSULE, tap.next)
        assertEquals(OverlayFormEffect.MOVE_TOP_CENTER, tap.effect)
    }

    @Test
    fun capsuleTapOnlyTogglesControls() {
        // 胶囊按键保留：点按展开/收起控制行，虚拟屏与否都不直接进舞台。
        for (vd in listOf(true, false)) {
            val t = transition(OverlayForm.CAPSULE, OverlayFormEvent.TAP_CAPSULE, vdActive = vd)
            assertEquals(OverlayForm.CAPSULE, t.next)
            assertEquals(OverlayFormEffect.TOGGLE_CONTROLS, t.effect)
            assertFalse(t.morph)
        }
    }

    @Test
    fun ballAndCapsuleDraggedAwayFromCornerBecomeStage() {
        for (form in listOf(OverlayForm.BALL, OverlayForm.CAPSULE)) {
            val t = transition(form, OverlayFormEvent.DRAG_AWAY_FROM_CORNER, vdActive = true)
            assertEquals(form.name, OverlayForm.STAGE, t.next)
            assertEquals(OverlayFormEffect.ENTER_STAGE, t.effect)
            assertTrue(t.morph)
            // 无虚拟屏时拖离角落不进舞台（胶囊拖动走贴边/停留原逻辑）。
            val noVd = transition(form, OverlayFormEvent.DRAG_AWAY_FROM_CORNER, vdActive = false)
            assertEquals(form.name, form, noVd.next)
            assertEquals(OverlayFormEffect.NONE, noVd.effect)
        }
    }

    @Test
    fun ballReleasedInCornerSnapsAndCapsuleStays() {
        val left = transition(OverlayForm.BALL, OverlayFormEvent.DRAG_RELEASE_IN_CORNER_LEFT)
        assertEquals(OverlayForm.BALL, left.next)
        assertEquals(OverlayFormEffect.SNAP_BALL_TOP_LEFT, left.effect)
        val right = transition(OverlayForm.BALL, OverlayFormEvent.DRAG_RELEASE_IN_CORNER_RIGHT)
        assertEquals(OverlayForm.BALL, right.next)
        assertEquals(OverlayFormEffect.SNAP_BALL_TOP_RIGHT, right.effect)
        for (event in listOf(
            OverlayFormEvent.DRAG_RELEASE_IN_CORNER_LEFT,
            OverlayFormEvent.DRAG_RELEASE_IN_CORNER_RIGHT,
        )) {
            val capsule = transition(OverlayForm.CAPSULE, event)
            assertEquals(OverlayForm.CAPSULE, capsule.next)
            assertEquals(OverlayFormEffect.NONE, capsule.effect)
        }
    }

    @Test
    fun stageTapAlwaysShrinksToMin() {
        // 1.6.4：非最小任意大小单击都缩到最小。
        for (form in listOf(OverlayForm.STAGE, OverlayForm.STAGE_ENLARGED)) {
            val t = transition(form, OverlayFormEvent.TAP_STAGE)
            assertEquals(OverlayForm.STAGE, t.next)
            assertEquals(OverlayFormEffect.SHRINK_STAGE, t.effect)
        }
        val shrink = transition(OverlayForm.STAGE_ENLARGED, OverlayFormEvent.TAP_STAGE)
        assertTrue(shrink.morph)
    }

    @Test
    fun stageTapAtMinRestoresEnlarged() {
        // 1.6.5：最小状态单击恢复之前大小/放大形态，与缩最小不冲突。
        val t = transition(
            OverlayForm.STAGE, OverlayFormEvent.TAP_STAGE, stageAtMin = true,
        )
        assertEquals(OverlayForm.STAGE_ENLARGED, t.next)
        assertEquals(OverlayFormEffect.ENLARGE_STAGE, t.effect)
        assertTrue(t.morph)
    }

    @Test
    fun stageDoubleTapTogglesMuteWithoutMorph() {
        for (form in listOf(OverlayForm.STAGE, OverlayForm.STAGE_ENLARGED)) {
            val t = transition(form, OverlayFormEvent.DOUBLE_TAP_STAGE)
            assertEquals(form, t.next)
            assertEquals(OverlayFormEffect.TOGGLE_MUTE, t.effect)
            assertFalse(t.morph)
        }
    }

    @Test
    fun stageDragToCornerBecomesBallSnappedToThatCorner() {
        val left = transition(OverlayForm.STAGE_ENLARGED, OverlayFormEvent.DRAG_STAGE_TO_CORNER_LEFT)
        assertEquals(OverlayForm.BALL, left.next)
        assertEquals(OverlayFormEffect.SNAP_BALL_TOP_LEFT, left.effect)
        assertTrue(left.morph)

        val right = transition(OverlayForm.STAGE, OverlayFormEvent.DRAG_STAGE_TO_CORNER_RIGHT)
        assertEquals(OverlayForm.BALL, right.next)
        assertEquals(OverlayFormEffect.SNAP_BALL_TOP_RIGHT, right.effect)
        assertTrue(right.morph)
    }

    @Test
    fun stageDragReleaseOutsideAndHandleResizeKeepForm() {
        for (form in listOf(OverlayForm.STAGE, OverlayForm.STAGE_ENLARGED)) {
            val release = transition(form, OverlayFormEvent.DRAG_STAGE_RELEASE_OUTSIDE)
            assertEquals(form, release.next)
            assertEquals(OverlayFormEffect.NONE, release.effect)
            assertFalse(release.morph)

            val resize = transition(form, OverlayFormEvent.HANDLE_RESIZE)
            assertEquals(form, resize.next)
            assertEquals(OverlayFormEffect.NONE, resize.effect)
        }
    }

    @Test
    fun virtualDisplayNeverIdleCollapsesToBall() {
        // 虚拟屏舞台/胶囊闲置不收球。
        for (form in listOf(OverlayForm.STAGE, OverlayForm.STAGE_ENLARGED, OverlayForm.CAPSULE)) {
            val t = transition(form, OverlayFormEvent.IDLE_TIMEOUT, vdActive = true)
            assertEquals(form.name, form, t.next)
            assertEquals(OverlayFormEffect.NONE, t.effect)
            assertFalse(t.morph)
        }
    }

    @Test
    fun nonVirtualDisplayCapsuleIdleCollapsesToBallTopRight() {
        // 非虚拟屏胶囊按设定秒数变小球（既有行为）。
        val t = transition(OverlayForm.CAPSULE, OverlayFormEvent.IDLE_TIMEOUT, vdActive = false)
        assertEquals(OverlayForm.BALL, t.next)
        assertEquals(OverlayFormEffect.MOVE_BALL_TOP_RIGHT, t.effect)
        assertTrue(t.morph)
        // 已是小球：闲置计时不重复形变。
        val ball = transition(OverlayForm.BALL, OverlayFormEvent.IDLE_TIMEOUT, vdActive = false)
        assertEquals(OverlayForm.BALL, ball.next)
        assertEquals(OverlayFormEffect.NONE, ball.effect)
        assertFalse(ball.morph)
    }

    @Test
    fun taskFinishedBecomesCompletionBallFromAnyRunningForm() {
        for (form in listOf(
            OverlayForm.BALL,
            OverlayForm.CAPSULE,
            OverlayForm.STAGE,
            OverlayForm.STAGE_ENLARGED,
        )) {
            val t = transition(form, OverlayFormEvent.TASK_FINISHED)
            assertEquals(form.name, OverlayForm.COMPLETION_BALL, t.next)
            assertEquals(OverlayFormEffect.MOVE_BALL_TOP_RIGHT, t.effect)
        }
    }

    @Test
    fun completionBallTapReturnsToConversationNeverBecomesCapsule() {
        // 完成绿勾球即使虚拟屏仍激活也只回对话，不被点球变虚拟屏抢走。
        val tap = transition(OverlayForm.COMPLETION_BALL, OverlayFormEvent.TAP_BALL, vdActive = true)
        assertEquals(OverlayForm.COMPLETION_BALL, tap.next)
        assertEquals(OverlayFormEffect.RETURN_TO_CONVERSATION, tap.effect)
        assertFalse(tap.morph)

        // 完成态其余事件一律不动：闲置计时、胶囊/舞台点按、拖角落都不抢。
        for (event in OverlayFormEvent.entries - OverlayFormEvent.TAP_BALL) {
            val t = transition(OverlayForm.COMPLETION_BALL, event)
            assertEquals(event.name, OverlayForm.COMPLETION_BALL, t.next)
            assertEquals(event.name, OverlayFormEffect.NONE, t.effect)
        }
    }

    @Test
    fun invalidEventsKeepFormWithoutEffect() {
        for (event in listOf(
            OverlayFormEvent.TAP_CAPSULE,
            OverlayFormEvent.TAP_STAGE,
            OverlayFormEvent.DOUBLE_TAP_STAGE,
            OverlayFormEvent.DRAG_STAGE_TO_CORNER_LEFT,
            OverlayFormEvent.DRAG_STAGE_TO_CORNER_RIGHT,
            OverlayFormEvent.IDLE_TIMEOUT,
        )) {
            val ball = transition(OverlayForm.BALL, event)
            assertEquals(event.name, OverlayForm.BALL, ball.next)
            assertEquals(event.name, OverlayFormEffect.NONE, ball.effect)
        }
        for (event in listOf(
            OverlayFormEvent.TAP_BALL,
            OverlayFormEvent.TAP_STAGE,
            OverlayFormEvent.DOUBLE_TAP_STAGE,
            OverlayFormEvent.DRAG_STAGE_TO_CORNER_LEFT,
            OverlayFormEvent.HANDLE_RESIZE,
        )) {
            val capsule = transition(OverlayForm.CAPSULE, event)
            assertEquals(event.name, OverlayForm.CAPSULE, capsule.next)
            assertEquals(event.name, OverlayFormEffect.NONE, capsule.effect)
        }
    }

    @Test
    fun fullCycleStageBallStageAndStageCapsuleStage() {
        // 虚拟屏初始舞台 → 单击缩最小 → 拖左上角吸入变小球 → 单击直接回
        // 舞台 → 拖顶部中心吸入变胶囊 → 胶囊下拉回舞台，整圈形态闭合
        // 且全程不闲置收球。
        var form = OverlayFormStateMachine.initialForm(virtualDisplayActive = true)
        assertEquals(OverlayForm.STAGE, form)
        form = transition(form, OverlayFormEvent.TAP_STAGE).next
        assertEquals(OverlayForm.STAGE, form)
        form = transition(form, OverlayFormEvent.IDLE_TIMEOUT).next
        assertEquals(OverlayForm.STAGE, form)
        form = transition(form, OverlayFormEvent.DRAG_STAGE_TO_CORNER_LEFT).next
        assertEquals(OverlayForm.BALL, form)
        form = transition(form, OverlayFormEvent.TAP_BALL).next
        assertEquals(OverlayForm.STAGE, form)
        form = transition(form, OverlayFormEvent.DRAG_STAGE_TO_TOP_CENTER).next
        assertEquals(OverlayForm.CAPSULE, form)
        form = transition(form, OverlayFormEvent.DRAG_CAPSULE_PULL_DOWN).next
        assertEquals(OverlayForm.STAGE, form)
    }
}

class OverlayStageGeometryTest {

    // 一加15 量级：屏宽 424dp；基准画面宽 160dp。
    private val screenWidthDp = 424f

    @Test
    fun initialStageScaleMatchesScreenWidthFraction() {
        // 初始舞台画面宽 = 屏宽 18%。
        assertEquals(
            screenWidthDp * 0.18f,
            OverlayStageGeometry.stageWidthDp(OverlayStageGeometry.minScale(screenWidthDp)),
            0.01f,
        )
    }

    @Test
    fun tapEnlargeIsAbout45PercentScreenWidth() {
        val current = OverlayStageGeometry.minScale(screenWidthDp)
        val enlarged = OverlayStageGeometry.enlargedScale(
            current, screenWidthDp = screenWidthDp, maxScale = 10f,
        )
        assertEquals(0.45f, OverlayStageGeometry.STAGE_ENLARGED_WIDTH_FRACTION, 0.001f)
        // 放大后画面宽 = 屏宽约 45%，不再是当前宽 ×2.5（最小 18%×2.5=45%
        // 仅在最小态巧合相等；从中间尺寸放大也落到同一 45% 目标）。
        assertEquals(
            screenWidthDp * 0.45f,
            OverlayStageGeometry.stageWidthDp(enlarged),
            0.01f,
        )
        val fromMid = OverlayStageGeometry.enlargedScale(
            currentScale = 0.8f, screenWidthDp = screenWidthDp, maxScale = 10f,
        )
        assertEquals(enlarged, fromMid, 0.001f)
        // 高按比例：宽高比不变，高随宽同比例。
        val aspect = 0.459f
        assertEquals(
            OverlayStageGeometry.stageWidthDp(enlarged) / aspect,
            OverlayStageGeometry.stageHeightDp(enlarged, aspect),
            0.01f,
        )
        assertTrue(
            OverlayStageGeometry.canEnlarge(current, screenWidthDp, maxScale = 10f),
        )
        // 缩回最小：最小画面宽 = 屏宽 18%。
        assertEquals(
            screenWidthDp * 0.18f,
            OverlayStageGeometry.stageWidthDp(OverlayStageGeometry.minScale(screenWidthDp)),
            0.01f,
        )
    }

    @Test
    fun tapEnlargeClampsToScreenAndReportsCannotEnlargeAt45Percent() {
        val current = OverlayStageGeometry.minScale(screenWidthDp)
        // 上限不足 45% 时钳制到上限，不超屏。
        val capped = OverlayStageGeometry.enlargedScale(
            current, screenWidthDp = screenWidthDp, maxScale = 0.9f,
        )
        assertEquals(0.9f, capped, 0.001f)
        assertTrue(OverlayStageGeometry.canEnlarge(current, screenWidthDp, maxScale = 0.9f))
        // 当前已达/超过 45%：放大目标等于当前，宿主不翻转放大标记。
        val at45 = OverlayStageGeometry.enlargedScale(
            current, screenWidthDp = screenWidthDp, maxScale = 10f,
        )
        assertEquals(
            at45,
            OverlayStageGeometry.enlargedScale(at45, screenWidthDp, maxScale = 10f),
            0.001f,
        )
        assertFalse(OverlayStageGeometry.canEnlarge(at45, screenWidthDp, maxScale = 10f))
        assertFalse(
            OverlayStageGeometry.canEnlarge(at45 + 0.5f, screenWidthDp, maxScale = 10f),
        )
    }

    @Test
    fun stageWindowIncludesCompactShadowMarginAllAround() {
        // 1.0.18 透明边距由 20dp 收紧到 6dp：无透明框/触摸死区。
        assertEquals(6, OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP)
        val scale = OverlayStageGeometry.minScale(screenWidthDp)
        val margin = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP.toFloat()
        assertEquals(
            OverlayStageGeometry.stageWidthDp(scale) + margin * 2f,
            OverlayStageGeometry.stageWindowWidthDp(scale),
            0.01f,
        )
        assertEquals(
            OverlayStageGeometry.stageHeightDp(scale, 0.459f) + margin * 2f,
            OverlayStageGeometry.stageWindowHeightDp(scale, 0.459f),
            0.01f,
        )
    }

    @Test
    fun nearTopCornerUsesWindowCenterDistance() {
        // 屏宽 1272，边距 36，top inset 120，保留区阈值 96dp@3x=288：
        // 小球吸附左上角时中心 (36+96, 156+96) 在区内；胶囊顶部居中
        // 中心 (636, 156+102) 距角落超阈值。保留区量中心距，维持 96dp。
        assertEquals(96, OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP)
        val threshold = OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP * 3
        val ball = OverlayStageGeometry.nearTopCorner(
            centerXPx = 132f, centerYPx = 252f,
            screenWidthPx = 1272, topInsetPx = 120, edgeMarginPx = 36,
            thresholdPx = threshold,
        )
        assertEquals(OverlayTopCorner.LEFT, ball?.corner)
        val ballRight = OverlayStageGeometry.nearTopCorner(
            centerXPx = 1272f - 132f, centerYPx = 252f,
            screenWidthPx = 1272, topInsetPx = 120, edgeMarginPx = 36,
            thresholdPx = threshold,
        )
        assertEquals(OverlayTopCorner.RIGHT, ballRight?.corner)
        assertNull(
            OverlayStageGeometry.nearTopCorner(
                centerXPx = 636f, centerYPx = 258f,
                screenWidthPx = 1272, topInsetPx = 120, edgeMarginPx = 36,
                thresholdPx = threshold,
            ),
        )
        // 屏幕中部/底部不在角落区。
        assertNull(
            OverlayStageGeometry.nearTopCorner(
                centerXPx = 132f, centerYPx = 2000f,
                screenWidthPx = 1272, topInsetPx = 120, edgeMarginPx = 36,
                thresholdPx = threshold,
            ),
        )
    }

    @Test
    fun handleMaxScaleRespectsWidthAndHeight() {
        val aspect = 0.459f // 1272×2772
        // 可用高充足时由屏宽封顶：画面宽不超屏宽留 16dp 边。
        val byWidth = OverlayStageGeometry.handleMaxScale(screenWidthDp, 900f, aspect)
        assertEquals(screenWidthDp - 16f, OverlayStageGeometry.stageWidthDp(byWidth), 0.01f)
        // 可用高不足时由高度封顶：画面高不超可用高。
        val byHeight = OverlayStageGeometry.handleMaxScale(screenWidthDp, 400f, aspect)
        assertEquals(
            400f,
            OverlayStageGeometry.stageHeightDp(byHeight, aspect),
            0.01f,
        )
        assertTrue(byHeight < byWidth)
        // 极端小可用高也不低于拉手最小倍率（不倒挂）。
        val tiny = OverlayStageGeometry.handleMaxScale(screenWidthDp, 10f, aspect)
        assertEquals(OverlayStageGeometry.handleMinScale(screenWidthDp), tiny, 0.001f)
    }

    @Test
    fun topCenterAndTopLeftPositions() {
        val center = OverlayStageGeometry.topCenterPosition(
            screenWidthPx = 1272,
            windowWidthPx = 972,
            topInsetPx = 120,
            edgeMarginPx = 36,
        )
        assertEquals((1272 - 972) / 2, center.xPx)
        assertEquals(120 + 36, center.yPx)
        // 胶囊水平中心与挖孔中心对齐（挖孔不在屏宽中点时跟随挖孔）。
        val cutoutAligned = OverlayStageGeometry.topCenterPosition(
            screenWidthPx = 1272,
            windowWidthPx = 972,
            topInsetPx = 120,
            edgeMarginPx = 36,
            centerXPx = 700,
        )
        assertEquals(700 - 972 / 2, cutoutAligned.xPx)

        val topLeft = OverlayStageGeometry.topLeftStagePosition(topInsetPx = 120, edgeMarginPx = 36)
        assertEquals(36, topLeft.xPx)
        assertEquals(156, topLeft.yPx)
    }

    @Test
    fun cornerBallPositionsSnapToBothTopCorners() {
        val left = OverlayStageGeometry.cornerBallPosition(
            corner = OverlayTopCorner.LEFT,
            screenWidthPx = 1272,
            screenHeightPx = 2772,
            topInsetPx = 120,
            bottomInsetPx = 60,
            ballWidthPx = 192,
            ballHeightPx = 192,
            edgeMarginPx = 36,
        )
        assertEquals(36, left.xPx)
        assertEquals(156, left.yPx)

        val right = OverlayStageGeometry.cornerBallPosition(
            corner = OverlayTopCorner.RIGHT,
            screenWidthPx = 1272,
            screenHeightPx = 2772,
            topInsetPx = 120,
            bottomInsetPx = 60,
            ballWidthPx = 192,
            ballHeightPx = 192,
            edgeMarginPx = 36,
        )
        assertEquals(1272 - 192 - 36, right.xPx)
        assertEquals(156, right.yPx)
    }

    // 紧贴磁吸几何：屏宽 1272px，顶部安全线 120px，触发间隙
    // 14dp@3x=42px，贴死间隙（阴影边距）6dp@3x=18px；坐标为画面坐标。
    private val thresholdPx = OverlayStageGeometry.MAGNETIC_THRESHOLD_DP * 3
    private val minGapPx = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP * 3

    private fun magnetic(windowX: Int, windowY: Int, windowWidth: Int = 318) =
        OverlayStageGeometry.magneticCorner(
            windowXPx = windowX,
            windowYPx = windowY,
            windowWidthPx = windowWidth,
            screenWidthPx = 1272,
            topInsetPx = 120,
            thresholdPx = thresholdPx,
            minGapPx = minGapPx,
        )

    @Test
    fun magneticThresholdIsTight14DpWithReleaseHysteresis() {
        // 紧贴判定：间隙 ≤14dp 才吸（1.0.18 为 48dp 隔空吸），
        // 保持区 24dp 防抖，挖孔横向对齐容差 16dp。
        assertEquals(14, OverlayStageGeometry.MAGNETIC_THRESHOLD_DP)
        assertEquals(24, OverlayStageGeometry.MAGNETIC_RELEASE_THRESHOLD_DP)
        assertEquals(16, OverlayStageGeometry.MAGNETIC_CENTER_TOLERANCE_DP)
        // 间隙 60px（20dp）：未进磁吸不触发，已在磁吸中保持区内仍保持。
        assertNull(magnetic(windowX = 60, windowY = 120 + minGapPx))
        val held = OverlayStageGeometry.magneticCorner(
            windowXPx = 60, windowYPx = 120 + minGapPx, windowWidthPx = 318,
            screenWidthPx = 1272, topInsetPx = 120,
            thresholdPx = OverlayStageGeometry.MAGNETIC_RELEASE_THRESHOLD_DP * 3,
            triggerThresholdPx = thresholdPx,
            minGapPx = minGapPx,
        )
        assertEquals(OverlayTopCorner.LEFT, held?.corner)
        assertTrue(held!!.strength >= 0.25f)
    }

    @Test
    fun magneticTopCenterNeedsTopEdgeTightAndCutoutAligned() {
        // 舞台宽 318，顶部中心对齐挖孔中心 636、顶边贴死安全线。
        val atCenter = OverlayStageGeometry.magneticTopCenter(
            windowXPx = 636 - 159, windowYPx = 120 + minGapPx, windowWidthPx = 318,
            anchorCenterXPx = 636, topInsetPx = 120,
            thresholdPx = thresholdPx, centerTolerancePx = 48, minGapPx = minGapPx,
        )
        assertEquals(OverlayTopCorner.CENTER, atCenter?.corner)
        assertEquals(1f, atCenter!!.strength, 0.001f)
        // 顶边间隙恰 14dp 仍进区，超出一像素区外（不隔空吸）。
        val onBoundary = OverlayStageGeometry.magneticTopCenter(
            windowXPx = 636 - 159, windowYPx = 120 + thresholdPx, windowWidthPx = 318,
            anchorCenterXPx = 636, topInsetPx = 120,
            thresholdPx = thresholdPx, centerTolerancePx = 48, minGapPx = minGapPx,
        )
        assertEquals(OverlayTopCorner.CENTER, onBoundary?.corner)
        assertNull(
            OverlayStageGeometry.magneticTopCenter(
                windowXPx = 636 - 159, windowYPx = 120 + thresholdPx + 1,
                windowWidthPx = 318, anchorCenterXPx = 636, topInsetPx = 120,
                thresholdPx = thresholdPx, centerTolerancePx = 48, minGapPx = minGapPx,
            ),
        )
        // 顶边贴紧但横向偏离挖孔超过 16dp：不触发中心磁吸。
        assertNull(
            OverlayStageGeometry.magneticTopCenter(
                windowXPx = 636 - 159 + 49, windowYPx = 120 + minGapPx,
                windowWidthPx = 318, anchorCenterXPx = 636, topInsetPx = 120,
                thresholdPx = thresholdPx, centerTolerancePx = 48, minGapPx = minGapPx,
            ),
        )
        // 舞台贴左上角时顶部中心距挖孔远，不误触发中心磁吸。
        assertNull(
            OverlayStageGeometry.magneticTopCenter(
                windowXPx = minGapPx, windowYPx = 120 + minGapPx, windowWidthPx = 318,
                anchorCenterXPx = 636, topInsetPx = 120,
                thresholdPx = thresholdPx, centerTolerancePx = 48, minGapPx = minGapPx,
            ),
        )
    }

    @Test
    fun cutoutAnchorPrefersSystemRectAndFallsBackToTopCenter() {
        // 系统上报顶部居中挖孔：取实际中心与直径。
        val system = OverlayCutoutPolicy.resolve(
            rects = listOf(OverlayCutoutRect(600, 12, 672, 84)),
            screenWidthPx = 1272, topInsetPx = 120, fallbackDiameterPx = 72,
        )
        assertEquals(636, system.centerXPx)
        assertEquals(48, system.centerYPx)
        // 1.0.20 校准：安全区短边 72 的五成半 ≈ 39，贴合物理挖孔。
        assertEquals(39, system.diameterPx)
        assertTrue(system.fromSystem)
        // 无上报：回退顶部中心估算。
        val fallback = OverlayCutoutPolicy.resolve(
            rects = emptyList(),
            screenWidthPx = 1272, topInsetPx = 120, fallbackDiameterPx = 72,
        )
        assertEquals(636, fallback.centerXPx)
        assertEquals(60, fallback.centerYPx)
        assertEquals(72, fallback.diameterPx)
        assertFalse(fallback.fromSystem)
        // 底部挖孔矩形不认，回退估算。
        val bottomOnly = OverlayCutoutPolicy.resolve(
            rects = listOf(OverlayCutoutRect(600, 2600, 672, 2672)),
            screenWidthPx = 1272, topInsetPx = 120, fallbackDiameterPx = 72,
        )
        assertFalse(bottomOnly.fromSystem)
    }

    @Test
    fun nearestMagneticPicksCloserAnchor() {
        val corner = magnetic(windowX = 30, windowY = 120 + minGapPx)!!
        val center = OverlayStageGeometry.magneticTopCenter(
            windowXPx = 636 - 159, windowYPx = 120 + 24, windowWidthPx = 318,
            anchorCenterXPx = 636, topInsetPx = 120,
            thresholdPx = thresholdPx, centerTolerancePx = 48, minGapPx = minGapPx,
        )!!
        assertEquals(
            OverlayTopCorner.CENTER,
            OverlayStageGeometry.nearestMagnetic(corner, center)?.corner,
        )
        assertEquals(
            OverlayTopCorner.LEFT,
            OverlayStageGeometry.nearestMagnetic(corner, null)?.corner,
        )
        assertNull(OverlayStageGeometry.nearestMagnetic(null, null))
    }

    @Test
    fun capsulePullDownNeedsDistanceAndVerticalDominance() {
        val threshold = OverlayStageGeometry.CAPSULE_PULL_DOWN_THRESHOLD_DP * 3
        assertEquals(56, OverlayStageGeometry.CAPSULE_PULL_DOWN_THRESHOLD_DP)
        // 下拉够距且纵向占主导：触发。
        assertTrue(OverlayStageGeometry.isCapsulePullDown(20f, threshold.toFloat(), threshold))
        assertTrue(OverlayStageGeometry.isCapsulePullDown(0f, threshold * 2f, threshold))
        // 下拉不足距、横向占主导、上滑：不触发。
        assertFalse(
            OverlayStageGeometry.isCapsulePullDown(0f, threshold - 1f, threshold),
        )
        assertFalse(
            OverlayStageGeometry.isCapsulePullDown(threshold.toFloat(), threshold.toFloat(), threshold),
        )
        assertFalse(OverlayStageGeometry.isCapsulePullDown(0f, -threshold.toFloat(), threshold))
    }

    @Test
    fun nearTopCenterRetentionForCapsuleHome() {
        val threshold = OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP * 3
        // 胶囊吸附顶部中心时中心 (636, 258) 在保留区内；拖远后区外。
        val home = OverlayStageGeometry.nearTopCenter(
            centerXPx = 636f, centerYPx = 258f, screenWidthPx = 1272,
            anchorCenterYPx = 258f, thresholdPx = threshold,
        )
        assertEquals(OverlayTopCorner.CENTER, home?.corner)
        assertNull(
            OverlayStageGeometry.nearTopCenter(
                centerXPx = 636f, centerYPx = 258f + threshold + 1, screenWidthPx = 1272,
                anchorCenterYPx = 258f, thresholdPx = threshold,
            ),
        )
    }

    @Test
    fun magneticDetectsLeftAndRightCornersWithStrength() {
        // 画面贴死左上角（间隙 = 阴影边距）：强度 1。
        val atLeft = magnetic(windowX = minGapPx, windowY = 120 + minGapPx)
        assertEquals(OverlayTopCorner.LEFT, atLeft?.corner)
        assertEquals(1f, atLeft!!.strength, 0.001f)

        // 画面贴死右上角：强度 1。
        val atRight = magnetic(windowX = 1272 - minGapPx - 318, windowY = 120 + minGapPx)
        assertEquals(OverlayTopCorner.RIGHT, atRight?.corner)
        assertEquals(1f, atRight!!.strength, 0.001f)

        // 间隙在贴死与触发阈值正中：强度约 0.5，越贴越强（单调）。
        val half = magnetic(windowX = (minGapPx + thresholdPx) / 2, windowY = 120 + minGapPx)
        assertEquals(OverlayTopCorner.LEFT, half?.corner)
        assertEquals(0.5f, half!!.strength, 0.01f)
        val nearer = magnetic(windowX = minGapPx + 6, windowY = 120 + minGapPx)
        assertTrue(nearer!!.strength > half.strength)
    }

    @Test
    fun magneticBoundaryAndOutside() {
        // 间隙恰 14dp 仍进磁吸区（强度 0），超出一像素即区外，不隔空吸。
        val onBoundary = magnetic(windowX = thresholdPx, windowY = 120 + minGapPx)
        assertEquals(OverlayTopCorner.LEFT, onBoundary?.corner)
        assertEquals(0f, onBoundary!!.strength, 0.001f)
        assertNull(magnetic(windowX = thresholdPx + 1, windowY = 120 + minGapPx))
        // 侧边贴紧但顶边间隙超限：不吸（必须紧贴角落，两边都贴）。
        assertNull(magnetic(windowX = minGapPx, windowY = 120 + thresholdPx + 1))

        // 屏幕中部、底部都不磁吸（只认左上/右上角）。
        assertNull(magnetic(windowX = 480, windowY = 120 + minGapPx))
        assertNull(magnetic(windowX = minGapPx, windowY = 2000))
        assertNull(magnetic(windowX = 1272 - minGapPx - 318, windowY = 2000))
    }

    @Test
    fun magneticPicksNearerCorner() {
        // 大舞台贴左选左、贴右选右。
        val wideLeft = magnetic(windowX = 30, windowY = 120 + minGapPx, windowWidth = 1000)
        assertEquals(OverlayTopCorner.LEFT, wideLeft?.corner)
        val wideRight = magnetic(
            windowX = 1272 - 30 - 1000, windowY = 120 + minGapPx, windowWidth = 1000,
        )
        assertEquals(OverlayTopCorner.RIGHT, wideRight?.corner)
    }

    @Test
    fun magneticPullOffsetPullsTowardCornerProportionally() {
        val magnetic = magnetic(windowX = 30, windowY = 120 + 30)!!
        val (pullX, pullY) = OverlayStageGeometry.magneticPullOffsetPx(
            magnetic = magnetic,
            windowXPx = 30,
            windowYPx = 120 + 30,
            windowWidthPx = 318,
            screenWidthPx = 1272,
            topInsetPx = 120,
            minGapPx = minGapPx,
        )
        // 朝紧贴方向拉：x 负、y 负；拉掉的距离不超过剩余间隙一半。
        assertTrue(pullX < 0)
        assertTrue(pullY < 0)
        assertTrue(-pullX <= (30 - minGapPx) / 2)
        assertTrue(-pullY <= (30 - minGapPx) / 2)

        // 贴死时无剩余间隙，拉拽为 0（不把舞台拉过角落）。
        val atCorner = magnetic(windowX = minGapPx, windowY = 120 + minGapPx)!!
        val (zeroX, zeroY) = OverlayStageGeometry.magneticPullOffsetPx(
            magnetic = atCorner,
            windowXPx = minGapPx,
            windowYPx = 120 + minGapPx,
            windowWidthPx = 318,
            screenWidthPx = 1272,
            topInsetPx = 120,
            minGapPx = minGapPx,
        )
        assertEquals(0, zeroX)
        assertEquals(0, zeroY)
    }

}
