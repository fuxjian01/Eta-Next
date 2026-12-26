package io.github.mangi.eta.ui.screens.enhance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.device.isValidSuPath
import io.github.mangi.eta.ui.state.description
import io.github.mangi.eta.ui.state.rememberDeviceCapabilities
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.nextai.NextAiActionRow
import io.github.mangi.eta.ui.components.nextai.NextAiArrowPreference
import io.github.mangi.eta.ui.components.nextai.NextAiInlineError
import io.github.mangi.eta.ui.model.AgentSystemEnhanceAction
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField

@Composable
fun SystemEnhanceScreen(
    onAction: (AgentSystemEnhanceAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val capabilities = rememberDeviceCapabilities()
    val canRequestRoot = capabilities.root.suPresent && !capabilities.root.isGranted
    val rootButtonText = stringResource(
        if (canRequestRoot) R.string.capability_root_request else R.string.capability_root_refresh,
    )
    val onRootAction: () -> Unit = {
        onAction(
            if (canRequestRoot) AgentSystemEnhanceAction.RequestRoot else AgentSystemEnhanceAction.RefreshRoot,
        )
    }

    val customSuPath by RootAccess.customSuPath.collectAsStateWithLifecycle()
    var showSuPathDialog by remember { mutableStateOf(false) }

    ScaffoldPage(
        title = stringResource(R.string.capability_enhancements),
        onBack = { onAction(AgentSystemEnhanceAction.NavigateBack) },
        modifier = modifier,
        overlay = {
            SuPathDialog(
                show = showSuPathDialog,
                current = customSuPath,
                onDismiss = { showSuPathDialog = false },
                onSave = { path ->
                    showSuPathDialog = false
                    RootAccess.setCustomSuPath(context.applicationContext, path)
                },
            )
        },
    ) {
        item(key = "access") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                BasicComponent(
                    title = "Root",
                    summary = capabilities.root.description(context),
                    endActions = {
                        TextButton(
                            text = rootButtonText,
                            enabled = !capabilities.root.isChecking,
                            minWidth = 0.dp,
                            minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            onClick = onRootAction,
                        )
                    },
                )
                // 部分 Root 方案的 su 不在默认路径（或被隐藏），可以指定 su 的绝对路径；所有 Root 进程都用它启动。
                NextAiArrowPreference(
                    title = stringResource(R.string.next_root_su_path_title),
                    summary = customSuPath ?: stringResource(R.string.next_root_su_path_auto),
                    icon = Icons.Rounded.Code,
                    enabled = !capabilities.root.isChecking,
                    onClick = { showSuPathDialog = true },
                )
                BasicComponent(
                    title = stringResource(R.string.capability_xposed_service),
                    summary = stringResource(
                        if (capabilities.xposedConnected) R.string.capability_xposed_connected
                        else R.string.capability_xposed_disconnected,
                    ),
                )
            }
        }
        item(key = "framework-help") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.capability_xposed_help),
                    summary = stringResource(R.string.capability_xposed_help_summary),
                )
            }
        }
        item(key = "root-features") {
            SmallTitle(stringResource(R.string.capability_root_features))
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.capability_root_device),
                    summary = stringResource(R.string.capability_root_device_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_root_data),
                    summary = stringResource(R.string.capability_root_data_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_root_linux),
                    summary = stringResource(R.string.capability_root_linux_summary),
                )
            }
        }
        item(key = "hook-features") {
            SmallTitle(stringResource(R.string.capability_system_features))
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.capability_hook_google),
                    summary = stringResource(R.string.capability_hook_google_summary),
                )
                BasicComponent(
                    title = stringResource(R.string.capability_hook_accessibility),
                    summary = stringResource(R.string.capability_hook_accessibility_summary),
                )
            }
        }
    }
}

@Composable
private fun SuPathDialog(
    show: Boolean,
    current: String?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit,
) {
    val fieldState = rememberTextFieldState()
    LaunchedEffect(show) {
        if (show) fieldState.setTextAndPlaceCursorAtEnd(current.orEmpty())
    }
    val text = fieldState.text.toString().trim()
    val valid = text.isEmpty() || isValidSuPath(text)
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.next_root_su_path_title),
        summary = stringResource(R.string.next_root_su_path_dialog_summary),
        onDismissRequest = onDismiss,
    ) {
        Column {
            GlassTextField(
                state = fieldState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.ui_absolute_path_9ac6fc),
                useLabelAsPlaceholder = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            if (!valid) {
                NextAiInlineError(
                    message = stringResource(R.string.next_root_su_path_invalid),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (current != null) {
                NextAiActionRow(
                    text = stringResource(R.string.next_root_su_path_reset),
                    icon = Icons.Rounded.Refresh,
                    onClick = { onSave(null) },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            DialogActions(
                confirmText = stringResource(R.string.next_root_su_path_save),
                confirmEnabled = valid && text != current.orEmpty(),
                onCancel = onDismiss,
                onConfirm = { onSave(text.ifEmpty { null }) },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}
