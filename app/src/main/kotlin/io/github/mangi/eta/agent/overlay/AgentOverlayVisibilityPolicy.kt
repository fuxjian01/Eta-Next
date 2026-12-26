package io.github.mangi.eta.agent.overlay

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.GuiControlStatus
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentToolRequirements

/** 浮窗只跟随实际手机操作权；模型正在生成工具参数不表示已经可以操作前台。 */
internal object AgentOverlayVisibilityPolicy {
    fun shouldRevealFor(event: AgentEvent): Boolean = when (event) {
        is AgentEvent.GuiControlChanged -> event.status == GuiControlStatus.Acquired
        is AgentEvent.ToolFinished -> isForegroundOperationTool(event.name)
        is AgentEvent.ToolImagesAttached -> isForegroundOperationTool(event.toolName)
        else -> false
    }

    fun shouldDismissEntrySurfaceFor(event: AgentEvent): Boolean =
        event is AgentEvent.GuiControlChanged && event.status == GuiControlStatus.Acquired

    internal fun isForegroundOperationTool(name: String?): Boolean =
        AgentToolRequirements.requiresGuiControl(name)

    internal fun requiresEntrySurfaceDismissal(name: String?): Boolean =
        AgentToolRequirements.requiresGuiControl(name) || AgentToolRequirements.hasForegroundIntentFallback(name)

    internal fun shouldRecordForegroundExecution(
        event: AgentEvent,
        entrySurfaceReady: Boolean,
        usedGuiOverlay: Boolean = false,
    ): Boolean = entrySurfaceReady && event is AgentEvent.ToolFinished &&
        event.success != false &&
        (requiresEntrySurfaceDismissal(event.name) || (usedGuiOverlay && event.name == AgentConsolidatedTools.ALARM.name))

    /**
     * App 自身聊天页发起的任务，当用户仍停留在 Eta 前台且未启用后台虚拟屏时不再叠加系统浮窗，
     * 避免遮挡已经在展示实时过程的对话流；若后台虚拟屏已激活，则保留顶部微缩镜胶囊供用户随时展开查看或接管。
     */
    internal fun shouldSuppressOverlayInEtaUi(
        handoffSource: String?,
        etaUiInForeground: Boolean,
        virtualDisplayActive: Boolean = false,
    ): Boolean = !virtualDisplayActive &&
        etaUiInForeground &&
        handoffSource == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE

    internal fun shouldShowResultCard(
        hasExecutedForegroundTool: Boolean,
        handoffSource: String?,
        etaUiInForeground: Boolean,
    ): Boolean = hasExecutedForegroundTool && !shouldSuppressOverlayInEtaUi(handoffSource, etaUiInForeground, virtualDisplayActive = false)

    /**
     * 旧版 live_update 开关从未被运行时读取，存量值多半是改其他悬浮设置时
     * 被整表写入的默认值，不能代表用户真的选过流体云。因此只认新的显式
     * opt-in 键：没存过一律回落胶囊优先，用户在设置页重新打开才改用流体云。
     */
    internal fun resolveUseLiveUpdate(
        hasStoredOptIn: Boolean,
        storedOptIn: Boolean,
    ): Boolean = hasStoredOptIn && storedOptIn

    /**
     * 任务运行期间是否展示自有胶囊（与流体云互斥的另一半）：
     * - GUI 控制权在场（含用户暂停保留）时两种模式都展示胶囊，操作安全优先；
     * - 胶囊模式（默认，[useLiveUpdate] = false）下，后台聊天任务从开始就展示
     *   胶囊，不等取得 GUI 控制权；语音入口面板在场期间不叠加，取得过 GUI
     *   控制权（面板已让路）后保留胶囊；
     * - 流体云模式下后台阶段不展示胶囊，进度改走状态栏提升；
     * - 静默定时任务与压缩/重写等内部操作不弹胶囊；Eta 自身前台且无虚拟屏时
     *   对话流已在展示进度，同样不叠加；结果卡在场时不与之重叠。
     */
    internal fun shouldShowCapsuleForRun(
        useLiveUpdate: Boolean,
        operation: String,
        silentScheduledRun: Boolean,
        handoffSource: String?,
        hasUsedGuiOverlay: Boolean,
        hasActiveGuiOwnerOrPaused: Boolean,
        etaUiInForeground: Boolean,
        virtualDisplayActive: Boolean,
        resultCardVisible: Boolean,
    ): Boolean {
        if (resultCardVisible) return false
        if (shouldSuppressOverlayInEtaUi(handoffSource, etaUiInForeground, virtualDisplayActive)) return false
        if (hasActiveGuiOwnerOrPaused) return true
        if (operation != AgentRuntimeWire.OP_CHAT || silentScheduledRun) return false
        if (useLiveUpdate) return false
        if (handoffSource == AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE && !hasUsedGuiOverlay) return false
        return true
    }

