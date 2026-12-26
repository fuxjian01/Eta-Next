package io.github.mangi.eta.ui.components.chat

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import io.github.mangi.eta.R
import io.github.mangi.eta.core.readableErrorMessage
import io.github.mangi.eta.agent.browser.BrowserSessionSnapshot
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import io.github.mangi.eta.agent.tasklist.AgentTaskListToolCatalog
import io.github.mangi.eta.agent.replay.TaskReplayRecorder
import io.github.mangi.eta.agent.tasklist.TaskListSnapshot
import io.github.mangi.eta.agent.terminal.files.FileActivityPayload
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.LocalAgentBrowserSession
import io.github.mangi.eta.ui.components.browser.BrowserReceiptStrip
import io.github.mangi.eta.ui.components.StatusRunning
import io.github.mangi.eta.ui.components.taskLineStatusColors
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.iconForTool
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 工作过程之外单独出现的工具条目（例如旧会话或语音浮层），沿用时间线节点外观。
 */
@Composable
internal fun ToolActivityInline(
    message: ToolActivityMessageUi,
    onOpenBrowser: () -> Unit,
    showBrowserShortcut: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (compact) {
        ToolActivityRow(message, onOpenBrowser, showBrowserShortcut, modifier)
        return
    }
    Box(modifier = modifier.padding(horizontal = 20.dp, vertical = 2.dp)) {
        WorkTimelineNode(
            icon = iconForTool(message.toolName),
            tone = message.nodeTone(),
            isLast = true,
            connectTop = false,
        ) {
            ToolActivityRow(message, onOpenBrowser, showBrowserShortcut)
        }
    }
}

/**
 * 工具行是两行：做了什么，以及一行结论。点击打开详情抽屉看完整输入/输出/错误/耗时，
 * 详情只在抽屉打开时组合，长会话中成百上千个工具行保持轻量。
 */
