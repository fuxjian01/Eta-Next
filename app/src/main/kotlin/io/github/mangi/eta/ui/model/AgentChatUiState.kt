package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.ToolCallDetail
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.roleplay.RoleplayBinding
import io.github.mangi.eta.agent.roleplay.RoleplayMessageState
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.ui.components.RoleplayChatUi

@Immutable
internal data class AgentChatUiState(
    val messages: List<AgentChatMessageUi>,
    val history: List<AgentModelClient.ConversationMessage> = emptyList(),
    // 完整脱敏历史独立于模型投影；摘要替换 history 时不覆盖 journal。
    val journal: List<AgentModelClient.ConversationMessage> = emptyList(),
    val input: String,
    val isStreaming: Boolean,
    val isCompacting: Boolean = false,
    val thinkingEnabled: Boolean,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.fromLegacy(thinkingEnabled),
    val availableReasoningEfforts: List<ReasoningEffort> = emptyList(),
    val pendingImages: List<PendingImageUi> = emptyList(),
    val pendingFileReferences: List<PendingFileReferenceUi> = emptyList(),
    val queuedMessages: List<QueuedMessageUi> = emptyList(),
    val inputSyncVersion: Int = 0,
    val focusInputOnSync: Boolean = true,
    val appliedRuntimeRunIds: List<String> = emptyList(),
    val messageEdit: MessageEditUiState? = null,
    val quotedMessage: QuotedMessageUi? = null,
    val roleplay: RoleplayBinding? = null,
    val roleplayMessages: RoleplayMessageState = RoleplayMessageState(),
    /** 窗口外但参与正文修订的同批消息原文；仅按需加载，不写入会话元数据。 */
    val roleplayOriginalContents: Map<String, String> = emptyMap(),
    /** 会话最近一次发送使用的本地 Model.id；null 表示尚未绑定，跟随默认模型。 */
    val modelId: String? = null,
    /** 未打开的会话仅保留侧栏预览，不能把占位状态写回消息和上下文。 */
    val isConversationLoaded: Boolean = true,
    /** 当前展示窗口首条消息的持久化 sort_index，保存只更新这一位置之后的后缀。 */
    val messageStartIndex: Int = 0,
    val hasEarlierMessages: Boolean = false,
    val conversationCharacterId: String? = null,
    val conversationCharacterName: String? = null,
    val conversationCharacterAvatarPath: String? = null,
) {
    val canCompactContext: Boolean get() = !isStreaming && messageEdit == null && history.any {
        !it.contextSummary && (it.role == "assistant" || it.role == "tool")
    }
}

@Immutable
sealed interface AgentChatMessageUi {
    val id: String
}

@Immutable
data class UserMessageUi(
    override val id: String,
    val content: String,
    val images: List<String> = emptyList(),
    val isEdited: Boolean = false,
    val createdAt: Long = 0L,
    /** 运行中插话的采纳状态；普通消息为 [SteeringMessageState.NONE]。不落库，历史插话按 id 识别为已采纳。 */
    val steeringState: SteeringMessageState = SteeringMessageState.NONE,
) : AgentChatMessageUi

/** 插话气泡状态：运行时已收到（下一模型回合注入）→ 已注入模型回合采纳。 */
enum class SteeringMessageState {
    NONE,
    RECEIVED,
    ADOPTED,
}

@Immutable
data class MessageSourceUi(
    val url: String,
    val title: String = "",
)

@Immutable
data class AgentMessageUi(
    override val id: String,
    val content: String,
    val isStreaming: Boolean = false,
    val renderMarkdown: Boolean = true,
    val usage: TokenUsageUi? = null,
    val characterEditable: Boolean = false,
    val candidateCount: Int = 1,
    val selectedCandidate: Int = 0,
    val sources: List<MessageSourceUi> = emptyList(),
    val createdAt: Long = 0L,
) : AgentChatMessageUi

enum class SystemNoticeCode(val wireValue: String) {
    Stopped("stopped"),
    EmptyResult("empty_result"),
    RuntimeFailed("runtime_failed"),
    ModelRetry("model_retry"),
    ContextCompaction("context_compaction"),
    Interrupted("interrupted");

    companion object {
        fun fromWireValue(value: String): SystemNoticeCode? = entries.firstOrNull {
            it.wireValue == value
        }
    }
}

/** 上下文压缩的持久化终态；与运行期 [SystemNoticeMessageUi.running] 正交。 */
enum class CompactionOutcome(val wireValue: String) {
    Succeeded("succeeded"),
    Failed("failed");

    companion object {
        fun fromWireValue(value: String?): CompactionOutcome? = entries.firstOrNull {
            it.wireValue == value
        }
    }
}

/** Eta 自己生成的消息只保存稳定状态码，展示时再按当前语言解析。 */
@Immutable
data class SystemNoticeMessageUi(
    override val id: String,
    val code: SystemNoticeCode,
    val detail: String? = null,
    val contextTokens: Int? = null,
    /** 仅运行期存在的进行中标记，不随消息持久化；恢复的历史通知始终视为已结束。 */
    val running: Boolean = false,
    val usage: TokenUsageUi? = null,
    val archiveId: String = "",
    val tokensBefore: Int? = null,
    val summaryText: String? = null,
    val coveredUserTurns: Int? = null,
    val compactionOutcome: CompactionOutcome? = null,
) : AgentChatMessageUi

