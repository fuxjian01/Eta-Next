package io.github.mangi.eta.ui.screens.settings

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.JoinLeft
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SportsBar
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.BuildConfig
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AccessibilityProtectionClient
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.CrashReportStore
import io.github.mangi.eta.data.model.ExternalLinkConfirmMode
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.data.model.ExternalLinkPreferences
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.state.EnhancementSettingsHistory
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.LanguagePreference
import io.github.mangi.eta.ui.components.CouiProgressiveBlurPage
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusBarTapToTopOverlay
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.FlatCircleIconButton
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.screens.terminal.linuxEnvironmentSummary
import io.github.mangi.eta.ui.screens.videogen.VideoGenSettingsHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.Icon
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import io.github.mangi.eta.ui.components.coui.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.SecurityStatus
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.ui.components.coui.CouiFloatingBallIcon
import io.github.mangi.eta.ui.components.coui.CouiLoopGuardIcon
import io.github.mangi.eta.ui.components.coui.CouiMemoryMapIcon
import io.github.mangi.eta.ui.components.coui.CouiToolProfileIcon
import io.github.mangi.eta.ui.components.coui.CouiSettingsIcons
import io.github.mangi.eta.ui.components.coui.CouiSpecIconTile
import io.github.mangi.eta.ui.components.coui.CouiIconColors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.rounded.Circle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Groups
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.StartupConversationMode
import io.github.mangi.eta.data.repository.AppearanceSettingsRepository
import androidx.compose.material.icons.rounded.PlayArrow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets

@Composable
private fun SettingsGroupCard(content: @Composable () -> Unit) {
    if (LocalChatShellMode.current == ChatShellMode.FlatMinimal) {
        FlatSettingsGroupCard(
            modifier = Modifier.padding(bottom = SettingsDimens.GroupBottom),
        ) {
            content()
        }
    } else {
        Card(
            modifier = Modifier
                .padding(horizontal = SettingsDimens.PageHorizontal)
                .padding(bottom = SettingsDimens.GroupBottom),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsSectionHeading(title: String) {
    if (LocalChatShellMode.current == ChatShellMode.FlatMinimal) {
        FlatSettingsSectionHeader(title = title)
    } else {
        SmallTitle(title)
    }
}

private data class SettingsRowSpec(
    val searchTexts: List<String?>,
    val content: @Composable () -> Unit,
)

private data class SettingsSectionSpec(
    val key: String,
    val title: String,
    // 旧分组名等别名：改名/归类后按旧说法搜索仍能命中整组。
    val searchAliases: List<String> = emptyList(),
    val rows: List<SettingsRowSpec>,
)

private fun matchesSettingsQuery(query: String, texts: List<String?>): Boolean {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return true
    return texts.any { !it.isNullOrBlank() && it.contains(trimmed, ignoreCase = true) }
}

@Composable
private fun SettingsIcon(
    icon: ImageVector,
    enabled: Boolean = true,
    showBadge: Boolean = false,
    color: Color? = null,
) {
    SettingsIconTile(icon = icon, color = color, enabled = enabled, showBadge = showBadge)
}


/** 悬浮球设置图标：与侧栏常用工具共用共享定义（CouiSettingsKit），改一处两处同步。 */
@Composable
private fun FloatingBallSettingsIcon() = CouiFloatingBallIcon()


/** 记忆地图设置图标：与侧栏常用工具共用共享定义（CouiSettingsKit），改一处两处同步。 */
@Composable
private fun MemoryMapSettingsIcon(endPadding: androidx.compose.ui.unit.Dp = 12.dp) =
    CouiMemoryMapIcon(endPadding = endPadding)

/** COUI 右侧当前值文字（值 + 箭头形态，箭头由 ArrowPreference 绘制）。 */
@Composable
private fun SettingsRowValue(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = 1,
    )
}

private data class SettingsSystemStatus(
    val accessibilityGranted: Boolean = false,
    val accessibilityProtectionEnabled: Boolean = false,
)

@Volatile
private var cachedSettingsSystemStatus: SettingsSystemStatus? = null


/**
 * COUI 首页顶部状态卡：当前供应商/模型 + 本地状态点，点按直达当前供应商配置页。
 * 只读已有本地状态，不查余额/用量（用量状态条已删，不在此恢复其数据链）。
 */
@Composable
private fun SettingsStatusCard(
    providerSummary: String,
    enabledProviderCount: Int,
    accessibilityEnabled: Boolean,
    frameworkConnected: Boolean,
    hasProvider: Boolean,
    onClick: () -> Unit,
) {
    val isFlat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val palette = rememberFlatChatPalette()
    val shape = RoundedCornerShape(SettingsDimens.CardRadius)
    val primary = MiuixTheme.colorScheme.primary
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = MotionTokens.standard(),
        label = "settings_status_card_press",
    )
    val titleColor = if (isFlat) palette.textPrimary else MiuixTheme.colorScheme.onBackground
    val subColor = if (isFlat) palette.textSecondary else MiuixTheme.colorScheme.onSurfaceVariantSummary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsDimens.PageHorizontal)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            // 背景纯色：取原渐变左端色，不再渐变。
            .background(primary.copy(alpha = 0.16f), shape)
            .then(
                if (isFlat) {
                    Modifier.background(palette.surfaceElevated.copy(alpha = 0.55f), shape)
                        .border(0.5.dp, palette.borderSubtle, shape)
                } else {
                    Modifier
                },
            )
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        // 全部文字居中：标题与状态行都以卡片中心对齐，箭头悬浮右端不占位。
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (!hasProvider) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.error, CircleShape),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = providerSummary,
                    style = MiuixTheme.textStyles.title4.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = titleColor,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(
                    14.dp,
                    Alignment.CenterHorizontally,
                ),
            ) {
                SettingsStatusDot(
                    label = "已启用供应商 $enabledProviderCount 个",
                    active = enabledProviderCount > 0,
                    labelColor = subColor,
                )
                SettingsStatusDot(
                    label = if (accessibilityEnabled) "无障碍已开" else "无障碍未开",
                    active = accessibilityEnabled,
                    labelColor = subColor,
                )
                SettingsStatusDot(
                    label = if (frameworkConnected) "框架已连接" else "框架未连接",
                    active = frameworkConnected,
                    labelColor = subColor,
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(20.dp),
            tint = subColor,
        )
    }
}

@Composable
private fun SettingsStatusDot(label: String, active: Boolean, labelColor: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(
                    if (active) CouiIconColors.Green else labelColor.copy(alpha = 0.45f),
                    CircleShape,
                ),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp),
            color = labelColor,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
/** COUI 常用入口宫格单卡：彩色图标块 + 名称 + 一行状态，按压缩放缓慢平滑；长按换功能。 */
@Composable
private fun SettingsEntranceCard(
    title: String,
    status: String,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    customIcon: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val isFlat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val palette = rememberFlatChatPalette()
    val shape = RoundedCornerShape(20.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // 固定显示直接在位（2.1.8）：无入场动画（侧栏卡入场动画保留）；
    // 不再长按拖动排序，长按恢复为换功能；按住时提起阴影保留余额胶囊同款同参数。
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = if (pressed) {
            MotionTokens.cardPress()
        } else {
            MotionTokens.cardRelease()
        },
        label = "settings_entrance_press",
    )
    val pressSinkPx = with(LocalDensity.current) { 2.dp.toPx() }
    Column(
        modifier = modifier
            .graphicsLayer {
                outsets = balanceCapsuleShadowOutsets()
                scaleX = scale; scaleY = scale
                translationY = if (pressed) pressSinkPx else 0f
            }
            // 阴影统一（2.1.8 定版）：按住提起时余额胶囊同款同参数原样，不用图层投影，
            // outsets 外扩防阴影被图层裁出边角。
            .then(
                if (pressed) {
                    Modifier.balanceCapsuleDropShadow(cornerRadius = 20.dp, elevationDp = 6f)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .then(
                if (isFlat) {
                    Modifier.background(palette.surfaceElevated, shape)
                        .border(0.5.dp, palette.borderSubtle, shape)
                } else {
                    Modifier.background(
                        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                        shape,
                    )
                },
            )
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(16.dp),
    ) {
        if (customIcon != null) customIcon() else SettingsIconTile(icon = icon, color = color, endPadding = 0.dp)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = MiuixTheme.textStyles.body1.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = if (isFlat) palette.textPrimary else MiuixTheme.colorScheme.onBackground,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = status,
            style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp),
            color = if (isFlat) palette.textSecondary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
        )
    }
}

/** 宫格可自定义项（1.7.6）：设置项任意功能，长按宫格卡换一项，持久化。 */
private data class EntranceItem(
    val id: String,
    val title: String,
    val status: String,
    val icon: ImageVector,
    val color: Color,
    val route: AppRoute,
)

