package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable

@Immutable
data class ConversationPaneUiState(
    val conversations: List<ConversationSummaryUi>,
    val selectedConversationId: String?,
    val searchQuery: String,
    val projects: List<ProjectSummaryUi> = emptyList(),
    val activeProjectId: String? = null,
)

@Immutable
data class ProjectSummaryUi(
    val id: String,
    val name: String,
    val workingDirLabel: String? = null,
    val hasInstructions: Boolean = false,
    val conversationCount: Int = 0,
)

@Immutable
data class ConversationSummaryUi(
    val id: String,
    val title: String,
    val preview: String,
    val timeLabel: String,
    val updatedAtMillis: Long = 0L,
    val mode: ConversationModeUi,
    val isPinned: Boolean = false,
    val isActiveRun: Boolean = false,
    val runStatus: String? = null,
    val characterName: String? = null,
    val characterAvatarPath: String? = null,
    val projectId: String? = null,
    val projectName: String? = null,
)

/**
 * 引用对话的解析索引项：以 conversationId 为键保存当前标题等展示信息。
 * 草稿/消息正文里只存协议标记（标题 + id），展示时按 id 查这里，
 * 因此改名后显示新标题、重名互不串扰、查不到即视为已删除。
 */
@Immutable
data class ConversationReferenceInfo(
    val id: String,
    val title: String,
    val updatedAtMillis: Long = 0L,
    val preview: String = "",
)

@Immutable
enum class ConversationModeUi {
    Chat,
    PhoneAgent,
    Terminal,
    Automation,
}
