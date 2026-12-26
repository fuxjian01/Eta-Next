package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.chat.shell.FlatCircleIconButton
import io.github.mangi.eta.ui.components.chat.shell.FlatChatPalette
import io.github.mangi.eta.ui.components.TopBarBackdrop
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.progressiveTopBarBackdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Edit
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import androidx.compose.ui.graphics.graphicsLayer

/**
 * 侧栏导航入口：图标 + 标题 + 可选右侧浅灰计数/说明。
 */
internal data class FlatPaneNavEntry(
    val icon: ImageVector,
    val title: String,
    val trailing: String? = null,
    val onClick: () -> Unit,
)

/**
 * 侧栏顶部：平时仅呈现品牌标题与多选管理入口；多选态切换为计数、全选/选未置顶与退出操作栏。
 */
@Composable
internal fun FlatPaneHeader(
    onCustomizeQuickCards: () -> Unit = {},
    selectionMode: Boolean = false,
    onNewConversation: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onOpenBrowser: () -> Unit = {},
    selectedCount: Int = 0,
    allSelected: Boolean = false,
    hasUnpinnedSelectable: Boolean = false,
    onToggleSelectAll: () -> Unit = {},
    onSelectUnpinned: () -> Unit = {},
    onExitSelectionMode: () -> Unit = {},
    containerColor: Color = Color.Transparent,
    backdrop: LayerBackdrop? = null,
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    val safeInsets = WindowInsets.safeDrawing.only(
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
    )

    // 侧栏顶部渐进模糊（2.1.7）：与设置页顶栏同组件同参数，列表滑入顶部渐进模糊淡出。
    TopBarBackdrop(
        progressiveBackdrop = progressiveTopBarBackdrop(backdrop),
        backgroundColor = containerColor,
        fallbackBrush = Brush.verticalGradient(
            listOf(containerColor, containerColor.copy(alpha = 0.92f), Color.Transparent),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(safeInsets)
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!selectionMode) {
            // 左上角圆形品牌图标：点击可更换、缩放与拖动。
            var showBrandEditor by remember { mutableStateOf(false) }
            Box(contentAlignment = Alignment.CenterStart) {
                PaneBrandIconButton(
                    diameter = GlassTopAppBarDefaults.ButtonSize,
                    onClick = { showBrandEditor = true },
                )
            }
            Spacer(Modifier.weight(1f)) // 1.5.5：logo 已删
            PaneBrandIconEditorSheet(
                show = showBrandEditor,
                onDismissRequest = { showBrandEditor = false },
                onChanged = {},
            )
            // 编辑常用工具入口：菜单键左边，与菜单键共用同一按键组件
            // PaneTopIconButton（颜色/大小/阴影全同，只换铅笔图标），
            // 不再自绘扁平圆底，避免与菜单键样式不一致（1.5.4）。
            PaneTopIconButton(
                icon = MiuixIcons.Glass.Edit,
                contentDescription = "编辑常用工具",
                backdrop = null,
                onClick = onCustomizeQuickCards,
            )
            PaneMoreMenuButton(
                backdrop = null,
                onNewConversation = onNewConversation,
                onOpenTerminal = onOpenTerminal,
                onOpenBrowser = onOpenBrowser,
            )
        } else {
            Text(
                text = stringResource(R.string.conversation_batch_selected_count, selectedCount),
                style = MiuixTheme.textStyles.body1.copy(
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (hasUnpinnedSelectable) {
                HeaderTextChip(
                    text = stringResource(R.string.conversation_batch_select_unpinned),
                    color = MiuixTheme.colorScheme.primary,
                    bgColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.10f),
                    onClick = onSelectUnpinned,
                )
            }
            HeaderTextChip(
                text = stringResource(
                    if (allSelected) R.string.conversation_batch_clear_all else R.string.conversation_batch_select_all,
                ),
                color = palette.textPrimary,
                bgColor = palette.surfaceMuted,
                onClick = onToggleSelectAll,
            )
            HeaderTextChip(
                text = stringResource(R.string.conversation_batch_done),
                color = palette.textSecondary,
                bgColor = Color.Transparent,
                onClick = onExitSelectionMode,
            )
        }
    }
    }
}

