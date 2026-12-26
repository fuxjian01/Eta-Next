package io.github.mangi.eta.ui.components.pane

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.JoinLeft
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.SportsBar
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.mangi.eta.ui.components.coui.CouiSettingsIcons
import io.github.mangi.eta.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.SecurityStatus

/**
 * 侧栏常用工具（1.5.3 三列九宫格）：原固定四项（模型/技能/角色/定时任务）
 * 与自定义项统一成一份最多 9 个的清单，一行 3 个、共 3 行，区域高度固定。
 * 图标与设置页对应项同源（1.5.4）：显式颜色的入口直接引用共享定义
 * CouiSettingsIcons（设置页行/宫格引用同一份），定制图标（记忆地图球体、
 * 悬浮球）走 [PaneQuickCustomIcon] 渲染共享组件，不在此自创图标/颜色；
 * 其余 color=null，由 CouiIconTile 按设置页同一色板（couiIconTileColor）
 * 散列取色。存的是选项 id，跳转走 AppRoute，存量 id 失效时自动忽略。
 */

/** 设置页定制绘制图标（非 ImageVector）：侧栏渲染共享组件，与设置页逐像素同款。 */
internal enum class PaneQuickCustomIcon { MemoryMap, FloatingBall }
internal data class PaneQuickCardOption(
    val id: String,
    val title: String,
    val icon: ImageVector,
    val color: Color? = null,
    val route: AppRoute,
    val customIcon: PaneQuickCustomIcon? = null,
)

internal object PaneQuickCards {
    const val MAX_CARDS = 6

    /** 默认六项（用户定版顺序）：模型/角色/记忆地图/技能/记忆/All-in。
     *  首次/旧数据迁移时作为默认清单，之后可在编辑页增删拖动；已保存的自定义顺序不覆盖。 */
    val DEFAULT_IDS: List<String> = listOf(
        "models", "characters", "memory_map", "skills", "memory", "allin",
    )

    private const val PREFS = "pane_quick_cards"

    /** 1.5.2 及以前：只存自定义项（最多 8 个），固定四项不入存储。 */
    private const val KEY_LEGACY = "ids"

    /** 1.5.3 起：存统一清单（含原固定四项，最多 9 个）；键存在即以它为准，
     *  用户删掉默认项后不会被旧数据或默认值重新加回。 */
    private const val KEY = "ids_v2"

