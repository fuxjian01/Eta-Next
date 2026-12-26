package io.github.mangi.eta.ui.screens.plugins

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.mangi.eta.agent.quark.QuarkApiClient
import io.github.mangi.eta.agent.quark.QuarkDownloadEngine
import io.github.mangi.eta.agent.quark.QuarkDownloadStatus
import io.github.mangi.eta.agent.quark.QuarkDownloadTask
import io.github.mangi.eta.agent.quark.QuarkException
import io.github.mangi.eta.agent.quark.QuarkFile
import io.github.mangi.eta.agent.quark.QuarkLoginExpiredException
import io.github.mangi.eta.agent.quark.QuarkSessionStore
import io.github.mangi.eta.agent.quark.QuarkSettings
import io.github.mangi.eta.agent.quark.QuarkShareLinks
import io.github.mangi.eta.agent.quark.QuarkSort
import io.github.mangi.eta.ui.components.CouiProgressiveBlurPage
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.chat.shell.FlatCircleIconButton
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.coui.CouiIconColors
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiSearchCapsule
import io.github.mangi.eta.ui.components.coui.Switch
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.screens.settings.FlatSettingsGroupCard
import io.github.mangi.eta.ui.screens.settings.FlatSettingsSectionHeader
import io.github.mangi.eta.ui.screens.settings.FlatSettingsTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class QuarkCrumb(val fid: String, val name: String)

private enum class QuarkDialog { NONE, ACTIONS, RENAME, NEW_FOLDER, SHARE_SAVE, MOVE, DELETE, LOGOUT }

/**
 * 夸克网盘原生页：手动登录（WebView 抓 Cookie 加密存本机）+ 原生文件管理 +
 * 分片下载 + 下载设置（母选项展开子项）。不走虚拟屏、不操作网页做文件管理。
 */
