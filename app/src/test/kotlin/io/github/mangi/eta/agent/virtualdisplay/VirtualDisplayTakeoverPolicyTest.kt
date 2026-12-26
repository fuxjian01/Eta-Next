package io.github.mangi.eta.agent.virtualdisplay

import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy.Control
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy.Effect
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy.Event
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy.NormalizedPoint
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy.UserTouch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayTakeoverPolicyTest {

    @Test
    fun longPressAndControlButtonToggleTakeover() {
        for (event in listOf(Event.LONG_PRESS_STAGE, Event.CONTROL_BUTTON)) {
            val enter = VirtualDisplayTakeoverPolicy.transition(Control.AGENT, event)
            assertEquals(Control.USER, enter.next)
            assertEquals(Effect.ENTER_TAKEOVER, enter.effect)
            val exit = VirtualDisplayTakeoverPolicy.transition(Control.USER, event)
            assertEquals(Control.AGENT, exit.next)
            assertEquals(Effect.RETURN_TO_AGENT, exit.effect)
        }
    }

    @Test
    fun stageHiddenOrDisplayEndedReturnsToAgentOnlyWhenControlling() {
        for (event in listOf(Event.STAGE_HIDDEN, Event.VIRTUAL_DISPLAY_ENDED)) {
            val exit = VirtualDisplayTakeoverPolicy.transition(Control.USER, event)
            assertEquals(Control.AGENT, exit.next)
            assertEquals(Effect.RETURN_TO_AGENT, exit.effect)
            val idle = VirtualDisplayTakeoverPolicy.transition(Control.AGENT, event)
            assertEquals(Control.AGENT, idle.next)
            assertEquals(Effect.NONE, idle.effect)
        }
    }

    // 舞台窗口 360×780px、阴影边距 18px：画面区 324×744px。
    private val windowW = 360f
    private val windowH = 780f
    private val margin = 18f

    @Test
    fun pictureCornersAndCenterMapToNormalized() {
        assertEquals(
            NormalizedPoint(0f, 0f),
            VirtualDisplayTakeoverPolicy.normalizeInPicture(
                margin, margin, windowW, windowH, margin,
            ),
        )
        assertEquals(
            NormalizedPoint(1f, 1f),
            VirtualDisplayTakeoverPolicy.normalizeInPicture(
                windowW - margin, windowH - margin, windowW, windowH, margin,
            ),
        )
        val center = VirtualDisplayTakeoverPolicy.normalizeInPicture(
            windowW / 2f, windowH / 2f, windowW, windowH, margin,
        )!!
        assertEquals(0.5f, center.x, 0.001f)
        assertEquals(0.5f, center.y, 0.001f)
    }

    @Test
    fun marginRingAndOutsideDoNotInject() {
        // 边距环内（画面外）与窗口外一律 null，不误触应用边缘。
        assertNull(
            VirtualDisplayTakeoverPolicy.normalizeInPicture(
                margin - 1f, windowH / 2f, windowW, windowH, margin,
            ),
        )
        assertNull(
            VirtualDisplayTakeoverPolicy.normalizeInPicture(
                windowW / 2f, windowH - margin + 1f, windowW, windowH, margin,
            ),
        )
        assertNull(
            VirtualDisplayTakeoverPolicy.normalizeInPicture(
                -5f, -5f, windowW, windowH, margin,
            ),
        )
        // 退化尺寸不除零。
        assertNull(
            VirtualDisplayTakeoverPolicy.normalizeInPicture(0f, 0f, 36f, 36f, margin),
        )
    }

    @Test
    fun swipeEndClampsToPictureEdge() {
        val end = VirtualDisplayTakeoverPolicy.clampNormalizeInPicture(
            windowW + 200f, -100f, windowW, windowH, margin,
        )!!
        assertEquals(1f, end.x, 0.001f)
        assertEquals(0f, end.y, 0.001f)
    }

    @Test
    fun normalizedMapsToVirtualPixelsAcrossResolutions() {
        // 一加15 虚拟屏 1272×2772：中心、右下角、越界钳制。
        assertEquals(
            636 to 1386,
            VirtualDisplayTakeoverPolicy.toVirtualPixels(
                NormalizedPoint(0.5f, 0.5f), 1272, 2772,
            ),
        )
        assertEquals(
            1271 to 2771,
            VirtualDisplayTakeoverPolicy.toVirtualPixels(
                NormalizedPoint(1f, 1f), 1272, 2772,
            ),
        )
        assertEquals(
            0 to 0,
            VirtualDisplayTakeoverPolicy.toVirtualPixels(
                NormalizedPoint(-0.2f, 0f), 1272, 2772,
            ),
        )
        assertEquals(
            0 to 2771,
            VirtualDisplayTakeoverPolicy.toVirtualPixels(
                NormalizedPoint(0f, 2f), 1272, 2772,
            ),
        )
    }

    @Test
    fun userTouchClassification() {
        val slop = 24f
        assertEquals(
            UserTouch.TAP,
            VirtualDisplayTakeoverPolicy.classifyUserTouch(120L, 3f, 4f, slop),
        )
        assertEquals(
            UserTouch.SWIPE,
            VirtualDisplayTakeoverPolicy.classifyUserTouch(200L, 0f, -300f, slop),
        )
        // 按住很久才滑仍是滑动，不误判交还。
        assertEquals(
            UserTouch.SWIPE,
            VirtualDisplayTakeoverPolicy.classifyUserTouch(900L, 100f, 0f, slop),
        )
        assertEquals(
            UserTouch.LONG_PRESS_TOGGLE,
            VirtualDisplayTakeoverPolicy.classifyUserTouch(
                VirtualDisplayTakeoverPolicy.LONG_PRESS_MS, 2f, 2f, slop,
            ),
        )
        assertEquals(140, VirtualDisplayTakeoverPolicy.swipeDurationMs(30L))
        assertEquals(420, VirtualDisplayTakeoverPolicy.swipeDurationMs(420L))
        assertEquals(1_000, VirtualDisplayTakeoverPolicy.swipeDurationMs(5_000L))
    }

    @Test
    fun agentMutationBlockedOnlyOnTakenOverVirtualDisplay() {
        assertTrue(
            VirtualDisplayTakeoverPolicy.agentMutationBlocked(
                userControlling = true, controllingDisplayId = 7, targetDisplayId = 7,
            ),
        )
        // 未接管、目标是别的屏、目标是主屏都不拦（主屏另有死命令）。
        assertFalse(
            VirtualDisplayTakeoverPolicy.agentMutationBlocked(
                userControlling = false, controllingDisplayId = 7, targetDisplayId = 7,
            ),
        )
        assertFalse(
            VirtualDisplayTakeoverPolicy.agentMutationBlocked(
                userControlling = true, controllingDisplayId = 7, targetDisplayId = 8,
            ),
        )
        assertFalse(
            VirtualDisplayTakeoverPolicy.agentMutationBlocked(
                userControlling = true, controllingDisplayId = 0, targetDisplayId = 0,
            ),
        )
    }
}