private fun entranceCatalog(enabledProviderCount: Int): List<EntranceItem> = listOf(
    EntranceItem("models", "模型供应商", "已启用 $enabledProviderCount 个供应商",
        CouiSettingsIcons.Models.icon, CouiSettingsIcons.Models.color ?: CouiIconColors.Blue,
        AppRoute.ModelProviders),
    EntranceItem("skills", "技能", "技能包与市场",
        CouiSettingsIcons.Skills.icon, CouiSettingsIcons.Skills.color ?: CouiIconColors.Green,
        AppRoute.Skills),
    EntranceItem("mcp", "MCP 服务器", "服务器与健康诊断",
        CouiSettingsIcons.Mcp.icon, CouiSettingsIcons.Mcp.color ?: CouiIconColors.Purple,
        AppRoute.McpServers),
    EntranceItem("memory_map", "记忆地图", "对话与记忆要点球体",
        CouiSettingsIcons.MemoryMap.icon, CouiSettingsIcons.MemoryMap.color ?: CouiIconColors.Teal,
        AppRoute.MemoryMap),
    EntranceItem("memory", "记忆", "查看和整理长期记忆",
        Icons.AutoMirrored.Rounded.MenuBook, CouiIconColors.Teal, AppRoute.Memory),
    EntranceItem("plugins", "连接器与插件", "网盘与插件管理",
        Icons.Rounded.Extension, CouiIconColors.Orange, AppRoute.Plugins),
    EntranceItem("allin", "All-in 网关", "本地网关与积分签到",
        Icons.Rounded.Hub, CouiIconColors.Blue, AppRoute.AllInSettings),
    EntranceItem("inspect", "应用运行时透视", "只读查看应用界面结构",
        Icons.Rounded.Notifications, CouiIconColors.Teal, AppRoute.AppInspectSettings),
    EntranceItem("appearance", "外观与主题", "主题、壁纸与界面缩放",
        Icons.Rounded.Palette, CouiIconColors.Pink, AppRoute.AppearanceSettings),
    EntranceItem("overlay", "悬浮球", "任务胶囊与虚拟屏显示",
        Icons.Rounded.PictureInPictureAlt, CouiIconColors.Blue, AppRoute.OverlaySettings),
    EntranceItem("tools", "工具列表", "开关 Agent 可用工具",
        Icons.Rounded.Dashboard, CouiIconColors.Brown, AppRoute.Tools),
    EntranceItem("web_tools", "网页搜索与读取", "网页搜索与读取设置",
        Icons.Rounded.TravelExplore, CouiIconColors.Teal, AppRoute.WebToolsSettings),
    EntranceItem("linux", "Linux 工具环境", "手机里的 Linux 工具",
        Icons.Rounded.Inventory2, CouiIconColors.Green, AppRoute.LinuxEnvironment),
    EntranceItem("speech", "语音", "语音识别与朗读设置",
        Icons.Rounded.Mic, CouiIconColors.Orange, AppRoute.SpeechSettings),
    EntranceItem("roleplay", "角色扮演", "角色与世界书",
        CouiSettingsIcons.Roleplay.icon,
        CouiSettingsIcons.Roleplay.color ?: CouiIconColors.Purple,
        AppRoute.RoleplaySettings),
    EntranceItem("subagents", "子代理", "配置分工子代理",
        Icons.Rounded.JoinLeft, CouiIconColors.Blue, AppRoute.Subagents),
    EntranceItem("commander", "分工模式", "指挥官派发、工人执行",
        Icons.Rounded.Groups, CouiIconColors.Purple, AppRoute.CommanderMode),
    EntranceItem("scheduled", "定时任务", "定时自动执行任务",
        Icons.Rounded.Schedule, CouiIconColors.Orange, AppRoute.ScheduledTasks),
    EntranceItem("conditional", "条件工作流", "条件触发自动执行",
        CouiSettingsIcons.Conditional.icon,
        CouiSettingsIcons.Conditional.color ?: CouiIconColors.Brown,
        AppRoute.ConditionalWorkflows),
    EntranceItem("patrol", "主动巡检", "定期检查余额与异常",
        Icons.Rounded.Notifications, CouiIconColors.Green, AppRoute.PatrolSettings),
    EntranceItem("token", "Token 使用明细", "用量与预算",
        Icons.Rounded.BarChart, CouiIconColors.Blue, AppRoute.TokenUsage),
    EntranceItem("multimodal", "多模态", "看图、生图与生视频",
        Icons.Rounded.PermMedia, CouiIconColors.Pink, AppRoute.MultimodalSettings),
    EntranceItem("title", "自动生成对话标题", "自动生成对话标题",
        Icons.Rounded.AutoAwesome, CouiIconColors.Teal,
        AppRoute.ConversationTitleSettings),
    EntranceItem("backup", "数据备份", "备份或恢复全部数据",
        Icons.Rounded.Description, CouiIconColors.Brown, AppRoute.DataBackup),
    EntranceItem("permissions", "权限健康", "检查各项系统权限",
        MiuixIcons.Glass.SecurityStatus, CouiIconColors.Green, AppRoute.Permissions),
    EntranceItem("enhance", "Root 与系统增强", "可选增强功能开关",
        Icons.Rounded.Security, CouiIconColors.Purple, AppRoute.SystemEnhance),
    EntranceItem("features", "功能总览", "筛选并开关全部功能",
        Icons.Rounded.Apps, CouiIconColors.Blue, AppRoute.FeatureOverview),
    EntranceItem("doctor", "自助排障与急救", "一键检查并修复问题",
        Icons.Rounded.BugReport, CouiIconColors.Green, AppRoute.SelfHelpDoctor),
)

