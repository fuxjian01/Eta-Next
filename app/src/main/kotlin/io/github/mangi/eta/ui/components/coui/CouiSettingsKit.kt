package io.github.mangi.eta.ui.components.coui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.ImportContacts
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsBar
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.FlatCircleIconButton
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import top.yukonga.miuix.kmp.basic.BasicComponentColors
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference as MiuixGlassDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.BasicComponent as MiuixBasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference as MiuixArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxPreference as MiuixCheckboxPreference
import top.yukonga.miuix.kmp.preference.SliderPreference as MiuixSliderPreference
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * COUI 设置子页统一令牌与组件（1.3.4）：设置主页（FlatSettingsComponents）、
 * 全部设置子页/详情页、NextAi/Maple 两套 SettingsKit 共用这一处。
 *
 * 做法是同名包装 Miuix 行/卡组件：子页只换 import，调用点与存储键、路由、
 * 运行时读取全部不动；视觉参数（分组白卡 24dp 圆角、16dp 页边距、彩色图案图标、
 * COUI 开关 44×24、行内边距 16/12、分组标题节奏）只在这里改一处全子页生效。
 * 数值依据 COUI 设置页重组方案（社区 COUI 17 复刻参数 + 用户习惯微调）。
 */
internal object CouiDimens {
    /** 分组卡片距屏幕两侧。 */
    val PageHorizontal: Dp = 16.dp

    /** 分组标题上方留白 / 与下方卡片之间。 */
    val SectionTop: Dp = 20.dp
    val SectionBottom: Dp = 8.dp

    /** 分组卡片下方留白。 */
    val GroupBottom: Dp = 12.dp

    /** 分组卡片圆角（COUI XL 档）。 */
    val CardRadius: Dp = 24.dp

    /** 母项展开后子项组的左缩进（同卡续排不加底衬）。 */
    val ChildIndent: Dp = 16.dp

    /** 行首图标块：色块边长 / 内图标 / 圆角 / 右侧留白。 */
    val IconTileSize: Dp = 32.dp
    val IconTileGlyph: Dp = 28.dp
    val IconTileRadius: Dp = 9.dp
    val IconEndPadding: Dp = 12.dp

    /** 行间分隔线左缩进：与行标题左缘对齐（行内边距 16 + 图标块 32 + 间距 12）。 */
    val DividerStart: Dp = 60.dp

    /** COUI 行内边距与最小行高（48 基准 + 用户热区习惯上浮）。 */
    val RowInsideMargin: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    val RowMinHeight: Dp = 52.dp

    
/** COUI 开关：轨道 44×24、滑块 18、行程 20。 */
    val SwitchTrackWidth: Dp = 44.dp
    val SwitchTrackHeight: Dp = 24.dp
    val SwitchThumb: Dp = 18.dp
    val SwitchTravel: Dp = 20.dp

    /** 行尾展开箭头列：母行箭头宽 / 与开关间距 / 无箭头开关行预留宽（开关列全页同一竖线）。 */
    val TrailingChevronSize: Dp = 20.dp
    val TrailingChevronGap: Dp = 8.dp
    val SwitchTrailingReserve: Dp = TrailingChevronSize + TrailingChevronGap

    /** 子页大标题（折叠前）与顶栏小标题。 */
    val PageTitleSize = 28.sp
    val TopBarTitleSize = 18.sp
}

/**
 * COUI 原版图标色系（1.5.4）：参照 ColorOS 系统设置——无框彩色实心图案、
 * 每项一个鲜明纯色（飞行模式橙黄、WLAN/蓝牙/通知蓝、移动网络/应用/电池绿、
 * 显示黄、SOS 红），饱和度与系统设置一致，不用淡色底+深色图标。
 * 设置主页、全部子页与侧栏共用这一处，改色只改这里。
 */
internal object CouiIconColors {
    // 1.5.6 重做：COUI 高饱和鲜亮纯色，提亮增饱和治灰暗（棕改琥珀、灰蓝改亮蓝灰）。
    val Blue = Color(0xFF0091FF) // WLAN/蓝牙/通知蓝
    val Green = Color(0xFF00C853) // 移动网络/应用/电池绿
    val Orange = Color(0xFFFF8A00) // 飞行模式橙黄/桌面橙
    val Yellow = Color(0xFFFFC400) // 显示黄
    val Red = Color(0xFFFF2D55) // SOS 红
    val Purple = Color(0xFF9640FF)
    val Pink = Color(0xFFFF2E93)
    val Teal = Color(0xFF00B8D9) // 设备互联青蓝
    val Indigo = Color(0xFF4353FF)
    val Brown = Color(0xFFE08A00)
    val GrayBlue = Color(0xFF4A90D9) // 中性动作（更多/关闭类）
}

