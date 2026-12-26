package io.github.mangi.eta.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.ChevronBackward
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 顶栏返回键与动作键统一直径，左右圆圈同大。 */
private val TOP_BAR_BUTTON_DIAMETER = 44.dp

/**
 * 把可点击节点的布局/命中范围提升到至少 [minSize]，内容仍按原尺寸居中绘制（视觉尺寸不变）。
 * 与 clickable/pointerInput 处于同一 Modifier 链时，节点边界即命中边界；父级约束更小时以父级为准。
 * 项目未直接依赖 material3，故不用 minimumInteractiveComponentSize，改用等价的 layout 实现。
 */
internal fun Modifier.minimumTouchTarget(minSize: Dp = 44.dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val minPx = minSize.roundToPx()
    val width = maxOf(placeable.width, minPx).coerceAtMost(constraints.maxWidth)
    val height = maxOf(placeable.height, minPx).coerceAtMost(constraints.maxHeight)
    layout(width, height) {
        placeable.placeRelative((width - placeable.width) / 2, (height - placeable.height) / 2)
    }
}

/**
 * 二级页面统一 OS4 玻璃返回按钮，保持图标、语义、RTL 方向与点击区域一致。
 */
@Composable
fun TopBarBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
) {
    GlassIconButton(
        onClick = onClick,
        backdrop = backdrop,
        // 图标视觉 28.dp 不变，命中/无障碍边界至少 44.dp；合并后代语义使返回描述与按钮角色同节点。
        // 与动作按钮同一显式直径（44dp），左右两键圆圈大小一致。
        modifier = modifier
            .size(TOP_BAR_BUTTON_DIAMETER)
            .minimumTouchTarget()
            .semantics(mergeDescendants = true) { role = Role.Button },
    ) {
        Icon(
            imageVector = MiuixIcons.Glass.ChevronBackward,
            contentDescription = stringResource(R.string.action_back),
            modifier = Modifier.size(28.dp),
            tint = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/**
 * 玻璃顶栏内的动作按钮：统一 28.dp Glass 图标尺寸，并在禁用态阻断点击与补齐无障碍语义。
 */
@Composable
internal fun TopBarActionButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    backdrop: Backdrop? = null,
    tint: Color = MiuixTheme.colorScheme.onSurface,
) {
    val resolvedTint = if (enabled) tint else MiuixTheme.colorScheme.disabledOnSecondaryVariant
    GlassIconButton(
        onClick = { if (enabled) onClick() },
        backdrop = backdrop,
        modifier = modifier
            .size(TOP_BAR_BUTTON_DIAMETER)
            .minimumTouchTarget()
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (!enabled) disabled()
            },
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(28.dp),
            tint = resolvedTint,
        )
    }
}
