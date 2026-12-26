package io.github.mangi.eta.ui.screens.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.chat.AgentChatBody
import io.github.mangi.eta.ui.components.chat.BalanceCapsuleOverlay
import io.github.mangi.eta.ui.components.chat.DollOverlay
import io.github.mangi.eta.ui.components.chat.TaskInsuranceBanner
import io.github.mangi.eta.ui.components.chat.AgentConversationLoadState
import io.github.mangi.eta.ui.components.chat.LocalCompactionHistorySummaries
import io.github.mangi.eta.ui.components.chat.extractCompactionHistoryIndex
import io.github.mangi.eta.ui.components.LocalRoleplayChat
import io.github.mangi.eta.ui.components.chat.LocalCurrentConversationId
import io.github.mangi.eta.ui.components.LocalAgentBrowserSession
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.plugin.model.PendingPluginInstall
import io.github.mangi.eta.ui.components.chat.chatConversationCompositionKey
import io.github.mangi.eta.ui.model.AgentChatHomeUiState
import io.github.mangi.eta.ui.model.ConversationHistoryLoadState
import io.github.mangi.eta.ui.model.AgentHomeAction
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import io.github.mangi.eta.ui.model.deriveSessionStatsSummary
import io.github.mangi.eta.ui.model.roleplayChatUi
import io.github.mangi.eta.ui.state.PluginMessageActionEntry

/**
 * AgentChatHome：首屏为聊天主舞台。
 *
 * 顶部入口统一由 [io.github.mangi.eta.ui.app.AgentAppShell] 提供，
 * 本 Screen 只负责消息流、Run trace、工具摘要和底部输入框。
 */