/**
 * 图标语义色：按图标名（末段）映射到 COUI 纯色，同一图标全设置页/侧栏同色；
 * 同图标不同义的行（如条件工作流 AccountTree 棕 vs MCP 紫）由调用点显式传色覆盖。
 * 未登记图标散列到鲜明色板兜底，仍保持 COUI 饱和度。
 */
internal fun couiIconTileColor(icon: ImageVector): Color {
    val semantic = when (icon.name.substringAfterLast('.')) {
        // 蓝：云/网络/通知/统计类（模型供应商、Token、多模态、联网工具）
        "Cloud", "BarChart", "PermMedia", "Notifications", "Language", "TravelExplore",
        "Link", "AddLink", "Visibility", "Public", "PhoneAndroid", "Info", "HelpOutline",
        "Search", "Add", "Settings", "Folder", "FolderOpen", "FolderShared", "FileOpen",
        "InsertDriveFile", "Article", "Edit", "Quickreply", "ContentPaste", "UploadFile",
        "IosShare", "RestartAlt", "Refresh", "AccessibilityNew", "ViewAgenda", "Insights",
        "Dns" -> CouiIconColors.Blue
        // 绿：技能书/分工/应用/终端类
        "ImportContacts", "Groups", "Apps", "CheckCircle", "Check", "Android", "Terminal",
        "Code", "FactCheck", "AccountBalanceWallet", "CurrencyExchange" -> CouiIconColors.Green
        // 橙：定时/播放/插件/工具类
        "Schedule", "PlayArrow", "PlayCircleOutline", "Extension", "Build", "Mic",
        "PushPin", "VpnKey", "Toll", "WarningAmber", "FolderZip" -> CouiIconColors.Orange
        // 黄：显示/亮度类
        "BrightnessHigh" -> CouiIconColors.Yellow
        // 红：子代理/安全/删除/报错类
        "JoinLeft", "Shield", "Security", "Lock", "Block", "Delete", "DeleteOutline",
        "ErrorOutline", "Stop", "BugReport" -> CouiIconColors.Red
        // 紫：MCP/角色扮演/智能生成类
        "AccountTree", "SportsBar", "AutoAwesome", "AutoStories", "FindReplace",
        "AdminPanelSettings", "DataObject" -> CouiIconColors.Purple
        // 粉红：思考/外观/图片类
        "Psychology", "Tune", "Palette", "Image", "PhotoLibrary" -> CouiIconColors.Pink
        // 青蓝：网关/记忆/压缩类
        "Hub", "MenuBook", "Compress", "Memory" -> CouiIconColors.Teal
        // 靛蓝：虚拟屏/工具总览/分层类
        "PictureInPictureAlt", "Dashboard", "Layers", "Workspaces", "PieChart" ->
            CouiIconColors.Indigo
        // 棕：Linux 环境/历史/备份文件类
        "Inventory2", "History", "Description" -> CouiIconColors.Brown
        // 灰蓝：中性/禁用语义类
        "MoreHoriz", "Close", "CloudOff", "VisibilityOff", "LinkOff", "SearchOff",
        "Keyboard", "KeyboardHide", "KeyboardReturn" -> CouiIconColors.GrayBlue
        else -> null
    }
    if (semantic != null) return semantic
    val palette = listOf(
        CouiIconColors.Blue,
        CouiIconColors.Green,
        CouiIconColors.Orange,
        CouiIconColors.Purple,
        CouiIconColors.Pink,
        CouiIconColors.Teal,
        CouiIconColors.Red,
        CouiIconColors.Indigo,
        CouiIconColors.Brown,
        CouiIconColors.Yellow,
    )
    return palette[Math.floorMod(icon.name.hashCode(), palette.size)]
}

/**
 * COUI 彩色图案图标：无方形外框、只有内部图案本身着色（系统设置同款），
 * 图案在 32dp 占位内居中、26dp 大小，全设置页逐项大小对齐、标题左缘一致。
 * [color] 可显式指定图案色，默认按图标语义取 COUI 纯色（见 [couiIconTileColor]）。
 */