@Composable
internal fun ToolActivityRow(
    message: ToolActivityMessageUi,
    onOpenBrowser: () -> Unit,
    showBrowserShortcut: Boolean,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
    val running = message.status == ToolActivityStatusUi.Running
    val elapsedSeconds = rememberRunningSeconds(message.id, running)
    if (message.toolName == AgentTaskListToolCatalog.TOOL_NAME) {
        val snapshot = remember(message.command) {
            TaskListSnapshot.decode(message.command)
        }
        if (snapshot != null) {
            ArchivedTaskListWorkRow(
                snapshot = snapshot,
                running = running,
                modifier = modifier,
            )
            return
        }
    }
    if (message.toolName == AgentSubagentToolCatalog.TOOL_NAME) {
        val snapshot = remember(message.command, message.argumentsSummary, message.resultSummary, message.status) {
            SubagentActivitySnapshot.decode(message.command) ?: SubagentActivitySnapshot(
                subagentType = message.argumentsSummary.substringBefore(" · ").ifBlank { "subagent" },
                description = message.argumentsSummary.substringAfter(" · ", message.argumentsSummary),
                status = when (message.status) {
                    ToolActivityStatusUi.Running -> SubagentActivitySnapshot.STATUS_RUNNING
                    ToolActivityStatusUi.Failed -> SubagentActivitySnapshot.STATUS_FAILED
                    ToolActivityStatusUi.Unknown, ToolActivityStatusUi.Skipped ->
                        SubagentActivitySnapshot.STATUS_CANCELLED
                    ToolActivityStatusUi.Success -> SubagentActivitySnapshot.STATUS_COMPLETED
                },
                output = message.resultSummary.orEmpty(),
            )
        }
        SubagentActivityRow(
            message = message,
            snapshot = snapshot,
            elapsedSeconds = elapsedSeconds,
            modifier = modifier,
        )
        return
    }
    var showDetailSheet by rememberSaveable(message.id) { mutableStateOf(false) }
    var webCardExpanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val webPages = remember(message.toolName, message.detail) { webPagePreviews(message) }
    var showFileSheet by rememberSaveable(message.id) { mutableStateOf(false) }
    // 只有「当前浏览器」条目订阅实时会话快照，避免每个工具行都跟随快照重组。
    val browser = LocalAgentBrowserSession.current
    val browserSnapshot = if (showBrowserShortcut && browser != null) {
        browser.snapshots.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val failed = message.status == ToolActivityStatusUi.Failed
    val outcome = remember(message.status, message.resultSummary) { message.outcomeLine() }
    val browserLine = browserSnapshot?.let { snapshot ->
        when {
            snapshot.isLoading -> stringResource(R.string.tool_browser_loading, snapshot.progress)
            snapshot.host.isNotBlank() && snapshot.title.isNotBlank() -> "${snapshot.host} · ${snapshot.title}"
            snapshot.host.isNotBlank() -> snapshot.host
            else -> null
        }
    }
    val filePayload = remember(message.command) { FileActivityPayload.decode(message.command) }
    val filePresentation = filePayload?.let { payload ->
        rememberFileActivityRowPresentation(
            payload = payload,
            argumentsSummary = message.argumentsSummary,
            outcome = outcome,
            running = running,
            failed = failed,
        )
    }
    val isTerminal = message.isTerminalTool()
    val terminalFirstCmd = remember(isTerminal, message.command) {
        if (isTerminal) extractTerminalFirstCommand(message.command) else null
    }
    val terminalExitCode = remember(isTerminal, failed, message.resultSummary) {
        if (isTerminal && failed) extractTerminalExitCode(message.resultSummary) else null
    }
    val title = when {
        filePresentation != null -> filePresentation.title
        terminalFirstCmd != null -> {
            val baseLabel = toolDisplayName(message.toolName)
            if (message.argumentsSummary.contains("Linux", ignoreCase = true)) {
                "$baseLabel (Linux) · $terminalFirstCmd"
            } else {
                "$baseLabel · $terminalFirstCmd"
            }
        }
        else -> message.argumentsSummary.ifBlank { toolDisplayName(message.toolName) }
    }
    val subtitle = when {
        browserLine != null -> browserLine
        filePresentation != null -> filePresentation.subtitle
        terminalExitCode != null -> terminalFailureDetailLine(message.resultSummary)
        else -> outcome
    }
    val trailingBadge: ToolRowBadgeUi? = when {
        filePresentation != null -> filePresentation.badge
        terminalExitCode != null -> ToolRowBadgeUi.ErrorPill(
            stringResource(R.string.terminal_exit_code_badge, terminalExitCode),
        )
        else -> null
    }
    val resultDetail = message.resultSummary?.trim()
        ?.let { if (failed) readableErrorMessage(it, "失败 · 执行异常，请重试") else it }
        ?.takeIf { it.isNotEmpty() && it != outcome }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WorkRowHeight)
                .clip(RoundedCornerShape(10.dp))
                // 读取网页行点开真实网页卡片（原地展开不打乱时间线）；
                // 其余工具行点击打开完整详情抽屉。
                .clickable {
                    if (webPages.isNotEmpty()) webCardExpanded = !webCardExpanded
                    else showDetailSheet = true
                }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (showTitle) {
                    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
                    ShimmerText(
                        text = title,
                        active = running,
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp),
                        color = if (running) {
                            MiuixTheme.colorScheme.onSurface
                        } else {
                            MiuixTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.56f else 0.52f)
                        },
                    )
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = if (isTerminal && browserLine == null) {
                            MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace)
                        } else {
                            MiuixTheme.textStyles.footnote2
                        },
                        // 副标题是状态/结果行：成功原样墨色、失败红、跳过灰，与节点图标和连线同色；
                        // 标题是内容，保持次级墨色不整行染色。
                        color = when (message.status) {
                            ToolActivityStatusUi.Failed ->
                                taskLineStatusColors(
                                    MiuixTheme.colorScheme.surface.luminance() < 0.5f,
                                ).failure
                            // 成功只图标绿，文字不绿（1.7.6 用户更正）。
                            ToolActivityStatusUi.Success ->
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f)
                            else -> MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = if (showTitle) 1.dp else 0.dp),
                    )
                }
            }
            if (trailingBadge != null) {
                ToolRowTrailingBadge(
                    badge = trailingBadge,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            // 逐步骤实时统计：运行中每秒计时，完成后常显本步耗时。
            val finishedDurationMs = message.detail?.durationMs
            if (!running && finishedDurationMs != null && finishedDurationMs >= 1_000) {
                Text(
                    text = formatToolDetailDuration(finishedDurationMs),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            if (elapsedSeconds != null && elapsedSeconds >= RUNNING_TIMER_THRESHOLD_SECONDS) {
                Text(
                    text = stringResource(R.string.tool_elapsed_seconds, elapsedSeconds),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            ExpandChevron(
                expanded = webPages.isNotEmpty() && webCardExpanded,
                contentDescription = stringResource(R.string.tool_details_expand),
                modifier = Modifier.padding(start = 6.dp, end = 4.dp),
            )
        }
        AnimatedVisibility(
            visible = webPages.isNotEmpty() && webCardExpanded,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            WebPageToolCard(pages = webPages, onOpenBrowser = onOpenBrowser)
        }
    }

    ToolCallDetailSheet(
        show = showDetailSheet,
        message = message,
        runningElapsedSeconds = elapsedSeconds,
        onDismiss = { showDetailSheet = false },
        showExtraContent = filePayload != null || showBrowserShortcut ||
            TaskReplayRecorder.isReplayTool(message.toolName),
    ) {
        // 任务回放（1.3.1）：虚拟屏/浏览器任务详情可按帧回放关键步骤时间线。
        if (TaskReplayRecorder.isReplayTool(message.toolName)) {
            TaskReplaySection(
                toolMessageId = message.id,
                visible = showDetailSheet,
            )
        }
        if (filePayload != null) {
            FileActivityInlineCard(
                payload = filePayload,
                failed = failed,
                failureSummary = resultDetail ?: outcome,
                onOpenFull = { showFileSheet = true },
            )
        }
        if (showBrowserShortcut) {
            // Browser 2.0 操作轨迹回执：有回执时优先胶片带，否则实时预览。
            val browserSession = LocalAgentBrowserSession.current
            val receipts = browserSession?.receipts?.collectAsStateWithLifecycle()?.value.orEmpty()
            if (receipts.isNotEmpty()) {
                BrowserReceiptStrip(
                    receipts = receipts,
                    onOpenBrowser = onOpenBrowser,
                )
            } else {
                browserSnapshot?.takeIf { it.available }?.let { snapshot ->
                    BrowserPagePreview(snapshot = snapshot)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    text = stringResource(R.string.ui_open_current_browser_58358e),
                    onClick = onOpenBrowser,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    minHeight = 36.dp,
                    textStyle = MiuixTheme.textStyles.body2,
                )
            }
        }
    }

    if (filePayload != null && filePresentation != null) {
        FileActivitySheet(
            show = showFileSheet,
            payload = filePayload,
            title = filePresentation.sheetTitle,
            onDismiss = { showFileSheet = false },
        )
    }
}

/**
 * 连续调用同一工具的分组：标题汇总次数，展开后每次调用只占一行，点击任一调用打开其详情抽屉。
 */
@Composable
internal fun ToolGroupRow(
    group: AgentWorkStep.ToolGroup,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(group.key) { mutableStateOf(false) }
    val onExpandItem = LocalOnChatItemExpand.current
    val running = group.running
    val latest = group.calls.last()
    val title = toolDisplayName(group.toolName) + " · " +
        pluralStringResource(R.plurals.tool_group_calls, group.calls.size, group.calls.size)
    val groupFileNames = remember(group.calls) {
        group.calls.mapNotNull { call ->
            FileActivityPayload.decode(call.command)?.let { p ->
                p.fileName.ifBlank { p.query.takeIf { it.isNotBlank() } }
            }
        }.distinct()
    }
    val subtitle = when {
        running -> FileActivityPayload.decode(latest.command)?.oneLineSummary()?.takeIf(String::isNotBlank)
            ?: (if (latest.isTerminalTool()) extractTerminalFirstCommand(latest.command) else null)
            ?: latest.argumentsSummary.takeIf(String::isNotBlank)
        group.failedCount > 0 -> pluralStringResource(
            R.plurals.work_summary_failed,
            group.failedCount,
            group.failedCount,
        )
        group.skippedCount == group.calls.size ->
            stringResource(R.string.trace_res_skipped_by_steering)
        groupFileNames.isNotEmpty() -> {
            val sep = stringResource(R.string.trace_list_separator)
            val head = groupFileNames.take(3).joinToString(sep)
            if (groupFileNames.size > 3) "$head…" else head
        }
        else -> null
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WorkRowHeight)
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    val nextExpanded = !expanded
                    if (nextExpanded) onExpandItem()
                    expanded = nextExpanded
                }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
                ShimmerText(
                    text = title,
                    active = running,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp),
                    color = if (running) {
                        MiuixTheme.colorScheme.onSurface
                    } else {
                        MiuixTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.56f else 0.52f)
                    },
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.footnote2,
                        color = when {
                            running || group.calls.all {
                                it.status == ToolActivityStatusUi.Unknown ||
                                    it.status == ToolActivityStatusUi.Skipped
                            } ->
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f)
                            group.failedCount > 0 ->
                                taskLineStatusColors(
                                    MiuixTheme.colorScheme.surface.luminance() < 0.5f,
                                ).failure
                            else ->
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            ExpandChevron(
                expanded = expanded,
                contentDescription = stringResource(
                    if (expanded) R.string.tool_details_collapse else R.string.tool_details_expand,
                ),
                modifier = Modifier.padding(start = 6.dp, end = 4.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            Column(modifier = Modifier.padding(bottom = 4.dp)) {
                group.calls.forEach { call ->
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            modifier = Modifier
                                .padding(top = 13.dp, end = 8.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(call.status.dotColor()),
                        )
                        ToolActivityRow(
                            message = call,
                            onOpenBrowser = onOpenBrowser,
                            showBrowserShortcut = false,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 运行计时只在工具执行中组合，每秒仅使这一小段文字重组。起点按条目身份保存，
 * 滚出视口再回来时继续计时；它是界面侧的近似值，不写入归档。
 */
@Composable
private fun rememberRunningSeconds(id: String, running: Boolean): Int? {
    if (!running) return null
    val startedAt = rememberSaveable(id) { SystemClock.elapsedRealtime() }
    var seconds by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(id, startedAt) {
        while (true) {
            seconds = ((SystemClock.elapsedRealtime() - startedAt) / 1_000).toInt()
            delay(1_000)
        }
    }
    return seconds
}

internal fun ToolActivityMessageUi.isTerminalTool(): Boolean =
    toolName in setOf("terminal", "terminal_job", "terminal_daemon", "run_command")

@Composable
private fun ToolActivityStatusUi.dotColor() = when (this) {
    ToolActivityStatusUi.Running -> StatusRunning
    ToolActivityStatusUi.Success ->
        taskLineStatusColors(MiuixTheme.colorScheme.surface.luminance() < 0.5f).success
    ToolActivityStatusUi.Failed ->
        taskLineStatusColors(MiuixTheme.colorScheme.surface.luminance() < 0.5f).failure
    ToolActivityStatusUi.Unknown, ToolActivityStatusUi.Skipped ->
        MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
}

private const val RUNNING_TIMER_THRESHOLD_SECONDS = 3

/**
 * 浏览器工具的实时页面预览：迷你地址条 + 当前视口截图。
 *
 * 截图只在页面加载中或内容稳定后的低频节拍刷新；组合销毁即停止，
 * 不做后台轮询。截图不可用时退化为图标占位。
 */
@Composable
private fun BrowserPagePreview(
    snapshot: BrowserSessionSnapshot,
    modifier: Modifier = Modifier,
) {
    val browser = LocalAgentBrowserSession.current ?: return
    // Browser 2.0：优先内存实时帧，帧未就绪时回退既有截图轮询。
    val liveFrame by browser.liveFrames.collectAsStateWithLifecycle()
    var preview by remember(snapshot.url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(browser, snapshot.url, snapshot.isLoading) {
        if (liveFrame == null) {
            withContext(Dispatchers.IO) { browser.refreshLiveFrame() }
        }
        while (true) {
            if (browser.liveFrames.value == null) {
                val image = withContext(Dispatchers.IO) {
                    browser.capturePreview()?.let { decodeDataUrlBitmap(it.dataUrl) }
                }
                if (image != null) preview = image
            }
            delay(if (snapshot.isLoading) 1_200L else 4_000L)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = 10.dp,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                            if (snapshot.isLoading) {
                                StatusRunning
                            } else {
                                taskLineStatusColors(
                                    MiuixTheme.colorScheme.surface.luminance() < 0.5f,
                                ).success
                            },
                        ),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = snapshot.host.ifBlank { snapshot.displayUrl },
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val image = liveFrame?.bitmap ?: preview
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = stringResource(R.string.tool_browser_preview),
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.FillWidth,
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MiuixTheme.colorScheme.outline,
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (snapshot.title.isNotBlank()) {
                Text(
                    text = snapshot.title,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (snapshot.displayUrl.isNotBlank()) {
                Text(
                    text = snapshot.displayUrl,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