@Composable
private fun HeaderTextChip(
    text: String,
    color: Color,
    bgColor: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .then(if (bgColor != Color.Transparent) Modifier.background(bgColor, shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun SearchField(
    query: String,
    palette: FlatChatPalette,
    onSearchChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hint = stringResource(R.string.flat_pane_search_hint)
    // 1.5.6：侧栏底部搜索改 COUI 搜索胶囊同款参数（白填充/1dp 描边/18dp 图标/
    // 15sp 文案，与 CouiSearchCapsule 一致）+ 半透明毛玻璃观感（扁平外壳不做
    // 背景采样，靠半透明填充+柔和阴影呈现，避免扁平模式性能红线）。
    val frostedFill = if (palette.isDark) Color(0xFF26272B).copy(alpha = 0.72f)
        else Color.White.copy(alpha = 0.72f)
    Row(
        modifier = modifier
            .heightIn(min = 42.dp)
            // 阴影统一（2.1.8）：余额胶囊同款同参数（高 42dp 胶囊半径 21dp）。
            .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
            .balanceCapsuleDropShadow(cornerRadius = 21.dp, elevationDp = 6f)
            .clip(CircleShape)
            .background(frostedFill, CircleShape)
            .border(
                1.dp,
                if (palette.isDark) Color.White.copy(alpha = 0.14f)
                else Color.Black.copy(alpha = 0.10f),
                CircleShape,
            )
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = palette.textSecondary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = hint,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 15.sp),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onSearchChange,
                singleLine = true,
                textStyle = MiuixTheme.textStyles.body2.copy(
                    fontSize = 15.sp,
                    color = palette.textPrimary,
                ),
                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable { onSearchChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.page_clear_84fcd7),
                    modifier = Modifier.size(15.dp),
                    tint = palette.textSecondary,
                )
            }
        }
    }
}

/**
 * 侧栏导航分区：无外框卡片，纯粹靠行高与圆角选中态分隔，视觉噪音最低。
 */
@Composable
internal fun FlatPaneNavSection(
    entries: List<FlatPaneNavEntry>,
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        entries.forEach { entry ->
            val interaction = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = entry.onClick,
                    )
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = entry.icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = palette.textPrimary,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = entry.title,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val trailing = entry.trailing
                if (!trailing.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = trailing,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp),
                        color = palette.textSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 历史会话行（极简）。
 *
 * 选中态铺一层柔和浅底胶囊，而不是加竖条或描边；置顶与运行中只用一个极小的
 * 角标/圆点提示，保证扫视时不会被装饰元素抢走注意力。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FlatConversationRow(
    title: String,
    subtitle: String?,
    statusText: String?,
    selected: Boolean,
    isPinned: Boolean,
    isActiveRun: Boolean,
    selectionMode: Boolean = false,
    checked: Boolean = false,
    characterAvatar: (@Composable () -> Unit)?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit,
    onTogglePin: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    val rowShape = RoundedCornerShape(14.dp)
    val hasMeta = !subtitle.isNullOrBlank() || !statusText.isNullOrBlank()
    // 置顶行用品牌蓝底白字，优先级高于当前会话高亮。
    val pinnedActive = isPinned && !selectionMode
    val rowBg = when {
        pinnedActive -> Color(0xFF007AFF)
        selectionMode && checked -> MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.16f else 0.10f)
        !selectionMode && selected -> palette.surfaceMuted
        else -> Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 1.dp)
            .heightIn(min = 52.dp)
            .clip(rowShape)
            .then(
                if (rowBg != Color.Transparent) {
                    Modifier.background(rowBg, rowShape)
                } else {
                    Modifier
                },
            )
            // 当前会话行加一圈细黑线框，便于在列表里定位。
            .then(
                if (!selectionMode && selected && !pinnedActive) {
                    Modifier.border(0.7.dp, Color.Black, rowShape)
                } else {
                    Modifier
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = selectionMode,
            enter = MotionTokens.ExpandHorizontalFastEnter,
            exit = MotionTokens.CollapseHorizontalFastExit,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val boxColor = when {
                    isActiveRun -> palette.borderSubtle.copy(alpha = 0.4f)
                    checked -> MiuixTheme.colorScheme.primary
                    else -> Color.Transparent
                }
                val borderColor = when {
                    isActiveRun -> palette.textSecondary.copy(alpha = 0.25f)
                    checked -> MiuixTheme.colorScheme.primary
                    else -> palette.textSecondary.copy(alpha = 0.55f)
                }
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(boxColor, CircleShape)
                        .border(1.4.dp, borderColor, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked && !isActiveRun) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = Color.White,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
            }
        }
        if (characterAvatar != null) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                characterAvatar()
            }
            Spacer(modifier = Modifier.width(10.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 14.5.sp),
                    color = when {
                        pinnedActive -> Color.White
                        selectionMode && isActiveRun -> palette.textSecondary.copy(alpha = 0.65f)
                        else -> palette.textPrimary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isActiveRun) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.primary, CircleShape),
                    )
                }
            }
            if (hasMeta) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val meta = if (selectionMode && isActiveRun) {
                        stringResource(R.string.conversation_batch_running_protected)
                    } else {
                        subtitle?.takeIf { it.isNotBlank() } ?: statusText.orEmpty()
                    }
                    Text(
                        text = meta,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp),
                        color = if (pinnedActive) Color.White.copy(alpha = 0.82f) else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val extra = if (selectionMode && isActiveRun) null else statusText?.takeIf { it.isNotBlank() && it != meta }
                    if (extra != null) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = extra,
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                            color = palette.textSecondary.copy(alpha = 0.8f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (!selectionMode) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onMoreClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.action_more),
                    modifier = Modifier.size(17.dp),
                    tint = if (pinnedActive) Color.White.copy(alpha = 0.9f) else palette.textSecondary.copy(alpha = if (selected) 0.90f else 0.58f),
                )
            }
        }
    }
}