@Immutable
data class TokenUsageUi(
    val contextTokens: Int? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val cachedTokens: Int? = null,
    val cacheWriteTokens: Int? = null,
    val requestKind: String? = null,
    val stepCount: Int? = null,
    val llmMs: Long? = null,
    val toolMs: Long? = null,
    val ttftMs: Long? = null,
    val ttftSteps: Int? = null,
    val decodeMs: Long? = null,
    val decodeTokens: Int? = null,
) {
    val isEmpty: Boolean
        get() = contextTokens == null &&
            inputTokens == null &&
            outputTokens == null &&
            reasoningTokens == null &&
            cachedTokens == null &&
            cacheWriteTokens == null &&
            stepCount == null &&
            llmMs == null &&
            toolMs == null &&
            ttftMs == null &&
            ttftSteps == null &&
            decodeMs == null &&
            decodeTokens == null

    val hasPerformanceStats: Boolean
        get() = (llmMs != null && llmMs > 0L) ||
            (toolMs != null && toolMs > 0L) ||
            (ttftMs != null && (ttftSteps ?: 1) > 0) ||
            (decodeMs != null && decodeMs > 0L && (decodeTokens ?: outputTokens ?: 0) > 0)
}

@Immutable
data class ThinkingMessageUi(
    override val id: String,
    val content: String,
    val isStreaming: Boolean,
    val elapsedSeconds: Int? = null,
    val collapsed: Boolean = false,
) : AgentChatMessageUi {
    /** 仅在流式进行中或存在非空白内容时视为可见思考，统一过滤空壳历史记录。 */
    val isVisible: Boolean
        get() = isStreaming || content.isNotBlank()
}

/**
 * 首页的 Run trace 入口卡片：展示 Agent 当前可调用的能力分组。
 */
@Immutable
data class RunTraceMessageUi(
    override val id: String,
    val capabilities: List<CapabilityUi>,
) : AgentChatMessageUi

@Immutable
data class CapabilityUi(
    val title: String,
    val items: List<String>,
)

/**
 * 工具调用摘要：出现在消息流中，显示当前/最近一步调用了哪些工具。
 */
@Immutable
data class ToolSummaryMessageUi(
    override val id: String,
    val tools: List<String>,
) : AgentChatMessageUi

@Immutable
data class ToolActivityMessageUi(
    override val id: String,
    val toolName: String,
    val status: ToolActivityStatusUi,
    val argumentsSummary: String,
    val command: String? = null,
    val resultSummary: String? = null,
    val imageCount: Int = 0,
    /** 脱敏限长后的完整输入/输出/错误/耗时；旧历史记录为 null。 */
    val detail: ToolCallDetail? = null,
) : AgentChatMessageUi

enum class ToolActivityStatusUi {
    Running,
    Success,
    Failed,
    Unknown,
    /** 因用户插话转向被跳过、未执行：不是失败，任务线灰色展示且不计入失败数。 */
    Skipped,
}

/**
 * 建议语 chip 行。
 */
@Immutable
data class SuggestionChipsMessageUi(
    override val id: String,
    val prompts: List<String>,
) : AgentChatMessageUi

@Immutable
data class PendingImageUi(
    val id: String,
    val uri: String,
    val dataUrl: String,
    val mimeType: String,
)

@Immutable
data class PendingFileReferenceUi(
    val id: String,
    val reference: AgentFileReference,
)

/**
 * 排队/插话条目状态：
 * - [QUEUED]：等当前 Run 结束后按 FIFO 作为新一轮发送（长按发送、带图插话、插话被拒退回）。
 * - [STEER_SENDING]：插话已提交运行时 IPC、等待接纳确认；期间不可撤回/删除，避免运行时已采纳而界面丢失。
 *   接纳后条目移除并转为消息流中的插话气泡（已收到→已采纳），拒绝则退回 [QUEUED] 队首。
 */
enum class QueuedMessageStatus {
    QUEUED,
    STEER_SENDING,
}

@Immutable
internal data class QueuedMessageUi(
    val id: String,
    val content: String,
    val pendingImages: List<PendingImageUi> = emptyList(),
    val pendingFileReferences: List<PendingFileReferenceUi> = emptyList(),
    val status: QueuedMessageStatus = QueuedMessageStatus.QUEUED,
) {
    /** 兼容旧命名：正在向运行中 Run 插话（不中断当前工具，下一模型回合注入）。 */
    val immediateInterrupt: Boolean get() = status == QueuedMessageStatus.STEER_SENDING
}

@Immutable
data class MessageEditUiState(
    val targetMessageId: String,
    val previousInput: String,
    val previousImages: List<PendingImageUi>,
    val previousFileReferences: List<PendingFileReferenceUi>,
    val hasLaterTurns: Boolean,
    val preserveFollowingMessages: Boolean = false,
)

@Immutable
internal data class QuotedMessageUi(
    val messageId: String,
    val role: String,
    val content: String,
    val preview: String,
)

/** 角色对话在界面上的身份投影；普通对话返回 null。 */
internal fun AgentChatHomeUiState.roleplayChatUi(): RoleplayChatUi? = roleplay?.let {
    RoleplayChatUi(characterName = it.characterName, avatarPath = it.avatarPath, userName = it.userName)
}
