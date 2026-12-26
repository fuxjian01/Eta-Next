package io.github.mangi.eta.agent.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayCapsuleLayoutPolicyTest {

    @Test
    fun defaultPositionCentersHorizontallyBelowTopInset() {
        val pos = OverlayCapsuleLayoutPolicy.defaultPosition(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            topInsetPx = 100,
            bottomInsetPx = 80,
            windowWidthPx = 600,
        )
        assertEquals(240, pos.xPx)
        assertEquals(100, pos.yPx)
        assertEquals(OverlayDockEdge.NONE, pos.dockEdge)
    }

    @Test
    fun settleSnapsToLeftOrRightEdgeWhenDraggedPastThreshold() {
        val left = OverlayCapsuleLayoutPolicy.settlePosition(
            rawXPx = -90,
            rawYPx = 500,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            topInsetPx = 100,
            bottomInsetPx = 80,
            windowWidthPx = 600,
            collapsedHeightPx = 160,
            dockWindowWidthPx = 100,
            dockHeightPx = 140,
            dockTriggerPx = 60,
        )
        assertEquals(OverlayDockEdge.LEFT, left.dockEdge)
        assertEquals(0, left.xPx)

        val right = OverlayCapsuleLayoutPolicy.settlePosition(
            rawXPx = 560, // 560 + 600 - 1080 = 80 >= 60
            rawYPx = 500,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            topInsetPx = 100,
            bottomInsetPx = 80,
            windowWidthPx = 600,
            collapsedHeightPx = 160,
            dockWindowWidthPx = 100,
            dockHeightPx = 140,
            dockTriggerPx = 60,
        )
        assertEquals(OverlayDockEdge.RIGHT, right.dockEdge)
        assertEquals(980, right.xPx)
    }

    @Test
    fun undockRestoresFullWindowInsideScreen() {
        val dockedRight = OverlayCapsulePosition(xPx = 980, yPx = 700, dockEdge = OverlayDockEdge.RIGHT)
        val restored = OverlayCapsuleLayoutPolicy.undockPosition(
            dockedPosition = dockedRight,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            topInsetPx = 100,
            bottomInsetPx = 80,
            windowWidthPx = 600,
            collapsedHeightPx = 160,
            edgeMarginPx = 16,
        )
        assertEquals(OverlayDockEdge.NONE, restored.dockEdge)
        assertEquals(464, restored.xPx)
        assertEquals(700, restored.yPx)
    }

    @Test
    fun expansionDirectionSwitchesUpwardNearBottomAndKeepsBoundsSafe() {
        assertFalse(
            OverlayCapsuleLayoutPolicy.shouldExpandUpward(
                anchorYPx = 120,
                collapsedHeightPx = 160,
                expandedHeightPx = 900,
                screenHeightPx = 2400,
                bottomInsetPx = 80,
            )
        )
        assertTrue(
            OverlayCapsuleLayoutPolicy.shouldExpandUpward(
                anchorYPx = 1800,
                collapsedHeightPx = 160,
                expandedHeightPx = 900,
                screenHeightPx = 2400,
                bottomInsetPx = 80,
            )
        )
        val topY = OverlayCapsuleLayoutPolicy.expandedWindowTopY(
            anchorYPx = 2000,
            collapsedHeightPx = 160,
            expandedHeightPx = 900,
            screenHeightPx = 2400,
            topInsetPx = 100,
            bottomInsetPx = 80,
            expandUpward = true,
        )
        assertEquals(1260, topY)
        assertTrue(topY >= 100)
        assertTrue(topY + 900 <= 2400 - 80)
    }

    @Test
    fun normalizedRoundTripPreservesRelativePositionAcrossSizes() {
        val original = OverlayCapsulePosition(xPx = 240, yPx = 1200, dockEdge = OverlayDockEdge.NONE)
        val norm = OverlayCapsuleLayoutPolicy.toNormalized(
            position = original,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            topInsetPx = 100,
            bottomInsetPx = 80,
            windowWidthPx = 600,
            collapsedHeightPx = 160,
        )
        assertEquals(0.5f, norm.xFraction, 0.01f)
        val landscape = OverlayCapsuleLayoutPolicy.fromNormalized(
            normalized = norm,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            topInsetPx = 40,
            bottomInsetPx = 40,
            windowWidthPx = 600,
            collapsedHeightPx = 160,
            dockWindowWidthPx = 100,
            dockHeightPx = 140,
        )
        assertEquals(900, landscape.xPx)
        assertEquals(OverlayDockEdge.NONE, landscape.dockEdge)
    }

    @Test
    fun dockRestPositionFollowsLeftCenterRightSetting() {
        fun rest(side: OverlayDockSide, currentYPx: Int? = 500, yFraction: Float = 0f) =
            OverlayCapsuleLayoutPolicy.dockRestPosition(
                side = side,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                topInsetPx = 100,
                bottomInsetPx = 80,
                windowWidthPx = 600,
                collapsedHeightPx = 160,
                edgeMarginPx = 36,
                currentYPx = currentYPx,
                yFraction = yFraction,
            )
        assertEquals(36, rest(OverlayDockSide.LEFT).xPx)
        assertEquals(240, rest(OverlayDockSide.CENTER).xPx)
        assertEquals(444, rest(OverlayDockSide.RIGHT).xPx)
        // 停靠是完整胶囊落位，不是贴边收耳；高度沿用当前位置。
        assertEquals(OverlayDockEdge.NONE, rest(OverlayDockSide.LEFT).dockEdge)
        assertEquals(500, rest(OverlayDockSide.RIGHT).yPx)
        // 无当前位置时按 dockY 分数恢复高度，并钳在安全区内。
        assertEquals(100, rest(OverlayDockSide.CENTER, currentYPx = null, yFraction = 0f).yPx)
        assertEquals(2160, rest(OverlayDockSide.CENTER, currentYPx = null, yFraction = 1f).yPx)
        assertEquals(2160, rest(OverlayDockSide.CENTER, currentYPx = 9999).yPx)
    }

    @Test
    fun dockSettingAppliesOnShowOnlyWhenChanged() {
        fun shouldApply(applied: String?, dock: OverlayDockSide, saved: Boolean) =
            OverlayCapsuleLayoutPolicy.shouldApplyDockOnShow(applied, dock, saved)
        // 已应用过当前值：尊重用户拖动保存的位置。
        assertFalse(shouldApply("left", OverlayDockSide.LEFT, saved = true))
        assertFalse(shouldApply("center", OverlayDockSide.CENTER, saved = true))
        // 改过设置（胶囊不在场时改的也算）：下次出现必须落位。
        assertTrue(shouldApply("center", OverlayDockSide.LEFT, saved = true))
        assertTrue(shouldApply("pending", OverlayDockSide.CENTER, saved = true))
        assertTrue(shouldApply(null, OverlayDockSide.RIGHT, saved = false))
        // 存量迁移：默认居中且已有拖动位置时不抢位；存量显式靠左/靠右补生效。
        assertFalse(shouldApply(null, OverlayDockSide.CENTER, saved = true))
        assertTrue(shouldApply(null, OverlayDockSide.LEFT, saved = true))
        assertTrue(shouldApply(null, OverlayDockSide.CENTER, saved = false))
    }
}