@Composable
internal fun AgentHomeScreen(
    state: AgentChatHomeUiState,
    modelPickerState: AgentModelPickerUiState,
    conversationKey: String?,
    onAction: (AgentHomeAction) -> Unit,
    isLoadingConversation: Boolean = false,
    conversationLoadFailed: Boolean = false,
    historyLoadState: ConversationHistoryLoadState = ConversationHistoryLoadState.Idle,
    isDrawerOpen: Boolean = false,
    isBranching: Boolean = false,
    topInset: Dp = 0.dp,
    pendingPluginInstall: PendingPluginInstall? = null,
    pendingPluginInstallBusy: Boolean = false,
    onConfirmPluginInstall: (String) -> Unit = {},
    onDismissPluginInstall: (String) -> Unit = {},
    pluginMessageActions: List<PluginMessageActionEntry> = emptyList(),
    onRunPluginMessageAction: (PluginMessageActionEntry, String, String, String) -> Unit = { _, _, _, _ -> },
    onBrowserCompanionVisibilityChanged: (Boolean) -> Unit = {},
    emptyContent: (@Composable (Modifier) -> Unit)? = null,
    inputPlaceholderOverride: String? = null,
    modifier: Modifier = Modifier,
) {
    // key 内保持完整分支，避免提前返回遗留无法转换为 DEX 的编译器标记。
    key(chatConversationCompositionKey(conversationKey)) {
        if (!state.isConversationLoaded) {
            AgentConversationLoadState(
                isLoading = isLoadingConversation,
                failed = conversationLoadFailed,
                onRetry = { onAction(AgentHomeAction.RetryConversationLoad) },
                modifier = modifier,
            )
        } else {
            val browser = remember(conversationKey) {
                BrowserSessionRegistry.get(conversationKey ?: BrowserSessionRegistry.MANUAL_SESSION_KEY)
            }
            val compactionHistorySummaries = remember(state.history) {
                extractCompactionHistoryIndex(state.history)
            }
            CompositionLocalProvider(
                LocalCurrentConversationId provides conversationKey,
                LocalRoleplayChat provides state.roleplayChatUi(),
                LocalAgentBrowserSession provides browser,
                LocalCompactionHistorySummaries provides compactionHistorySummaries,
            ) {
                // 余额悬浮胶囊 overlay：仅在此叠加一层，不改聊天主体与输入栏结构。
                Box(modifier = modifier) {
                AgentChatBody(
                    messages = state.messages,
                    modelPickerState = modelPickerState,
                    topInset = topInset,
                    pendingPluginInstall = pendingPluginInstall,
                    pendingPluginInstallBusy = pendingPluginInstallBusy,
                    onConfirmPluginInstall = onConfirmPluginInstall,
                    onDismissPluginInstall = onDismissPluginInstall,
                    pluginMessageActions = pluginMessageActions,
                    onRunPluginMessageAction = onRunPluginMessageAction,
                    isCompacting = state.isCompacting,
                    isBranching = isBranching,
                    input = state.input,
                    isStreaming = state.isStreaming,
                    reasoningEffort = state.reasoningEffort,
                    availableReasoningEfforts = state.availableReasoningEfforts,
                    pendingImages = state.pendingImages,
                    pendingFileReferences = state.pendingFileReferences,
                    queuedMessages = state.queuedMessages,
                    inputSyncVersion = state.inputSyncVersion,
                    focusInputOnSync = state.focusInputOnSync,
                    messageEdit = state.messageEdit,
                    quotedMessage = state.quotedMessage,
                    onReasoningEffortChange = { onAction(AgentHomeAction.ReasoningEffortChanged(it)) },
                    onCompactContext = { onAction(AgentHomeAction.CompactContext) },
                    canCompactContext = state.canCompactContext,
                    onModelSelected = { onAction(AgentHomeAction.ModelSelected(it)) },
                    onSubmit = { text -> onAction(AgentHomeAction.SubmitMessage(text)) },
                    onInterruptAndSubmit = { text -> onAction(AgentHomeAction.InterruptAndSubmitMessage(text)) },
                    onSteerQueuedMessage = { id -> onAction(AgentHomeAction.SteerQueuedMessage(id)) },
                    onRecallQueuedMessage = { id, draft -> onAction(AgentHomeAction.RecallQueuedMessage(id, draft)) },
                    onRemoveQueuedMessage = { id -> onAction(AgentHomeAction.RemoveQueuedMessage(id)) },
                    onStop = { onAction(AgentHomeAction.StopRun) },
                    onAttachImage = { uri -> onAction(AgentHomeAction.ImageAttached(uri)) },
                    onRemoveImage = { id -> onAction(AgentHomeAction.RemoveImage(id)) },
                    onAttachFiles = { uris -> onAction(AgentHomeAction.FilesAttached(uris)) },
                    onAttachFolder = { uri -> onAction(AgentHomeAction.FolderAttached(uri)) },
                    onAttachFilePath = { path -> onAction(AgentHomeAction.FilePathAttached(path)) },
                    onRemoveFileReference = { id -> onAction(AgentHomeAction.RemoveFileReference(id)) },
                    onEditMessage = { id -> onAction(AgentHomeAction.EditMessage(id)) },
                    onCancelMessageEdit = { onAction(AgentHomeAction.CancelMessageEdit) },
                    onQuoteMessage = { id, role, text -> onAction(AgentHomeAction.QuoteMessage(id, role, text)) },
                    onClearQuotedMessage = { onAction(AgentHomeAction.ClearQuotedMessage) },
                    onDeleteMessage = { id -> onAction(AgentHomeAction.DeleteMessage(id)) },
                    onRegenerateMessage = { id -> onAction(AgentHomeAction.RegenerateMessage(id)) },
                    onBranchMessage = { id ->
                        conversationKey?.let { onAction(AgentHomeAction.BranchConversation(it, id)) }
                    },
                    onSelectReplyCandidate = { id, index -> onAction(AgentHomeAction.SelectReplyCandidate(id, index)) },
                    onSuggestionClick = { prompt ->
                        onAction(AgentHomeAction.SubmitMessage(prompt))
                    },
                    onSuggestionPrefill = { prompt ->
                        onAction(AgentHomeAction.PrefillDraft(prompt))
                    },
                    onOpenSuggestionSettings = {
                        onAction(AgentHomeAction.OpenAppearanceSettings)
                    },
                    onOpenTokenUsageDashboard = {
                        onAction(AgentHomeAction.OpenTokenUsageDashboard)
                    },
                    onRunTraceClick = { onAction(AgentHomeAction.ExpandRunTrace) },
                    onOpenBrowser = { onAction(AgentHomeAction.OpenBrowser) },
                    onBrowserCompanionVisibilityChanged = onBrowserCompanionVisibilityChanged,
                    hasEarlierMessages = state.hasEarlierMessages,
                    messageStartIndex = state.messageStartIndex,
                    historyLoadState = historyLoadState,
                    onLoadEarlierMessages = { onAction(AgentHomeAction.LoadEarlierMessages) },
                    onHistoryViewportChanged = { onAction(AgentHomeAction.HistoryViewportChanged(it)) },
                    isDrawerOpen = isDrawerOpen,
                    emptyContent = emptyContent,
                    inputPlaceholderOverride = inputPlaceholderOverride,
                    taskInsuranceBanner = {
                        TaskInsuranceBanner(
                            conversationId = conversationKey,
                            isStreaming = state.isStreaming,
                            onContinue = { prompt ->
                                onAction(AgentHomeAction.SubmitMessage(prompt))
                            },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // 本会话实时统计随消息推进，喂给胶囊与账本取大，运行中数字实时更新。
                val liveSessionStats = remember(state.messages) {
                    deriveSessionStatsSummary(state.messages)
                }
                // 流式实时估算（2.0.6）：思考/正文/工具参数字符加权，按 32 字符分桶节流刷新不跳动。
                val streamingTexts = if (state.isStreaming) {
                    state.messages.flatMap { message ->
                        when (message) {
                            is io.github.mangi.eta.ui.model.AgentMessageUi ->
                                if (message.isStreaming) listOf(message.content) else emptyList()
                            is io.github.mangi.eta.ui.model.ThinkingMessageUi ->
                                if (message.isStreaming) listOf(message.content) else emptyList()
                            is io.github.mangi.eta.ui.model.ToolActivityMessageUi ->
                                if (message.status == io.github.mangi.eta.ui.model.ToolActivityStatusUi.Running) {
                                    listOf(message.argumentsSummary, message.command.orEmpty())
                                } else {
                                    emptyList()
                                }
                            else -> emptyList()
                        }
                    }
                } else {
                    emptyList()
                }
                val streamingCharBucket = streamingTexts.sumOf { it.length } / 32
                val streamingEstimatedTokens = remember(streamingCharBucket, state.isStreaming) {
                    if (state.isStreaming) {
                        io.github.mangi.eta.data.repository.LiveTokenEstimator.estimateAll(streamingTexts)
                    } else {
                        0L
                    }
                }
                BalanceCapsuleOverlay(
                    conversationId = conversationKey,
                    selectedModel = modelPickerState.selectedModel,
                    isStreaming = state.isStreaming,
                    liveSessionInputTokens = (
                        liveSessionStats.promptTokens +
                            liveSessionStats.compactionPromptTokens +
                            liveSessionStats.subagentPromptTokens
                        ).toLong(),
                    liveSessionOutputTokens = (
                        liveSessionStats.outputTokens +
                            liveSessionStats.compactionOutputTokens +
                            liveSessionStats.subagentOutputTokens
                        ).toLong(),
                    streamingEstimatedTokens = streamingEstimatedTokens,
                    topInset = topInset,
                )
                // 玩偶动画覆盖层（2.1.0）：顶部中间指定位置，状态跟随真实工作状态，
                // 不参与布局、不拦截触摸，其他界面不动。「Next 形象」开关
                // （外观与主题，默认开）关闭时整层不挂载、不播放视频。
                if (LocalAppearanceSettings.current.dollEnabled) DollOverlay(
                    messages = state.messages,
                    isStreaming = state.isStreaming,
                    displayName = state.roleplay?.characterName
                        ?: state.conversationCharacterName
                        ?: "Next",
                    visible = !isDrawerOpen,
                    topInset = topInset,
                )
                }
            }
        }
    }
}
