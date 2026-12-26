package io.github.mangi.eta.ui.screens.plugins

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.mangi.eta.agent.cloudlink.CLOUD_PROVIDER_ENTRIES
import io.github.mangi.eta.agent.cloudlink.CloudProvider
import io.github.mangi.eta.agent.cloudlink.CloudProviderEntry
import io.github.mangi.eta.agent.cloudlink.CloudDirectDownloader
import io.github.mangi.eta.agent.cloudlink.CloudLinkParser
import io.github.mangi.eta.agent.cloudlink.CloudLinkResolver
import io.github.mangi.eta.agent.cloudlink.CloudSessionStore
import io.github.mangi.eta.agent.cloudlink.CloudDriveApi
import io.github.mangi.eta.agent.cloudlink.CloudFile
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TextField
import io.github.mangi.eta.agent.quark.QuarkSessionStore
import androidx.compose.ui.graphics.graphicsLayer
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.CouiRowValue
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.screens.settings.SettingsDimens
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 分享链接直下网盘页（1.7.3）：需要登录的网盘给登录入口（官方页手动登录，
 * 登录态加密存本机），不需要登录的（123/蓝奏）在此说明免登录发链接直下。
 * 夸克登录与文件管理仍在夸克网盘页，本页夸克行点进该页。
 */
