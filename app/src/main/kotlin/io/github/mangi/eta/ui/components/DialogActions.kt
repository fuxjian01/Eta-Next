package io.github.mangi.eta.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 弹窗底部 OS4 操作按钮行：取消在左、确认在右，平分整行。
 * 任一文案较长（如「已知晓风险并开启」）时改上下整行排列（确认在上、取消在下），
 * 文字完整显示不省略、居中对齐；短文案保持左右平分不变。
 *
 * @param confirmText 确认按钮文案。
 * @param onCancel 取消回调。
 * @param onConfirm 确认回调。
 * @param modifier 根修饰符。
 * @param cancelText 取消按钮文案。
 * @param cancelEnabled 取消按钮是否可用。
 * @param confirmEnabled 确认按钮是否可用。
 * @param destructive 确认是否为破坏性操作（使用 error 配色）。
 */
@Composable
fun DialogActions(
    confirmText: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    cancelText: String? = null,
    cancelEnabled: Boolean = true,
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
) {
    val resolvedCancelText = cancelText ?: stringResource(R.string.action_cancel)
    // 平分宽度下约 7 个汉字即溢出省略；超长改整行上下排，杜绝「已晓风险并…」。
    val stacked = maxOf(confirmText.length, resolvedCancelText.length) > 7

    @Composable
    fun CancelButton(buttonModifier: Modifier) {
        GlassDialogButton(
            onClick = onCancel,
            enabled = cancelEnabled,
            role = GlassDialogButtonRole.Normal,
            modifier = buttonModifier,
        ) {
            Text(
                text = resolvedCancelText,
                style = MiuixTheme.textStyles.button,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
            )
        }
    }

    @Composable
    fun ConfirmButton(buttonModifier: Modifier) {
        GlassDialogButton(
            onClick = onConfirm,
            enabled = confirmEnabled,
            role = if (destructive) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
            modifier = buttonModifier,
        ) {
            Text(
                text = confirmText,
                style = MiuixTheme.textStyles.button,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
            )
        }
    }

    if (stacked) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ConfirmButton(Modifier.fillMaxWidth())
            CancelButton(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CancelButton(Modifier.weight(1f))
            ConfirmButton(Modifier.weight(1f))
        }
    }
}
