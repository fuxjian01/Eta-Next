/*
 * Adapted from Maple Code (GPL-3.0), itself based on Eta (GPL-3.0).
 * See LICENSE and assets/licenses/GPL-3.0.txt. Package adapted to Next.
 */
package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.markdown.MarkdownTone
import android.content.ClipData
import android.text.format.DateFormat
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.nextai.NextAiDimens
import io.github.mangi.eta.ui.components.nextai.NextAiErrorState
import io.github.mangi.eta.ui.components.nextai.NextAiInlineButton
import io.github.mangi.eta.ui.components.nextai.NextAiLoadingState
import io.github.mangi.eta.ui.components.nextai.NextAiMotion
import io.github.mangi.eta.ui.components.nextai.SettingsGroupCard
import io.github.mangi.eta.ui.components.nextai.StatusText
import io.github.mangi.eta.ui.components.nextai.nextaiAnimateItem
import io.github.mangi.eta.ui.components.nextai.rememberNextAiHaptics
import io.github.mangi.eta.ui.state.DependencyInstallState
import io.github.mangi.eta.ui.state.DependencyInstallStore
import io.github.mangi.eta.ui.state.DependencyLogLine
import io.github.mangi.eta.ui.state.DependencyTargetId
import io.github.mangi.eta.ui.state.isPending
import io.github.mangi.eta.ui.state.label
import io.github.mangi.eta.ui.state.titleRes
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import io.github.mangi.eta.ui.components.coui.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Copy
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 每个可选中文本块的行数：整份日志放进一个 Text 会让几千行一次排版，逐行又无法跨行选中。 */
private const val LOG_CHUNK_LINES = 40L

/**
 * 某个安装目标的日志页。内容来自 [DependencyInstallStore] 持有的真实安装输出，
 * 安装进行中且停在底部时持续跟随最新行；用户向上翻看后不再强行拉回。
 */
@Composable
internal fun InstallLogScreen(targetId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val id = remember(targetId) { DependencyTargetId.parse(targetId) }
    val listState = rememberLazyListState()
    val title = stringResource(R.string.next_route_install_log)
    if (id == null) {
        ScaffoldPage(title = title, onBack = onBack, listState = listState) {
            item(key = "unknown") {
                NextAiErrorState(
                    message = stringResource(R.string.next_dependencies_log_unknown_target, targetId),
                    modifier = nextaiAnimateItem(),
                )
            }
        }
        return
    }

    val store = remember(appContext) { DependencyInstallStore.get(appContext) }
    LaunchedEffect(store, id) { store.refreshNow(listOf(id)) }
    val logFlow = remember(store, id) { store.log(id) }
    val snapshot by logFlow.collectAsStateWithLifecycle()
    val stateFlow = remember(store, id) {
        store.states.map { states ->
            val state = states[id.value] ?: DependencyInstallState.NotInstalled
            if (state is DependencyInstallState.Installing) DependencyInstallState.Installing(state.stage) else state
        }.distinctUntilChanged()
    }
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = store.state(id))
    val lines = snapshot?.lines.orEmpty()
    val chunks = remember(lines) { lines.groupBy { it.sequence / LOG_CHUNK_LINES }.toList() }
    val clipboard = LocalClipboard.current
    val haptics = rememberNextAiHaptics()
    val scope = rememberCoroutineScope()

    LogTailFollower(listState = listState, lineCount = lines.size, pending = state.isPending)

    ScaffoldPage(
        title = title,
        onBack = onBack,
        listState = listState,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Glass.Copy,
                contentDescription = stringResource(R.string.next_action_copy),
                enabled = lines.isNotEmpty(),
                onClick = {
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { store.logText(id) }
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(targetId, text)))
                        haptics.confirm()
                    }
                },
            )
        },
    ) {
        item(key = "header") {
            SettingsGroupCard(modifier = nextaiAnimateItem()) {
                BasicComponent(
                    title = stringResource(id.target.titleRes),
                    summary = id.distribution.label(appContext),
                    endActions = {
                        StatusText(text = state.statusLabel(), tone = state.tone)
                    },
                )
                // 修复按键放在日志里（1.7.2）：重装该工具，日志在分隔线后接着写。
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NextAiInlineButton(
                        text = stringResource(R.string.next_action_repair),
                        onClick = { store.installWithDependencies(id, reinstall = true) },
                        enabled = !state.isPending,
                        primary = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(NextAiDimens.InlineButtonHeight),
                    )
                }
            }
        }
        val current = snapshot
        when {
            current == null -> item(key = "loading") {
                NextAiLoadingState(
                    text = stringResource(R.string.next_dependencies_log_loading),
                    modifier = nextaiAnimateItem(),
                )
            }
            current.loadError != null -> item(key = "error") {
                NextAiErrorState(
                    message = stringResource(R.string.next_dependencies_log_load_failed, current.loadError),
                    modifier = nextaiAnimateItem(),
                    onAction = { store.reloadLog(id) },
                )
            }
            current.lines.isEmpty() -> item(key = "empty") {
                ListEmptyState(
                    title = stringResource(R.string.next_dependencies_log_empty_title),
                    summary = stringResource(R.string.next_dependencies_log_empty_summary),
                    modifier = nextaiAnimateItem(),
                )
            }
            else -> chunks.forEach { (chunk, chunkLines) ->
                item(key = "chunk-$chunk", contentType = "log_chunk") {
                    LogChunk(lines = chunkLines, modifier = nextaiAnimateItem())
                }
            }
        }
    }
}

@Composable
private fun LogChunk(lines: List<DependencyLogLine>, modifier: Modifier = Modifier) {
    val text = remember(lines) {
        lines.joinToString("\n") { line ->
            DateFormat.format("HH:mm:ss", line.timeMillis).toString() + "  " + line.text
        }
    }
    SelectionContainer(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NextAiDimens.PageHorizontal + NextAiDimens.CardContentPadding),
    ) {
        // 1.5.6：长文本日志全部按 Markdown 格式显示。
        StaticMarkdown(content = text, tone = MarkdownTone.Answer)
    }
}

/**
 * 安装进行中跟随日志尾部：只在用户停在底部时跟随；用户手动向上滚动并松手后暂停，
 * 再滚回底部即恢复。距离较远时先定位到末尾条目，剩余距离用弹簧补齐，不出现整屏跳切。
 */
@Composable
private fun LogTailFollower(listState: LazyListState, lineCount: Int, pending: Boolean) {
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) follow = !listState.canScrollForward
        }
    }
    LaunchedEffect(lineCount, pending) {
        if (!pending || !follow || lineCount == 0) return@LaunchedEffect
        val lastIndex = listState.layoutInfo.totalItemsCount - 1
        if (lastIndex < 0) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()
        if (lastVisible == null || lastVisible.index < lastIndex - 1) {
            listState.animateScrollToItem(lastIndex)
        }
        val info = listState.layoutInfo
        val tail = info.visibleItemsInfo.lastOrNull() ?: return@LaunchedEffect
        val distance = tail.offset + tail.size - info.viewportEndOffset
        if (distance > 0) {
            listState.animateScrollBy(distance.toFloat(), NextAiMotion.spatial())
        }
    }
}
