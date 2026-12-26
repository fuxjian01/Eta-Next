package io.github.mangi.eta.ui.screens.providers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.data.model.MAX_EXTRA_API_KEYS
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 多 Key 轮换的备用 Key 编辑区（Next 1.3.2 P2）。
 *
 * 接线方式（协调者）：在供应商详情的 API Key 字段下方、仅 API Key 模式显示：
 * ```
 * ProviderExtraKeysSection(
 *     extraApiKeys = draft.extraApiKeys,
 *     enabled = enabled,
 *     onExtraApiKeysChange = { onDraftChange(draft.copy(extraApiKeys = it)) },
 * )
 * ```
 * 保存链路已通：ProviderConfigDraft.extraApiKeys → buildUpdatedProvider 规范化 →
 * ProviderEntity.extra_api_keys_json → RuntimeConfigRepository → AgentModelRetry 自动切换并提示。
 */
@Composable
internal fun ProviderExtraKeysSection(
    extraApiKeys: List<String>,
    enabled: Boolean,
    onExtraApiKeysChange: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "备用 API Key（多 Key 轮换）",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = "主 Key 失效时自动切换",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        extraApiKeys.forEachIndexed { index, extraKey ->
            key(index) {
                ExtraKeyRow(
                    label = "备用 Key ${index + 1}",
                    value = extraKey,
                    enabled = enabled,
                    onValueChange = { updated ->
                        onExtraApiKeysChange(
                            extraApiKeys.toMutableList().also { it[index] = updated },
                        )
                    },
                    onRemove = {
                        onExtraApiKeysChange(
                            extraApiKeys.toMutableList().also { it.removeAt(index) },
                        )
                    },
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
        if (extraApiKeys.size < MAX_EXTRA_API_KEYS) {
            TextButton(
                text = "添加备用 Key",
                enabled = enabled,
                onClick = { onExtraApiKeysChange(extraApiKeys + "") },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = "最多 $MAX_EXTRA_API_KEYS 个备用 Key",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun ExtraKeyRow(
    label: String,
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val state = rememberDraftTextFieldState(value, onValueChange)
    var visible by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SecureTextField(
            state = state,
            label = label,
            enabled = enabled,
            visible = visible,
            trailingIcon = {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        imageVector = if (visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        contentDescription = if (visible) "隐藏" else "显示",
                    )
                }
            },
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove, enabled = enabled) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "删除$label",
            )
        }
    }
}
