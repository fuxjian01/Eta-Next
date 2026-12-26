package io.github.mangi.eta.agent.overlay

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.GuiControlStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentOverlayVisibilityPolicyTest {
    @Test
    fun plannedToolsAndWaitingForGuiDoNotRevealOrDismissTheEntrySurface() {
        val events = listOf(
            AgentEvent.AssistantBlockStart(1, AgentEvent.AssistantBlockKind.TOOL_CALL, 0, name = "tap"),
            AgentEvent.AssistantReceived(1, 0, "", listOf("launch_app", "observe_screen")),
            AgentEvent.ToolStarted(1, "tap-1", "tap", "点击"),
            AgentEvent.ToolStarted(1, "alarm-1", "set_alarm", "创建闹钟"),
            AgentEvent.GuiControlChanged(GuiControlStatus.Waiting),
            AgentEvent.GuiControlChanged(GuiControlStatus.Released),
        )
        events.forEach {
            assertFalse(AgentOverlayVisibilityPolicy.shouldRevealFor(it))
            assertFalse(AgentOverlayVisibilityPolicy.shouldDismissEntrySurfaceFor(it))
        }
    }

    @Test
    fun onlyAcquiredGuiControlDismissesTheEntrySurface() {
        val acquired = AgentEvent.GuiControlChanged(GuiControlStatus.Acquired)
        assertTrue(AgentOverlayVisibilityPolicy.shouldRevealFor(acquired))
        assertTrue(AgentOverlayVisibilityPolicy.shouldDismissEntrySurfaceFor(acquired))
        assertFalse(AgentOverlayVisibilityPolicy.shouldDismissEntrySurfaceFor(
            AgentEvent.GuiControlChanged(GuiControlStatus.UserPaused),
        ))
    }

    @Test
    fun completedForegroundToolsRevealTheOverlayAndAreRecordedAfterPreparation() {
        val finished = AgentEvent.ToolFinished(1, "observe-1", "observe_screen", "完成", 0, 0, success = true)
        assertTrue(AgentOverlayVisibilityPolicy.shouldRevealFor(finished))
        assertFalse(AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(finished, false))
        assertTrue(AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(finished, true))
        assertFalse(AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(finished.copy(success = false), true))
    }

    @Test
    fun backgroundToolsAndReleaseHaveNoForegroundSideEffects() {
        listOf("terminal", "terminal_job", "read_file", "browser_use", "web_search", "release_gui", "get_current_context")
            .forEach { name ->
                val event = AgentEvent.ToolFinished(1, "call", name, "完成", 0, 0)
                assertFalse(name, AgentOverlayVisibilityPolicy.shouldRevealFor(event))
                assertFalse(name, AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(name))
            }
        assertTrue(AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal("set_alarm"))
        assertFalse(AgentOverlayVisibilityPolicy.isForegroundOperationTool("set_alarm"))
    }

    @Test
    fun etaUiRunsSuppressOverlayAndResultCardOnlyWhileEtaIsInForeground() {
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = true,
                virtualDisplayActive = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = false,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )

        assertFalse(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = true,
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = true,
                handoffSource = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                etaUiInForeground = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = true,
                handoffSource = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                etaUiInForeground = true,
            ),
        )
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldShowResultCard(
                hasExecutedForegroundTool = false,
                handoffSource = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                etaUiInForeground = false,
            ),
        )
    }

    @Test
    fun liveUpdateIsPromotedOnlyForActiveNonGuiRunsWithoutVisibleOverlays() {
        // 只有显式 opt-in 流体云后，后台非 GUI run 才可能被提升。
        assertFalse(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = true,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = true,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = true,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = true,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = true,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = true,
                targetRunFinalizing = false,
                useLiveUpdate = true,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = true,
                useLiveUpdate = true,
            ),
        )
    }

    @Test
    fun capsuleModeIsDefaultAndAlwaysSuppressesLiveUpdate() {
        // 默认（未 opt-in）即使后台 run 本可提升、且胶囊暂未挂上，也不走流体云。
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
            ),
        )
        assertTrue(
            AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
                capsuleVisible = false,
                resultCardVisible = false,
                virtualDisplayActive = false,
                hasActiveGuiOwner = false,
                allActiveRunsSilent = false,
                targetRunUsedGuiOverlay = false,
                targetRunFinalizing = false,
                useLiveUpdate = false,
            ),
        )
        // 旧 live_update 存量值不算数：只有新 opt-in 键存过且为 true 才用流体云。
        assertFalse(AgentOverlayVisibilityPolicy.resolveUseLiveUpdate(hasStoredOptIn = false, storedOptIn = true))
        assertFalse(AgentOverlayVisibilityPolicy.resolveUseLiveUpdate(hasStoredOptIn = true, storedOptIn = false))
        assertTrue(AgentOverlayVisibilityPolicy.resolveUseLiveUpdate(hasStoredOptIn = true, storedOptIn = true))
    }

    @Test
    fun executionNotificationStyleBindsChronometerToPromotedOptInOnly() {
        fun style(
            useLiveUpdate: Boolean = false,
            suppress: Boolean = false,
            chip: Boolean = true,
            supported: Boolean = true,
        ) = AgentOverlayVisibilityPolicy.executionNotificationStyle(
            useLiveUpdate = useLiveUpdate,
            suppressLiveUpdate = suppress,
            hasLiveChipText = chip,
            supportsPromotedOngoing = supported,
        )
        // 胶囊模式（默认）：不 promoted、不带计时器，避免 ongoing+chronometer
        // 被 ColorOS 启发式提升为流体云（哪怕系统特殊权限已关闭）。
        assertFalse(style().requestPromotedOngoing)
        assertFalse(style().showChronometer)
        // 显式 opt-in 且未被抑制、是 Agent run、系统支持：才提升并带计时。
        assertTrue(style(useLiveUpdate = true).requestPromotedOngoing)
        assertTrue(style(useLiveUpdate = true).showChronometer)
        // opt-in 但 GUI/胶囊接管、非 Agent run、或系统不支持 promoted：
        // 一律退回普通通知且不带计时器。
        assertFalse(style(useLiveUpdate = true, suppress = true).requestPromotedOngoing)
        assertFalse(style(useLiveUpdate = true, suppress = true).showChronometer)
        assertFalse(style(useLiveUpdate = true, chip = false).requestPromotedOngoing)
        assertFalse(style(useLiveUpdate = true, chip = false).showChronometer)
        assertFalse(style(useLiveUpdate = true, supported = false).requestPromotedOngoing)
        assertFalse(style(useLiveUpdate = true, supported = false).showChronometer)
    }

    @Test
    fun capsuleShowsForBackgroundRunsOnlyInCapsuleMode() {
        fun show(
            useLiveUpdate: Boolean = false,
            operation: String = AgentRuntimeWire.OP_CHAT,
            silent: Boolean = false,
            source: String? = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
            usedGui: Boolean = false,
            guiActive: Boolean = false,
            etaForeground: Boolean = false,
            virtualDisplay: Boolean = false,
            resultCard: Boolean = false,
        ) = AgentOverlayVisibilityPolicy.shouldShowCapsuleForRun(
            useLiveUpdate = useLiveUpdate,
            operation = operation,
            silentScheduledRun = silent,
            handoffSource = source,
            hasUsedGuiOverlay = usedGui,
            hasActiveGuiOwnerOrPaused = guiActive,
            etaUiInForeground = etaForeground,
            virtualDisplayActive = virtualDisplay,
            resultCardVisible = resultCard,
        )

        // 胶囊模式：后台聊天任务从开始就显示胶囊，不等 GUI 控制权。
        assertTrue(show())
        assertTrue(show(source = AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE))
        assertTrue(show(source = null))
        // 流体云模式：后台阶段不显示胶囊；GUI 控制期间两种模式都显示。
        assertFalse(show(useLiveUpdate = true))
        assertTrue(show(useLiveUpdate = true, guiActive = true))
        assertTrue(show(guiActive = true))
        // Eta 前台对话流已在展示进度时不叠加；虚拟屏激活时保留微缩镜胶囊。
        assertFalse(show(etaForeground = true))
        assertTrue(show(etaForeground = true, virtualDisplay = true))
        // 语音面板在场时不叠加，取得过 GUI 控制权（面板已让路）后保留。
        assertFalse(show(source = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE))
        assertTrue(show(source = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE, usedGui = true))
        assertTrue(show(source = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE, guiActive = true))
        // 静默定时任务、内部操作、结果卡在场时不弹胶囊。
        assertFalse(show(silent = true))
        assertFalse(show(operation = AgentRuntimeWire.OP_COMPACT))
        assertFalse(show(operation = AgentRuntimeWire.OP_REWRITE_REPLY))
        assertFalse(show(resultCard = true))
    }

    @Test
    fun returnWhenDoneOnlyReturnsAfterSuccessfulBackgroundCompletion() {
        fun shouldReturn(
            returnWhenDone: Boolean = true,
            finished: Boolean = true,
            foreground: Boolean = false,
            target: Boolean = true,
            scheduled: Boolean = false,
        ) = AgentOverlayVisibilityPolicy.shouldReturnToConversationWhenDone(
            returnWhenDone = returnWhenDone,
            finishedSuccessfully = finished,
            etaUiInForeground = foreground,
            hasConversationTarget = target,
            scheduledRun = scheduled,
        )
        assertTrue(shouldReturn())
        // 设置关闭、失败/停止、已在 Next 前台、无对应对话、定时任务都不自动跳回。
        assertFalse(shouldReturn(returnWhenDone = false))
        assertFalse(shouldReturn(finished = false))
        assertFalse(shouldReturn(foreground = true))
        assertFalse(shouldReturn(target = false))
        assertFalse(shouldReturn(scheduled = true))
    }
}