    val options: List<PaneQuickCardOption> = listOf(
        PaneQuickCardOption("models", "模型供应商", CouiSettingsIcons.Models.icon, CouiSettingsIcons.Models.color, AppRoute.ModelProviders),
        PaneQuickCardOption("skills", "技能", CouiSettingsIcons.Skills.icon, CouiSettingsIcons.Skills.color, AppRoute.Skills),
        // 角色与设置页角色扮演行同图标同色（共享定义，1.5.5 统一）。
        PaneQuickCardOption("characters", "角色", CouiSettingsIcons.Roleplay.icon, CouiSettingsIcons.Roleplay.color, AppRoute.Characters),
        PaneQuickCardOption("scheduled", "定时任务", Icons.Rounded.Schedule, null, AppRoute.ScheduledTasks),
        PaneQuickCardOption("conditional", "条件工作流", CouiSettingsIcons.Conditional.icon, CouiSettingsIcons.Conditional.color, AppRoute.ConditionalWorkflows),
        PaneQuickCardOption("patrol", "主动巡检", Icons.Rounded.Notifications, null, AppRoute.PatrolSettings),
        PaneQuickCardOption("allin", "All-in 网关", Icons.Rounded.Hub, null, AppRoute.AllInSettings),
        PaneQuickCardOption("token_usage", "Token 使用明细", Icons.Rounded.BarChart, null, AppRoute.TokenUsage),
        PaneQuickCardOption("memory", "记忆", Icons.AutoMirrored.Rounded.MenuBook, null, AppRoute.Memory),
        // 记忆地图：设置页定制球体图标，侧栏渲染同一共享组件。
        PaneQuickCardOption("memory_map", "记忆地图", CouiSettingsIcons.MemoryMap.icon, CouiSettingsIcons.MemoryMap.color, AppRoute.MemoryMap, PaneQuickCustomIcon.MemoryMap),
        PaneQuickCardOption("mcp", "MCP 服务器", CouiSettingsIcons.Mcp.icon, CouiSettingsIcons.Mcp.color, AppRoute.McpServers),
        PaneQuickCardOption("plugins", "连接器与插件", Icons.Rounded.Extension, null, AppRoute.Plugins),
        PaneQuickCardOption("subagents", "子代理", Icons.Rounded.JoinLeft, null, AppRoute.Subagents),
        PaneQuickCardOption("image_gen", "AI 生图", Icons.Rounded.Image, null, AppRoute.ImageGenSettings),
        PaneQuickCardOption("multimodal", "多模态", Icons.Rounded.PermMedia, null, AppRoute.MultimodalSettings),
        PaneQuickCardOption("speech", "语音", Icons.Rounded.Mic, null, AppRoute.SpeechSettings),
        PaneQuickCardOption("appearance", "外观与主题", Icons.Rounded.Palette, null, AppRoute.AppearanceSettings),
        // 悬浮球：设置页定制球体图标，侧栏渲染同一共享组件（声明图标仅作兜底）。
        PaneQuickCardOption("overlay", "悬浮球", Icons.Rounded.PictureInPictureAlt, null, AppRoute.OverlaySettings, PaneQuickCustomIcon.FloatingBall),
        PaneQuickCardOption("commander", "分工模式", Icons.Rounded.Groups, null, AppRoute.CommanderMode),
        PaneQuickCardOption("roleplay", "角色扮演", CouiSettingsIcons.Roleplay.icon, CouiSettingsIcons.Roleplay.color, AppRoute.RoleplaySettings),
        PaneQuickCardOption("linux", "Linux 工具环境", Icons.Rounded.Inventory2, null, AppRoute.LinuxEnvironment),
        PaneQuickCardOption("workspace", "工作区", Icons.Rounded.Code, null, AppRoute.Workspace),
        PaneQuickCardOption("backup", "数据备份", Icons.Rounded.Description, null, AppRoute.DataBackup),
        // 设置页权限健康行：MiuixIcons.Glass.SecurityStatus。
        PaneQuickCardOption("permissions", "权限", MiuixIcons.Glass.SecurityStatus, null, AppRoute.Permissions),
        PaneQuickCardOption("feature_overview", "功能总览", Icons.Rounded.Apps, null, AppRoute.FeatureOverview),
        PaneQuickCardOption("doctor", "自检诊断", Icons.Rounded.BugReport, null, AppRoute.SelfHelpDoctor),
        PaneQuickCardOption("tools", "工具", Icons.Rounded.Dashboard, null, AppRoute.Tools),
        PaneQuickCardOption("web_tools", "搜索设置", Icons.Rounded.TravelExplore, null, AppRoute.WebToolsSettings),
        PaneQuickCardOption("history", "生成图库", Icons.Rounded.History, null, AppRoute.ImageGenGallery),
        PaneQuickCardOption("settings", "设置", Icons.Rounded.Settings, null, AppRoute.Settings),
    )

    fun option(id: String): PaneQuickCardOption? = options.firstOrNull { it.id == id }

    private fun sanitize(ids: List<String>): List<String> =
        ids.map { it.trim() }
            .filter { option(it) != null }
            .distinct()
            .take(MAX_CARDS)

    fun loadIds(context: Context): List<String> {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY)) {
            // 新格式：统一清单原样读（可为空，用户删光不回填默认值）。
            return sanitize(prefs.getString(KEY, "").orEmpty().split(","))
        }
        // 旧数据兼容：旧存储只有自定义项，固定四项补在前面去重截断到 9；
        // 从未自定义过（旧键为空）则只显示默认四项。
        val legacy = sanitize(prefs.getString(KEY_LEGACY, "").orEmpty().split(","))
        return sanitize(DEFAULT_IDS + legacy)
    }

    fun saveIds(context: Context, ids: List<String>) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, sanitize(ids).joinToString(","))
            .apply()
    }
}