@Composable
internal fun CouiIconTile(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    color: Color? = null,
    enabled: Boolean = true,
    showBadge: Boolean = false,
    endPadding: Dp = CouiDimens.IconEndPadding,
) {
    val glyphColor = color ?: couiIconTileColor(icon)
    Box(
        modifier = modifier
            .padding(end = endPadding)
            .size(CouiDimens.IconTileSize),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(CouiDimens.IconTileGlyph),
            tint = if (enabled) glyphColor else glyphColor.copy(alpha = 0.35f),
        )
        if (showBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.error, CircleShape),
            )
        }
    }
}

/**
 * 设置页与侧栏常用工具共用的图标定义（1.5.4 同源）：显式指定颜色的入口只在此
 * 定义一次，设置页行/宫格与侧栏卡片都引用同一份，改色只改这里、两处同步。
 * 未显式指定颜色的入口 color=null，两处都走 [couiIconTileColor] 同一语义色映射。
 */
internal data class CouiIconSpec(val icon: ImageVector, val color: Color? = null)

internal object CouiSettingsIcons {
    // 模型供应商：设置页行与宫格同为 Cloud + 蓝。
    val Models = CouiIconSpec(
        Icons.Rounded.Cloud, CouiIconColors.Blue,
    )
    // 技能：拼图块 Extension + 绿（1.7.6 用户选定，设置/侧栏/输入框技能键同源）。
    val Skills = CouiIconSpec(
        Icons.Rounded.Extension, CouiIconColors.Green,
    )
    // MCP 服务器：设置页宫格 AccountTree + 紫。
    val Mcp = CouiIconSpec(
        Icons.Rounded.AccountTree, CouiIconColors.Purple,
    )
    // 记忆地图宫格声明图标/色（实际渲染用下方定制球体 [CouiMemoryMapIcon]）。
    val MemoryMap = CouiIconSpec(
        Icons.Rounded.AccountTree, CouiIconColors.Teal,
    )
    // 条件工作流：与 MCP 同为 AccountTree，棕色区分（设置行显式覆盖语义紫）。
    val Conditional = CouiIconSpec(
        Icons.Rounded.AccountTree, CouiIconColors.Brown,
    )
    // 角色/角色扮演：设置页行与侧栏角色卡同为 SportsBar + 紫（1.5.5 统一，侧栏此前 SmartToy 不一致）。
    val Roleplay = CouiIconSpec(
        Icons.Rounded.SportsBar, CouiIconColors.Purple,
    )
    // 破甲提示词置顶行：Shield + 红。
    val Armor = CouiIconSpec(
        Icons.Rounded.Shield, Color(0xFFE5484D),
    )
}

/** 按共享定义渲染图标（与设置页 SettingsIcon 同一 CouiIconTile 参数）。 */
@Composable
internal fun CouiSpecIconTile(
    spec: CouiIconSpec,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showBadge: Boolean = false,
    endPadding: Dp = CouiDimens.IconEndPadding,
) = CouiIconTile(
    icon = spec.icon,
    modifier = modifier,
    color = spec.color,
    enabled = enabled,
    showBadge = showBadge,
    endPadding = endPadding,
)

/**
 * 悬浮球定制图标（1.5.6 继续重做，COUI 风格）：无框纯色、居中大球——
 * 浅蓝光晕圈 + COUI 蓝实心球 + 白色高光 + 右上橙色呼吸点，
 * 去掉 1.5.5 斜轨道弧（小尺寸显乱、与记忆地图撞脸）；设置页与侧栏共用。
 */
@Composable
internal fun CouiFloatingBallIcon(endPadding: Dp = CouiDimens.IconEndPadding) {
    Box(
        modifier = Modifier
            .padding(end = endPadding)
            .size(CouiDimens.IconTileSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(28.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                color = CouiIconColors.Blue.copy(alpha = 0.16f),
                radius = size.minDimension * 0.48f,
                center = center,
            )
            val radius = size.minDimension * 0.34f
            drawCircle(color = CouiIconColors.Blue, radius = radius, center = center)
            drawCircle(
                color = Color.White,
                radius = radius * 0.30f,
                center = Offset(center.x - radius * 0.34f, center.y - radius * 0.40f),
            )
            drawCircle(
                color = CouiIconColors.Orange,
                radius = size.minDimension * 0.13f,
                center = Offset(center.x + radius * 0.92f, center.y - radius * 0.92f),
            )
        }
    }
}