    /**
     * 设置页「完成后回到 Next」（returnWhenDone）的运行时语义：任务成功结束、
     * 用户不在 Next 前台、且有可打开的对应对话时，打开该对话并发完成通知，
     * 不再停留在结果卡。失败/被停止不自动跳回（保留结果卡供查看原因）；
     * 定时任务有自己的通知渠道，不抢前台；已在 Next 前台时结果就在
     * 对话流里，同样不跳。
     */
    internal fun shouldReturnToConversationWhenDone(
        returnWhenDone: Boolean,
        finishedSuccessfully: Boolean,
        etaUiInForeground: Boolean,
        hasConversationTarget: Boolean,
        scheduledRun: Boolean,
    ): Boolean = returnWhenDone &&
        finishedSuccessfully &&
        !etaUiInForeground &&
        hasConversationTarget &&
        !scheduledRun

    /**
     * 决定是否撤销执行通知的 Live Update（灵动岛 / 流体云）提升，仅保留普通前台通知：
     * - 胶囊模式（默认，[useLiveUpdate] = false）下始终不申请提升，任务进度只走
     *   自有胶囊；只有用户在设置页显式改用流体云后才可能提升；
     * - Eta 浮层（运行胶囊、结果弹框、虚拟屏）或活动 GUI 控制权在场时，始终与系统顶栏胶囊互斥；
     * - 已进入前台 GUI 展示渠道或正在收尾提交的 run，不再在释放胶囊与结果弹框衔接的空窗期回弹灵动岛；
     * - 仅有静默定时任务在跑时同样不申请提升。
     */
    internal fun shouldSuppressLiveUpdate(
        capsuleVisible: Boolean,
        resultCardVisible: Boolean,
        virtualDisplayActive: Boolean,
        hasActiveGuiOwner: Boolean,
        allActiveRunsSilent: Boolean,
        targetRunUsedGuiOverlay: Boolean,
        targetRunFinalizing: Boolean,
        useLiveUpdate: Boolean = false,
    ): Boolean = !useLiveUpdate ||
        capsuleVisible ||
        resultCardVisible ||
        virtualDisplayActive ||
        hasActiveGuiOwner ||
        allActiveRunsSilent ||
        targetRunUsedGuiOverlay ||
        targetRunFinalizing

    /** 执行前台通知的样式决策：是否申请 promoted 提升、是否带计时器。 */
    internal data class ExecutionNotificationStyle(
        val requestPromotedOngoing: Boolean,
        val showChronometer: Boolean,
    )

    /**
     * 模式 → 通知样式的唯一决策点，发送方不得再自行拼组合：
     * - 只有用户显式 opt-in 流体云、当前未被抑制（胶囊/GUI/虚拟屏等接管）、
     *   是 Agent run（有胶囊短文本）且系统支持 promoted 时，才申请提升；
     * - 计时器（chronometer）与提升严格绑定：ColorOS 流体云会把
     *   ongoing + chronometer 的前台通知启发式识别为实时活动并在顶部
     *   显示计时黑胶囊，哪怕没申请 promoted、系统特殊权限里已关闭
     *   「流体云显示实时活动」也照样触发（1.0.13 真机实测）。因此胶囊
     *   模式（默认）与被抑制阶段一律不带计时器，只保留普通 ongoing
     *   前台通知，进度走自有胶囊。
     */
    internal fun executionNotificationStyle(
        useLiveUpdate: Boolean,
        suppressLiveUpdate: Boolean,
        hasLiveChipText: Boolean,
        supportsPromotedOngoing: Boolean,
    ): ExecutionNotificationStyle {
        val promoted = useLiveUpdate && !suppressLiveUpdate &&
            hasLiveChipText && supportsPromotedOngoing
        return ExecutionNotificationStyle(
            requestPromotedOngoing = promoted,
            showChronometer = promoted,
        )
    }
}