/**
 * Grok 式底部操作栏：左侧常驻圆角搜索胶囊，右侧权限与设置两个圆形按钮。
 */
@Composable
internal fun FlatPaneBottomBar(
    query: String,
    onSearchChange: (String) -> Unit,
    hasPermissionAttention: Boolean,
    hasUpdateAttention: Boolean = false,
    onOpenPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    selectionMode: Boolean = false,
    selectedCount: Int = 0,
    onRequestBatchMove: () -> Unit = {},
    onRequestBatchDelete: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    val haptic = LocalHapticFeedback.current
    val navInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(navInsets)
            .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (selectionMode) {
            val enabled = selectedCount > 0
            val moveShape = CircleShape
            val moveBg = if (enabled) palette.surfaceMuted else palette.surfaceMuted.copy(alpha = 0.55f)
            val moveFg = if (enabled) palette.textPrimary else palette.textSecondary.copy(alpha = 0.55f)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(moveShape)
                    .background(moveBg, moveShape)
                    .border(0.6.dp, palette.borderSubtle, moveShape)
                    .then(
                        if (enabled) {
                            Modifier.clickable(onClick = onRequestBatchMove)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DriveFileMove,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = moveFg,
                )
                Spacer(modifier = Modifier.size(5.dp))
                Text(
                    text = stringResource(R.string.project_move_batch_action),
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = moveFg,
                    maxLines = 1,
                )
            }

            val deleteShape = CircleShape
            val bgColor = if (enabled) {
                MiuixTheme.colorScheme.error
            } else {
                MiuixTheme.colorScheme.error.copy(alpha = 0.25f)
            }
            Row(
                modifier = Modifier
                    .weight(1.25f)
                    .heightIn(min = 42.dp)
                    .clip(deleteShape)
                    .background(bgColor, deleteShape)
                    .then(
                        if (enabled) {
                            Modifier.clickable(onClick = onRequestBatchDelete)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = Color.White.copy(alpha = if (enabled) 1f else 0.7f),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(
                    text = stringResource(R.string.conversation_batch_delete_action, selectedCount),
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color.White.copy(alpha = if (enabled) 1f else 0.7f),
                    maxLines = 1,
                )
            }
            return@Row
        }
        SearchField(
            query = query,
            palette = palette,
            onSearchChange = onSearchChange,
            modifier = Modifier.weight(1f),
        )

        FlatCircleIconButton(
            onClick = {
                // 1.5.6：侧栏设置按键轻震动（与工具栏卡片点按同档）。
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOpenSettings()
            },
            size = 42.dp,
            contentDescription = stringResource(
                if (hasUpdateAttention) {
                    R.string.conversation_settings_update_attention
                } else {
                    R.string.route_settings
                },
            ),
            palette = palette,
            modifier = Modifier.size(42.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                // 右下角设置齿轮改灰色（1.5.4）：主题次级灰，不用 COUI 彩色散列。
                tint = palette.textSecondary,
            )
            if (hasUpdateAttention) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 8.dp, end = 8.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.error, CircleShape),
                )
            }
        }
    }
}