/**
 * 记忆地图定制图标（1.5.8 简约版，COUI 鲜亮纯色）：只留三颗纯色节点
 * （粉红/橙/亮蓝）+ 两条细连线，无白芯、无卫星点、无球体经纬线；
 * 设置页与侧栏共用，32dp 占位对齐。
 */
@Composable
internal fun CouiMemoryMapIcon(endPadding: Dp = CouiDimens.IconEndPadding) {
    Box(
        modifier = Modifier
            .padding(end = endPadding)
            .size(CouiDimens.IconTileSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(28.dp)) {
            val w = size.width
            val h = size.height
            val nodes = listOf(
                Offset(w * 0.24f, h * 0.72f) to CouiIconColors.Pink,
                Offset(w * 0.50f, h * 0.30f) to CouiIconColors.Orange,
                Offset(w * 0.78f, h * 0.66f) to CouiIconColors.Blue,
            )
            val linkColor = CouiIconColors.Indigo.copy(alpha = 0.40f)
            val linkWidth = size.minDimension * 0.07f
            for (i in 0 until nodes.lastIndex) {
                drawLine(
                    color = linkColor,
                    start = nodes[i].first,
                    end = nodes[i + 1].first,
                    strokeWidth = linkWidth,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            nodes.forEach { (pos, color) ->
                drawCircle(color = color, radius = size.minDimension * 0.16f, center = pos)
            }
        }
    }
}

/**
 * 工具档位定制图标（2.1.8 按效果图重做）：无背景无边框，仅橙色图案——
 * 三条粗圆角滑杆轨道，空心圆环滑块自上而下右→中→左阶梯排布，
 * 轨道在滑块两侧断开留白（裁剪实现，深浅底都透底）；与其他设置图标同为
 * 32dp 占位内 28dp 无框彩色图案。
 */
@Composable
internal fun CouiToolProfileIcon(
    enabled: Boolean = true,
    endPadding: Dp = CouiDimens.IconEndPadding,
) {
    Box(
        modifier = Modifier
            .padding(end = endPadding)
            .size(CouiDimens.IconTileSize)
            .alpha(if (enabled) 1f else 0.35f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(28.dp)) {
            val w = size.width
            val h = size.height
            val color = CouiIconColors.Orange
            val barLeft = w * 0.05f
            val barWidth = w * 0.90f
            val barThickness = h * 0.11f
            val knobOuterRadius = w * 0.155f
            val knobStroke = w * 0.085f
            val knobGap = w * 0.025f
            // 行中心纵坐标 to 滑块中心横坐标：右→中→左阶梯。
            val rows = listOf(0.22f to 0.69f, 0.50f to 0.50f, 0.78f to 0.31f)
            rows.forEach { (yFraction, knobFraction) ->
                val y = h * yFraction
                val knobX = w * knobFraction
                // 整条轨道裁成滑块左右两段：外端半圆、靠滑块端平切，
                // 短段（顶行右/底行左）自然成效果图的小截头。
                clipRect(right = knobX - knobOuterRadius - knobGap) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(barLeft, y - barThickness / 2f),
                        size = Size(barWidth, barThickness),
                        cornerRadius = CornerRadius(barThickness / 2f, barThickness / 2f),
                    )
                }
                clipRect(left = knobX + knobOuterRadius + knobGap) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(barLeft, y - barThickness / 2f),
                        size = Size(barWidth, barThickness),
                        cornerRadius = CornerRadius(barThickness / 2f, barThickness / 2f),
                    )
                }
                drawCircle(
                    color = color,
                    radius = knobOuterRadius - knobStroke / 2f,
                    center = Offset(knobX, y),
                    style = Stroke(width = knobStroke),
                )
            }
        }
    }
}

/**
 * 循环守卫定制图标（2.1.8 按效果图重做）：无背景无边框，仅绿色图案——
 * 中央实心盾牌（左内侧月牙镂空透底）+ 外圈双向循环箭头
 * （上弧自左绕顶指向右下、下弧自右绕底指向左上，旋转对称）；
 * 与其他设置图标同为 32dp 占位内 28dp 无框彩色图案。
 */
