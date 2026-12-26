package io.github.mangi.eta.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.chat.shell.FlatCircleIconButton
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.coui.CouiDimens
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.CouiSearchCapsule
import io.github.mangi.eta.ui.components.coui.CouiSwitch
import io.github.mangi.eta.ui.components.coui.CouiTopBar
import io.github.mangi.eta.ui.components.coui.couiIconTileColor
import io.github.mangi.eta.ui.components.coui.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页统一尺寸令牌（8dp 网格）：主设置页、设置子页与 Token 页共用，
 * 页面内不再另写间距/圆角，避免同类卡片左右边距与组间距漂移。
 */
internal object SettingsDimens {
    /** 分组卡片距屏幕两侧。 */
    val PageHorizontal: Dp = CouiDimens.PageHorizontal

    /** 分组标题上方留白（与上一组卡片的间距，COUI 类别标题节奏）。 */
    val SectionTop: Dp = CouiDimens.SectionTop

    /** 分组标题与下方卡片之间。 */
    val SectionBottom: Dp = CouiDimens.SectionBottom

    /** 分组卡片下方留白。 */
    val GroupBottom: Dp = 8.dp

    /** 分组卡片圆角（COUI XL 档）。 */
    val CardRadius: Dp = CouiDimens.CardRadius

    /** 母项展开后子项组的左缩进（相对卡片左缘，同卡续排不加底衬）。 */
    val ChildIndent: Dp = CouiDimens.ChildIndent

    /** 行首图标尺寸与右侧留白，全设置页一致。 */
    val IconSize: Dp = 24.dp
    val IconEndPadding: Dp = CouiDimens.IconEndPadding

    /** COUI 彩色图标块：色块边长 / 内图标 / 圆角。 */
    val IconTileSize: Dp = CouiDimens.IconTileSize
    val IconTileGlyph: Dp = CouiDimens.IconTileGlyph
    val IconTileRadius: Dp = CouiDimens.IconTileRadius

    /** 行间分隔线左缩进：与行标题左缘对齐（行内边距 16 + 图标块 32 + 间距 12）。 */
    val DividerStart: Dp = CouiDimens.DividerStart
}

/** COUI 彩色图标块：委托共享 CouiIconTile，主页与全部子页同一形态。 */
@Composable
internal fun SettingsIconTile(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    color: Color? = null,
    enabled: Boolean = true,
    showBadge: Boolean = false,
    endPadding: Dp = SettingsDimens.IconEndPadding,
) {
    CouiIconTile(
        icon = icon,
        modifier = modifier,
        color = color,
        enabled = enabled,
        showBadge = showBadge,
        endPadding = endPadding,
    )
}

/** 图标块色板：委托共享色板，同一图标全设置页同色。 */
internal fun settingsIconTileColor(icon: ImageVector): Color = couiIconTileColor(icon)

/** COUI 行间分隔线：委托共享实现。 */
@Composable
internal fun SettingsRowDivider(modifier: Modifier = Modifier) {
    CouiRowDivider(modifier = modifier)
}

/**
 * 母设置项行：整行点击展开/收起子项；可选行尾开关（开关只管功能启停，
 * 点击开关不触发展开）。子项由 [SettingsChildGroup] 承接，禁止子设置
 * 再以顶层行散落在分组里。
 */
@Composable
internal fun SettingsMotherRow(
    title: String,
    icon: ImageVector?,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    switchChecked: Boolean? = null,
    onSwitchChange: ((Boolean) -> Unit)? = null,
    /** 右侧当前值文字（COUI 形态：值 + 箭头），为空不显示。 */
    value: String? = null,
    iconColor: Color? = null,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MotionTokens.standard(),
        label = "settings_mother_chevron",
    )
    BasicComponent(
        title = title,
        summary = summary,
        modifier = modifier,
        startAction = if (icon == null) {
            null
        } else {
            { SettingsIconTile(icon = icon, color = iconColor, enabled = enabled) }
        },
        endActions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(CouiDimens.TrailingChevronGap),
            ) {
                if (!value.isNullOrBlank()) {
                    Text(
                        text = value,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
                if (switchChecked != null && onSwitchChange != null) {
                    // COUI SwitchWithDivider：竖分隔线隔开主区域与开关，互不误触。
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(22.dp)
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
                    )
                    CouiSwitch(
                        checked = switchChecked,
                        onCheckedChange = onSwitchChange,
                        enabled = enabled,
                    )
                }
                // 带开关的母行不画向下小箭头：竖分隔线已表示还有更多信息，
                // 开关放最右边与普通开关行右缘对齐；无开关母行保留箭头。
                if (switchChecked == null || onSwitchChange == null) Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) {
                            R.string.ui_misc_collapse_description
                        } else {
                            R.string.ui_misc_expand_description
                        },
                    ),
                    modifier = Modifier
                        .size(CouiDimens.TrailingChevronSize)
                        .rotate(chevronRotation),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        },
        onClick = onToggleExpanded,
        enabled = enabled,
    )
}

/**
 * 母项的子项组：同卡内续排（COUI 形态，不加底衬），左缩进一档拉开层级；
 * 展开/收起走全仓统一的平滑展开动画。
 */
@Composable
internal fun SettingsChildGroup(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    indent: Dp = SettingsDimens.ChildIndent,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = expanded,
        enter = MotionTokens.ExpandEnter,
        exit = MotionTokens.CollapseExit,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = indent,
                    bottom = 4.dp,
                ),
            content = content,
        )
    }
}

/** 设置页顶栏：委托共享 CouiTopBar，主页与全部子页同一顶栏。 */
@Composable
internal fun FlatSettingsTopBar(
    title: String,
    onBack: () -> Unit,
    trailingButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** 小标题透明度：大标题在列表顶部时为 0，滚动收起后渐显（COUI 折叠）。 */
    titleAlpha: Float = 1f,
) {
    CouiTopBar(
        title = title,
        onBack = onBack,
        trailingButton = trailingButton,
        modifier = modifier,
        titleAlpha = titleAlpha,
    )
}

/**
 * 分组小标题：轻灰、字距略松，与下方卡片留出呼吸感。
 */
@Composable
internal fun FlatSettingsSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    Text(
        text = title,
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
            .padding(start = 24.dp, end = 24.dp, top = SettingsDimens.SectionTop, bottom = SettingsDimens.SectionBottom),
    )
}

/**
 * 分组卡片：24dp 大圆角 + 极细描边的抬升纯色卡，用于包裹一组设置项。
 *
 * 不做阴影叠加（设置页元素密集，多层阴影会显脏），只靠描边与底色区分层级。
 */
@Composable
internal fun FlatSettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = rememberFlatChatPalette()
    val shape = RoundedCornerShape(SettingsDimens.CardRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsDimens.PageHorizontal)
            .clip(shape)
            .background(palette.surfaceElevated, shape)
            .border(0.5.dp, palette.borderSubtle, shape),
        content = content,
    )
}

/** COUI 搜索胶囊：委托共享 CouiSearchCapsule，主页与全部子页搜索同一形态。 */
@Composable
internal fun SettingsSearchCapsule(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    CouiSearchCapsule(
        query = query,
        onQueryChange = onQueryChange,
        hint = stringResource(R.string.flat_settings_search_hint),
        modifier = modifier.padding(horizontal = SettingsDimens.PageHorizontal),
    )
}
