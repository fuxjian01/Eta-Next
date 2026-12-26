package io.github.mangi.eta.ui.navigation

import kotlinx.serialization.Serializable
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import top.yukonga.miuix.kmp.nav.core.NavKey

@Serializable
sealed interface AppRoute : NavKey {
    @Serializable
    data object Home : AppRoute

    @Serializable
    data class Browser(val sessionKey: String = BrowserSessionRegistry.MANUAL_SESSION_KEY) : AppRoute

    @Serializable
    data object Terminal : AppRoute

    @Serializable
    data object Tools : AppRoute

    @Serializable
    data object WebToolsSettings : AppRoute

    @Serializable
    data object ImageGenSettings : AppRoute

    @Serializable
    data object ImageGenGallery : AppRoute

    @Serializable
    data object Skills : AppRoute

    @Serializable
    data object Plugins : AppRoute

    /** 夸克网盘原生页（连接器页入口）。 */
    @Serializable
    data object QuarkDrive : AppRoute

    /** 分享链接直下网盘页（各网盘登录入口与免登录说明）。 */
    @Serializable
    data class CloudDrives(val provider: String = "") : AppRoute

    @Serializable
    data class PluginDetail(val pluginId: String) : AppRoute

    @Serializable
    data class PluginPanel(val pluginId: String, val panelId: String) : AppRoute

    @Serializable
    data object ScheduledTasks : AppRoute

    @Serializable
    data object ConditionalWorkflows : AppRoute

    @Serializable
    data object PatrolSettings : AppRoute

    @Serializable
    data object AllInSettings : AppRoute

    @Serializable
    data object AppInspectSettings : AppRoute

    @Serializable
    data object VirtualDisplaySettings : AppRoute

    @Serializable
    data class ScheduledTaskDetail(val taskId: String) : AppRoute

    @Serializable
    data class ScheduledTaskEditor(
        val taskId: String? = null,
        val presetId: String? = null,
    ) : AppRoute

    @Serializable
    data object Subagents : AppRoute

    @Serializable
    data object ConversationTitleSettings : AppRoute


    /** 角色扮演独立页：角色/世界书/正则/快捷消息四入口，设置主页点开直达。 */
    @Serializable
    data object RoleplaySettings : AppRoute

    @Serializable
    data object Characters : AppRoute

    @Serializable
    data class CharacterDetail(val characterId: String) : AppRoute

    @Serializable
    data class CharacterEditor(val characterId: String? = null) : AppRoute

    @Serializable
    data object CharacterPersona : AppRoute

    @Serializable
    data class CharacterMemory(val characterId: String) : AppRoute

    /** 独立世界书（Maple Code 移植）：条目按关键词触发后注入请求。 */
    @Serializable
    data object LoreBooks : AppRoute

    @Serializable
    data class LoreBookDetail(val bookId: String) : AppRoute

    @Serializable
    data class LoreEntryEditor(val bookId: String, val entryId: String? = null) : AppRoute

    @Serializable
    data object RegexRules : AppRoute

    @Serializable
    data object QuickMessages : AppRoute

    @Serializable
    data object Permissions : AppRoute

    @Serializable
    data object SystemEnhance : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data object AppearanceSettings : AppRoute

    @Serializable
    data object OverlaySettings : AppRoute

    @Serializable

    /** 破甲插件 1.0.8（dsh.purge）提示词库与技能包。 */
    @Serializable

    @Serializable
    data object CommanderMode : AppRoute

    @Serializable
    data object AppIconSettings : AppRoute

    @Serializable
    data object TokenUsage : AppRoute

    @Serializable
    data object SelfHelpDoctor : AppRoute

    @Serializable
    data object FeatureOverview : AppRoute

    @Serializable
    data object MultimodalSettings : AppRoute

    @Serializable
    data object SpeechSettings : AppRoute

    @Serializable
    data object SpeechRecognition : AppRoute

    @Serializable
    data object SpeechSynthesis : AppRoute

    @Serializable
    data object SpeechOss : AppRoute

    @Serializable
    data object DataBackup : AppRoute

    @Serializable
    data object Memory : AppRoute

    @Serializable
    data object MemoryMap : AppRoute

    @Serializable
    data object LinuxEnvironment : AppRoute

    @Serializable
    data object SharedFolders : AppRoute

    @Serializable
    data object Workspace : AppRoute

    /** Linux 文件；[openPath] 非空时进入后直接打开这个文件（例如从工作区跳来查看）。 */
    @Serializable
    data class LinuxFiles(val distribution: String, val openPath: String? = null) : AppRoute

    /** 某个依赖安装目标的真实安装日志。 */
    @Serializable
    data class InstallLog(val targetId: String) : AppRoute

    /** 自定义 Linux 工具：模型可调用的命令模板。 */
    @Serializable
    data object CustomLinuxTools : AppRoute

    @Serializable
    data object ModelProviders : AppRoute

    @Serializable
    data object CommunityCatalog : AppRoute

    @Serializable
    data class CommunityCatalogProvider(val catalogId: String) : AppRoute

    @Serializable
    data object McpServers : AppRoute

    @Serializable
    data class McpServerDetail(val serverId: String) : AppRoute

    @Serializable
    data class ModelProviderDetail(val providerId: String, val highlightModelId: String? = null) : AppRoute

    @Serializable
    data class ModelProviderNew(val providerType: NewProviderType) : AppRoute
}

@Serializable
enum class NewProviderType { OpenAiCompatible, Anthropic, Gemini }