@Composable
internal fun CouiLoopGuardIcon(
    enabled: Boolean = true,
    endPadding: Dp = CouiDimens.IconEndPadding,
) {
    Box(
        modifier = Modifier
            .padding(end = endPadding)
            .size(CouiDimens.IconTileSize)
            .alpha(if (enabled) 1f else 0.35f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(28.dp)) {
            val w = size.width
            val h = size.height
            val color = CouiIconColors.Green
            // 盾牌 + 左内月牙镂空：EvenOdd 一次填充，镂空处透底不刷白。
            val shield = Path().apply {
                fillType = PathFillType.EvenOdd
                moveTo(w * 0.50f, h * 0.245f)
                cubicTo(w * 0.555f, h * 0.30f, w * 0.63f, h * 0.34f, w * 0.70f, h * 0.365f)
                cubicTo(w * 0.70f, h * 0.52f, w * 0.625f, h * 0.64f, w * 0.50f, h * 0.715f)
                cubicTo(w * 0.375f, h * 0.64f, w * 0.30f, h * 0.52f, w * 0.30f, h * 0.365f)
                cubicTo(w * 0.37f, h * 0.34f, w * 0.445f, h * 0.30f, w * 0.50f, h * 0.245f)
                close()
                // 月牙：上尖贴盾顶左坡、下尖近盾底，中间最宽。
                moveTo(w * 0.465f, h * 0.33f)
                cubicTo(w * 0.41f, h * 0.365f, w * 0.36f, h * 0.40f, w * 0.355f, h * 0.475f)
                cubicTo(w * 0.36f, h * 0.56f, w * 0.41f, h * 0.63f, w * 0.465f, h * 0.66f)
                cubicTo(w * 0.415f, h * 0.595f, w * 0.405f, h * 0.52f, w * 0.41f, h * 0.45f)
                cubicTo(w * 0.415f, h * 0.40f, w * 0.44f, h * 0.36f, w * 0.465f, h * 0.33f)
                close()
            }
            drawPath(color = color, path = shield)
            // 双向循环箭头：两段 150° 弧旋转对称，尾端圆头、头端三角箭头。
            val center = Offset(w * 0.50f, h * 0.50f)
            val arcRadius = w * 0.407f
            val arcStroke = w * 0.085f
            // 上弧 165°→315°（左略下绕顶到右上），下弧 345°→135°（右略上绕底到左下）。
            listOf(165f, 345f).forEach { startAngle ->
                drawArc(
                    color = color,
                    startAngle = startAngle,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                    size = Size(arcRadius * 2f, arcRadius * 2f),
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round),
                )
            }
            // 箭头：尖沿弧端切线方向伸出，底边沿径向展开。
            listOf(315f, 135f).forEach { endAngle ->
                val theta = endAngle * PI.toFloat() / 180f
                val radial = Offset(cos(theta), sin(theta))
                val tangent = Offset(-sin(theta), cos(theta))
                val end = center + radial * arcRadius
                val tip = end + tangent * (w * 0.14f)
                val base = end - tangent * (w * 0.02f)
                val headHalf = w * 0.088f
                val arrow = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(base.x + radial.x * headHalf, base.y + radial.y * headHalf)
                    lineTo(base.x - radial.x * headHalf, base.y - radial.y * headHalf)
                    close()
                }
                drawPath(color = color, path = arrow)
            }
        }
    }
}

/** COUI 开关：44×24 轨道、18 滑块、缓慢平滑动画；语义与点击区与系统开关一致。 */
@Composable
internal fun CouiSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val primary = MiuixTheme.colorScheme.primary
    val offColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val trackColor by animateColorAsState(
        targetValue = if (checked) primary else offColor,
        animationSpec = MotionTokens.fast(),
        label = "coui_switch_track",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) CouiDimens.SwitchTravel else 0.dp,
        animationSpec = MotionTokens.standard(),
        label = "coui_switch_thumb",
    )
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && onCheckedChange != null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange?.invoke(!checked)
            }
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .width(CouiDimens.SwitchTrackWidth)
                .height(CouiDimens.SwitchTrackHeight)
                .clip(CircleShape)
                .background(trackColor, CircleShape),
        ) {
            Box(
                modifier = Modifier
                    .offset(x = 3.dp + thumbOffset)
                    .align(Alignment.CenterStart)
                    .size(CouiDimens.SwitchThumb)
                    .clip(CircleShape)
                    .background(Color.White, CircleShape)
                    .border(0.5.dp, Color.Black.copy(alpha = 0.06f), CircleShape),
            )
        }
    }
}

