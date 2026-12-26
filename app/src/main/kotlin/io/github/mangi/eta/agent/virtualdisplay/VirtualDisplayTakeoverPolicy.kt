package io.github.mangi.eta.agent.virtualdisplay

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 虚拟屏舞台用户接管的纯逻辑：接管/交还状态机、舞台触控坐标映射与
 * Agent 工具互斥判定。无 Android / Compose 依赖，可单测。
 *
 * 接管入口只有两个：长按舞台、胶囊控制行「接管」键；交还同样两个：
 * 再长按舞台、控制行「继续」键。舞台离开画面形态（变小球/胶囊/补充
 * 面板）或虚拟屏结束时自动交还，避免看不见的接管把 Agent 一直挡住。
 * 接管期间舞台触控直达虚拟屏内应用（点按/滑动注入），舞台自身的
 * 单击缩到最小、双击静音、拖动移窗停用；双指捏合仍缩放舞台、左右下角
 * 拉手仍可调大小（注入通道只有单指点按/滑动，应用内双指手势不注入）。
 * 长按在接管中是交还手势，因此应用内长按在接管期间不可用。
 */
internal object VirtualDisplayTakeoverPolicy {

    /** 长按舞台切换接管/交还的按住时长（ms）；到时即触发，不等抬手。 */
    const val LONG_PRESS_MS = 550L

    enum class Control { AGENT, USER }

    enum class Event {
        LONG_PRESS_STAGE,
        CONTROL_BUTTON,
        STAGE_HIDDEN,
        VIRTUAL_DISPLAY_ENDED,
    }

    enum class Effect { NONE, ENTER_TAKEOVER, RETURN_TO_AGENT }

    data class Transition(val next: Control, val effect: Effect)

    fun transition(control: Control, event: Event): Transition = when (control) {
        Control.AGENT -> when (event) {
            Event.LONG_PRESS_STAGE, Event.CONTROL_BUTTON ->
                Transition(Control.USER, Effect.ENTER_TAKEOVER)
            Event.STAGE_HIDDEN, Event.VIRTUAL_DISPLAY_ENDED ->
                Transition(Control.AGENT, Effect.NONE)
        }
        Control.USER -> Transition(Control.AGENT, Effect.RETURN_TO_AGENT)
    }

    /** 舞台窗口内归一化坐标（0–1，相对虚拟屏画面区，不含阴影边距环）。 */
    data class NormalizedPoint(val x: Float, val y: Float)

    /**
     * 舞台窗口本地坐标 → 画面归一化坐标。窗口四周有一圈阴影边距环，
     * 画面区为窗口内缩 [marginPx] 后的矩形（与舞台 UI 的 padding 一致）；
     * 落点在边距环或窗口外返回 null（不注入，避免点到画面外还误触应用
     * 边缘）；窗口/画面尺寸退化同样返回 null。
     */
    fun normalizeInPicture(
        xPx: Float,
        yPx: Float,
        windowWidthPx: Float,
        windowHeightPx: Float,
        marginPx: Float,
    ): NormalizedPoint? {
        val pictureWidth = windowWidthPx - marginPx * 2f
        val pictureHeight = windowHeightPx - marginPx * 2f
        if (pictureWidth <= 0f || pictureHeight <= 0f) return null
        val nx = (xPx - marginPx) / pictureWidth
        val ny = (yPx - marginPx) / pictureHeight
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
        return NormalizedPoint(nx, ny)
    }

    /**
     * 滑动终点用钳制版：手指滑出画面区时终点钳到画面边缘，滑动仍完整
     * 注入（滚动到顶/底），不因终点出界整段丢弃。尺寸退化返回 null。
     */
    fun clampNormalizeInPicture(
        xPx: Float,
        yPx: Float,
        windowWidthPx: Float,
        windowHeightPx: Float,
        marginPx: Float,
    ): NormalizedPoint? {
        val pictureWidth = windowWidthPx - marginPx * 2f
        val pictureHeight = windowHeightPx - marginPx * 2f
        if (pictureWidth <= 0f || pictureHeight <= 0f) return null
        return NormalizedPoint(
            x = ((xPx - marginPx) / pictureWidth).coerceIn(0f, 1f),
            y = ((yPx - marginPx) / pictureHeight).coerceIn(0f, 1f),
        )
    }

    /** 归一化坐标 → 虚拟屏像素坐标（注入通道的坐标系），钳在屏内。 */
    fun toVirtualPixels(
        point: NormalizedPoint,
        virtualWidthPx: Int,
        virtualHeightPx: Int,
    ): Pair<Int, Int> {
        val maxX = (virtualWidthPx - 1).coerceAtLeast(0)
        val maxY = (virtualHeightPx - 1).coerceAtLeast(0)
        return (point.x.coerceIn(0f, 1f) * maxX).roundToInt().coerceIn(0, maxX) to
            (point.y.coerceIn(0f, 1f) * maxY).roundToInt().coerceIn(0, maxY)
    }

    enum class UserTouch { TAP, SWIPE, LONG_PRESS_TOGGLE }

    /**
     * 接管中一次单指触摸的判定：位移超阈值必为滑动（哪怕按住很久才
     * 滑）；原地按住达到长按时长为交还；其余为点按。长按在按住到时
     * 已由 UI 实时触发，本判定是抬手时的兜底口径，两处共用同一阈值。
     */
    fun classifyUserTouch(
        durationMs: Long,
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
    ): UserTouch = when {
        hypot(totalDxPx, totalDyPx) > touchSlopPx -> UserTouch.SWIPE
        durationMs >= LONG_PRESS_MS -> UserTouch.LONG_PRESS_TOGGLE
        else -> UserTouch.TAP
    }

    /** 注入滑动时长：跟随手指实际时长，钳制防过快识别不到/过慢拖沓。 */
    fun swipeDurationMs(actualDurationMs: Long): Int =
        actualDurationMs.coerceIn(140L, 1_000L).toInt()

    /**
     * Agent 变更类工具互斥：用户接管中且目标正是被接管的虚拟屏时拦截，
     * 不与用户抢屏；主屏/其他屏操作与只读观察不受影响（主屏变更另有
     * 死命令拦截）。接管入口同时暂停 Agent，本判定是工具层第二道闸，
     * 覆盖暂停检查点未拦住的在途/子代理工具调用。
     */
    fun agentMutationBlocked(
        userControlling: Boolean,
        controllingDisplayId: Int,
        targetDisplayId: Int,
    ): Boolean = userControlling &&
        controllingDisplayId == targetDisplayId &&
        CanvasRoutingPolicy.isVirtualDisplay(targetDisplayId)
}