@Composable
internal fun QuarkDriveScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val palette = rememberFlatChatPalette()
    val scope = rememberCoroutineScope()

    var loggedIn by remember { mutableStateOf(QuarkSessionStore.isLoggedIn(context)) }
    var accountLabel by remember { mutableStateOf(QuarkSettings.accountLabel(context)) }
    var capacityText by remember { mutableStateOf("") }
    var showLogin by remember { mutableStateOf(false) }
    var loginExpired by remember { mutableStateOf(false) }

    var path by remember { mutableStateOf(listOf(QuarkCrumb("0", "全部文件"))) }
    var files by remember { mutableStateOf<List<QuarkFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(QuarkSort.UPDATED_DESC) }
    var searching by remember { mutableStateOf(false) }

    var dialog by remember { mutableStateOf(QuarkDialog.NONE) }
    var selected by remember { mutableStateOf<QuarkFile?>(null) }
    var settingsExpanded by remember { mutableStateOf(false) }
    var concurrency by remember { mutableStateOf(QuarkSettings.concurrency(context)) }
    var wifiOnly by remember { mutableStateOf(QuarkSettings.wifiOnly(context)) }
    var downloadDir by remember { mutableStateOf(QuarkSettings.downloadDir(context)) }
    var downloadDirCustom by remember { mutableStateOf(QuarkSettings.downloadDirCustom(context)) }
    val customDirField = rememberTextFieldState(QuarkSettings.customDownloadDir(context))
    val dirPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            QuarkSettings.setCustomTreeUri(context, uri.toString())
            downloadDirCustom = true
            downloadDir = QuarkSettings.downloadDir(context)
            notice = "下载目录已设为 $downloadDir"
        }
    }

    val downloads by QuarkDownloadEngine.tasks.collectAsState()

    fun fail(error: Throwable) {
        if (error is QuarkLoginExpiredException) {
            loginExpired = true
            notice = error.message
        } else {
            notice = (error as? QuarkException)?.message ?: "操作没完成，检查网络后重试"
        }
    }

    fun refresh() {
        if (!loggedIn) return
        loading = true
        scope.launch {
            try {
                val api = QuarkApiClient.fromStoredSession(context)
                val result = withContext(Dispatchers.IO) {
                    if (searching && query.isNotBlank()) api.search(query.trim())
                    else api.list(path.last().fid, sort)
                }
                files = result
                loginExpired = false
            } catch (error: Exception) {
                fail(error)
            } finally {
                loading = false
            }
        }
    }

    fun runAction(success: String, block: (QuarkApiClient) -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block(QuarkApiClient.fromStoredSession(context)) }
                notice = success
                dialog = QuarkDialog.NONE
                refresh()
            } catch (error: Exception) {
                fail(error)
            }
        }
    }

    LaunchedEffect(Unit) {
        QuarkDownloadEngine.restore(context)
        if (loggedIn) {
            refresh()
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        QuarkApiClient.fromStoredSession(context).account()
                    }
                }.onSuccess { account ->
                    accountLabel = account.nickname
                    QuarkSettings.saveAccountLabel(context, account.nickname)
                    if (account.totalBytes > 0) {
                        capacityText = "已用 ${formatBytes(account.usedBytes)} / ${formatBytes(account.totalBytes)}"
                    }
                }.onFailure { fail(it) }
            }
        }
    }
    LaunchedEffect(sort, path) { if (loggedIn && !searching) refresh() }
    LaunchedEffect(query) {
        if (!loggedIn) return@LaunchedEffect
        delay(450)
        searching = query.isNotBlank()
        refresh()
    }

    BackHandler(enabled = showLogin || path.size > 1) {
        when {
            showLogin -> showLogin = false
            path.size > 1 -> path = path.dropLast(1)
        }
    }

    if (showLogin) {
        QuarkLoginWebView(
            onClose = { showLogin = false },
            onCaptured = { cookie ->
                scope.launch {
                    try {
                        val account = withContext(Dispatchers.IO) {
                            QuarkApiClient(cookie).account()
                        }
                        QuarkSessionStore.saveCookie(context, cookie)
                        QuarkSettings.saveAccountLabel(context, account.nickname)
                        accountLabel = account.nickname
                        if (account.totalBytes > 0) {
                            capacityText = "已用 ${formatBytes(account.usedBytes)} / ${formatBytes(account.totalBytes)}"
                        }
                        loggedIn = true
                        loginExpired = false
                        showLogin = false
                        notice = "夸克登录成功，登录态已加密保存在本机"
                        path = listOf(QuarkCrumb("0", "全部文件"))
                        searching = false
                        query = ""
                        refresh()
                    } catch (error: Exception) {
                        notice = "还没检测到登录成功，请在页面里完成登录后再点「我已登录」"
                    }
                }
            },
        )
        QuarkNoticeDialog(notice) { notice = null }
        return
    }

    QuarkDialogs(
        dialog = dialog,
        selected = selected,
        currentFid = path.last().fid,
        onDismiss = { dialog = QuarkDialog.NONE },
        onRename = { name ->
            selected?.let { file -> runAction("已重命名为「$name」") { it.rename(file.fid, name) } }
        },
        onNewFolder = { name ->
            runAction("已新建文件夹「$name」") { it.createFolder(path.last().fid, name) }
        },
        onShareSave = { linkText, downloadAfter ->
            val share = QuarkShareLinks.parse(linkText)
            if (share == null) {
                notice = "没认出夸克分享链接，请粘贴完整的 pan.quark.cn/s/ 链接"
            } else {
                scope.launch {
                    try {
                        val saved = withContext(Dispatchers.IO) {
                            val api = QuarkApiClient.fromStoredSession(context)
                            val fids = api.saveShare(share, path.last().fid)
                            if (downloadAfter) {
                                api.list(path.last().fid)
                                    .firstOrNull { it.fid in fids && !it.isDir }
                            } else null
                        }
                        dialog = QuarkDialog.NONE
                        if (saved != null) {
                            QuarkDownloadEngine.enqueue(context, saved)
                            notice = "已转存并开始下载「${saved.name}」"
                        } else {
                            notice = "已转存到当前文件夹"
                        }
                        refresh()
                    } catch (error: Exception) {
                        fail(error)
                    }
                }
            }
        },
        onMove = { toFid ->
            selected?.let { file -> runAction("已移动「${file.name}」") { it.move(listOf(file.fid), toFid) } }
        },
        onDelete = {
            selected?.let { file -> runAction("已删除「${file.name}」（进夸克回收站）") { it.delete(listOf(file.fid)) } }
        },
        onLogout = {
            QuarkSessionStore.clear(context)
            loggedIn = false
            accountLabel = ""
            capacityText = ""
            files = emptyList()
            dialog = QuarkDialog.NONE
            notice = "已退出夸克登录，本机登录态已清除"
        },
        onDownload = { file ->
            QuarkDownloadEngine.enqueue(context, file)
            dialog = QuarkDialog.NONE
            notice = "已开始下载「${file.name}」到 $downloadDir"
        },
        onOpenDialog = { dialog = it },
    )
    QuarkNoticeDialog(notice) { notice = null }

    val navInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
    CouiProgressiveBlurPage(
        modifier = modifier,
        extraTopBarHeight = 60.dp,
        topBar = {
            Column {
                FlatSettingsTopBar(
                    title = "夸克网盘",
                    onBack = { if (path.size > 1) path = path.dropLast(1) else onBack() },
                    trailingButton = {
                        FlatCircleIconButton(
                            onClick = { refresh() },
                            enabled = loggedIn && !loading,
                            size = 38.dp,
                            contentDescription = "刷新",
                            palette = palette,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = palette.textPrimary,
                            )
                        }
                    },
                )
                if (loggedIn) {
                    CouiSearchCapsule(
                        query = query,
                        onQueryChange = { query = it },
                        hint = "搜索夸克文件",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
        },
    ) { captureModifier, topPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(captureModifier)
                .windowInsetsPadding(navInsets),
            contentPadding = PaddingValues(top = topPadding + 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 账号卡
            item(key = "account") {
                FlatSettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CouiIconTile(icon = Icons.Rounded.Cloud, color = CouiIconColors.Blue)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    loginExpired -> "登录已过期"
                                    loggedIn -> accountLabel.ifBlank { "夸克账号" }
                                    else -> "未登录夸克网盘"
                                },
                                style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = when {
                                    loginExpired -> "点重新登录，登录态只加密存在本机"
                                    loggedIn -> capacityText.ifBlank { "已登录，文件直接在 Next 里管理" }
                                    else -> "手动登录一次，之后文件直接在 Next 里显示"
                                },
                                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        if (!loggedIn || loginExpired) {
                            Text(
                                text = if (loginExpired) "重新登录" else "登录",
                                style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                color = CouiIconColors.Blue,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { showLogin = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        } else {
                            Text(
                                text = "退出",
                                style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                                color = palette.textSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { dialog = QuarkDialog.LOGOUT }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            if (loggedIn) {
                // 路径 + 排序 + 新建/转存
                item(key = "toolbar") {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (searching) "搜索结果" else path.joinToString(" / ") { it.name },
                                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            QuarkChip("新建文件夹") { dialog = QuarkDialog.NEW_FOLDER }
                            Spacer(modifier = Modifier.width(8.dp))
                            QuarkChip("分享转存") { dialog = QuarkDialog.SHARE_SAVE }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            QuarkSort.entries.forEach { option ->
                                QuarkChip(option.label, selected = sort == option) { sort = option }
                            }
                            if (loading) {
                                Text(
                                    text = "加载中…",
                                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(vertical = 5.dp),
                                )
                            }
                        }
                    }
                }

                if (files.isEmpty() && !loading) {
                    item(key = "empty") {
                        FlatSettingsGroupCard {
                            Text(
                                text = if (searching) "没搜到匹配的文件" else "这个文件夹是空的",
                                style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                                color = palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                            )
                        }
                    }
                } else {
                    item(key = "files") {
                        FlatSettingsGroupCard {
                            files.forEachIndexed { index, file ->
                                QuarkFileRow(
                                    file = file,
                                    onClick = {
                                        if (file.isDir) {
                                            searching = false
                                            query = ""
                                            path = path + QuarkCrumb(file.fid, file.name)
                                        } else {
                                            selected = file
                                            dialog = QuarkDialog.ACTIONS
                                        }
                                    },
                                    onMore = {
                                        selected = file
                                        dialog = QuarkDialog.ACTIONS
                                    },
                                )
                                if (index < files.lastIndex) {
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = palette.borderSubtle,
                                        modifier = Modifier.padding(start = 60.dp, end = 16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (downloads.isNotEmpty()) {
                item(key = "downloads-header") { FlatSettingsSectionHeader("下载任务") }
                item(key = "downloads") {
                    FlatSettingsGroupCard {
                        downloads.forEachIndexed { index, task ->
                            QuarkDownloadRow(
                                task = task,
                                onPause = { QuarkDownloadEngine.pause(task.id) },
                                onResume = { QuarkDownloadEngine.resume(context, task.id) },
                                onCancel = { QuarkDownloadEngine.cancel(context, task.id) },
                            )
                            if (index < downloads.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = palette.borderSubtle,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 下载设置：母选项展开子项（并发/目录/仅 Wi-Fi/登录态），运行时真读。
            item(key = "settings-header") { FlatSettingsSectionHeader("设置") }
            item(key = "settings") {
                FlatSettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { settingsExpanded = !settingsExpanded }
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CouiIconTile(icon = Icons.Rounded.Settings, color = CouiIconColors.Indigo)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "下载设置",
                                style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                                color = palette.textPrimary,
                            )
                            Text(
                                text = "并发 $concurrency · $downloadDir" + if (wifiOnly) " · 仅 Wi-Fi" else "",
                                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                                color = palette.textSecondary,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (settingsExpanded) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = palette.borderSubtle,
                            modifier = Modifier.padding(start = 60.dp, end = 16.dp),
                        )
                        Column(
                            modifier = Modifier.padding(start = 60.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "分片并发数",
                                        style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = "默认 16，服务端限速时调大也没用",
                                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                                        color = palette.textSecondary,
                                    )
                                }
                                QuarkStepper(
                                    value = concurrency,
                                    onChange = {
                                        concurrency = it
                                        QuarkSettings.setConcurrency(context, it)
                                    },
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "仅 Wi-Fi 下载",
                                        style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = "开着时移动网络下点下载会先暂停",
                                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                                        color = palette.textSecondary,
                                    )
                                }
                                Switch(
                                    checked = wifiOnly,
                                    onCheckedChange = {
                                        wifiOnly = it
                                        QuarkSettings.setWifiOnly(context, it)
                                    },
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "下载目录",
                                    style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                                    color = palette.textPrimary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    QuarkChip(
                                        "默认 ${QuarkSettings.DEFAULT_DOWNLOAD_DIR}",
                                        selected = !downloadDirCustom,
                                    ) {
                                        QuarkSettings.setDownloadDirCustom(context, false)
                                        downloadDirCustom = false
                                        downloadDir = QuarkSettings.downloadDir(context)
                                    }
                                    QuarkChip("自定义", selected = downloadDirCustom) {
                                        QuarkSettings.setDownloadDirCustom(context, true)
                                        downloadDirCustom = true
                                        downloadDir = QuarkSettings.downloadDir(context)
                                    }
                                }
                                if (downloadDirCustom) {
                                    Text(
                                        text = "当前：$downloadDir",
                                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                                        color = palette.textSecondary,
                                    )
                                    TextField(
                                        state = customDirField,
                                        lineLimits = TextFieldLineLimits.SingleLine,
                                        label = "手填相对路径，如 Download/MyQuark",
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        QuarkChip("保存手填路径") {
                                            if (QuarkSettings.setCustomDownloadDir(
                                                    context,
                                                    customDirField.text.toString(),
                                                )
                                            ) {
                                                downloadDir = QuarkSettings.downloadDir(context)
                                                notice = "下载目录已设为 $downloadDir"
                                            } else {
                                                notice = "路径不对：填相对路径，如 Download/MyQuark，不要带 .."
                                            }
                                        }
                                        QuarkChip("选择目录") { dirPicker.launch(null) }
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "登录态",
                                        style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = if (loggedIn) "已加密保存在本机，过期会提示重登" else "未登录",
                                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                                        color = palette.textSecondary,
                                    )
                                }
                                Text(
                                    text = if (loggedIn) "退出登录" else "去登录",
                                    style = MiuixTheme.textStyles.body1.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                                    color = if (loggedIn) StatusError else CouiIconColors.Blue,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            if (loggedIn) dialog = QuarkDialog.LOGOUT else showLogin = true
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "risk") {
                Text(
                    text = "夸克没有公开开放接口，这里走网页版私有接口，夸克改版可能暂时失效，需要跟版修复；" +
                        "操作已限速克制频率，仍有账号风控可能。下载靠分片并发绕单连接限速，服务端按账号限速时跑不满，速度以实测为准。",
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun QuarkChip(text: String, selected: Boolean = false, onClick: () -> Unit) {
    val palette = rememberFlatChatPalette()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) CouiIconColors.Blue else palette.surfaceMuted,
                RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
            color = if (selected) Color.White else palette.textPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun QuarkStepper(value: Int, onChange: (Int) -> Unit) {
    val palette = rememberFlatChatPalette()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "−",
            style = MiuixTheme.textStyles.body1.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
            modifier = Modifier
                .clip(CircleShape)
                .background(palette.surfaceMuted, CircleShape)
                .clickable { onChange((value - 1).coerceAtLeast(QuarkSettings.MIN_CONCURRENCY)) }
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
        Text(
            text = value.toString(),
            style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Text(
            text = "+",
            style = MiuixTheme.textStyles.body1.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
            modifier = Modifier
                .clip(CircleShape)
                .background(palette.surfaceMuted, CircleShape)
                .clickable { onChange((value + 1).coerceAtMost(QuarkSettings.MAX_CONCURRENCY)) }
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun QuarkFileRow(file: QuarkFile, onClick: () -> Unit, onMore: () -> Unit) {
    val palette = rememberFlatChatPalette()
    val (icon, color) = quarkFileIcon(file)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CouiIconTile(icon = icon, color = color)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                style = MiuixTheme.textStyles.body1.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (file.isDir) {
                    "文件夹" + formatTime(file.updatedAtMs).let { if (it.isEmpty()) "" else " · $it" }
                } else {
                    formatBytes(file.size) + formatTime(file.updatedAtMs).let { if (it.isEmpty()) "" else " · $it" }
                },
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                color = palette.textSecondary,
                maxLines = 1,
            )
        }
        Icon(
            imageVector = Icons.Rounded.MoreVert,
            contentDescription = "更多操作",
            tint = palette.textSecondary,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onMore)
                .padding(8.dp),
        )
    }
}

@Composable
private fun QuarkDownloadRow(
    task: QuarkDownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = rememberFlatChatPalette()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CouiIconTile(icon = Icons.Rounded.CloudDownload, color = CouiIconColors.Teal)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.name,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = downloadStatusText(task),
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                    color = if (task.status == QuarkDownloadStatus.FAILED) StatusError else palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (task.status) {
                QuarkDownloadStatus.RUNNING, QuarkDownloadStatus.QUEUED ->
                    QuarkIconAction(Icons.Rounded.Pause, "暂停", onPause)
                QuarkDownloadStatus.PAUSED, QuarkDownloadStatus.FAILED ->
                    QuarkIconAction(Icons.Rounded.PlayArrow, "继续", onResume)
                else -> Unit
            }
            if (task.status != QuarkDownloadStatus.DONE) {
                QuarkIconAction(Icons.Rounded.Close, "取消", onCancel)
            }
        }
        if (task.status == QuarkDownloadStatus.RUNNING || task.status == QuarkDownloadStatus.PAUSED ||
            task.status == QuarkDownloadStatus.QUEUED
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.surfaceMuted, RoundedCornerShape(999.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(task.progress.coerceAtLeast(0.01f))
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(CouiIconColors.Blue, RoundedCornerShape(999.dp)),
                )
            }
        }
    }
}

@Composable
private fun QuarkIconAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val palette = rememberFlatChatPalette()
    Icon(
        imageVector = icon,
        contentDescription = label,
        tint = palette.textPrimary,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(palette.surfaceMuted, CircleShape)
            .clickable(onClick = onClick)
            .padding(8.dp),
    )
}

@Composable
private fun QuarkNoticeDialog(notice: String?, onDismiss: () -> Unit) {
    var retained by remember { mutableStateOf(notice) }
    if (notice != null) retained = notice
    GlassDialog(
        show = notice != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = "夸克网盘",
        summary = notice ?: retained,
        onDismissRequest = onDismiss,
        onDismissFinished = { if (notice == null) retained = null },
    ) {
        GlassDialogButton(
            onClick = onDismiss,
            role = GlassDialogButtonRole.Primary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = "知道了", style = MiuixTheme.textStyles.button)
        }
    }
}

@Composable
private fun QuarkDialogs(
    dialog: QuarkDialog,
    selected: QuarkFile?,
    currentFid: String,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onNewFolder: (String) -> Unit,
    onShareSave: (String, Boolean) -> Unit,
    onMove: (String) -> Unit,
    onDelete: () -> Unit,
    onLogout: () -> Unit,
    onDownload: (QuarkFile) -> Unit,
    onOpenDialog: (QuarkDialog) -> Unit,
) {
    val palette = rememberFlatChatPalette()
    when (dialog) {
        QuarkDialog.NONE -> Unit
        QuarkDialog.ACTIONS -> {
            val file = selected ?: return
            GlassDialog(
                show = true,
                backdrop = currentGlassOverlayBackdrop(),
                title = file.name,
                summary = if (file.isDir) "文件夹" else formatBytes(file.size),
                onDismissRequest = onDismiss,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (!file.isDir) {
                        QuarkActionRow(Icons.Rounded.Download, CouiIconColors.Blue, "下载到手机") {
                            onDownload(file)
                        }
                    }
                    QuarkActionRow(Icons.Rounded.Edit, CouiIconColors.Orange, "重命名") {
                        onOpenDialog(QuarkDialog.RENAME)
                    }
                    QuarkActionRow(Icons.Rounded.DriveFileMove, CouiIconColors.Purple, "移动到…") {
                        onOpenDialog(QuarkDialog.MOVE)
                    }
                    QuarkActionRow(Icons.Rounded.DeleteOutline, CouiIconColors.Red, "删除") {
                        onOpenDialog(QuarkDialog.DELETE)
                    }
                    GlassDialogButton(
                        onClick = onDismiss,
                        role = GlassDialogButtonRole.Normal,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = "取消", style = MiuixTheme.textStyles.button)
                    }
                }
            }
        }
        QuarkDialog.RENAME, QuarkDialog.NEW_FOLDER -> {
            val isRename = dialog == QuarkDialog.RENAME
            val field = rememberTextFieldState(if (isRename) selected?.name.orEmpty() else "")
            GlassDialog(
                show = true,
                backdrop = currentGlassOverlayBackdrop(),
                title = if (isRename) "重命名" else "新建文件夹",
                summary = null,
                onDismissRequest = onDismiss,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextField(
                        state = field,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = if (isRename) "新名称" else "文件夹名称",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DialogActions(
                        confirmText = if (isRename) "保存" else "新建",
                        confirmEnabled = field.text.toString().trim().isNotEmpty(),
                        onCancel = onDismiss,
                        onConfirm = {
                            val name = field.text.toString().trim()
                            if (isRename) onRename(name) else onNewFolder(name)
                        },
                    )
                }
            }
        }
        QuarkDialog.SHARE_SAVE -> {
            val field = rememberTextFieldState("")
            var downloadAfter by remember { mutableStateOf(false) }
            GlassDialog(
                show = true,
                backdrop = currentGlassOverlayBackdrop(),
                title = "分享链接转存",
                summary = "粘贴夸克分享链接（可带提取码），转存到当前文件夹",
                onDismissRequest = onDismiss,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextField(
                        state = field,
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 4),
                        label = "分享链接",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { downloadAfter = !downloadAfter }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "转存后直接下载",
                            style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(checked = downloadAfter, onCheckedChange = { downloadAfter = it })
                    }
                    DialogActions(
                        confirmText = "转存",
                        confirmEnabled = field.text.toString().contains("quark.cn/s/"),
                        onCancel = onDismiss,
                        onConfirm = { onShareSave(field.text.toString().trim(), downloadAfter) },
                    )
                }
            }
        }
        QuarkDialog.MOVE -> QuarkMovePicker(
            currentFid = currentFid,
            onDismiss = onDismiss,
            onPick = onMove,
        )
        QuarkDialog.DELETE -> {
            GlassDialog(
                show = true,
                backdrop = currentGlassOverlayBackdrop(),
                title = "删除「${selected?.name.orEmpty()}」？",
                summary = "会进夸克回收站，可在夸克里恢复",
                onDismissRequest = onDismiss,
            ) {
                DialogActions(
                    confirmText = "删除",
                    confirmEnabled = true,
                    onCancel = onDismiss,
                    onConfirm = onDelete,
                )
            }
        }
        QuarkDialog.LOGOUT -> {
            GlassDialog(
                show = true,
                backdrop = currentGlassOverlayBackdrop(),
                title = "退出夸克登录？",
                summary = "本机加密保存的登录态会被清除，下次需要重新手动登录",
                onDismissRequest = onDismiss,
            ) {
                DialogActions(
                    confirmText = "退出",
                    confirmEnabled = true,
                    onCancel = onDismiss,
                    onConfirm = onLogout,
                )
            }
        }
    }
}

@Composable
private fun QuarkActionRow(icon: ImageVector, color: Color, text: String, onClick: () -> Unit) {
    val palette = rememberFlatChatPalette()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CouiIconTile(icon = icon, color = color)
        Text(
            text = text,
            style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
        )
    }
}

/** 移动目标文件夹选择：从根目录逐级进，只列文件夹。 */
@Composable
private fun QuarkMovePicker(currentFid: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val context = LocalContext.current
    val palette = rememberFlatChatPalette()
    var stack by remember { mutableStateOf(listOf(QuarkCrumb("0", "全部文件"))) }
    var folders by remember { mutableStateOf<List<QuarkFile>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(stack) {
        try {
            folders = withContext(Dispatchers.IO) {
                QuarkApiClient.fromStoredSession(context).list(stack.last().fid)
                    .filter { it.isDir }
            }
            error = null
        } catch (failure: Exception) {
            error = (failure as? QuarkException)?.message ?: "文件夹列表加载失败"
        }
    }

    GlassDialog(
        show = true,
        backdrop = currentGlassOverlayBackdrop(),
        title = "移动到",
        summary = stack.joinToString(" / ") { it.name },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (stack.size > 1) {
                QuarkActionRow(Icons.Rounded.Folder, CouiIconColors.GrayBlue, "返回上一级") {
                    stack = stack.dropLast(1)
                }
            }
            error?.let {
                Text(
                    text = it,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                    color = StatusError,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            folders.forEach { folder ->
                QuarkActionRow(Icons.Rounded.Folder, CouiIconColors.Yellow, folder.name) {
                    stack = stack + QuarkCrumb(folder.fid, folder.name)
                }
            }
            if (folders.isEmpty() && error == null) {
                Text(
                    text = "这里没有子文件夹",
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            DialogActions(
                confirmText = "移动到这里",
                confirmEnabled = stack.last().fid != currentFid,
                onCancel = onDismiss,
                onConfirm = { onPick(stack.last().fid) },
            )
        }
    }
}

/**
 * 手动登录 WebView：用户在夸克官方页面完成登录（含验证码/扫码），
 * 成功后从 CookieManager 抓 .quark.cn 登录 Cookie 交回加密保存。
 * Cookie 不展示、不记录；页面只做登录，不做文件管理。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun QuarkLoginWebView(onClose: () -> Unit, onCaptured: (String) -> Unit) {
    val palette = rememberFlatChatPalette()
    var captured by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var autoRetried by remember { mutableStateOf(false) }
    var loadStartedAt by remember { mutableLongStateOf(0L) }
    var lastProgressAt by remember { mutableLongStateOf(0L) }

    // 加载卡死看门狗（2.0.2，与通用网盘登录页一致）：停滞 12 秒/总 30 秒自动重试一次，
    // 再卡住人话报错+刷新，不无限卡百分比。
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            val now = System.currentTimeMillis()
            if (loadError == null && progress in 1..99 && loadStartedAt > 0L &&
                (now - lastProgressAt > 12_000 || now - loadStartedAt > 30_000)
            ) {
                if (!autoRetried) {
                    autoRetried = true
                    progress = 0
                    loadStartedAt = now
                    lastProgressAt = now
                    webViewRef?.reload()
                } else {
                    loadError = "夸克登录页加载卡住（停在 $progress%），点刷新重试；一直卡住请检查网络。"
                    progress = 0
                }
            }
        }
    }

    fun tryCapture(force: Boolean) {
        if (captured) return
        val manager = CookieManager.getInstance()
        val cookie = listOf(
            "https://drive-pc.quark.cn",
            "https://pan.quark.cn",
            "https://quark.cn",
        ).mapNotNull { manager.getCookie(it) }
            .flatMap { it.split(";") }
            .map { it.trim() }
            .filter { it.contains("=") }
            .distinctBy { it.substringBefore("=") }
            .joinToString("; ")
        val loggedIn = cookie.split(";").any {
            val name = it.trim().substringBefore("=")
            name == "__pus" || name == "__puus"
        }
        if (loggedIn || force) {
            if (cookie.isNotBlank()) {
                captured = true
                manager.flush()
                onCaptured(cookie)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBackground),
    ) {
        FlatSettingsTopBar(title = "登录夸克网盘", onBack = onClose)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "在夸克官方页面手动登录，成功后自动保存到本机（加密）",
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            QuarkChip("刷新") {
                loadError = null
                progress = 0
                webViewRef?.reload()
            }
            Spacer(modifier = Modifier.width(8.dp))
            QuarkChip("我已登录") { tryCapture(force = true) }
        }
        if (progress in 1..99 && loadError == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(palette.surfaceMuted),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress / 100f)
                        .height(3.dp)
                        .background(CouiIconColors.Blue),
                )
            }
            Text(
                text = "正在打开夸克官方登录页… $progress%",
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.setSupportMultipleWindows(false)
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.textZoom = 100
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        // 登录页不能用 Electron 客户端 UA（真机灰屏）；用手机版 Chrome UA 打开官方页（1.7.5 用户定版），
                        // API/下载仍用客户端 UA，两者分开。
                        settings.userAgentString =
                            "Mozilla/5.0 (Linux; Android 14; PLK110) AppleWebKit/537.36 " +
                                "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                if (newProgress != progress) lastProgressAt = System.currentTimeMillis()
                                progress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                loadError = null
                                val now = System.currentTimeMillis()
                                loadStartedAt = now
                                lastProgressAt = now
                                progress = 1
                            }
                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: android.webkit.RenderProcessGoneDetail?,
                            ): Boolean {
                                progress = 0
                                return true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                progress = 100
                                // 只补缺失 meta，不覆写不注样式（强注会把固定布局页裁成白屏，2.0.1）。
                                view?.evaluateJavascript(
                                    "(function(){if(!document.querySelector('meta[name=viewport]')){" +
                                        "var m=document.createElement('meta');m.name='viewport';" +
                                        "m.content='width=device-width,initial-scale=1';" +
                                        "document.head&&document.head.appendChild(m);}})()",
                                    null,
                                )
                                tryCapture(force = false)
                            }
                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    loadError = "登录页加载失败：${error?.description ?: "网络错误"}" +
                                        "（${error?.errorCode ?: ""}）。检查网络后点重试。"
                                }
                            }
                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    loadError = "夸克登录页返回 HTTP ${errorResponse?.statusCode ?: ""}，" +
                                        "稍后点重试；一直失败可能是夸克改版。"
                                }
                            }
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val url = request?.url?.toString().orEmpty()
                                // 只放行 http(s) 官方跳转，夸克 App 深链不跳出，避免登录页被带走变空白。
                                return !(url.startsWith("https://") || url.startsWith("http://"))
                            }
                        }
                        loadUrl("https://pan.quark.cn/")
                    }
                },
                onRelease = { webView ->
                    // 安全销毁防原生 SIGSEGV：先摘父容器/清回调再 destroy（1.7.5）
                    runCatching { webView.stopLoading() }
                    webView.webChromeClient = null
                    webView.webViewClient = android.webkit.WebViewClient()
                    (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                    webView.removeAllViews()
                    webView.post { runCatching { webView.destroy() } }
                    if (webViewRef === webView) webViewRef = null
                },
            )
            loadError?.let { message ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.pageBackground)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = message,
                        style = MiuixTheme.textStyles.body1.copy(fontSize = 14.sp),
                        color = palette.textPrimary,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    QuarkChip("重试打开登录页") {
                        loadError = null
                        progress = 0
                        webViewRef?.loadUrl("https://pan.quark.cn/")
                    }
                }
            }
        }
    }
}

private fun quarkFileIcon(file: QuarkFile): Pair<ImageVector, Color> {
    if (file.isDir) return Icons.Rounded.Folder to CouiIconColors.Yellow
    val ext = file.name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "mp4", "mkv", "avi", "mov", "webm", "flv", "ts" -> Icons.Rounded.Movie to CouiIconColors.Pink
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> Icons.Rounded.Image to CouiIconColors.Green
        "mp3", "flac", "wav", "aac", "ogg", "m4a" -> Icons.Rounded.AudioFile to CouiIconColors.Purple
        "zip", "rar", "7z", "tar", "gz" -> Icons.Rounded.Archive to CouiIconColors.Orange
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md" ->
            Icons.Rounded.Description to CouiIconColors.Blue
        "apk" -> Icons.Rounded.InsertDriveFile to CouiIconColors.Teal
        else -> Icons.Rounded.InsertDriveFile to CouiIconColors.Indigo
    }
}

private fun downloadStatusText(task: QuarkDownloadTask): String {
    val sizePart = if (task.totalBytes > 0) {
        "${formatBytes(task.downloadedBytes)} / ${formatBytes(task.totalBytes)}" +
            " · ${(task.progress * 100).toInt()}%"
    } else {
        formatBytes(task.downloadedBytes)
    }
    return when (task.status) {
        QuarkDownloadStatus.QUEUED -> task.message.ifBlank { "排队中" }
        QuarkDownloadStatus.RUNNING ->
            "$sizePart" + if (task.speedBytesPerSec > 0) " · ${formatBytes(task.speedBytesPerSec)}/s" else ""
        QuarkDownloadStatus.PAUSED -> "$sizePart · ${task.message.ifBlank { "已暂停" }}"
        QuarkDownloadStatus.DONE -> "已保存到 ${task.displayPath}"
        QuarkDownloadStatus.FAILED -> task.message.ifBlank { "下载失败，可继续重试" }
        QuarkDownloadStatus.CANCELED -> "已取消"
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "未知大小"
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024
    var unit = units[0]
    for (next in units.drop(1)) {
        if (value < 1024) break
        value /= 1024
        unit = next
    }
    return String.format(Locale.US, "%.1f %s", value, unit)
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return ""
    val normalized = if (ms < 10_000_000_000L) ms * 1000 else ms
    return SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(normalized))
}