/** 同名包装：Miuix Switch 的 COUI 形态，子页换 import 即生效。 */
@Composable
internal fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) = CouiSwitch(checked, onCheckedChange, modifier, enabled)

/**
 * 同名包装：分组白卡。扁平外观用主页同款抬升白卡色（深色为半透明白卡的等效色），
 * 玻璃外观保留 Miuix 卡面；圆角统一 COUI 24dp。布局/内边距语义与 Miuix Card 一致。
 */
@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = CouiDimens.CardRadius,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    colors: CardColors? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val flat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val palette = rememberFlatChatPalette()
    MiuixCard(
        // 阴影统一（2.1.8 定版）：余额胶囊同款同参数原样。
        modifier = modifier
            .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
            .balanceCapsuleDropShadow(cornerRadius = cornerRadius, elevationDp = 6f),
        cornerRadius = cornerRadius,
        insideMargin = insideMargin,
        colors = colors ?: if (flat) {
            CardDefaults.defaultColors(color = palette.surfaceElevated)
        } else {
            CardDefaults.defaultColors()
        },
        content = content,
    )
}

/** 同名包装：COUI 分组标题（14sp medium 次级色，标题上 24 / 下 8，左缘与卡内标题对齐）。 */
@Composable
internal fun SmallTitle(
    text: String,
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(
        start = 24.dp,
        end = 24.dp,
        top = CouiDimens.SectionTop,
        bottom = CouiDimens.SectionBottom,
    ),
) {
    val flat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    if (flat) {
        val palette = rememberFlatChatPalette()
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
            ),
            color = palette.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
                .fillMaxWidth()
                .padding(insideMargin),
        )
    } else {
        MiuixSmallTitle(text = text, modifier = modifier, insideMargin = insideMargin)
    }
}

/** 同名包装：COUI 基础行（行内边距 16/12、最小高 52），其余语义与 Miuix 一致。 */
@Composable
internal fun BasicComponent(
    title: String = "",
    modifier: Modifier = Modifier,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
    summary: String? = null,
    summaryColor: BasicComponentColors = BasicComponentDefaults.summaryColor(),
    startAction: (@Composable () -> Unit)? = null,
    endActions: (@Composable RowScope.() -> Unit)? = {},
    bottomAction: (@Composable () -> Unit)? = null,
    insideMargin: PaddingValues = CouiDimens.RowInsideMargin,
    onClick: (() -> Unit)? = null,
    role: Role? = null,
    enabled: Boolean = true,
) {
    MiuixBasicComponent(
        title = title,
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        titleColor = titleColor,
        summary = summary,
        summaryColor = summaryColor,
        startAction = startAction,
        endActions = endActions ?: {},
        bottomAction = bottomAction,
        insideMargin = insideMargin,
        onClick = onClick,
        role = role,
        enabled = enabled,
    )
}

/** 同名包装：COUI 跳转行（右侧当前值由调用方 endActions 给，箭头由 Miuix 绘制）。 */
@Composable
internal fun ArrowPreference(
    title: String,
    modifier: Modifier = Modifier,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
    summary: String? = null,
    summaryColor: BasicComponentColors = BasicComponentDefaults.summaryColor(),
    startAction: (@Composable () -> Unit)? = null,
    endActions: (@Composable RowScope.() -> Unit)? = {},
    insideMargin: PaddingValues = CouiDimens.RowInsideMargin,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    MiuixArrowPreference(
        title = title,
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        titleColor = titleColor,
        summary = summary,
        summaryColor = summaryColor,
        startAction = startAction,
        endActions = endActions ?: {},
        insideMargin = insideMargin,
        onClick = onClick,
        enabled = enabled,
    )
}

/**
 * 同名包装：COUI 开关行。整行点按与开关点按都只切换同一状态（与 Miuix 语义一致），
 * 开关本体换 COUI 44×24 形态；存储写入仍走调用方 onCheckedChange，不动运行时。
 */
