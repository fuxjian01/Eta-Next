/*
 * YunX (云析) - AGPL-3.0, Copyright (C) 2026 CYQawa
 * Next 内置版设置页：COUI 分组白卡重组，删除主题/关于/更新/公告/支持等冗余设置，
 * 只保留下载必要项；多选一为下拉菜单，开关带震动。
 */
package com.yunx.app.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yunx.app.data.backup.AuthBackupManager
import com.yunx.app.data.download.DownloadSaver
import com.yunx.app.util.StorageDirs
import com.yunx.app.data.gopeed.GopeedEngine
import com.yunx.app.data.network.HttpClients
import com.yunx.app.data.prefs.SettingsRepository
import com.yunx.app.ui.SnackbarController
import com.yunx.app.ui.theme.ThemeController

@Composable
fun SettingsScreen(
    scrollBehavior: TopAppBarScrollBehavior,
    themeRowModifier: Modifier = Modifier,
    aboutRowModifier: Modifier = Modifier,
    supportRowModifier: Modifier = Modifier,
    engineRowModifier: Modifier = Modifier,
    linkOpenRowModifier: Modifier = Modifier,
    multiAccountRowModifier: Modifier = Modifier,
    onThemeClick: () -> Unit,
    onAboutClick: () -> Unit,
    onSupportClick: () -> Unit,
    onGopeedClick: () -> Unit,
    onLinkOpenClick: () -> Unit,
    onMultiAccountDownloadClick: () -> Unit,
    backupManager: AuthBackupManager,
    onCheckUpdate: () -> Unit,
    onPreviewUpdateSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val repo = remember { SettingsRepository(context) }
    var engineOn by remember { mutableStateOf(repo.downloadEngine == SettingsRepository.ENGINE_GOPEED) }
    var threads by remember { mutableIntStateOf(repo.downloadThreads) }
    var maxConcurrent by remember { mutableIntStateOf(repo.maxConcurrentDownloads) }
    var speedLimit by remember { mutableLongStateOf(repo.downloadSpeedLimit) }
    var retry by remember { mutableIntStateOf(repo.downloadRetryCount) }
    var downloadDirUri by remember { mutableStateOf(repo.downloadDirUri) }
    var engineDir by remember { mutableStateOf(repo.engineDownloadDir) }
    var quarkNoSave by remember { mutableStateOf(repo.quarkNoSaveDownload) }
    var keepLocked by remember { mutableStateOf(repo.keepDownloadWhenLocked) }
    var showSpeed by remember { mutableStateOf(repo.notificationShowSpeed) }
    var thumbnails by remember { mutableStateOf(repo.cloudThumbnails) }
    var clipboard by remember { mutableStateOf(repo.clipboardSuggestEnabled) }
    var proxyEnabled by remember { mutableStateOf(repo.proxyEnabled) }
    var showProxy by remember { mutableStateOf(false) }

    val dirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            if (engineOn) {
                val path = GopeedEngine.realPathFromTreeUri(uri)
                val dir = path?.let { runCatching { GopeedEngine.prepareDownloadDir(it.absolutePath) }.getOrNull() }
                if (dir != null) {
                    repo.engineDownloadDir = dir.absolutePath; engineDir = dir.absolutePath
                    SnackbarController.show("下载目录已更新")
                } else SnackbarController.show("这个位置拿不到真实路径，请换一个目录")
            } else {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
                repo.downloadDirUri = uri.toString(); downloadDirUri = uri.toString()
                SnackbarController.show("下载保存目录已更新")
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("设置", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        CouiGroup("下载") {
            CouiRow(Icons.Outlined.SwapHoriz, Color(0xFF2F7CF6), "下载引擎",
                if (engineOn) "Gopeed 引擎" else "内置分片下载器", engineRowModifier, onClick = onGopeedClick)
            CouiDivider()
            CouiDropdown(Icons.Outlined.Tune, Color(0xFF34C759), "下载线程数", "分片并发数，越大越快",
                listOf(4, 8, 16, 32, 64, 128).map { "$it 线程" },
                listOf(4, 8, 16, 32, 64, 128).indexOf(threads).coerceAtLeast(0)) { i ->
                threads = listOf(4, 8, 16, 32, 64, 128)[i]; repo.downloadThreads = threads
            }
            CouiDivider()
            CouiRow(Icons.Outlined.SwitchAccount, Color(0xFFAF52DE), "多账号下载",
                "多账号轮流取链，单文件多源提速", multiAccountRowModifier, onClick = onMultiAccountDownloadClick)
            CouiDivider()
            CouiRow(Icons.Outlined.FolderOpen, Color(0xFFFF9500), "下载保存目录",
                when {
                    engineOn && engineDir.isNotBlank() -> engineDir
                    engineOn -> "默认 ${StorageDirs.defaultDownloadPath()}"
                    else -> downloadDirUri?.let { "已自定义：${DownloadSaver.safDirDisplay(it)}" }
                        ?: "默认 ${StorageDirs.defaultDownloadPath()}"
                }, onClick = { runCatching { dirLauncher.launch(null) } })
            CouiDivider()
            CouiDropdown(Icons.Outlined.Layers, Color(0xFF5AC8FA), "最大同时下载任务数", "超出的任务排队等待",
                (1..10).map { "$it 个" }, (maxConcurrent - 1).coerceIn(0, 9)) { i ->
                maxConcurrent = i + 1; repo.maxConcurrentDownloads = maxConcurrent
            }
            if (!engineOn) {
                CouiDivider()
                CouiDropdown(Icons.Outlined.Speed, Color(0xFFFF3B30), "下载速度限制", "限制最高下载速度",
                    listOf("不限速", "1 MB/s", "5 MB/s", "10 MB/s", "20 MB/s", "50 MB/s"),
                    listOf(0L, 1_000_000L, 5_000_000L, 10_000_000L, 20_000_000L, 50_000_000L)
                        .indexOf(speedLimit).coerceAtLeast(0)) { i ->
                    speedLimit = listOf(0L, 1_000_000L, 5_000_000L, 10_000_000L, 20_000_000L, 50_000_000L)[i]
                    repo.downloadSpeedLimit = speedLimit
                }
                CouiDivider()
                CouiDropdown(Icons.Outlined.Refresh, Color(0xFF34C759), "失败自动重试", "失败后断点续传重试",
                    listOf("不重试", "1 次", "3 次", "5 次", "10 次"),
                    listOf(0, 1, 3, 5, 10).indexOf(retry).coerceAtLeast(0)) { i ->
                    retry = listOf(0, 1, 3, 5, 10)[i]; repo.downloadRetryCount = retry
                }
            }
            CouiDivider()
            CouiSwitch(Icons.Outlined.SwapHoriz, Color(0xFF2F7CF6), "免转存下载",
                "夸克直接换直链，不转存到自己网盘", quarkNoSave) {
                quarkNoSave = it; repo.quarkNoSaveDownload = it
            }
            CouiDivider()
            CouiSwitch(Icons.Outlined.Power, Color(0xFFFF9500), "锁屏后保持下载",
                "锁屏时维持网络继续下载", keepLocked) {
                keepLocked = it; repo.keepDownloadWhenLocked = it
            }
            CouiDivider()
            CouiSwitch(Icons.Outlined.Notifications, Color(0xFF5AC8FA), "通知栏显示速度",
                "下载通知里显示实时速度", showSpeed) {
                showSpeed = it; repo.notificationShowSpeed = it
            }
        }
        CouiGroup("体验") {
            CouiSwitch(Icons.Outlined.Image, Color(0xFFAF52DE), "列表缩略图",
                "文件列表里显示图片小图", thumbnails) {
                thumbnails = it; ThemeController.setCloudThumbnails(context, it)
            }
            CouiDivider()
            CouiSwitch(Icons.Outlined.ContentPaste, Color(0xFF34C759), "自动识别剪贴板",
                "复制分享链接后提示一键解析", clipboard) {
                clipboard = it; ThemeController.setClipboardSuggestEnabled(context, it)
            }
        }
        CouiGroup("网络") {
            CouiRow(Icons.Outlined.VpnKey, Color(0xFF2F7CF6), "网络代理",
                if (proxyEnabled) "已开启 ${repo.proxyHost}:${repo.proxyPort}" else "直连，点击配置",
                onClick = { showProxy = true })
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showProxy) {
        var host by remember { mutableStateOf(repo.proxyHost) }
        var port by remember { mutableStateOf(repo.proxyPort.toString()) }
        AlertDialog(
            onDismissRequest = { showProxy = false },
            title = { Text("网络代理") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用代理", Modifier.weight(1f))
                        Switch(checked = proxyEnabled, onCheckedChange = { proxyEnabled = it })
                    }
                    OutlinedTextField(host, { host = it }, label = { Text("代理主机") }, singleLine = true)
                    OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("端口") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    repo.proxyEnabled = proxyEnabled
                    repo.proxyHost = host.trim()
                    repo.proxyPort = port.toIntOrNull() ?: 7890
                    if (proxyEnabled && host.isNotBlank()) HttpClients.setProxy(host.trim(), repo.proxyPort)
                    else HttpClients.setProxy(null, 0)
                    showProxy = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showProxy = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun CouiGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface),
            content = content,
        )
    }
}

@Composable
private fun CouiDivider() {
    HorizontalDivider(Modifier.padding(start = 64.dp), thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
private fun CouiIcon(icon: ImageVector, color: Color) {
    Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(color),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun CouiRow(
    icon: ImageVector, color: Color, title: String, summary: String,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CouiIcon(icon, color)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp)
            Text(summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CouiSwitch(
    icon: ImageVector, color: Color, title: String, summary: String,
    checked: Boolean, onChange: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().clickable {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress); onChange(!checked)
        }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CouiIcon(icon, color)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp)
            Text(summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress); onChange(it)
        })
    }
}

@Composable
private fun CouiDropdown(
    icon: ImageVector, color: Color, title: String, summary: String,
    items: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CouiIcon(icon, color)
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 16.sp)
                Text(summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(items.getOrElse(selectedIndex) { "" }, fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            items.forEachIndexed { index, label ->
                DropdownMenuItem(
                    text = {
                        Text(label, color = if (index == selectedIndex)
                            MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    },
                    trailingIcon = if (index == selectedIndex) {
                        { Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary) }
                    } else null,
                    onClick = { expanded = false; onSelect(index) },
                )
            }
        }
    }
}