@Composable
internal fun CloudDrivesScreen(
    onBack: () -> Unit,
    onOpenQuark: () -> Unit,
    modifier: Modifier = Modifier,
    initialProvider: String = "",
) {
    val context = LocalContext.current
    val initialEntry = CLOUD_PROVIDER_ENTRIES.firstOrNull {
        it.provider.name == initialProvider && it.needsLogin &&
            it.provider != CloudProvider.QUARK
    }
    // 已登录直进原生文件页（2.0.3）：母设置/连接器点进来不再落登录页。
    var loginEntry by remember {
        mutableStateOf(
            initialEntry?.takeIf { !CloudSessionStore.isLoggedIn(context, it.provider) },
        )
    }
    var nativeEntry by remember {
        mutableStateOf(
            initialEntry?.takeIf { CloudSessionStore.isLoggedIn(context, it.provider) },
        )
    }
    var refreshTick by remember { mutableStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }

    loginEntry?.let { entry ->
        CloudLoginWebView(
            entry = entry,
            onClose = { loginEntry = null },
            onCaptured = { cookie ->
                runCatching {
                    CloudSessionStore.saveCookie(context, entry.provider, cookie)
                }.onSuccess {
                    notice = "${entry.provider.label}登录态已保存到本机（加密）"
                }.onFailure {
                    notice = "${entry.provider.label}登录态保存失败，请重试登录"
                }
                loginEntry = null
                nativeEntry = entry
                refreshTick++
            },
        )
        return
    }

    nativeEntry?.let { entry ->
        CloudNativePage(
            entry = entry,
            onBack = { nativeEntry = null },
            onRelogin = { nativeEntry = null; loginEntry = entry },
            onLogout = {
                CloudSessionStore.clear(context, entry.provider)
                nativeEntry = null
                notice = "已清除${entry.provider.label}登录态"
                refreshTick++
            },
        )
        return
    }

    ScaffoldPage(title = "网盘", onBack = onBack, modifier = modifier) {
        item(key = "cloud_intro") {
            Text(
                text = "不用装网盘插件：把分享链接（含提取码）直接发给 Next 即可下载。" +
                    "需要登录的网盘先在这里登录一次，登录态加密存本机；免登录的直接发链接。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            notice?.let {
                Text(
                    text = it,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
        item(key = "cloud_login") {
            SmallTitle("全部网盘（点开直接登录）")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                val entries = CLOUD_PROVIDER_ENTRIES.filter { it.needsLogin }
                entries.forEachIndexed { index, entry ->
                    if (index > 0) CouiRowDivider()
                    val loggedIn = remember(refreshTick, entry.provider) {
                        if (entry.provider == CloudProvider.QUARK) {
                            QuarkSessionStore.isLoggedIn(context)
                        } else {
                            CloudSessionStore.isLoggedIn(context, entry.provider)
                        }
                    }
                    BasicComponent(
                        title = entry.provider.label,
                        summary = entry.note,
                        startAction = { CouiIconTile(Icons.Rounded.Cloud) },
                        endActions = {
                            CouiRowValue(if (loggedIn) "已登录" else "去登录")
                        },
                        onClick = {
                            when {
                                entry.provider == CloudProvider.QUARK -> onOpenQuark()
                                loggedIn -> nativeEntry = entry
                                else -> loginEntry = entry
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * 通用网盘登录 WebView：官方页面手动登录（含验证码/扫码），桌面 UA +
 * 进度 + 主帧错误原因与重试（E-029），成功后抓对应域名 Cookie 加密保存。
 * Cookie 不展示、不记录。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CloudLoginWebView(
    entry: CloudProviderEntry,
    onClose: () -> Unit,
    onCaptured: (String) -> Unit,
) {
    var captured by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var deepLinkNotice by remember { mutableStateOf<String?>(null) }
    var autoRetried by remember { mutableStateOf(false) }
    var loadStartedAt by remember { mutableLongStateOf(0L) }
    var lastProgressAt by remember { mutableLongStateOf(0L) }

    // 加载卡死看门狗（2.0.2）：进度停滞 12 秒或总时长超 30 秒仍未完成，
    // 自动重试一次；再卡住显示人话原因+重试键，不许无限卡在百分比。
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            val now = System.currentTimeMillis()
            if (loadError == null && progress in 1..99 && loadStartedAt > 0L &&
                (now - lastProgressAt > 12_000 || now - loadStartedAt > 30_000)
            ) {
                if (!autoRetried) {
                    autoRetried = true
                    deepLinkNotice = "登录页加载卡住，正在自动重试一次…"
                    progress = 0
                    loadStartedAt = now
                    lastProgressAt = now
                    webViewRef?.reload()
                } else {
                    loadError = "${entry.provider.label}登录页加载卡住（停在 $progress%）。" +
                        "可能是对方页面改版、拦截内置浏览器或网络不稳。点重试；" +
                        "一直卡住请告诉 Next 哪一家。"
                    progress = 0
                }
            }
        }
    }

    fun captureCookie(): String = entry.cookieHosts
        .mapNotNull { CookieManager.getInstance().getCookie(it) }
        .flatMap { it.split(";") }
        .map { it.trim() }
        .filter { it.contains("=") }
        .distinctBy { it.substringBefore("=") }
        .joinToString("; ")

    fun tryCapture(force: Boolean) {
        if (captured) return
        val cookie = captureCookie()
        // 强制保存（我已登录）或已出现较完整的登录 Cookie 时保存。
        if ((force || cookie.split(";").size >= 3) && cookie.isNotBlank()) {
            captured = true
            CookieManager.getInstance().flush()
            onCaptured(cookie)
        }
    }

    ScaffoldPage(title = "登录${entry.provider.label}", onBack = onClose) {
        item(key = "cloud_login_web") {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 头部布局（1.7.7 真修）：说明独占整行、两键等宽并排。
                // 旧版把全宽列表行 BasicComponent 与 weight 文字塞同一 Row，
                // 列表行抢满宽度，说明被压成一字宽竖排、「我已登录」被挤出屏。
                Text(
                    text = "在${entry.provider.label}官方页面手动登录，成功后点「我已登录」保存到本机（加密）",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    CloudLoginButton("刷新", primary = false, modifier = Modifier.weight(1f)) {
                        loadError = null
                        autoRetried = false
                        progress = 0
                        webViewRef?.reload()
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    CloudLoginButton("我已登录", primary = true, modifier = Modifier.weight(1f)) {
                        tryCapture(force = true)
                    }
                }
                deepLinkNotice?.let { notice ->
                    Text(
                        text = notice,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (progress in 1..99 && loadError == null) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(3.dp)
                            .background(MiuixTheme.colorScheme.surfaceVariant),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(progress / 100f).height(3.dp)
                                .background(MiuixTheme.colorScheme.primary),
                        )
                    }
                    Text(
                        text = "正在打开${entry.provider.label}官方登录页… $progress%",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                Box(
                    modifier = Modifier.fillMaxWidth().height(
                        (LocalConfiguration.current.screenHeightDp - 260).coerceAtLeast(480).dp,
                    ),
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewRef = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(true)
                                // 手机版视口（1.7.6）：认页面 meta viewport 并按屏宽缩放，
                                // 关掉会把电脑版布局硬挤进窄屏竖排。
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.textZoom = 100
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.mixedContentMode =
                                    WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.cacheMode = WebSettings.LOAD_DEFAULT
                                settings.userAgentString = if (entry.desktopUa) {
                                    // UC/迅雷/123/115 无可用手机版登录页（2.0.2 实测），桌面 UA 缩放显示登录框。
                                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                                        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                                } else {
                                    "Mozilla/5.0 (Linux; Android 14; PLK110) AppleWebKit/537.36 " +
                                        "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                                }
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance()
                                    .setAcceptThirdPartyCookies(this, true)
                                webChromeClient = object : android.webkit.WebChromeClient() {
                                    override fun onProgressChanged(
                                        view: WebView?,
                                        newProgress: Int,
                                    ) {
                                        if (newProgress != progress) {
                                            lastProgressAt = System.currentTimeMillis()
                                        }
                                        progress = newProgress
                                    }

                                    override fun onCreateWindow(
                                        view: WebView?,
                                        isDialog: Boolean,
                                        isUserGesture: Boolean,
                                        resultMsg: android.os.Message?,
                                    ): Boolean {
                                        // window.open 新窗登录（部分网盘扫码/授权页）：
                                        // 临时 WebView 拿到地址后在当前页打开，不无反应。
                                        val transport = resultMsg?.obj as?
                                            WebView.WebViewTransport ?: return false
                                        val temp = WebView(view?.context ?: return false)
                                        temp.webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                v: WebView?,
                                                request: WebResourceRequest?,
                                            ): Boolean {
                                                val target = request?.url?.toString().orEmpty()
                                                if (target.startsWith("http")) {
                                                    webViewRef?.loadUrl(target)
                                                }
                                                return true
                                            }
                                        }
                                        transport.webView = temp
                                        resultMsg.sendToTarget()
                                        return true
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(
                                        view: WebView?,
                                        url: String?,
                                        favicon: Bitmap?,
                                    ) {
                                        loadError = null
                                        progress = 1
                                        val now = System.currentTimeMillis()
                                        loadStartedAt = now
                                        lastProgressAt = now
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        progress = 100
                                        // 手机版兜底只补缺失的 meta viewport，绝不覆写已有
                                        // meta、绝不注入 max-width/overflow 样式：旧版强注
                                        // 把电脑版/固定布局登录页内容裁出屏外，闪现后整片
                                        // 白屏（2.0.1 百度/UC 真机根因）。
                                        view?.evaluateJavascript(
                                            "(function(){if(!document.querySelector('meta[name=viewport]')){" +
                                                "var m=document.createElement('meta');m.name='viewport';" +
                                                "m.content='width=device-width,initial-scale=1';" +
                                                "document.head&&document.head.appendChild(m);}})()",
                                            null,
                                        )
                                        // 白屏看门狗：加载完成 2.5 秒后页面仍无文字无控件，
                                        // 显示人话原因+最终落地地址+重试，不许白屏无提示。
                                        val finishedUrl = url
                                        view?.postDelayed({
                                            if (view.url != finishedUrl) return@postDelayed
                                            view.evaluateJavascript(
                                                "(function(){var t=(document.body&&document.body.innerText||'').trim();" +
                                                    "var c=document.querySelectorAll('input,button,a,iframe,img,canvas').length;" +
                                                    "return t.length+':'+c+':'+t.slice(0,60);})()",
                                            ) { raw ->
                                                val parts = raw?.trim('"')?.split(':')
                                                val textLen = parts?.getOrNull(0)?.toIntOrNull() ?: -1
                                                val controls = parts?.getOrNull(1)?.toIntOrNull() ?: -1
                                                val snippet = parts?.getOrNull(2).orEmpty()
                                                if (snippet.contains("退出中") && !autoRetried) {
                                                    // 蓝奏旧登录 Cookie 残留触发退出流程循环（2.0.2）：
                                                    // 清掉已知登录 Cookie 后重载一次。
                                                    autoRetried = true
                                                    clearCloudLoginCookies(entry)
                                                    deepLinkNotice = "检测到旧登录状态残留，已清理并重新打开登录页…"
                                                    view.reload()
                                                } else if (textLen in 0..4 && controls == 0 && loadError == null) {
                                                    loadError = "${entry.provider.label}登录页打开后是空白" +
                                                        "（落地页 ${finishedUrl ?: "未知"}）。" +
                                                        "可能是对方手机版页面改版或拦截了内置浏览器，点重试；" +
                                                        "一直空白请告诉 Next 哪一家。"
                                                }
                                            }
                                        }, 2_500)
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            loadError = "登录页加载失败：" +
                                                "${error?.description ?: "网络错误"}" +
                                                "（${error?.errorCode ?: ""}）。检查网络后点刷新。"
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            loadError = "${entry.provider.label}登录页返回 " +
                                                "HTTP ${errorResponse?.statusCode ?: ""}，" +
                                                "稍后点刷新；一直失败可能是对方改版。"
                                        }
                                    }

                                    override fun onRenderProcessGone(
                                        view: WebView?,
                                        detail: android.webkit.RenderProcessGoneDetail?,
                                    ): Boolean {
                                        // VizWebView 原生崩溃防崩（1.7.6）：渲染进程没了
                                        // 不带崩整个 App，提示重试。
                                        loadError = "登录页渲染进程异常退出，点刷新重试；" +
                                            "反复出现请重启 Next 再登录。"
                                        progress = 0
                                        return true
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val url = request?.url?.toString().orEmpty()
                                        val external = !(url.startsWith("https://") ||
                                            url.startsWith("http://"))
                                        if (external) {
                                            deepLinkNotice =
                                                "页面想打开外部应用（打开APP），已拦截，请在网页内登录。"
                                        }
                                        return external
                                    }
                                }
                                if (entry.provider == CloudProvider.LANZOU) {
                                    clearCloudLoginCookies(entry)
                                }
                                loadUrl(entry.loginUrl ?: "about:blank")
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
                                .background(MiuixTheme.colorScheme.surface)
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = message,
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            BasicComponent(
                                title = "重试打开登录页",
                                summary = "重新加载登录页面",
                                onClick = {
                                    loadError = null
                                    autoRetried = false
                                    progress = 0
                                    webViewRef?.reload()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun CloudNativePage(
    entry: CloudProviderEntry,
    onBack: () -> Unit,
    onRelogin: () -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val linkField = rememberTextFieldState()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val tasks by CloudDirectDownloader.tasks.collectAsState()
    ScaffoldPage(title = entry.provider.label, onBack = onBack) {
        item(key = "cloud_native") {
            SmallTitle("原生支持")
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                BasicComponent(
                    title = "已登录",
                    summary = "登录态加密存本机，下载走 Next 原生引擎",
                    startAction = { CouiIconTile(Icons.Rounded.Cloud) },
                    endActions = { CouiRowValue(entry.provider.support) },
                )
                CouiRowDivider()
                CloudFileBrowser(entry = entry)
                CouiRowDivider()
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        state = linkField,
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                        label = "粘贴${entry.provider.label}分享链接（含提取码）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    BasicComponent(
                        title = if (busy) "正在解析…" else "解析并下载",
                        summary = "原生解析直链并下载到本机",
                        startAction = { CouiIconTile(Icons.Rounded.CloudDownload) },
                        onClick = {
                            if (busy) return@BasicComponent
                            val text = linkField.text.toString().trim()
                            val link = CloudLinkParser.parse(text)
                            if (link == null) {
                                status = "没认出分享链接，请粘贴完整链接（含提取码）"
                                return@BasicComponent
                            }
                            busy = true
                            status = "正在解析${link.provider.label}链接…"
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val cookie = CloudSessionStore.cookie(
                                            context, link.provider,
                                        )
                                        val file = CloudLinkResolver.resolve(link, cookie)
                                        CloudDirectDownloader.enqueue(
                                            context, link.provider.label, file,
                                        )
                                    }
                                }
                                busy = false
                                status = result.fold(
                                    onSuccess = { "已开始下载「${it.name}」，进度见下方任务" },
                                    onFailure = {
                                        "下载失败：" + (it.message ?: "未知错误") +
                                            "；登录态可能过期，可重新登录再试"
                                    },
                                )
                            }
                        },
                    )
                    status?.let {
                        Text(
                            text = it,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                tasks.filter { it.providerLabel == entry.provider.label }
                    .takeLast(5).forEach { task ->
                        CouiRowDivider()
                        BasicComponent(
                            title = task.name,
                            summary = task.status.name.lowercase() +
                                if (task.totalBytes > 0) {
                                    " · ${task.downloadedBytes * 100 / task.totalBytes}%"
                                } else {
                                    ""
                                },
                            startAction = { CouiIconTile(Icons.Rounded.CloudDownload) },
                        )
                    }
                CouiRowDivider()
                BasicComponent(
                    title = "重新登录",
                    summary = "登录态过期时点这里",
                    startAction = { CouiIconTile(Icons.Rounded.Cloud) },
                    onClick = onRelogin,
                )
                CouiRowDivider()
                BasicComponent(
                    title = "退出登录",
                    summary = "清除本机保存的登录态",
                    startAction = { CouiIconTile(Icons.Rounded.Lock) },
                    onClick = onLogout,
                )
            }
            Text(
                text = "说明：上方是${entry.provider.label}自己网盘的原生文件列表；" +
                    "接口为网页版私有接口，改版或风控时可能失败，失败会人话提示。" +
                    if (entry.provider == CloudProvider.BAIDU) {
                        "百度风控强，谨慎使用。"
                    } else {
                        ""
                    },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
}

/** 登录页等宽胶囊按键（与夸克登录页 chip 同形态，整行等分不挤压文字）。 */
@Composable
private fun CloudLoginButton(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (primary) MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = if (primary) Color.White else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}


/** 清掉该网盘已知登录 Cookie（蓝奏 ylogin/phpdisk_info 等），防旧登录态残留卡退出流程。 */
private fun clearCloudLoginCookies(entry: CloudProviderEntry) {
    val manager = CookieManager.getInstance()
    val names = listOf("ylogin", "phpdisk_info", "PHPSESSID", "session", "token")
    entry.cookieHosts.forEach { host ->
        names.forEach { name ->
            manager.setCookie(
                host,
                "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/",
            )
        }
    }
    manager.flush()
}

/** 原生文件浏览（2.0.3，像夸克那样）：列表/进文件夹/搜索/新建/重命名/移动/删除（确认）/下载。 */
@Composable
private fun CloudFileBrowser(entry: CloudProviderEntry) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stack by remember(entry.provider) { mutableStateOf<List<CloudFile>>(emptyList()) }
    var files by remember(entry.provider) { mutableStateOf<List<CloudFile>>(emptyList()) }
    var loading by remember(entry.provider) { mutableStateOf(true) }
    var error by remember(entry.provider) { mutableStateOf<String?>(null) }
    var notice by remember(entry.provider) { mutableStateOf<String?>(null) }
    val searchField = rememberTextFieldState()
    var dialog by remember { mutableStateOf<Pair<String, CloudFile?>?>(null) }
    val nameField = rememberTextFieldState()

    fun cookie(): String = CloudSessionStore.cookie(context, entry.provider).orEmpty()
    fun load(dir: CloudFile?) {
        loading = true; error = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { CloudDriveApi.list(entry.provider, cookie(), dir) }
            }
            loading = false
            r.onSuccess { files = it }.onFailure { error = it.message ?: "列表加载失败" }
        }
    }
    LaunchedEffect(entry.provider) { load(null) }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (stack.isEmpty()) "我的文件" else stack.joinToString(" / ") { it.name },
                style = MiuixTheme.textStyles.body1,
                modifier = Modifier.weight(1f),
            )
            if (stack.isNotEmpty()) {
                Text("返回上级", color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        stack = stack.dropLast(1); load(stack.lastOrNull())
                    }.padding(8.dp))
            }
            Text("新建文件夹", color = MiuixTheme.colorScheme.primary,
                modifier = Modifier.clickable { dialog = "create" to null }.padding(8.dp))
            Text("刷新", color = MiuixTheme.colorScheme.primary,
                modifier = Modifier.clickable { load(stack.lastOrNull()) }.padding(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(state = searchField, label = "搜索自己网盘", modifier = Modifier.weight(1f))
            Text("搜索", color = MiuixTheme.colorScheme.primary,
                modifier = Modifier.clickable {
                    val key = searchField.text.toString().trim()
                    if (key.isEmpty()) { load(stack.lastOrNull()); return@clickable }
                    loading = true; error = null
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching { CloudDriveApi.search(entry.provider, cookie(), key) }
                        }
                        loading = false
                        r.onSuccess { files = it }.onFailure { error = it.message ?: "搜索失败" }
                    }
                }.padding(8.dp))
        }
        notice?.let { Text(it, style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary) }
        when {
            loading -> Text("正在加载文件列表…", style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(vertical = 12.dp))
            error != null -> Column {
                Text(error!!, style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 8.dp))
                Text("重试", color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable { load(stack.lastOrNull()) }.padding(8.dp))
            }
            files.isEmpty() -> Text("这个文件夹是空的", style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(vertical = 12.dp))
            else -> files.forEach { file ->
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (file.isDir) { stack = stack + file; load(file) }
                    }.padding(vertical = 8.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text((if (file.isDir) "📁 " else "📄 ") + file.name,
                            style = MiuixTheme.textStyles.body2)
                        if (!file.isDir && file.sizeBytes > 0) {
                            Text("${file.sizeBytes / 1024} KB",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                    if (!file.isDir) {
                        Text("下载", color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable {
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val resolved = CloudDriveApi.downloadFile(
                                                entry.provider, cookie(), file)
                                            CloudDirectDownloader.enqueue(
                                                context, entry.provider.label, resolved)
                                        }
                                    }
                                    notice = r.fold(
                                        onSuccess = { "已开始下载「${file.name}」" },
                                        onFailure = { "下载失败：" + (it.message ?: "未知错误") },
                                    )
                                }
                            }.padding(6.dp))
                    }
                    Text("重命名", color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable { dialog = "rename" to file }.padding(6.dp))
                    Text("移动", color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable { dialog = "move" to file }.padding(6.dp))
                    Text("删除", color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.clickable { dialog = "delete" to file }.padding(6.dp))
                }
            }
        }
    }

    dialog?.let { (kind, file) ->
        // COUI 圆角白卡弹窗（2.1.9 统一）：深色随 Miuix surface，阴影沿用余额胶囊同款，
        // 确认键蓝色（删除红色），与全软件 GlassDialog/DialogActions 同形态。
        androidx.compose.ui.window.Dialog(onDismissRequest = { dialog = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                    .balanceCapsuleDropShadow(cornerRadius = 24.dp, elevationDp = 6f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MiuixTheme.colorScheme.surface)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = when (kind) {
                        "create" -> "新建文件夹"
                        "rename" -> "重命名"
                        "move" -> "移动到根目录"
                        else -> "删除确认"
                    },
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                if (kind == "delete") {
                    Text(
                        text = "确定删除「${file?.name}」吗？删除后可能进回收站或直接消失。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else if (kind == "move") {
                    Text(
                        text = "把「${file?.name}」移动到网盘根目录？",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    TextField(state = nameField, label = "名称", modifier = Modifier.fillMaxWidth())
                }
                DialogActions(
                    confirmText = "确定",
                    destructive = kind == "delete",
                    onCancel = { dialog = null },
                    onConfirm = {
                        val name = nameField.text.toString().trim()
                        dialog = null
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                runCatching {
                                    when (kind) {
                                        "create" -> CloudDriveApi.createFolder(
                                            entry.provider, cookie(), stack.lastOrNull(), name)
                                        "rename" -> CloudDriveApi.rename(
                                            entry.provider, cookie(), file!!, name)
                                        "move" -> CloudDriveApi.move(
                                            entry.provider, cookie(), file!!,
                                            CloudFile("0", "根目录", true, path = "/"))
                                        else -> CloudDriveApi.delete(
                                            entry.provider, cookie(), file!!)
                                    }
                                }
                            }
                            notice = r.fold(
                                onSuccess = { "操作完成" },
                                onFailure = { "操作失败：" + (it.message ?: "未知错误") },
                            )
                            load(stack.lastOrNull())
                        }
                    },
                )
            }
        }
    }
}