@Composable
internal fun SwitchPreference(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
    summary: String? = null,
    summaryColor: BasicComponentColors = BasicComponentDefaults.summaryColor(),
    startAction: (@Composable () -> Unit)? = null,
    insideMargin: PaddingValues = CouiDimens.RowInsideMargin,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    MiuixBasicComponent(
        title = title,
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        titleColor = titleColor,
        summary = summary,
        summaryColor = summaryColor,
        startAction = startAction,
        endActions = {
            CouiSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
            // 开关放最右边：母行已删向下箭头，全部开关右缘同一竖线。
        },
        insideMargin = insideMargin,
        onClick = if (enabled) {
            {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
        } else {
            null
        },
        role = Role.Switch,
        enabled = enabled,
    )
}

/** 同名包装：COUI 勾选行（行参数统一，勾选本体保留 Miuix）。 */
@Composable
internal fun CheckboxPreference(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
    summary: String? = null,
    summaryColor: BasicComponentColors = BasicComponentDefaults.summaryColor(),
    startAction: (@Composable () -> Unit)? = null,
    checkboxLocation: CheckboxLocation = CheckboxLocation.Start,
    insideMargin: PaddingValues = CouiDimens.RowInsideMargin,
    enabled: Boolean = true,
) {
    MiuixCheckboxPreference(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        titleColor = titleColor,
        summary = summary,
        summaryColor = summaryColor,
        startAction = startAction,
        checkboxLocation = checkboxLocation,
        insideMargin = insideMargin,
        enabled = enabled,
    )
}

/** 同名包装：COUI 滑杆行（行参数统一，滑杆本体保留 Miuix）。 */
@Composable
internal fun SliderPreference(
    value: Float,
    onValueChange: (Float) -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
    summary: String? = null,
    summaryColor: BasicComponentColors = BasicComponentDefaults.summaryColor(),
    startAction: (@Composable () -> Unit)? = null,
    valueText: String? = null,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    MiuixSliderPreference(
        value = value,
        onValueChange = onValueChange,
        // 与其它 COUI 行同一最小行高，避免滑杆行比相邻行矮一截。
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        title = title,
        titleColor = titleColor,
        summary = summary,
        summaryColor = summaryColor,
        startAction = startAction,
        valueText = valueText,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
    )
}

/**
 * COUI 子页顶栏：左返回圆形按钮 + 居中粗体小标题 + 右侧操作区，与设置主页同一形态。
 * [titleAlpha] 由大标题折叠进度驱动：列表顶部为 0，滚动收起后渐显。
 */
@Composable
internal fun CouiTopBar(
    title: String,
    onBack: () -> Unit,
    trailingButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    titleAlpha: Float = 1f,
) {
    val palette = rememberFlatChatPalette()
    val safeInsets = WindowInsets.safeDrawing.only(
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(safeInsets)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .heightIn(min = 44.dp),
    ) {
        FlatCircleIconButton(
            onClick = onBack,
            size = 38.dp,
            contentDescription = stringResource(R.string.action_back),
            palette = palette,
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = palette.textPrimary,
            )
        }
        Text(
            text = title,
            style = MiuixTheme.textStyles.title3.copy(
                fontSize = CouiDimens.TopBarTitleSize,
                fontWeight = FontWeight.Bold,
            ),
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 52.dp)
                .alpha(titleAlpha),
        )
        if (trailingButton != null) {
            Box(
                modifier = Modifier.align(Alignment.CenterEnd),
                contentAlignment = Alignment.Center,
            ) {
                trailingButton()
            }
        } else {
            Spacer(modifier = Modifier.width(38.dp).align(Alignment.CenterEnd))
        }
    }
}

/** COUI 子页大标题：列表首项，滚动时收进顶栏小标题（折叠形态与设置主页一致）。 */
@Composable
internal fun CouiPageTitle(title: String, modifier: Modifier = Modifier) {
    val palette = rememberFlatChatPalette()
    Text(
        text = title,
        style = MiuixTheme.textStyles.title1.copy(
            fontSize = CouiDimens.PageTitleSize,
            fontWeight = FontWeight.Bold,
        ),
        color = palette.textPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
    )
}

/** COUI 行间分隔线：从标题处起、距卡片右缘 16dp。 */
@Composable
internal fun CouiRowDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = CouiDimens.DividerStart, end = 16.dp)
            .height(0.5.dp)
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
    )
}

