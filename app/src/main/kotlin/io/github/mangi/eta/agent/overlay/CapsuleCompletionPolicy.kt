package io.github.mangi.eta.agent.overlay

import kotlin.math.roundToInt

/**
 * 任务完成小球的纯决策策略（无 Android / Compose 依赖，可单测）。
 *
 * 成功完成且胶囊在场时，胶囊/舞台/贴边耳统一收成屏幕右上角的完成小球：
 * 停枫叶呼吸、右下角绿勾徽标（替换应用图标徽标）、点按直接回对话、
 * [CapsuleTimingPolicy.COMPLETION_BALL_DWELL_MS] 无操作后淡出消失。
 * 失败保持原有完成胶囊停留 + 结果卡路径，不进完成小球、不加红叉；
 * 胶囊本就不在场（流体云/Next 前台抑制）时也不强行弹出小球，
 * 沿用「完成后回到 Next」/结果卡的原收尾。
 */
internal object CapsuleCompletionPolicy {

    /** 收缩并移动到右上角的完整行程时长：比强调档更慢，跨屏移动不抢眼。 */
    const val COMPLETION_TRAVEL_MS = 800L

    /** 小球点按动作：执行中展开胶囊，完成态直接回对话且不展开。 */
    enum class BallTapAction { EXPAND_CAPSULE, RETURN_TO_CONVERSATION }

    fun isCompletionPhase(phase: AgentOverlayPhase): Boolean =
        phase == AgentOverlayPhase.FINISHED

    /** 只有成功完成且胶囊已经在场才收成完成小球。 */
    fun shouldEnterCompletionBall(phase: AgentOverlayPhase, capsuleVisible: Boolean): Boolean =
        isCompletionPhase(phase) && capsuleVisible

    fun ballTapAction(phase: AgentOverlayPhase): BallTapAction =
        if (isCompletionPhase(phase)) {
            BallTapAction.RETURN_TO_CONVERSATION
        } else {
            BallTapAction.EXPAND_CAPSULE
        }

    /** 绿勾徽标只出现在完成态，并替换同位置的应用图标徽标。 */
    fun shouldShowCheckBadge(phase: AgentOverlayPhase): Boolean = isCompletionPhase(phase)

    /** 枫叶呼吸只在执行中/暂停时进行；完成、失败与淡出阶段平滑停跳。 */
    fun shouldBreathe(phase: AgentOverlayPhase, dismissing: Boolean): Boolean =
        !dismissing &&
            (phase == AgentOverlayPhase.RUNNING || phase == AgentOverlayPhase.PAUSED)

    /**
     * 终态停留时长：完成小球停留 10 秒等用户点按回对话；
     * 失败沿用原 1.8 秒停留后淡出挂结果卡。
     */
    fun dwellMs(
        phase: AgentOverlayPhase,
        completionBallDwellSeconds: Int =
            CapsuleTimingPolicy.COMPLETION_BALL_DWELL_DEFAULT_SECONDS,
    ): Long =
        if (isCompletionPhase(phase)) {
            CapsuleTimingPolicy
                .coerceCompletionBallDwellSeconds(completionBallDwellSeconds) * 1_000L
        } else {
            CapsuleTimingPolicy.COMPLETION_DWELL_MS
        }

    /**
     * 新任务开始时是否取消完成小球的消失计时并接力展示新任务。
     * 仅完成小球停留期间、且新任务有可展示的胶囊候选时成立；
     * 失败停留不被新任务抢占（保持原收尾），并发旧任务的事件也不触发。
     */
    fun shouldPreemptCompletionBall(
        completionBallPending: Boolean,
        hasEligibleNewRun: Boolean,
    ): Boolean = completionBallPending && hasEligibleNewRun

    /**
     * 完成小球在屏幕右上角的落点：右边缘与顶部都留 [edgeMarginPx] 安全边距，
     * 顶部以状态栏/挖孔 inset 为基准再加边距，不钻进刘海或状态栏；
     * 屏幕过窄/过矮时钳位回安全区内，贴边半隐状态完成时同样移到此处。
     */
    fun topRightBallPosition(
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        ballWidthPx: Int,
        ballHeightPx: Int,
        edgeMarginPx: Int,
    ): OverlayCapsulePosition {
        val margin = edgeMarginPx.coerceAtLeast(0)
        val maxX = (screenWidthPx - ballWidthPx).coerceAtLeast(0)
        val x = (maxX - margin).coerceIn(0, maxX)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx - ballHeightPx).coerceAtLeast(minY)
        val y = (minY + margin).coerceIn(minY, maxY)
        return OverlayCapsulePosition(xPx = x, yPx = y, dockEdge = OverlayDockEdge.NONE)
    }

    /**
     * morph 进行中途改道到完成小球时，反解 morph 起点坐标：
     * 使当前进度 [fraction] 处的插值恰好等于当前窗口坐标 [currentPx]，
     * 改道瞬间窗口不跳变，只沿新终点 [targetPx] 继续平滑移动。
     */
    fun morphOriginPx(currentPx: Int, targetPx: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        if (f >= 1f) return currentPx
        return ((currentPx - f * targetPx) / (1f - f)).roundToInt()
    }
}
