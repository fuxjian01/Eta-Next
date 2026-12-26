package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.coui.CouiDimens
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 长列表保持逐项组合，仅对分组首尾绘制分组卡片标准圆角，避免将大量动态行塞入单个容器。 */
@Composable
internal fun PreferenceGroupItem(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val flat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val palette = rememberFlatChatPalette()
    val cardColor = if (flat) palette.surfaceElevated else colors.surfaceContainer
    val radius = CouiDimens.CardRadius
    val surface = if (isFirst || isLast) {
        Modifier.squircleSurface(
            color = cardColor,
            topStart = if (isFirst) radius else 0.dp,
            topEnd = if (isFirst) radius else 0.dp,
            bottomStart = if (isLast) radius else 0.dp,
            bottomEnd = if (isLast) radius else 0.dp,
        )
    } else {
        Modifier.background(cardColor)
    }
    CompositionLocalProvider(LocalContentColor provides colors.onSurfaceContainer) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = CouiDimens.PageHorizontal)
                .padding(bottom = if (isLast) CouiDimens.GroupBottom else 0.dp)
                .then(surface),
        ) {
            content()
        }
    }
}