@Composable
private fun SettingsEntranceGrid(
    context: Context,
    enabledProviderCount: Int,
    onNavigate: (AppRoute) -> Unit,
) {
    val catalog = remember(enabledProviderCount) { entranceCatalog(enabledProviderCount) }
    val prefs = remember {
        context.getSharedPreferences("settings_entrance_grid", Context.MODE_PRIVATE)
    }
    var slots by remember {
        mutableStateOf(
            (0..3).map { index ->
                prefs.getString("slot_$index", null)
                    ?: listOf("models", "skills", "mcp", "memory_map")[index]
            },
        )
    }
    var pickingSlot by remember { mutableStateOf<Int?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsDimens.PageHorizontal),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "长按卡片更换功能",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        for (row in 0..1) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (col in 0..1) {
                    val index = row * 2 + col
                    val item = catalog.firstOrNull { it.id == slots[index] } ?: catalog[index]
                    SettingsEntranceCard(
                        title = item.title,
                        status = item.status,
                        icon = item.icon,
                        color = item.color,
                        modifier = Modifier.weight(1f),
                        customIcon = when (item.id) {
                            "memory_map" -> ({ MemoryMapSettingsIcon(endPadding = 0.dp) })
                            "overlay" -> ({ FloatingBallSettingsIcon() })
                            else -> null
                        },
                        onLongClick = { pickingSlot = index },
                        onClick = { onNavigate(item.route) },
                    )
                }
            }
        }
    }
    pickingSlot?.let { slot ->
        Dialog(onDismissRequest = { pickingSlot = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                    .balanceCapsuleDropShadow(cornerRadius = 24.dp, elevationDp = 6f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MiuixTheme.colorScheme.surface)
                    .padding(16.dp),
            ) {
                Text(
                    text = "选择宫格功能",
                    style = MiuixTheme.textStyles.title3,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .height(420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    catalog.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    // 与其他槽位重复时交换，避免两张一样。
                                    val next = slots.toMutableList()
                                    val dup = next.indexOf(item.id)
                                    if (dup >= 0 && dup != slot) next[dup] = next[slot]
                                    next[slot] = item.id
                                    slots = next
                                    prefs.edit().apply {
                                        next.forEachIndexed { i, id ->
                                            putString("slot_$i", id)
                                        }
                                    }.apply()
                                    pickingSlot = null
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.id == "overlay") FloatingBallSettingsIcon() else if (item.id == "memory_map") MemoryMapSettingsIcon() else SettingsIconTile(icon = item.icon, color = item.color)
                            Column {
                                Text(
                                    text = item.title,
                                    style = MiuixTheme.textStyles.body1,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = item.status,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme
                                        .onSurfaceVariantSummary,
                                )
                            }
                            if (slots[slot] == item.id) {
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    text = "当前",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 模块配置界面。
 *
 * 开关默认值由 [Prefs.Keys.BOOLEAN_DEFAULTS] 统一定义。Eta Runtime 自己消费的开关写入
 * App 本地配置；仅 Hook 消费的开关通过 RemotePreferences 提交到 LSPosed。
 */
@Composable
internal fun SettingsScreen(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPageContent(context = context, onNavigate = onNavigate, onBack = onBack)
}

@Composable
private fun SettingsPageContent(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val enhancementHistory = remember(context.applicationContext) { EnhancementSettingsHistory(context) }
    var hasConnectedFramework by remember { mutableStateOf(enhancementHistory.hasConnected) }

    // 无障碍状态走异步查询，避免首帧进入设置页时在主线程触发同步 Binder IPC。
    var systemStatus by remember {
        mutableStateOf(cachedSettingsSystemStatus ?: SettingsSystemStatus())
    }
    val accessibilityGranted = systemStatus.accessibilityGranted
    val accessibilityProtectionEnabled = systemStatus.accessibilityProtectionEnabled
    var accessibilityProtectionPending by remember { mutableStateOf(false) }

    // 关于组：版本信息与自助诊断（检查更新入口已删除，静默检查同步停用）。
    val appVersionName = BuildConfig.VERSION_NAME
    val appVersionSummary = BuildConfig.VERSION_NAME
    // Provider / Model 选中状态展示
    val initialProviders = remember { ProviderRepository.cachedProviders() }
    val initialProviderId = remember { RuntimeConfigRepository.cachedSelectedProviderId() }
    val initialModelId = remember { RuntimeConfigRepository.cachedSelectedModelId() }
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = initialProviders)
    val selectedProviderId by RuntimeConfigRepository.selectedProviderIdFlow()
        .collectAsStateWithLifecycle(initialValue = initialProviderId)
    val selectedModelId by RuntimeConfigRepository.selectedModelIdFlow()
        .collectAsStateWithLifecycle(initialValue = initialModelId)
    val selectedProvider = remember(providers, selectedProviderId) {
        providers.find { it.id == selectedProviderId }
    }
    val selectedModel = remember(selectedProvider, selectedModelId) {
        selectedProvider?.models?.find { it.id == selectedModelId }
    }
    val providerSummary = selectedProvider?.let { provider ->
        val providerDisplayName = BuiltinProviders.defaultNameRes(provider.id, provider.name)?.let { stringResource(it) } ?: provider.name
        "$providerDisplayName / ${selectedModel?.displayName ?: stringResource(R.string.settings_model_not_selected)}"
    } ?: stringResource(R.string.settings_not_configured)
    // 1.5.6：模型提供商行右侧只显示供应商名，不显示模型名称（状态卡仍显示供应商/模型）。
    val providerNameOnly = selectedProvider?.let { provider ->
        BuiltinProviders.defaultNameRes(provider.id, provider.name)?.let { stringResource(it) } ?: provider.name
    } ?: stringResource(R.string.settings_not_configured)

    // prefs 绑定到 XposedService：service 到达时切换到 RemotePreferences（跨进程提交到
    // LSPosed 数据库）；未就绪时保持 null，UI 禁止修改。
    var prefs by remember {
        mutableStateOf(Prefs.cachedRemotePreferencesForUi(EtaApp.serviceInstance))
    }
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    val pickerState = remember(providers, selectedProviderId, selectedModelId) {
        AgentModelPickerProjector.project(providers, selectedProviderId, selectedModelId)
    }
    val effectivePrimary = remember(providers, pickerState.selectedModel?.id) {
        providers.enabledModel(pickerState.selectedModel?.id)
    }
    val effectiveCapabilities = remember(effectivePrimary) {
        effectivePrimary?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
    }
    val effortOptions = remember(effectiveCapabilities) {
        effectiveCapabilities?.selectableEfforts
            ?.filter { it != ReasoningEffort.OFF }
            .orEmpty()
    }
    val providerDefaultLabel = stringResource(R.string.conversation_title_settings_reasoning_provider_default)
    val effortLabels = remember(effortOptions, providerDefaultLabel) {
        effortOptions.map { effort ->
            when (effort) {
                ReasoningEffort.DEFAULT -> providerDefaultLabel
                else -> effort.displayName
            }
        }
    }
    val defaultThinkingKey = Prefs.Keys.AGENT_THINKING_ENABLED
    val defaultThinkingFallback = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(defaultThinkingKey)
    var defaultThinkingEnabled by remember(agentPrefs) {
        mutableStateOf(
            agentPrefs?.getBoolean(defaultThinkingKey, defaultThinkingFallback)
                ?: enhancementHistory.checked(defaultThinkingKey, defaultThinkingFallback),
        )
    }
    var savedDefaultEffort by remember(agentPrefs) {
        mutableStateOf(Prefs.defaultReasoningEffort(agentPrefs))
    }
    DisposableEffect(agentPrefs) {
        val targetPrefs = agentPrefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, key ->
            when (key) {
                defaultThinkingKey -> {
                    defaultThinkingEnabled = changedPrefs.getBoolean(defaultThinkingKey, defaultThinkingFallback)
                }
                Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT -> {
                    savedDefaultEffort = Prefs.defaultReasoningEffort(changedPrefs)
                }
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val effectiveSelectedEffort = remember(effectiveCapabilities, savedDefaultEffort) {
        effectiveCapabilities?.normalize(savedDefaultEffort) ?: ReasoningEffort.DEFAULT
    }
    val selectedEffortIndex = remember(effortOptions, effectiveSelectedEffort) {
        effortOptions.indexOf(effectiveSelectedEffort).takeIf { it >= 0 } ?: 0
    }
    val onDefaultEffortSelect: (Int) -> Unit = { index ->
        val chosen = effortOptions.getOrNull(index)
        val targetPrefs = agentPrefs
        if (chosen != null && targetPrefs != null) {
            if (putStringSync(targetPrefs, Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT, chosen.wireValue)) {
                savedDefaultEffort = chosen
            } else {
                Toast.makeText(
                    context.applicationContext,
                    context.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val defaultEffortTitle = stringResource(R.string.settings_default_reasoning_effort)
    val defaultEffortUnsupported = stringResource(R.string.conversation_title_settings_reasoning_unsupported)
    val defaultEffortEnabled = agentPrefs != null && defaultThinkingEnabled && effortOptions.size > 1
    val lifecycleOwner = LocalLifecycleOwner.current
    val refreshSystemStatuses: () -> Unit = {
        coroutineScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                SettingsSystemStatus(
                    accessibilityGranted = isAgentAccessibilityEnabled(context),
                    accessibilityProtectionEnabled = AccessibilityProtectionClient.isEnabled(context),
                )
            }
            cachedSettingsSystemStatus = snapshot
            systemStatus = snapshot
        }
    }
    LaunchedEffect(Unit) {
        refreshSystemStatuses()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshSystemStatuses()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) {
        var lastService = EtaApp.serviceInstance
        val initialCached = Prefs.cachedRemotePreferencesForUi(lastService)
        if (initialCached != null) {
            prefs = initialCached
            hasConnectedFramework = true
        }
        val listener = object : EtaApp.ServiceStateListener {
            override fun onServiceStateChanged(service: io.github.libxposed.service.XposedService?) {
                if (service === lastService && prefs != null) return
                lastService = service
                coroutineScope.launch {
                    val resolvedPrefs = withContext(Dispatchers.IO) {
                        Prefs.remotePreferencesForUi(service).also { connected ->
                            if (connected != null) {
                                enhancementHistory.captureConnected(connected)
                            }
                            Prefs.reconcileAgentPreferences(service)
                            RuntimeConfigRepository.ensureDefaults(service)
                        }
                    }
                    prefs = resolvedPrefs
                    if (resolvedPrefs != null) {
                        hasConnectedFramework = true
                    }
                }
            }
        }
        EtaApp.addServiceStateListener(listener, notifyImmediately = initialCached == null)
        onDispose { EtaApp.removeServiceStateListener(listener) }
    }
    val onAccessibilityProtectionToggle: (Boolean) -> Unit = { enabled ->
        if (!accessibilityProtectionPending) {
            accessibilityProtectionPending = true
            AccessibilityProtectionClient.setEnabled(
                context = context,
                enabled = enabled,
            ) { result ->
                accessibilityProtectionPending = false
                val updated = systemStatus.copy(
                    accessibilityProtectionEnabled = result.enabled,
                    accessibilityGranted = isAgentAccessibilityEnabled(context),
                )
                cachedSettingsSystemStatus = updated
                systemStatus = updated
                val failureMessage = when (result.status) {
                    AccessibilityProtectionClient.ControlStatus.APPLIED -> null
                    AccessibilityProtectionClient.ControlStatus.UNAVAILABLE ->
                        context.getString(R.string.accessibility_protection_unavailable)
                    AccessibilityProtectionClient.ControlStatus.REJECTED ->
                        context.getString(R.string.accessibility_protection_rejected)
                }
                if (failureMessage != null) {
                    Toast.makeText(
                        context.applicationContext,
                        failureMessage,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val isFlatShell = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val flatPalette = rememberFlatChatPalette()
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // 母项展开状态：子设置只在母项内展开，不再散落分组顶层。
    // 搜索时强制展开（见各母行 forceExpanded），保证搜子项关键词能直接看到子项。
    var thinkingExpanded by rememberSaveable { mutableStateOf(false) }
    var accessibilityExpanded by rememberSaveable { mutableStateOf(false) }
    var virtualDisplayExpanded by rememberSaveable { mutableStateOf(false) }
    var taskGuardExpanded by rememberSaveable { mutableStateOf(false) }
    var contextPanelExpanded by rememberSaveable { mutableStateOf(false) }
    var reviewExpanded by rememberSaveable { mutableStateOf(false) }
    var checkpointExpanded by rememberSaveable { mutableStateOf(false) }
    // Insight 功能母开关与详情行/功能总览共用同一份 InsightSettings 存储。
    val insightSettings by remember { SettingsDataStore.insightSettingsFlow() }
        .collectAsStateWithLifecycle(initialValue = InsightSettings())
    val updateInsightSettings: ((InsightSettings) -> InsightSettings) -> Unit = { transform ->
        coroutineScope.launch { SettingsDataStore.updateInsightSettings(transform) }
    }
    val searching = searchQuery.isNotBlank()
    val flatListState = rememberLazyListState()
    val flatScope = rememberCoroutineScope()

    val modelProviderTitle = stringResource(R.string.ui_model_provider_e8c7f5)
    val tokenUsageTitle = stringResource(R.string.token_usage_title)
    val thinkingTitle = stringResource(R.string.ui_deep_thinking_enabled_by_default_c032d6)
    val autoCompactionTitle = stringResource(R.string.settings_auto_compaction)
    val conversationTitleSettingsTitle = stringResource(R.string.conversation_title_settings_title)
    val memoryTitle = stringResource(R.string.ui_memory_b55ff5)
    val skillsTitle = stringResource(R.string.route_skills)
    val pluginsTitle = stringResource(R.string.route_plugins)
    val mcpTitle = stringResource(R.string.route_mcp_servers)
    val subagentsTitle = stringResource(R.string.ui_misc_route_subagents)
    val charactersTitle = stringResource(R.string.conversation_dock_characters)
    val roleplayTitle = stringResource(R.string.settings_roleplay_title)
    val roleplaySummary = stringResource(R.string.settings_roleplay_summary)
    val scheduledTasksTitle = stringResource(R.string.route_scheduled_tasks)
    val taskGuardTitle = stringResource(R.string.settings_task_guard_title)
    val taskReplayTitle = stringResource(R.string.settings_task_replay_title)
    val taskInsuranceTitle = stringResource(R.string.settings_task_insurance_title)
    val toolsListTitle = stringResource(R.string.settings_tools_list)
    val webToolsTitle = stringResource(R.string.web_tools_settings_title)
    val imageGenTitle = stringResource(R.string.image_gen_settings_title)
    val virtualDisplayTitle = stringResource(R.string.settings_virtual_display_title)
    val forceVirtualDisplayTitle = stringResource(R.string.settings_force_virtual_display_launch)
    val linuxEnvTitle = stringResource(R.string.ui_linux_tool_environment_314d22)
    val appearanceTitle = stringResource(R.string.appearance_title)
    val speechTitle = stringResource(R.string.speech_settings_title)
    val languageTitle = stringResource(R.string.settings_language)
    val externalLinkTitle = stringResource(R.string.settings_external_link_confirm)
    val externalLinkItems = listOf(
        stringResource(R.string.link_confirm_mode_always),
        stringResource(R.string.link_confirm_mode_24h),
        stringResource(R.string.link_confirm_mode_never),
    )
    var externalLinkMode by remember {
        mutableStateOf(ExternalLinkPreferences.getMode(context))
    }
    var startupMode by remember {
        mutableStateOf(SettingsDataStore.startupConversationModeOrDefault())
    }
    var toolProfileWire by remember {
        mutableStateOf(Prefs.toolProfileWire())
    }
    val startupTitle = stringResource(R.string.settings_startup_title)
    val startupModeLabels = listOf(
        stringResource(R.string.settings_startup_last),
        stringResource(R.string.settings_startup_new),
    )
    val overlayTitle = stringResource(R.string.settings_overlay_title)
    val keepScreenOnTitle = stringResource(R.string.settings_keep_screen_on)
    val dataBackupTitle = stringResource(R.string.data_backup_title)
    val permissionHealthTitle = stringResource(R.string.ui_permission_health_3048bb)
    val accessibilityToolsTitle = stringResource(R.string.ui_accessibility_enhancement_tools_8fd257)
    val enforceAccessibilityTitle = stringResource(R.string.ui_enforce_accessibility_55e838)
    val capabilityEnhancementsTitle = stringResource(R.string.capability_enhancements)
    val aboutVersionTitle = stringResource(R.string.ui_about_version_title)
    val selfHelpDoctorTitle = stringResource(R.string.self_help_doctor_title)
    val selfHelpDoctorSummary = stringResource(R.string.self_help_doctor_summary)

    // 设置顶层 7 母分组（1.3.3 COUI 重组，按使用频率）：模型与费用 / Agent 与任务 /
    // 对话 / 技能、工具与环境 / 记忆与数据 / 外观与悬浮 / 系统与诊断；破甲置顶保留。
    // 新功能全部收进母选项（开关+详情行、高级折叠），不平铺顶层；
    // 旧分组名保留为搜索别名。扁平与玻璃外观共用同一份分组与搜索索引。
    val allSections = buildList {
        add(
            SettingsSectionSpec(
                key = "section_model_providers",
                title = stringResource(R.string.settings_group_model_providers),
                searchAliases = listOf("LLM", "llm providers", "LLM 提供商", "LLM 供應商", "多模态", "生视频", "预算", "模型与供应商", "模型與供應商", "models & providers"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(modelProviderTitle, providerSummary, "model", "provider", "api", "api key", "apikey", "endpoint", "base url", "模型", "供应商", "服务商", "密钥", "接口地址", "模型与供应商", "models & providers", "备用Key", "备用 key", "多Key轮换", "key轮换", "extra key", "key rotation", "社区目录", "模型列表", "自定义请求体", "请求头", "余额接口", "协议")) {
                            ArrowPreference(
                                title = modelProviderTitle,
                                summary = "添加供应商并选择模型",
                                startAction = { CouiSpecIconTile(CouiSettingsIcons.Models) },
                                endActions = { SettingsRowValue(providerNameOnly) },
                                onClick = { onNavigate(AppRoute.ModelProviders) },
                            )
                        },
                    )
                    add(
                        // 母项：默认深度思考（开关）+ 子项默认推理强度。
                        SettingsRowSpec(listOf(thinkingTitle, defaultEffortTitle, defaultEffortUnsupported, "thinking", "reasoning", "深度思考", "思考", "effort", "reasoning effort", "推理强度", "思考强度")) {
                            MotherSwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = thinkingTitle,
                                summary = stringResource(R.string.settings_row_summary_thinking),
                                key = Prefs.Keys.AGENT_THINKING_ENABLED,
                                icon = Icons.Rounded.Psychology,
                                history = enhancementHistory,
                                expanded = thinkingExpanded || searching,
                                onToggleExpanded = { thinkingExpanded = !thinkingExpanded },
                                value = if (defaultThinkingEnabled) {
                                    effortLabels.getOrNull(selectedEffortIndex)
                                } else {
                                    null
                                },
                            ) {
                                if (effortOptions.size > 1) {
                                    GlassDropdownPreference(
                                        title = defaultEffortTitle,
                                        summary = stringResource(R.string.settings_row_summary_default_effort),
                                        items = effortLabels,
                                        selectedIndex = selectedEffortIndex,
                                        backdrop = currentGlassOverlayBackdrop(),
                                        enabled = defaultEffortEnabled,
                                        onSelectedIndexChange = onDefaultEffortSelect,
                                        startAction = {
                                            SettingsIcon(
                                                icon = Icons.Rounded.Tune,
                                                enabled = defaultEffortEnabled,
                                            )
                                        },
                                    )
                                } else {
                                    BasicComponent(
                                        title = defaultEffortTitle,
                                        summary = defaultEffortUnsupported,
                                        startAction = {
                                            SettingsIcon(
                                                icon = Icons.Rounded.Tune,
                                                enabled = false,
                                            )
                                        },
                                        enabled = false,
                                    )
                                }
                            }
                        },
                    )
                    add(
                        // 不下拉：点开直达 Token 使用明细页，预算告警/单价在该页内。
                        // 旧名「用量与预算」等保留为搜索别名。
                        SettingsRowSpec(listOf("Token 使用明细", "用量与预算", "预算", "预算告警", "费用", "单价", "budget", "usage strip", tokenUsageTitle, "token", "用量", "统计", "余额", "人民币", "每日预算", "用量趋势", "费用分布")) {
                            ArrowPreference(
                                title = "Token 使用明细",
                                summary = "预算告警与用量",
                                startAction = { SettingsIcon(Icons.Rounded.BarChart) },
                                onClick = { onNavigate(AppRoute.TokenUsage) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("多模态", "生图", "生视频", "视频", "视频生成", "图片理解桥", "图片桥", "视觉", "image", "video", "vision bridge", imageGenTitle, "生图画廊", "图片画廊")) {
                            // 长子菜单单独成页，不在设置主页下拉展开。
                            ArrowPreference(
                                title = "多模态",
                                summary = "生图、生视频与图片理解桥",
                                startAction = { SettingsIcon(Icons.Rounded.PermMedia) },
                                onClick = { onNavigate(AppRoute.MultimodalSettings) },
                            )
                        },
                    )
                },
            ),
        )
        add(
            SettingsSectionSpec(
                key = "section_agent_tasks",
                title = stringResource(R.string.settings_group_agent_tasks),
                searchAliases = listOf("Agent 能力", "agent capabilities", "扩展", "擴充", "extensions", "审查", "回滚", "虚拟屏"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(subagentsTitle, "subagent", "subagents", "agent", "子智能体", "子代理", "子代理设置", "自定义子代理", "内置子代理")) {
                            ArrowPreference(
                                title = subagentsTitle,
                                summary = "配置分工子代理",
                                startAction = { SettingsIcon(Icons.Rounded.JoinLeft) },
                                onClick = { onNavigate(AppRoute.Subagents) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(stringResource(R.string.nextai_commander_title), "分工", "commander", "planner", "orchestration", "规划", "编排", "指挥官", "工人", "子代理", "预设", "worker", "preset", "分工模式", "指挥链")) {
                            ArrowPreference(
                                title = stringResource(R.string.nextai_commander_title),
                                summary = "指挥官派发、工人执行",
                                startAction = { SettingsIcon(Icons.Rounded.Groups) },
                                onClick = { onNavigate(AppRoute.CommanderMode) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(scheduledTasksTitle, "scheduled", "schedule", "定时", "定时任务", "计划任务", "任务编辑", "任务详情")) {
                            ArrowPreference(
                                title = scheduledTasksTitle,
                                summary = "定时自动执行任务",
                                startAction = { SettingsIcon(Icons.Rounded.Schedule) },
                                onClick = { onNavigate(AppRoute.ScheduledTasks) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("条件工作流", "conditional", "workflow", "充电", "通知触发", "条件触发")) {
                            ArrowPreference(
                                title = "条件工作流",
                                summary = "20 个内置条件 + 自定义通知",
                                // 同为 AccountTree：条件工作流棕，与 MCP 紫区分。
                                startAction = {
                                    CouiSpecIconTile(CouiSettingsIcons.Conditional)
                                },
                                onClick = { onNavigate(AppRoute.ConditionalWorkflows) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("主动巡检", "patrol", "巡检", "余额提醒", "异常汇报")) {
                            ArrowPreference(
                                title = "主动巡检",
                                summary = "定期检查余额与异常",
                                startAction = { SettingsIcon(Icons.Rounded.Notifications) },
                                onClick = { onNavigate(AppRoute.PatrolSettings) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("All-in 网关", "allin", "all-in", "网关", "积分", "签到", "添加账号")) {
                            ArrowPreference(
                                title = "All-in 网关",
                                summary = "本地网关与积分签到",
                                startAction = { SettingsIcon(Icons.Rounded.Hub) },
                                onClick = { onNavigate(AppRoute.AllInSettings) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("应用运行时透视", "app_inspect", "透视", "inspect", "运行时")) {
                            ArrowPreference(
                                title = "应用运行时透视",
                                summary = "只读查看应用界面结构",
                                // 同为 Notifications：透视青蓝，与主动巡检通知蓝区分。
                                startAction = {
                                    SettingsIcon(Icons.Rounded.Notifications, color = CouiIconColors.Teal)
                                },
                                onClick = { onNavigate(AppRoute.AppInspectSettings) },
                            )
                        },
                    )
                    add(
                        // 母项「任务回放与保险」：回放/保险两个子开关收进母项，运行时真读取。
                        SettingsRowSpec(listOf(taskGuardTitle, taskReplayTitle, taskInsuranceTitle, "task replay", "task insurance", "replay", "checkpoint", "resume", "任务回放", "任务保险", "回放", "保险", "检查点", "断点续跑", "继续任务")) {
                            SettingsMotherRow(
                                title = taskGuardTitle,
                                summary = stringResource(R.string.settings_task_guard_summary),
                                icon = Icons.Rounded.Shield,
                                expanded = taskGuardExpanded || searching,
                                onToggleExpanded = { taskGuardExpanded = !taskGuardExpanded },
                            )
                            SettingsChildGroup(expanded = taskGuardExpanded || searching) {
                                SwitchPref(
                                    context = context,
                                    prefs = agentPrefs,
                                    title = taskReplayTitle,
                                    summary = stringResource(R.string.settings_task_replay_summary),
                                    key = Prefs.Keys.AGENT_TASK_REPLAY_ENABLED,
                                    icon = Icons.Rounded.PlayArrow,
                                    history = enhancementHistory,
                                )
                                SwitchPref(
                                    context = context,
                                    prefs = agentPrefs,
                                    title = taskInsuranceTitle,
                                    summary = stringResource(R.string.settings_task_insurance_summary),
                                    key = Prefs.Keys.AGENT_TASK_INSURANCE_ENABLED,
                                    icon = Icons.Rounded.Shield,
                                    history = enhancementHistory,
                                )
                            }
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("回答审查", "审查", "核查", "answer review", "review")) {
                            MotherSwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = "回答审查",
                                summary = "收尾核查回答，只标问题",
                                key = Prefs.Keys.AGENT_ANSWER_REVIEW_ENABLED,
                                icon = Icons.Rounded.FactCheck,
                                history = enhancementHistory,
                                expanded = reviewExpanded || searching,
                                onToggleExpanded = { reviewExpanded = !reviewExpanded },
                            ) {
                                AnswerReviewSettingsRows()
                            }
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("思考过程中文", "思考中文", "翻译思考", "thinking chinese")) {
                            SwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = "思考过程中文",
                                summary = "英文思考自动翻成中文",
                                key = Prefs.Keys.AGENT_THINKING_CHINESE_TRANSLATE,
                                icon = Icons.Rounded.Lightbulb,
                                history = enhancementHistory,
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("文件检查点回滚", "检查点", "回滚", "快照", "checkpoint", "rollback", "restore")) {
                            MotherSwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = "文件检查点回滚",
                                summary = "改文件前快照，可回滚",
                                key = Prefs.Keys.AGENT_FILE_CHECKPOINT_ENABLED,
                                icon = Icons.Rounded.History,
                                history = enhancementHistory,
                                expanded = checkpointExpanded || searching,
                                onToggleExpanded = { checkpointExpanded = !checkpointExpanded },
                            ) {
                                CheckpointSettingsRows()
                            }
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(stringResource(R.string.settings_virtual_display_settings_title), virtualDisplayTitle, forceVirtualDisplayTitle, "virtual display", "display", "虚拟屏", "虚拟屏设置", "虚拟显示", "虚拟屏执行", "force virtual display", "强制虚拟屏", "打开应用", "主屏", "强制走虚拟屏", "停留时长", "虚拟屏停留", "浏览器窗口", "浏览器舞台", "browser stage", "保留时长", "虚拟屏保留", "会话结束", "立即关闭", "常驻", "keep", "retention", "保留")) {
                            // 母设置「虚拟屏设置」：点进独立 COUI 页（2.0.4），不再展开长列表。
                            ArrowPreference(
                                title = stringResource(R.string.settings_virtual_display_settings_title),
                                summary = "虚拟屏执行、停留、画质与收起",
                                startAction = { SettingsIcon(Icons.Rounded.PictureInPictureAlt) },
                                onClick = { onNavigate(AppRoute.VirtualDisplaySettings) },
                            )
                        },
                    )
                    // 浏览器窗口开关在虚拟屏设置下面独立一行，不收进母选项（1.7.5）。
                    add(
                        SettingsRowSpec(listOf(stringResource(R.string.settings_browser_stage_title), "浏览器窗口", "浏览器舞台", "browser stage")) {
                            SwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = stringResource(R.string.settings_browser_stage_title),
                                summary = stringResource(R.string.settings_row_summary_browser_stage),
                                key = Prefs.Keys.AGENT_BROWSER_STAGE_ENABLED,
                                icon = Icons.Rounded.Language,
                                history = enhancementHistory,
                            )
                        },
                    )
                },
            ),
        )
        add(
            SettingsSectionSpec(
                key = "section_chat_context",
                title = stringResource(R.string.settings_group_chat_context),
                searchAliases = listOf("对话与记忆", "對話與記憶", "chat & memory", "上下文", "角色扮演", "对话与上下文", "對話與上下文", "chat & context"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(autoCompactionTitle, "compaction", "context", "自动压缩", "上下文压缩", "压缩")) {
                            SwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = autoCompactionTitle,
                                summary = stringResource(R.string.settings_row_summary_compaction),
                                key = Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED,
                                icon = Icons.Rounded.Compress,
                                history = enhancementHistory,
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("工具档位", "全能", "开发", "纯聊", "tool profile", "工具")) {
                            GlassDropdownPreference(
                                title = "工具档位",
                                summary = "纯聊不加载工具省 token",
                                items = listOf("全能", "开发", "纯聊"),
                                selectedIndex = listOf("all", "focus_dev", "pure_chat")
                                    .indexOf(toolProfileWire).coerceAtLeast(0),
                                backdrop = currentGlassOverlayBackdrop(),
                                onSelectedIndexChange = { idx ->
                                    val wire = listOf("all", "focus_dev", "pure_chat")[idx]
                                    toolProfileWire = wire
                                    Prefs.setToolProfileWire(wire)
                                },
                                startAction = { CouiToolProfileIcon() },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("循环守卫", "防死循环", "熔断", "loop guard", "省 token")) {
                            SwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = "循环守卫",
                                summary = "重复失败自动暂停确认，防烧 token",
                                key = Prefs.Keys.AGENT_LOOP_GUARD_ENABLED,
                                icon = Icons.Rounded.Shield,
                                iconContent = { CouiLoopGuardIcon() },
                                history = enhancementHistory,
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("上下文构成面板", "上下文", "上下文构成", "构成面板", "context panel", "context")) {
                            SettingsMotherRow(
                                title = "上下文构成面板",
                                summary = "查看上下文占比",
                                icon = Icons.Rounded.PieChart,
                                expanded = contextPanelExpanded || searching,
                                onToggleExpanded = { contextPanelExpanded = !contextPanelExpanded },
                                switchChecked = insightSettings.contextPanelEnabled,
                                onSwitchChange = { enabled ->
                                    updateInsightSettings { it.copy(contextPanelEnabled = enabled) }
                                },
                            )
                            SettingsChildGroup(expanded = contextPanelExpanded || searching) {
                                ContextPanelSettingsRows()
                            }
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(conversationTitleSettingsTitle, "title", "会话标题", "标题", "命名")) {
                            ArrowPreference(
                                title = conversationTitleSettingsTitle,
                                summary = "自动生成对话标题",
                                startAction = { SettingsIcon(Icons.Rounded.AutoAwesome) },
                                onClick = { onNavigate(AppRoute.ConversationTitleSettings) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(startupTitle, "启动时进入", "上次会话", "新建会话", "startup", "launch", "启动模式")) {
                            GlassDropdownPreference(
                                title = startupTitle,
                                summary = stringResource(R.string.settings_row_summary_startup),
                                items = startupModeLabels,
                                selectedIndex = startupMode.ordinal,
                                backdrop = currentGlassOverlayBackdrop(),
                                onSelectedIndexChange = { idx ->
                                    StartupConversationMode.entries.getOrNull(idx)?.let { mode ->
                                        startupMode = mode
                                        coroutineScope.launch {
                                            AppearanceSettingsRepository.update { current ->
                                                current.copy(startupConversationMode = mode)
                                            }
                                        }
                                    }
                                },
                                startAction = { SettingsIcon(Icons.Rounded.PlayArrow) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(speechTitle, "voice", "speech", "tts", "stt", "asr", "语音", "朗读", "听写", "语音识别", "语音合成", "音色", "对象存储", "oss")) {
                            ArrowPreference(
                                title = speechTitle,
                                summary = "语音识别与朗读设置",
                                startAction = { SettingsIcon(Icons.Rounded.Mic) },
                                onClick = { onNavigate(AppRoute.SpeechSettings) },
                            )
                        },
                    )
                    add(
                        // 不下拉：点开直达角色扮演独立页，四入口在该页内，返回逐级。
                        SettingsRowSpec(listOf(roleplayTitle, roleplaySummary, charactersTitle, stringResource(R.string.maple_lore_title), stringResource(R.string.maple_regex_title), stringResource(R.string.maple_quick_title), "character", "characters", "角色", "人设", "角色扮演", "roleplay", "lore", "lorebook", "worldbook", "世界书", "设定集", "regex", "正则", "替换规则", "quick", "快捷消息", "快捷回复", "角色详情", "世界书条目", "角色记忆")) {
                            ArrowPreference(
                                title = roleplayTitle,
                                summary = roleplaySummary,
                                startAction = { CouiSpecIconTile(CouiSettingsIcons.Roleplay) },
                                onClick = { onNavigate(AppRoute.RoleplaySettings) },
                            )
                        },
                    )
                },
            ),
        )
        add(
            SettingsSectionSpec(
                key = "section_skills_tools",
                title = stringResource(R.string.settings_group_skills_tools),
                searchAliases = listOf("技能", "工具", "市场", "诊断", "mcp", "linux", "终端", "技能与工具", "技能與工具", "skills & tools"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(toolsListTitle, "tools", "tool", "工具", "工具列表", "工具能力", "工具开关")) {
                            ArrowPreference(
                                title = toolsListTitle,
                                summary = "开关 Agent 可用工具",
                                startAction = { SettingsIcon(Icons.Rounded.Dashboard) },
                                onClick = { onNavigate(AppRoute.Tools) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(webToolsTitle, "web", "search", "联网", "联网搜索", "网页", "网络", "网页搜索", "网页抓取", "搜索服务")) {
                            ArrowPreference(
                                title = webToolsTitle,
                                summary = "网页搜索与读取设置",
                                startAction = { SettingsIcon(Icons.Rounded.TravelExplore) },
                                onClick = { onNavigate(AppRoute.WebToolsSettings) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(skillsTitle, "skill", "skills", "技能", "技能包", "技能市场", "市场", "marketplace", "技能体检", "体检")) {
                            ArrowPreference(
                                title = skillsTitle,
                                summary = "安装和管理技能",
                                startAction = { CouiSpecIconTile(CouiSettingsIcons.Skills) },
                                onClick = { onNavigate(AppRoute.Skills) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(pluginsTitle, "plugin", "plugins", "插件", "扩展", "插件详情", "插件面板", "连接器", "夸克", "夸克网盘", "网盘", "quark")) {
                            ArrowPreference(
                                title = pluginsTitle,
                                summary = "网盘与插件管理",
                                startAction = { SettingsIcon(Icons.Rounded.Extension) },
                                onClick = { onNavigate(AppRoute.Plugins) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(mcpTitle, "mcp", "server", "model context protocol", "服务器", "MCP健康诊断", "诊断", "健康诊断", "mcp health", "mcp服务端", "本地服务", "调用记录", "oauth", "rea", "逆向")) {
                            // 不下拉：点开直达 MCP 服务器页，健康诊断开关在该页诊断区内。
                            ArrowPreference(
                                title = mcpTitle,
                                summary = stringResource(R.string.settings_row_summary_mcp),
                                startAction = { CouiSpecIconTile(CouiSettingsIcons.Mcp) },
                                onClick = { onNavigate(AppRoute.McpServers) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(linuxEnvTitle, "linux", "terminal", "shell", "终端", "命令行", "环境", "Linux 环境", "terminal environment", "python", "node", "ssh", "apk分析", "rea", "开发工具", "git", "媒体工具", "网络工具", "原生工具", "android构建", "kimi", "自定义工具", "共享文件夹", "工作区", "linux文件", "基础环境", "基础工具")) {
                            val linuxSummary = linuxEnvironmentSummary()
                            ArrowPreference(
                                title = linuxEnvTitle,
                                summary = "手机里的 Linux 工具",
                                startAction = { SettingsIcon(Icons.Rounded.Inventory2) },
                                endActions = {
                                    if (!linuxSummary.isNullOrBlank()) {
                                        SettingsRowValue(linuxSummary)
                                    }
                                },
                                onClick = { onNavigate(AppRoute.LinuxEnvironment) },
                            )
                        },
                    )
                },
            ),
        )
        add(
            SettingsSectionSpec(
                key = "section_memory_data",
                title = stringResource(R.string.settings_group_memory_data),
                searchAliases = listOf("数据与备份", "資料與備份", "data & backup", "记忆", "备份"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(memoryTitle, "memory", "记忆", "长期记忆", "记忆与数据", "记忆地图", "记忆条目")) {
                            ArrowPreference(
                                title = memoryTitle,
                                summary = "查看和整理长期记忆",
                                startAction = { SettingsIcon(Icons.AutoMirrored.Rounded.MenuBook) },
                                onClick = { onNavigate(AppRoute.Memory) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(dataBackupTitle, "backup", "restore", "import", "export", "备份", "恢复", "导入", "导出", "数据", "备份范围", "范围", "预览", "scope", "preview")) {
                            ArrowPreference(
                                title = dataBackupTitle,
                                summary = "备份或恢复全部数据",
                                startAction = { SettingsIcon(Icons.Rounded.Description) },
                                onClick = { onNavigate(AppRoute.DataBackup) },
                            )
                        },
                    )
                },
            ),
        )
        add(
            SettingsSectionSpec(
                key = "section_appearance_overlay",
                title = stringResource(R.string.settings_group_appearance_overlay),
                searchAliases = listOf("外观与交互", "外觀與互動", "appearance & interaction", "通用", "一般", "general", "悬浮", "余额胶囊"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(appearanceTitle, "主题", "壁纸", "液态玻璃", "缩放", "启动", "新会话", "开屏建议", "快捷指令", "appearance", "theme", "wallpaper", "glass", "font", "外观", "字体", "背景", "深色", "dark mode", "应用图标", "图标", "聊天背景", "气泡", "界面缩放", "纯黑", "莫奈取色")) {
                            ArrowPreference(
                                title = appearanceTitle,
                                summary = "主题、壁纸与界面缩放",
                                startAction = { SettingsIcon(Icons.Rounded.Palette) },
                                onClick = { onNavigate(AppRoute.AppearanceSettings) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(languageTitle, "language", "locale", "语言", "中文", "english")) {
                            LanguagePreference(
                                startAction = { SettingsIcon(Icons.Rounded.Language) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(overlayTitle, "悬浮条", "悬浮球", "边缘光", "停靠", "自动收起", "收缩", "胶囊收缩", "闲置", "停留", "完成后", "立即消失", "overlay", "floating", "悬浮窗", "capsule", "auto-collapse", "dock")) {
                            ArrowPreference(
                                title = overlayTitle,
                                summary = "任务胶囊与虚拟屏显示",
                                startAction = { FloatingBallSettingsIcon() },
                                onClick = { onNavigate(AppRoute.OverlaySettings) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(stringResource(R.string.balance_capsule_title), "balance", "capsule", "余额", "悬浮胶囊", "中转站", "汇率", "exchange rate", "quota", "额度", "刷新间隔", "显示内容", "refresh interval", "美元汇率", "大小", "颜色", "透明度", "阴影", "外观", "size", "color", "opacity", "shadow")) {
                            BalanceCapsuleSettingsRows(forceExpanded = searching)
                        },
                    )
                },
            ),
        )
        add(
            SettingsSectionSpec(
                key = "section_system_diagnostics",
                title = stringResource(R.string.settings_group_system_diagnostics),
                searchAliases = listOf("设备与系统", "設備與系統", "device & system", "关于与诊断", "關於與診斷", "about & diagnostics", "权限与增强", "功能总览"),
                rows = buildList {
                    add(
                        SettingsRowSpec(listOf(permissionHealthTitle, "permission", "permissions", "权限", "授权", "权限健康")) {
                            ArrowPreference(
                                title = permissionHealthTitle,
                                summary = "检查各项系统权限",
                                startAction = { SettingsIcon(MiuixIcons.Glass.SecurityStatus) },
                                onClick = { onNavigate(AppRoute.Permissions) },
                            )
                        },
                    )
                    // 母项「无障碍增强工具」：打开系统无障碍设置 + 强制无障碍（保护）子项。
                    add(
                        SettingsRowSpec(listOf(accessibilityToolsTitle, enforceAccessibilityTitle, "accessibility", "protection", "无障碍", "辅助功能", "无障碍服务", "无障碍保护", "强制无障碍", "保护")) {
                            val accessibilityEnabled = accessibilityGranted || AgentAccessibilityService.isAvailable()
                            SettingsMotherRow(
                                title = accessibilityToolsTitle,
                                icon = Icons.Rounded.AccessibilityNew,
                                expanded = accessibilityExpanded || searching,
                                onToggleExpanded = { accessibilityExpanded = !accessibilityExpanded },
                                value = stringResource(
                                    if (accessibilityEnabled) R.string.status_enabled else R.string.status_disabled,
                                ),
                            )
                            SettingsChildGroup(expanded = accessibilityExpanded || searching) {
                                ArrowPreference(
                                    title = accessibilityToolsTitle,
                                    summary = stringResource(R.string.settings_row_summary_accessibility),
                                    startAction = { SettingsIcon(Icons.Rounded.AccessibilityNew) },
                                    endActions = {
                                        Text(
                                            text = stringResource(
                                                if (accessibilityEnabled) R.string.status_enabled else R.string.status_disabled,
                                            ),
                                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                                            color = if (accessibilityEnabled) {
                                                MiuixTheme.colorScheme.onSurfaceVariantActions
                                            } else {
                                                MiuixTheme.colorScheme.primary
                                            },
                                        )
                                    },
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                                            )
                                        }
                                    },
                                )
                                if (prefs != null || hasConnectedFramework) {
                                    SwitchPreference(
                                        title = enforceAccessibilityTitle,
                                        summary = stringResource(R.string.settings_row_summary_enforce_a11y),
                                        checked = accessibilityProtectionEnabled,
                                        onCheckedChange = onAccessibilityProtectionToggle,
                                        startAction = {
                                            SettingsIcon(
                                                icon = Icons.Rounded.Lock,
                                                enabled = prefs != null && !accessibilityProtectionPending,
                                            )
                                        },
                                        enabled = prefs != null && !accessibilityProtectionPending,
                                    )
                                }
                            }
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(capabilityEnhancementsTitle, "enhancements", "capability", "system enhance", "增强", "系统增强", "Root", "root")) {
                            ArrowPreference(
                                title = capabilityEnhancementsTitle,
                                summary = "可选增强功能开关",
                                startAction = { SettingsIcon(Icons.Rounded.Security) },
                                onClick = { onNavigate(AppRoute.SystemEnhance) },
                            )
                        },
                    )
                    
                    add(
                        SettingsRowSpec(listOf(keepScreenOnTitle, "keep screen on", "screen on", "屏幕常亮", "常亮")) {
                            SwitchPref(
                                context = context,
                                prefs = agentPrefs,
                                title = keepScreenOnTitle,
                                summary = stringResource(R.string.settings_row_summary_keep_screen),
                                key = Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED,
                                icon = Icons.Rounded.BrightnessHigh,
                                history = enhancementHistory,
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(externalLinkTitle, "scheme", "链接", "external link", "url", "外部链接", "跳转", "链接确认")) {
                            GlassDropdownPreference(
                                title = externalLinkTitle,
                                summary = stringResource(R.string.settings_row_summary_external_link),
                                items = externalLinkItems,
                                selectedIndex = externalLinkMode.ordinal,
                                backdrop = currentGlassOverlayBackdrop(),
                                onSelectedIndexChange = { idx ->
                                    ExternalLinkConfirmMode.entries.getOrNull(idx)?.let { mode ->
                                        ExternalLinkPreferences.applyMode(context, mode)
                                        externalLinkMode = mode
                                    }
                                },
                                startAction = { SettingsIcon(Icons.Rounded.Link) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf("功能总览", "全部功能", "已开启", "已关闭", "feature overview", "features")) {
                            // 长子菜单单独成页，不在设置主页内联展开。
                            ArrowPreference(
                                title = "功能总览",
                                summary = "筛选并开关全部功能",
                                startAction = { SettingsIcon(Icons.Rounded.Apps) },
                                onClick = { onNavigate(AppRoute.FeatureOverview) },
                            )
                        },
                    )
                    add(
                        SettingsRowSpec(listOf(selfHelpDoctorTitle, selfHelpDoctorSummary, "doctor", "diagnostics", "troubleshoot", "自助排障", "排障", "急救", "诊断", "体检", "日志")) {
                            ArrowPreference(
                                title = selfHelpDoctorTitle,
                                summary = "一键检查并修复问题",
                                startAction = { SettingsIcon(Icons.Rounded.BugReport) },
                                onClick = { onNavigate(AppRoute.SelfHelpDoctor) },
                            )
                        },
                    )
                },
            ),
        )
    }

    // 搜索在所有外观下生效：扁平与非扁平共用同一过滤逻辑与悬浮搜索胶囊。
    val activeQuery = searchQuery.trim()
    val visibleSections = if (activeQuery.isEmpty()) {
        allSections
    } else {
        allSections.mapNotNull { section ->
            if (matchesSettingsQuery(activeQuery, listOf(section.title) + section.searchAliases)) {
                section
            } else {
                val matchedRows = section.rows.filter { row ->
                    matchesSettingsQuery(activeQuery, row.searchTexts)
                }
                if (matchedRows.isEmpty()) null else section.copy(rows = matchedRows)
            }
        }
    }

    // COUI 首页层：大标题（扁平）+ 搜索胶囊 + 破甲置顶卡 + 状态卡 + 常用入口宫格，
    // 其下才是分组白卡；搜索时只留胶囊与结果列表（子项强制展开直达）。
    val enabledProviderCount = providers.count { it.isEnabled }
    // 版本文案移至滚动列表最底部居中（不再占分组卡一行）；搜索版本/关于时仍在末尾出现。
    val showVersionFooter = !searching || matchesSettingsQuery(
        activeQuery,
        listOf(aboutVersionTitle, appVersionSummary, "about", "version", "关于", "版本"),
    )
    val renderVisibleSections: LazyListScope.() -> Unit = {
        fun LazyListScope.sectionItems(section: SettingsSectionSpec) {
            if (section.title.isNotBlank()) {
                item(key = "${section.key}_title") {
                    SettingsSectionHeading(section.title)
                }
            }
            item(key = section.key) {
                SettingsGroupCard {
                    section.rows.forEachIndexed { index, row ->
                        if (index > 0) SettingsRowDivider()
                        row.content()
                    }
                }
            }
        }
        if (isFlatShell && !searching) {
            item(key = "settings_big_title") {
                // 大标题下不再放当前模型小字（突兀且与状态卡重复），模型信息只在状态卡。
                Text(
                    text = stringResource(R.string.ui_set_up_7debf9),
                    style = MiuixTheme.textStyles.title1.copy(
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = flatPalette.textPrimary,
                    maxLines = 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
                )
            }
        }
        item(key = "settings_search_capsule") {
            SettingsSearchCapsule(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                modifier = Modifier.padding(
                    top = if (isFlatShell && !searching) 0.dp else 8.dp,
                    bottom = 12.dp,
                ),
            )
        }
        if (!searching) {
            item(key = "settings_status_card") {
                SettingsStatusCard(
                    providerSummary = providerSummary,
                    enabledProviderCount = enabledProviderCount,
                    accessibilityEnabled = accessibilityGranted || AgentAccessibilityService.isAvailable(),
                    frameworkConnected = hasConnectedFramework,
                    hasProvider = selectedProvider != null,
                    // 点状态卡直达当前供应商模型列表并定位高光当前模型（不是列表/编辑弹窗）；
                    // 无当前供应商时回退列表。下方宫格长按换卡不受影响。
                    onClick = {
                        val providerId = selectedProvider?.id
                        if (providerId.isNullOrBlank()) {
                            onNavigate(AppRoute.ModelProviders)
                        } else {
                            onNavigate(AppRoute.ModelProviderDetail(providerId, selectedModel?.id))
                        }
                    },
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            item(key = "settings_entrance_grid") {
                SettingsEntranceGrid(
                    context = context,
                    enabledProviderCount = enabledProviderCount,
                    onNavigate = onNavigate,
                )
            }
            visibleSections.forEach { section -> sectionItems(section) }
        } else if (visibleSections.isEmpty() && !showVersionFooter) {
            item(key = "settings_search_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.flat_settings_search_empty),
                        style = MiuixTheme.textStyles.body2,
                        color = flatPalette.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            visibleSections.forEach { section -> sectionItems(section) }
        }
        if (showVersionFooter) {
            item(key = "settings_version_footer") {
                Text(
                    text = "$aboutVersionTitle $appVersionSummary",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 8.dp),
                )
            }
        }
    }

    if (isFlatShell) {
        val canvasColor = if (flatPalette.isDark) Color(0xFF0E0F12) else Color(0xFFF6F7F9)
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // 大标题滚动收起后小标题渐显（COUI 折叠顶栏）。
        val showSmallTitle by remember {
            derivedStateOf {
                flatListState.firstVisibleItemIndex > 0 ||
                    flatListState.firstVisibleItemScrollOffset > 48
            }
        }
        val smallTitleAlpha by animateFloatAsState(
            targetValue = if (showSmallTitle || searching) 1f else 0f,
            animationSpec = MotionTokens.standard(),
            label = "settings_small_title_alpha",
        )
        // 与模型供应商页（ScaffoldPage）同一形态：列表全屏在顶栏下滚动并捕获供样，
        // 顶栏渐进模糊才有内容可糊；旧 Column{顶栏;列表} 内容永不进顶栏下，模糊没生效。
        Box(modifier = Modifier.fillMaxSize()) {
        CouiProgressiveBlurPage(
            canvasColor = canvasColor,
            topBar = {
                FlatSettingsTopBar(
                    title = stringResource(R.string.ui_set_up_7debf9),
                    onBack = onBack,
                    titleAlpha = smallTitleAlpha,
                )
            },
        ) { captureModifier, topPadding ->
            LazyColumn(
                state = flatListState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(captureModifier)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                    )
                    .scrollEndHaptic()
                    .overScrollVertical(),
                contentPadding = PaddingValues(top = topPadding + 2.dp, bottom = navBottom + 28.dp),
                overscrollEffect = null,
                content = renderVisibleSections,
            )
        }
        // 点击状态栏回设置列表顶部（2.1.8）：只占状态栏高度，不挡顶栏返回键。
        StatusBarTapToTopOverlay(
            listState = flatListState,
            modifier = Modifier.align(Alignment.TopStart),
        )
        }
    } else {
        // 玻璃外观：ScaffoldPage 提供可折叠大标题与毛玻璃顶栏，
        // 首页层（搜索胶囊/状态卡/宫格/分组卡）与扁平外观共用同一份。
        // 传同一 flatListState：点击状态栏回顶由 ScaffoldPage 内置拦截层
        // 驱动，且切换外观时滚动位置不丢。
        ScaffoldPage(
            title = stringResource(R.string.ui_set_up_7debf9),
            onBack = onBack,
            listState = flatListState,
            content = renderVisibleSections,
        )
    }
}

@Composable
private fun SwitchPref(
    context: Context,
    prefs: SharedPreferences?,
    title: String,
    summary: String? = null,
    key: String,
    icon: ImageVector,
    iconContent: (@Composable () -> Unit)? = null,
    history: EnhancementSettingsHistory = remember(context.applicationContext) {
        EnhancementSettingsHistory(context)
    },
) {
    val enabled = prefs != null
    val default = Prefs.Keys.BOOLEAN_DEFAULTS[key] ?: true
    var checked by remember(prefs, key) {
        mutableStateOf(prefs?.getBoolean(key, default) ?: history.checked(key, default))
    }
    DisposableEffect(prefs, key) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, changedKey ->
            if (changedKey == key) {
                checked = changedPrefs.getBoolean(key, default)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val onToggle: (Boolean) -> Unit = { value ->
        val targetPrefs = prefs
        if (targetPrefs != null) {
            if (putBooleanSync(targetPrefs, key, value)) {
                checked = value
                history.recordCommittedBoolean(key, value)
                if (key in Prefs.Keys.LOCAL_AGENT_KEYS) {
                    Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
                }
            } else {
                Toast.makeText(
                    context.applicationContext,
                    context.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    SwitchPreference(
        title = title,
        summary = summary,
        checked = checked,
        onCheckedChange = onToggle,
        startAction = {
            if (iconContent != null) iconContent() else SettingsIcon(icon = icon, enabled = enabled)
        },
        enabled = enabled,
    )
}

/**
 * 「虚拟屏设置」子项：虚拟屏停留时长下拉菜单（立即关闭/常驻不自动关闭/
 * 5/15/30 分钟/1/2/4/8 小时）。与上下行同为 COUI 行：同款图标块对齐标题左缘、
 * 行右侧显示当前值，点开菜单选中项蓝字打勾（GlassDropdownPreference 同款）。
 * 值存本地 Agent 配置，运行时会话结束时现读；正处于保留期时改选即按新值
 * 重算自动关闭时刻（改立即关闭当场关、改常驻取消自动关闭）。
 */
@Composable
internal fun VirtualDisplayKeepMinutesPref(
    context: Context,
    prefs: SharedPreferences?,
) {
    val enabled = prefs != null
    var keepMinutes by remember(prefs) {
        mutableStateOf(Prefs.virtualDisplayKeepMinutes(prefs))
    }
    DisposableEffect(prefs) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, changedKey ->
            if (changedKey == Prefs.Keys.AGENT_VIRTUAL_DISPLAY_KEEP_MINUTES) {
                keepMinutes = Prefs.virtualDisplayKeepMinutes(changedPrefs)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val options = Prefs.Keys.VIRTUAL_DISPLAY_KEEP_MINUTES_OPTIONS
    val optionLabels = options.map { minutes ->
        when {
            minutes == Prefs.Keys.VIRTUAL_DISPLAY_KEEP_PERMANENT ->
                stringResource(R.string.settings_vd_keep_permanent)
            minutes <= 0 -> stringResource(R.string.settings_vd_keep_immediate)
            minutes < 60 -> stringResource(R.string.settings_vd_keep_minutes, minutes)
            else -> stringResource(R.string.settings_vd_keep_hours, minutes / 60)
        }
    }
    GlassDropdownPreference(
        title = stringResource(R.string.settings_vd_keep_title),
        items = optionLabels,
        selectedIndex = options.indexOf(keepMinutes).takeIf { it >= 0 } ?: 0,
        backdrop = currentGlassOverlayBackdrop(),
        enabled = enabled,
        startAction = {
            SettingsIcon(icon = Icons.Rounded.Schedule, enabled = enabled)
        },
        onSelectedIndexChange = { index ->
            val minutes = options.getOrNull(index) ?: return@GlassDropdownPreference
            if (minutes != keepMinutes) {
                keepMinutes = minutes
                prefs?.edit()
                    ?.putInt(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_KEEP_MINUTES, minutes)
                    ?.apply()
                VirtualDisplayController.applyKeepMinutesSetting(context)
            }
        },
    )
}

/**
 * 带开关的母设置项：母行开关管功能启停、整行点击展开子项组。
 * 子设置（如推理强度、强制虚拟屏）只能放进 [children]，不再散落顶层。
 */
@Composable
private fun MotherSwitchPref(
    context: Context,
    prefs: SharedPreferences?,
    title: String,
    key: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    summary: String? = null,
    value: String? = null,
    history: EnhancementSettingsHistory = remember(context.applicationContext) {
        EnhancementSettingsHistory(context)
    },
    children: @Composable () -> Unit,
) {
    val enabled = prefs != null
    val default = Prefs.Keys.BOOLEAN_DEFAULTS[key] ?: true
    var checked by remember(prefs, key) {
        mutableStateOf(prefs?.getBoolean(key, default) ?: history.checked(key, default))
    }
    DisposableEffect(prefs, key) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, changedKey ->
            if (changedKey == key) {
                checked = changedPrefs.getBoolean(key, default)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    SettingsMotherRow(
        title = title,
        summary = summary,
        icon = icon,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        enabled = enabled,
        value = value,
        switchChecked = checked,
        onSwitchChange = { value ->
            val targetPrefs = prefs
            if (targetPrefs != null) {
                if (putBooleanSync(targetPrefs, key, value)) {
                    checked = value
                    history.recordCommittedBoolean(key, value)
                    if (key in Prefs.Keys.LOCAL_AGENT_KEYS) {
                        Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
                    }
                    // 打开母开关即展开子项，方便顺手配置；关闭不强制收起。
                    if (value && !expanded) onToggleExpanded()
                } else {
                    Toast.makeText(
                        context.applicationContext,
                        context.getString(R.string.settings_write_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        },
    )
    SettingsChildGroup(expanded = expanded) {
        children()
    }
}

private fun putBooleanSync(
    prefs: SharedPreferences,
    key: String,
    value: Boolean,
): Boolean =
    runCatching { prefs.edit().putBoolean(key, value).commit() }.getOrDefault(false)

private fun putStringSync(
    prefs: SharedPreferences,
    key: String,
    value: String,
): Boolean =
    runCatching { prefs.edit().putString(key, value).commit() }.getOrDefault(false)

private fun isAgentAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(
        context,
        AgentAccessibilityService::class.java,
    ).flattenToString()
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ).orEmpty()
    return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
}

