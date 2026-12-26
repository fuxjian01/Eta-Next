package io.github.mangi.eta.agent.overlay

import kotlin.math.roundToInt

internal enum class OverlayDockEdge {
    NONE,
    LEFT,
    RIGHT,
}

internal data class OverlayCapsulePosition(
    val xPx: Int,
    val yPx: Int,
    val dockEdge: OverlayDockEdge = OverlayDockEdge.NONE,
)

internal data class OverlayNormalizedPosition(
    val xFraction: Float,
    val yFraction: Float,
    val dockEdge: OverlayDockEdge = OverlayDockEdge.NONE,
)

/**
 * 悬浮胶囊的纯数值布局与吸附策略：
 * - 安全区钳位：避免拖进状态栏挖孔或底部手势条内部。
 * - 贴边收耳停靠：拖至左右屏幕边缘超出阈值后自动吸附成半隐状态耳，释放底层页面按钮点击区。
 * - 自适应展开方向：屏幕上半区向下展开，下半区（或贴近底部安全区时）向上展开，始终完整留在可视区内。
 */
internal object OverlayCapsuleLayoutPolicy {

    fun defaultPosition(
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
    ): OverlayCapsulePosition {
        val x = ((screenWidthPx - windowWidthPx) / 2f).roundToInt()
            .coerceIn(0, (screenWidthPx - windowWidthPx).coerceAtLeast(0))
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - minY).coerceAtLeast(minY)
        return OverlayCapsulePosition(
            xPx = x,
            yPx = minY.coerceAtMost(maxY),
            dockEdge = OverlayDockEdge.NONE,
        )
    }

    /**
     * 设置页「悬浮条停靠位置」（左/中/右）的落点：完整胶囊靠左/居中/靠右，
     * 不是贴边收耳（收耳仍由拖动到边缘触发）。Y 优先沿用当前位置
     * [currentYPx]，没有时按 [yFraction]（OverlaySettings.dockY 的位置恢复值）
     * 在安全区内换算。
     */
    fun dockRestPosition(
        side: OverlayDockSide,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
        collapsedHeightPx: Int,
        edgeMarginPx: Int,
        currentYPx: Int? = null,
        yFraction: Float = 0f,
    ): OverlayCapsulePosition {
        val maxX = (screenWidthPx - windowWidthPx).coerceAtLeast(0)
        val margin = edgeMarginPx.coerceIn(0, maxX)
        val x = when (side) {
            OverlayDockSide.LEFT -> margin
            OverlayDockSide.CENTER -> (maxX / 2f).roundToInt()
            OverlayDockSide.RIGHT -> (maxX - margin).coerceAtLeast(0)
        }
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - collapsedHeightPx).coerceAtLeast(minY)
        val y = currentYPx?.coerceIn(minY, maxY)
            ?: (minY + (maxY - minY) * yFraction.coerceIn(0f, 1f)).roundToInt()
        return OverlayCapsulePosition(xPx = x, yPx = y, dockEdge = OverlayDockEdge.NONE)
    }

    /**
     * 胶囊出现时是否要按设置里的停靠位置重新落位。停靠设置被改过（与上次已
     * 应用值不同）必须生效，哪怕改设置时胶囊不在场；未改过则尊重用户拖动
     * 后保存的位置。存量迁移：从未应用过（[appliedDockWire] 为空）且是默认
     * 居中、已有拖动位置时不抢位；存量显式选过靠左/靠右则这次补上生效。
     */
    fun shouldApplyDockOnShow(
        appliedDockWire: String?,
        dock: OverlayDockSide,
        hasSavedPosition: Boolean,
    ): Boolean = when {
        appliedDockWire == dock.wire -> false
        appliedDockWire.isNullOrBlank() && dock == OverlayDockSide.CENTER && hasSavedPosition -> false
        else -> true
    }

    fun clampDragPosition(
        rawXPx: Int,
        rawYPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
        windowHeightPx: Int,
        allowEdgeOvershootPx: Int = 0,
    ): OverlayCapsulePosition {
        val minX = -allowEdgeOvershootPx.coerceAtLeast(0)
        val maxX = (screenWidthPx - windowWidthPx + allowEdgeOvershootPx.coerceAtLeast(0))
            .coerceAtLeast(minX)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - windowHeightPx).coerceAtLeast(minY)
        return OverlayCapsulePosition(
            xPx = rawXPx.coerceIn(minX, maxX),
            yPx = rawYPx.coerceIn(minY, maxY),
            dockEdge = OverlayDockEdge.NONE,
        )
    }

    fun settlePosition(
        rawXPx: Int,
        rawYPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
        collapsedHeightPx: Int,
        dockWindowWidthPx: Int,
        dockHeightPx: Int,
        dockTriggerPx: Int,
        canDock: Boolean = true,
    ): OverlayCapsulePosition {
        val clampedY = rawYPx.coerceIn(
            topInsetPx.coerceAtLeast(0),
            (screenHeightPx - bottomInsetPx - collapsedHeightPx).coerceAtLeast(topInsetPx.coerceAtLeast(0)),
        )
        if (canDock && rawXPx <= -dockTriggerPx) {
            val dockMaxY = (screenHeightPx - bottomInsetPx - dockHeightPx).coerceAtLeast(topInsetPx.coerceAtLeast(0))
            return OverlayCapsulePosition(
                xPx = 0,
                yPx = clampedY.coerceIn(topInsetPx.coerceAtLeast(0), dockMaxY),
                dockEdge = OverlayDockEdge.LEFT,
            )
        }
        val rightEdgeOverflow = rawXPx + windowWidthPx - screenWidthPx
        if (canDock && rightEdgeOverflow >= dockTriggerPx) {
            val dockMaxY = (screenHeightPx - bottomInsetPx - dockHeightPx).coerceAtLeast(topInsetPx.coerceAtLeast(0))
            return OverlayCapsulePosition(
                xPx = (screenWidthPx - dockWindowWidthPx).coerceAtLeast(0),
                yPx = clampedY.coerceIn(topInsetPx.coerceAtLeast(0), dockMaxY),
                dockEdge = OverlayDockEdge.RIGHT,
            )
        }
        val maxX = (screenWidthPx - windowWidthPx).coerceAtLeast(0)
        return OverlayCapsulePosition(
            xPx = rawXPx.coerceIn(0, maxX),
            yPx = clampedY,
            dockEdge = OverlayDockEdge.NONE,
        )
    }

    fun undockPosition(
        dockedPosition: OverlayCapsulePosition,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
        collapsedHeightPx: Int,
        edgeMarginPx: Int = 0,
    ): OverlayCapsulePosition {
        val safeMargin = edgeMarginPx.coerceAtLeast(0)
        val maxX = (screenWidthPx - windowWidthPx - safeMargin).coerceAtLeast(safeMargin)
        val x = when (dockedPosition.dockEdge) {
            OverlayDockEdge.LEFT -> safeMargin.coerceAtMost(maxX)
            OverlayDockEdge.RIGHT -> maxX
            OverlayDockEdge.NONE -> dockedPosition.xPx.coerceIn(0, (screenWidthPx - windowWidthPx).coerceAtLeast(0))
        }
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - collapsedHeightPx).coerceAtLeast(minY)
        return OverlayCapsulePosition(
            xPx = x,
            yPx = dockedPosition.yPx.coerceIn(minY, maxY),
            dockEdge = OverlayDockEdge.NONE,
        )
    }

    fun shouldExpandUpward(
        anchorYPx: Int,
        collapsedHeightPx: Int,
        expandedHeightPx: Int,
        screenHeightPx: Int,
        bottomInsetPx: Int,
    ): Boolean {
        val usableBottom = (screenHeightPx - bottomInsetPx).coerceAtLeast(collapsedHeightPx)
        val downwardBottom = anchorYPx + expandedHeightPx
        if (downwardBottom <= usableBottom) {
            val anchorCenter = anchorYPx + collapsedHeightPx / 2f
            return anchorCenter > screenHeightPx * 0.62f &&
                (anchorYPx + collapsedHeightPx - expandedHeightPx) >= 0
        }
        return true
    }

    fun expandedWindowTopY(
        anchorYPx: Int,
        collapsedHeightPx: Int,
        expandedHeightPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        expandUpward: Boolean,
    ): Int {
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - expandedHeightPx).coerceAtLeast(minY)
        val targetY = if (expandUpward) {
            anchorYPx + collapsedHeightPx - expandedHeightPx
        } else {
            anchorYPx
        }
        return targetY.coerceIn(minY, maxY)
    }

    fun toNormalized(
        position: OverlayCapsulePosition,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
        collapsedHeightPx: Int,
    ): OverlayNormalizedPosition {
        val minY = topInsetPx.coerceAtLeast(0)
        val ySpan = (screenHeightPx - bottomInsetPx - collapsedHeightPx - minY).coerceAtLeast(1)
        val xSpan = (screenWidthPx - windowWidthPx).coerceAtLeast(1)
        val xf = when (position.dockEdge) {
            OverlayDockEdge.LEFT -> 0f
            OverlayDockEdge.RIGHT -> 1f
            OverlayDockEdge.NONE -> ((position.xPx.toFloat()) / xSpan.toFloat()).coerceIn(0f, 1f)
        }
        val yf = (((position.yPx - minY).toFloat()) / ySpan.toFloat()).coerceIn(0f, 1f)
        return OverlayNormalizedPosition(xFraction = xf, yFraction = yf, dockEdge = position.dockEdge)
    }

    fun fromNormalized(
        normalized: OverlayNormalizedPosition,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        windowWidthPx: Int,
        collapsedHeightPx: Int,
        dockWindowWidthPx: Int,
        dockHeightPx: Int,
    ): OverlayCapsulePosition {
        val minY = topInsetPx.coerceAtLeast(0)
        return when (normalized.dockEdge) {
            OverlayDockEdge.LEFT -> {
                val maxY = (screenHeightPx - bottomInsetPx - dockHeightPx).coerceAtLeast(minY)
                val y = minY + ((maxY - minY) * normalized.yFraction.coerceIn(0f, 1f)).roundToInt()
                OverlayCapsulePosition(xPx = 0, yPx = y.coerceIn(minY, maxY), dockEdge = OverlayDockEdge.LEFT)
            }
            OverlayDockEdge.RIGHT -> {
                val maxY = (screenHeightPx - bottomInsetPx - dockHeightPx).coerceAtLeast(minY)
                val y = minY + ((maxY - minY) * normalized.yFraction.coerceIn(0f, 1f)).roundToInt()
                OverlayCapsulePosition(
                    xPx = (screenWidthPx - dockWindowWidthPx).coerceAtLeast(0),
                    yPx = y.coerceIn(minY, maxY),
                    dockEdge = OverlayDockEdge.RIGHT,
                )
            }
            OverlayDockEdge.NONE -> {
                val maxX = (screenWidthPx - windowWidthPx).coerceAtLeast(0)
                val maxY = (screenHeightPx - bottomInsetPx - collapsedHeightPx).coerceAtLeast(minY)
                OverlayCapsulePosition(
                    xPx = (maxX * normalized.xFraction.coerceIn(0f, 1f)).roundToInt().coerceIn(0, maxX),
                    yPx = minY + ((maxY - minY) * normalized.yFraction.coerceIn(0f, 1f)).roundToInt().coerceIn(0, (maxY - minY).coerceAtLeast(0)),
                    dockEdge = OverlayDockEdge.NONE,
                )
            }
        }
    }
}