/** COUI 右侧当前值文字（值 + 箭头形态，箭头由跳转行绘制）。 */
@Composable
internal fun CouiRowValue(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * COUI 搜索胶囊：圆角胶囊 + 放大镜 + 占位文案，聚焦/有输入时平滑展开「取消」，
 * 有输入时出现清除键；设置主页与全部子页搜索共用同一形态。
 * 外边距由调用方 modifier 给（主页与子页均为左右 16dp），胶囊本身不叠加。
 */
@Composable
internal fun CouiSearchCapsule(
    query: String,
    onQueryChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
) {
    val palette = rememberFlatChatPalette()
    val flat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val showCancel = focused || query.isNotEmpty()
    val fillColor = if (flat) {
        if (palette.isDark) Color(0xFF26272B) else Color.White
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    }
    val textColor = if (flat) palette.textPrimary else MiuixTheme.colorScheme.onBackground
    val hintColor = if (flat) {
        palette.textSecondary
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(CircleShape)
                .background(fillColor, CircleShape)
                .border(
                    1.dp,
                    if (palette.isDark) Color.White.copy(alpha = 0.14f)
                    else Color.Black.copy(alpha = 0.10f),
                    CircleShape,
                )
                .heightIn(min = 48.dp)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = hintColor,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = hint,
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 15.sp),
                        color = hintColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MiuixTheme.textStyles.body2.copy(
                        fontSize = 15.sp,
                        color = textColor,
                    ),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            onSearch?.invoke()
                            focusManager.clearFocus()
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = hintColor,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = showCancel,
            enter = expandHorizontally(animationSpec = MotionTokens.standard()) +
                fadeIn(animationSpec = MotionTokens.standard()),
            exit = shrinkHorizontally(animationSpec = MotionTokens.standard()) +
                fadeOut(animationSpec = MotionTokens.standard()),
        ) {
            Text(
                text = "取消",
                style = MiuixTheme.textStyles.body2.copy(fontSize = 15.sp),
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable {
                        onQueryChange("")
                        focusManager.clearFocus()
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** 同名包装：COUI 基础行（自定义内容版，技能/工具行用），参数与 Miuix 一致。 */
@Composable
internal fun BasicComponent(
    modifier: Modifier = Modifier,
    startAction: (@Composable () -> Unit)? = null,
    endActions: (@Composable RowScope.() -> Unit)? = {},
    bottomAction: (@Composable () -> Unit)? = null,
    insideMargin: PaddingValues = CouiDimens.RowInsideMargin,
    onClick: (() -> Unit)? = null,
    role: Role? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    MiuixBasicComponent(
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        startAction = startAction,
        endActions = endActions ?: {},
        bottomAction = bottomAction,
        insideMargin = insideMargin,
        onClick = onClick,
        role = role,
        enabled = enabled,
    ) {
        content(this)
    }
}

/** COUI 设置画布底色：浅色灰白、深色近黑，分组白卡靠底色差分层（与设置主页一致）。 */
@Composable
internal fun couiCanvasColor(): Color {
    val palette = rememberFlatChatPalette()
    return if (palette.isDark) Color(0xFF0E0F12) else Color(0xFFF6F7F9)
}

/** 同名包装：COUI 下拉行（右侧当前值 + 箭头，行距/行高与其它设置行一致）。 */
@Composable
internal fun GlassDropdownPreference(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    summary: String? = null,
    enabled: Boolean = true,
    startAction: (@Composable () -> Unit)? = null,
) {
    MiuixGlassDropdownPreference(
        title = title,
        items = items,
        selectedIndex = selectedIndex,
        onSelectedIndexChange = onSelectedIndexChange,
        modifier = modifier.heightIn(min = CouiDimens.RowMinHeight),
        backdrop = backdrop,
        summary = summary,
        enabled = enabled,
        startAction = startAction,
        insideMargin = CouiDimens.RowInsideMargin,
    )
}

/**
 * 子页列表嵌套滚动接线：玻璃外观顶栏靠它折叠大标题；COUI 扁平顶栏固定高度、
 * 不消费滚动量，若仍挂连接，连接会无上限吃掉全部滚动增量导致子页无法滑动
 * （1.3.4 真机回归）。扁平外观直接不挂，列表滚动与设置主页一致。
 */
@Composable
internal fun Modifier.couiNestedScroll(connection: NestedScrollConnection): Modifier =
    if (LocalChatShellMode.current == ChatShellMode.FlatMinimal) this
    else nestedScroll(connection)
