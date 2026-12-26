package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.checkpoint.FileCheckpoint
import io.github.mangi.eta.agent.checkpoint.FileCheckpointSettings
import io.github.mangi.eta.agent.checkpoint.FileCheckpointStore
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 文件检查点详情（1.3.2）：保留上限（高级）+ 最近快照列表 + 一键回滚入口。
 * 开关在母选项行（Prefs 同一份存储）；这里只做详情与回滚动作。
 * Android 路径直接写回；Linux 环境快照路径属于 rootfs 命名空间，
 * 设置页不假装能写回，明确标注需在原环境处理。
 */
@Composable
internal fun CheckpointSettingsRows() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val root = remember(context) { FileCheckpointStore.rootDir(context.filesDir) }
    var checkpoints by remember { mutableStateOf<List<FileCheckpoint>?>(null) }
    var totalBytes by remember { mutableStateOf(0L) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmRestoreId by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var maxCount by remember { mutableStateOf(FileCheckpointSettings.maxCount()) }
    var maxTotalMb by remember { mutableStateOf(FileCheckpointSettings.maxTotalMb()) }
    var advancedExpanded by remember { mutableStateOf(false) }

    suspend fun reload() {
        val (list, bytes) = withContext(Dispatchers.IO) {
            FileCheckpointStore.list(root) to FileCheckpointStore.totalBytes(root)
        }
        checkpoints = list
        totalBytes = bytes
    }

    LaunchedEffect(root) { reload() }

    val list = checkpoints
    Text(
        text = when {
            list == null -> "正在读取检查点…"
            list.isEmpty() -> "暂无检查点。Agent 改文件前会自动快照，之后可在这里回滚。"
            else -> "共 ${list.size} 份快照，占用 ${formatBytes(totalBytes)}。" +
                "回滚把文件恢复到 Agent 改动前的样子（新建文件回滚即删除）。"
        },
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
    notice?.let { message ->
        Text(
            text = message,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }

    // 高级折叠：保留上限默认收起。
    TextButton(
        text = if (advancedExpanded) "高级：保留上限（收起）" else "高级：保留上限",
        onClick = { advancedExpanded = !advancedExpanded },
        modifier = Modifier.padding(horizontal = 8.dp),
    )
    if (advancedExpanded) {
        val countOptions = listOf(20, 50, 100, 200, 500)
        GlassSpinnerPreference(
            title = "最多保留份数",
            items = countOptions.map { DropdownItem(text = "$it 份") },
            selectedIndex = countOptions.indexOf(maxCount).takeIf { it >= 0 } ?: 1,
            onSelectedIndexChange = { index ->
                maxCount = countOptions[index]
                FileCheckpointSettings.setMaxCount(maxCount)
                scope.launch {
                    withContext(Dispatchers.IO) {
                        FileCheckpointStore.prune(
                            root,
                            maxCount = maxCount,
                            maxTotalBytes = FileCheckpointSettings.maxTotalBytes(),
                        )
                    }
                    reload()
                }
            },
        )
        val sizeOptions = listOf(50, 100, 200, 500, 1024)
        GlassSpinnerPreference(
            title = "总占用上限",
            items = sizeOptions.map { DropdownItem(text = "$it MB") },
            selectedIndex = sizeOptions.indexOf(maxTotalMb).takeIf { it >= 0 } ?: 1,
            onSelectedIndexChange = { index ->
                maxTotalMb = sizeOptions[index]
                FileCheckpointSettings.setMaxTotalMb(maxTotalMb)
                scope.launch {
                    withContext(Dispatchers.IO) {
                        FileCheckpointStore.prune(
                            root,
                            maxCount = FileCheckpointSettings.maxCount(),
                            maxTotalBytes = FileCheckpointSettings.maxTotalBytes(),
                        )
                    }
                    reload()
                }
            },
        )
    }

    list.orEmpty().take(MAX_SHOWN).forEach { checkpoint ->
        CheckpointRow(
            checkpoint = checkpoint,
            busy = busy,
            confirming = confirmRestoreId == checkpoint.id,
            onRestoreClick = {
                if (confirmRestoreId != checkpoint.id) {
                    confirmRestoreId = checkpoint.id
                    notice = null
                } else {
                    confirmRestoreId = null
                    busy = true
                    scope.launch {
                        val restored = withContext(Dispatchers.IO) {
                            FileCheckpointStore.restoreLocal(root, checkpoint.id)
                        }
                        busy = false
                        notice = if (restored) {
                            "已回滚：${checkpoint.fileName}"
                        } else {
                            "回滚失败：${checkpoint.fileName}（文件可能被占用或无权限）"
                        }
                        reload()
                    }
                }
            },
        )
    }
    if ((list?.size ?: 0) > MAX_SHOWN) {
        Text(
            text = "仅显示最近 $MAX_SHOWN 份，其余按上限自动清理。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    if (!list.isNullOrEmpty()) {
        TextButton(
            text = when {
                busy -> "处理中…"
                confirmClear -> "确认清空全部检查点？"
                else -> "清空全部检查点"
            },
            enabled = !busy,
            onClick = {
                if (!confirmClear) {
                    confirmClear = true
                } else {
                    confirmClear = false
                    busy = true
                    scope.launch {
                        val removed = withContext(Dispatchers.IO) {
                            FileCheckpointStore.clear(root)
                        }
                        busy = false
                        notice = "已清空 $removed 份检查点"
                        reload()
                    }
                }
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun CheckpointRow(
    checkpoint: FileCheckpoint,
    busy: Boolean,
    confirming: Boolean,
    onRestoreClick: () -> Unit,
) {
    val isLinux = checkpoint.environment.equals("linux", ignoreCase = true)
    val timeText = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        .format(Date(checkpoint.createdAt))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = checkpoint.fileName,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = buildString {
                    append(timeText)
                    append(" · ")
                    append(checkpoint.path)
                    if (!checkpoint.existed) append(" · 新建文件")
                    if (checkpoint.note.isNotBlank()) append(" · ${checkpoint.note}")
                    if (isLinux) append(" · Linux 环境快照，设置页不可直接回滚")
                },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (checkpoint.restorable && !isLinux) {
            TextButton(
                text = if (confirming) "确认回滚？" else "回滚",
                enabled = !busy,
                onClick = onRestoreClick,
            )
        } else {
            Text(
                text = "不可回滚",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
    Spacer(modifier = Modifier.height(2.dp))
}

private const val MAX_SHOWN = 10

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
