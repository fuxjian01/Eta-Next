package io.github.mangi.eta.ui.components.chat

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.mangi.eta.ui.components.LocalAgentBrowserSession
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class WebPagePreviewData(
    val title: String,
    val url: String,
    val text: String,
) {
    val host: String get() = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
}

/** 读取网页类工具：fetch_url / web_search / browser_use 都能展开真实网页卡片。 */
internal fun webPagePreviews(message: ToolActivityMessageUi): List<WebPagePreviewData> {
    if (message.toolName !in setOf("fetch_url", "web_search", "browser_use")) return emptyList()
    val result = message.detail?.resultText?.let { runCatching { JSONObject(it) }.getOrNull() }
    val args = message.detail?.argumentsText?.let { runCatching { JSONObject(it) }.getOrNull() }
    val pages = mutableListOf<WebPagePreviewData>()
    fun add(title: String?, url: String?, text: String?) {
        val cleanUrl = url?.trim().orEmpty()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            if (!text.isNullOrBlank()) {
                pages += WebPagePreviewData(title.orEmpty(), "", text)
            }
            return
        }
        if (pages.any { it.url == cleanUrl }) return
        pages += WebPagePreviewData(title?.trim().orEmpty(), cleanUrl, text.orEmpty())
    }
    if (result != null) {
        add(
            result.optString("title"),
            result.optString("final_url").ifBlank { result.optString("url") }
                .ifBlank { result.optString("requested_url") },
            result.optString("text").ifBlank { result.optString("content") },
        )
        // web_search：每条结果都是可点开的真实网页。
        val arrays = listOf("results", "items", "sources")
        for (key in arrays) {
            val array = result.optJSONArray(key) ?: continue
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                add(
                    item.optString("title"),
                    item.optString("url").ifBlank { item.optString("link") },
                    item.optString("snippet").ifBlank { item.optString("summary") },
                )
            }
        }
    }
    if (pages.isEmpty() && args != null) {
        add("", args.optString("url"), "")
    }
    return pages
}

/**
 * 网页卡片窗口：默认真实 WebView 加载原网页（可滚动、可点链接），
 * 可切到工具实际读到的正文全文；不是只有摘要。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun WebPageToolCard(
    pages: List<WebPagePreviewData>,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (pages.isEmpty()) return
    var selectedIndex by remember(pages) { mutableStateOf(0) }
    val page = pages[selectedIndex.coerceIn(pages.indices)]
    var showText by remember(page.url, page.text) { mutableStateOf(page.url.isBlank()) }
    var loadError by remember(page.url) { mutableStateOf<String?>(null) }
    var loading by remember(page.url) { mutableStateOf(page.url.isNotBlank()) }
    val context = LocalContext.current
    val browserSession = LocalAgentBrowserSession.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp)
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = 14.dp,
            )
            .clip(RoundedCornerShape(14.dp)),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Language,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MiuixTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = page.title.ifBlank { page.host.ifBlank { "网页" } },
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (page.url.isNotBlank()) {
                    Text(
                        text = page.url,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (page.text.isNotBlank() && page.url.isNotBlank()) {
                TextButton(
                    text = if (showText) "网页" else "正文",
                    onClick = { showText = !showText },
                    minHeight = 32.dp,
                    textStyle = MiuixTheme.textStyles.body2,
                )
            }
            if (page.url.isNotBlank()) {
                TextButton(
                    text = "打开浏览器",
                    onClick = {
                        val session = browserSession
                        if (session != null) {
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    session.navigateFromUser(context.applicationContext, page.url)
                                }
                            }
                        }
                        onOpenBrowser()
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    minHeight = 32.dp,
                    textStyle = MiuixTheme.textStyles.body2,
                )
            }
        }

        if (pages.size > 1) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                pages.forEachIndexed { index, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { selectedIndex = index }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (index == selectedIndex) {
                                        MiuixTheme.colorScheme.primary
                                    } else {
                                        MiuixTheme.colorScheme.outline.copy(alpha = 0.4f)
                                    },
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title.ifBlank { item.host },
                                style = MiuixTheme.textStyles.body2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.host,
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(420.dp)
                .background(MiuixTheme.colorScheme.surface),
        ) {
            if (showText || page.url.isBlank()) {
                SelectionContainer {
                    Text(
                        text = page.text.ifBlank { "暂无正文" },
                        style = MiuixTheme.textStyles.body2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                    )
                }
            } else {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            isNestedScrollingEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val scheme = request.url.scheme.orEmpty()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                    loading = true
                                    loadError = null
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    loading = false
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    if (request.isForMainFrame) {
                                        loading = false
                                        loadError = error.description?.toString()
                                            ?: "网页加载失败，可切到正文查看"
                                    }
                                }
                            }
                            tag = page.url
                            loadUrl(page.url)
                        }
                    },
                    update = { webView ->
                        if (webView.tag != page.url) {
                            webView.tag = page.url
                            webView.loadUrl(page.url)
                        }
                    },
                    onRelease = { webView ->
                        runCatching { webView.stopLoading() }
                        webView.webChromeClient = null
                        webView.webViewClient = android.webkit.WebViewClient()
                        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                        webView.removeAllViews()
                        webView.post { runCatching { webView.destroy() } }
                    },
                    modifier = Modifier.fillMaxWidth().height(420.dp),
                )
                if (loading || loadError != null) {
                    Text(
                        text = loadError ?: "正在加载真实网页…",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .background(
                                MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                                RoundedCornerShape(999.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
