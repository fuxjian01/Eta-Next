package io.github.mangi.eta.ui.screens.backup

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.core.safeStackTrace
import io.github.mangi.eta.data.repository.backup.EtaBackupPreview
import io.github.mangi.eta.data.repository.backup.EtaBackupScope
import io.github.mangi.eta.data.repository.backup.EtaBackupSummary
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.CheckboxPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 数据备份（1.3.2 范围化）：导出先勾范围，导入先只读预览（范围/计数/导出时间）
 * 再勾要恢复的范围确认；未选范围保持本机现状。凭据类内容不随备份恢复，
 * 预览弹窗明示。范围与预览均走 EtaBackupRepository 同一套实现。
 */
@Composable
internal fun DataBackupScreen(
    context: Context,
    onBack: () -> Unit,
    onExport: suspend (OutputStream, Set<EtaBackupScope>) -> EtaBackupSummary,
    onImport: suspend (InputStream, Set<EtaBackupScope>) -> EtaBackupSummary,
    onInspectPreview: suspend (InputStream) -> EtaBackupPreview,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var exportScopes by remember { mutableStateOf(EtaBackupScope.ALL) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var importPreview by remember { mutableStateOf<EtaBackupPreview?>(null) }
    var importScopes by remember { mutableStateOf<Set<EtaBackupScope>>(emptySet()) }
    val showImportDialog = importPreview != null

    fun showFailure(throwable: Throwable) {
        if (throwable is CancellationException) throw throwable
        AndroidAgentLogger.error("Agent backup UI failed: type=${throwable.safeLogType()}\n${throwable.safeStackTrace()}")
        Toast.makeText(
            context,
            throwable.message ?: context.getString(R.string.data_backup_failed),
            Toast.LENGTH_LONG,
        ).show()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val scopes = exportScopes
        scope.launch {
            busy = true
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: error(context.getString(R.string.data_backup_file_open_failed))
                val summary = output.use { onExport(it, scopes) }
                Toast.makeText(
                    context,
                    context.getString(
                        R.string.data_backup_exported,
                        summary.conversationCount,
                        summary.providerCount,
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (throwable: Throwable) {
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 先只读预览：校验不过直接报错，不进入确认弹窗、不改本机数据。
        scope.launch {
            busy = true
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: error(context.getString(R.string.data_backup_file_open_failed))
                val preview = input.use { onInspectPreview(it) }
                pendingImportUri = uri
                importPreview = preview
                importScopes = preview.scopesPresent
            } catch (throwable: Throwable) {
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    val confirmImportText = if (busy) {
        stringResource(R.string.data_backup_working)
    } else {
        stringResource(R.string.action_import)
    }
    val onDismissImport: () -> Unit = {
        if (!busy) {
            importPreview = null
            pendingImportUri = null
            importScopes = emptySet()
        }
    }
    val onConfirmImport: () -> Unit = {
        val uri = pendingImportUri
        val scopes = importScopes
        if (uri != null && scopes.isNotEmpty()) {
            importPreview = null
            scope.launch {
                busy = true
                try {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error(context.getString(R.string.data_backup_file_open_failed))
                    val summary = input.use { onImport(it, scopes) }
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.data_backup_imported,
                            summary.conversationCount,
                            summary.providerCount,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (throwable: Throwable) {
                    showFailure(throwable)
                } finally {
                    pendingImportUri = null
                    importScopes = emptySet()
                    busy = false
                }
            }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.data_backup_title),
        onBack = onBack,
        overlay = {
            GlassDialog(
                show = showImportDialog,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.data_backup_import_confirm_title),
                summary = stringResource(R.string.data_backup_import_confirm_summary),
                onDismissRequest = onDismissImport,
            ) {
                importPreview?.let { preview ->
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        BackupPreviewLines(preview)
                        SmallTitle(stringResource(R.string.data_backup_import_scopes))
                        EtaBackupScope.entries
                            .filter { it in preview.scopesPresent }
                            .forEach { backupScope ->
                                CheckboxPreference(
                                    title = backupScopeLabel(backupScope),
                                    summary = backupScopeSummary(backupScope),
                                    checked = backupScope in importScopes,
                                    enabled = !busy,
                                    onCheckedChange = { checked ->
                                        importScopes = if (checked) {
                                            importScopes + backupScope
                                        } else {
                                            importScopes - backupScope
                                        }
                                    },
                                )
                            }
                        if (preview.secretsExcluded.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.data_backup_secrets_excluded),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                DialogActions(
                    confirmText = confirmImportText,
                    destructive = true,
                    cancelEnabled = !busy,
                    confirmEnabled = !busy && importScopes.isNotEmpty(),
                    onCancel = onDismissImport,
                    onConfirm = onConfirmImport,
                )
            }
        },
    ) {
        item(key = "warning") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.data_backup_warning_title),
                    summary = stringResource(R.string.data_backup_warning_summary),
                )
            }
        }
        item(key = "export_scopes") {
            SmallTitle(stringResource(R.string.data_backup_export_scopes))
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                EtaBackupScope.entries.forEach { backupScope ->
                    CheckboxPreference(
                        title = backupScopeLabel(backupScope),
                        summary = backupScopeSummary(backupScope),
                        checked = backupScope in exportScopes,
                        enabled = !busy,
                        onCheckedChange = { checked ->
                            exportScopes = if (checked) {
                                exportScopes + backupScope
                            } else {
                                exportScopes - backupScope
                            }
                        },
                    )
                }
                Text(
                    text = stringResource(R.string.data_backup_secrets_excluded),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        item(key = "actions") {
            SmallTitle(stringResource(R.string.data_backup_actions))
            Card(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = stringResource(R.string.data_backup_export),
                    summary = when {
                        busy -> stringResource(R.string.data_backup_working)
                        exportScopes.isEmpty() ->
                            stringResource(R.string.data_backup_no_scope_selected)
                        else -> null
                    },
                    enabled = !busy && exportScopes.isNotEmpty(),
                    endActions = {
                        if (busy) {
                            InfiniteProgressIndicator(size = 20.dp)
                        }
                    },
                    onClick = {
                        exportLauncher.launch(defaultBackupFileName())
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.data_backup_import),
                    summary = if (busy) stringResource(R.string.data_backup_working) else null,
                    enabled = !busy,
                    onClick = {
                        importLauncher.launch(arrayOf("application/json", "text/plain"))
                    },
                )
            }
        }
    }
}

@Composable
private fun BackupPreviewLines(preview: EtaBackupPreview) {
    val summary = preview.summary
    val exportedAtText = if (preview.exportedAt > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(preview.exportedAt))
    } else {
        "-"
    }
    val lines = buildList {
        add(stringResource(R.string.data_backup_preview_exported_at, exportedAtText))
        if (EtaBackupScope.CONVERSATIONS in preview.scopesPresent) {
            add(
                "${backupScopeLabel(EtaBackupScope.CONVERSATIONS)}：" +
                    "${summary.conversationCount} / ${summary.messageCount}",
            )
        }
        if (EtaBackupScope.PROVIDERS in preview.scopesPresent) {
            add("${backupScopeLabel(EtaBackupScope.PROVIDERS)}：${summary.providerCount}")
        }
        if (EtaBackupScope.MEMORY in preview.scopesPresent) {
            add("${backupScopeLabel(EtaBackupScope.MEMORY)}：${summary.memoryBytes} B")
        }
        if (EtaBackupScope.ROLEPLAY in preview.scopesPresent) {
            add("${backupScopeLabel(EtaBackupScope.ROLEPLAY)}：${summary.characterCount}")
        }
        if (EtaBackupScope.SETTINGS in preview.scopesPresent) {
            add("${backupScopeLabel(EtaBackupScope.SETTINGS)}：${summary.settingsCount}")
        }
        if (EtaBackupScope.MCP in preview.scopesPresent) {
            val names = preview.mcpServerNames.takeIf { it.isNotEmpty() }
                ?.joinToString("、")?.let { "（$it）" }.orEmpty()
            add("${backupScopeLabel(EtaBackupScope.MCP)}：${summary.mcpServerCount}$names")
        }
        if (EtaBackupScope.SKILLS in preview.scopesPresent) {
            val ids = preview.skillIds.takeIf { it.isNotEmpty() }
                ?.joinToString("、")?.let { "（$it）" }.orEmpty()
            add("${backupScopeLabel(EtaBackupScope.SKILLS)}：${summary.skillCount}$ids")
        }
    }
    Text(
        text = lines.joinToString("\n"),
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun backupScopeLabel(backupScope: EtaBackupScope): String = stringResource(
    when (backupScope) {
        EtaBackupScope.CONVERSATIONS -> R.string.data_backup_scope_conversations
        EtaBackupScope.PROVIDERS -> R.string.data_backup_scope_providers
        EtaBackupScope.MEMORY -> R.string.data_backup_scope_memory
        EtaBackupScope.ROLEPLAY -> R.string.data_backup_scope_roleplay
        EtaBackupScope.SETTINGS -> R.string.data_backup_scope_settings
        EtaBackupScope.MCP -> R.string.data_backup_scope_mcp
        EtaBackupScope.SKILLS -> R.string.data_backup_scope_skills
    },
)

@Composable
private fun backupScopeSummary(backupScope: EtaBackupScope): String = stringResource(
    when (backupScope) {
        EtaBackupScope.CONVERSATIONS -> R.string.data_backup_scope_conversations_summary
        EtaBackupScope.PROVIDERS -> R.string.data_backup_scope_providers_summary
        EtaBackupScope.MEMORY -> R.string.data_backup_scope_memory_summary
        EtaBackupScope.ROLEPLAY -> R.string.data_backup_scope_roleplay_summary
        EtaBackupScope.SETTINGS -> R.string.data_backup_scope_settings_summary
        EtaBackupScope.MCP -> R.string.data_backup_scope_mcp_summary
        EtaBackupScope.SKILLS -> R.string.data_backup_scope_skills_summary
    },
)

private fun defaultBackupFileName(): String =
    "Eta-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.eta-backup.json"
