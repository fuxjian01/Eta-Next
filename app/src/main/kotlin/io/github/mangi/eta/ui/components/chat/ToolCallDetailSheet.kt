package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.markdown.MarkdownTone
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.terminal.files.FileActivityPayload
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.taskLineStatusColors
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 工具调用详情抽屉：工具名、状态、耗时、脱敏后的输入参数、输出全文与错误信息。
 * 长文本按段切分后放进 LazyColumn 分页展开，单段只组合一小块等宽文本，
 * 不因几万字输出卡顿；复制按钮复制已保存的脱敏全文。
 */
@Composable
internal fun ToolCallDetailSheet(
    show: Boolean,
    message: ToolActivityMessageUi,
    runningElapsedSeconds: Int?,
    onDismiss: () -> Unit,
    showExtraContent: Boolean = false,
    extraContent: @Composable () -> Unit = {},
) {
    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = toolDisplayName(message.toolName),
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        ToolCallDetailContent(
            message = message,
            runningElapsedSeconds = runningElapsedSeconds,
            contentPadding = innerPadding,
            showExtraContent = showExtraContent,
            extraContent = extraContent,
        )
    }
}

@Composable
private fun ToolCallDetailContent(
    message: ToolActivityMessageUi,
    runningElapsedSeconds: Int?,
    contentPadding: PaddingValues,
    showExtraContent: Boolean,
    extraContent: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.82f
    val detail = message.detail
    // 旧历史没有详情投影时，退回行上已有的命令/结果摘要，至少能看全已保存的部分。
    val argumentsText = detail?.argumentsText?.takeUnless {
        message.toolName == io.github.mangi.eta.agent.widget.InlineWidget.TOOL_NAME
    } ?: message.command?.takeUnless {
        FileActivityPayload.isEncoded(it) ||
            message.toolName == io.github.mangi.eta.agent.widget.InlineWidget.TOOL_NAME
    }?.takeIf { it.isNotBlank() }
    val resultText = detail?.resultText
        ?: message.resultSummary?.takeIf { it.isNotBlank() }
    val errorText = detail?.errorText?.takeIf { it.isNotBlank() }
        ?: if (message.status == ToolActivityStatusUi.Failed) resultText else null

    val argumentsChunks = remember(argumentsText) { chunkToolDetailText(argumentsText.orEmpty()) }
    val resultChunks = remember(resultText) { chunkToolDetailText(resultText.orEmpty()) }
    val errorChunks = remember(errorText) { chunkToolDetailText(errorText.orEmpty()) }
    var argumentsVisible by rememberSaveable(message.id) {
        mutableIntStateOf(INITIAL_VISIBLE_CHUNKS)
    }
    var resultVisible by rememberSaveable(message.id) {
        mutableIntStateOf(INITIAL_VISIBLE_CHUNKS)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .padding(contentPadding)
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            ToolDetailHeader(message = message, runningElapsedSeconds = runningElapsedSeconds)
        }
        if (detail?.sensitiveOmitted == true) {
            item(key = "sensitive-note") {
                ToolDetailNote(text = stringResource(R.string.tool_detail_sensitive_omitted))
            }
        } else if (detail == null && argumentsText == null && resultText == null) {
            item(key = "not-retained-note") {
                ToolDetailNote(text = stringResource(R.string.tool_detail_not_retained))
            }
        }
        if (errorChunks.isNotEmpty()) {
            item(key = "error-header") {
                ToolDetailSectionHeader(
                    title = stringResource(R.string.tool_detail_error),
                    copyText = errorText,
                )
            }
            itemsIndexed(errorChunks, key = { index, _ -> "error-$index" }) { _, chunk ->
                ToolDetailChunk(text = chunk, isError = true)
            }
        }
        if (argumentsChunks.isNotEmpty()) {
            item(key = "arguments-header") {
                ToolDetailSectionHeader(
                    title = stringResource(R.string.tool_detail_arguments),
                    copyText = argumentsText,
                )
            }
            itemsIndexed(
                argumentsChunks.take(argumentsVisible),
                key = { index, _ -> "arguments-$index" },
            ) { _, chunk ->
                ToolDetailChunk(text = chunk, isError = false)
            }
            if (argumentsVisible < argumentsChunks.size) {
                item(key = "arguments-more") {
                    ToolDetailLoadMore(
                        remainingChars = argumentsChunks.drop(argumentsVisible).sumOf { it.length },
                        onClick = { argumentsVisible += CHUNKS_PER_PAGE },
                    )
                }
            }
            if (detail?.argumentsTruncated == true) {
                item(key = "arguments-truncated") {
                    ToolDetailNote(
                        text = stringResource(
                            R.string.tool_detail_truncated,
                            detail.argumentsOriginalChars ?: argumentsText.orEmpty().length,
                            argumentsText.orEmpty().length,
                        ),
                    )
                }
            }
        }
        item(key = "result-header") {
            ToolDetailSectionHeader(
                title = stringResource(R.string.tool_detail_result),
                copyText = resultText,
            )
        }
        if (resultChunks.isEmpty()) {
            item(key = "result-empty") {
                ToolDetailNote(text = stringResource(R.string.tool_detail_no_result))
            }
        } else {
            itemsIndexed(
                resultChunks.take(resultVisible),
                key = { index, _ -> "result-$index" },
            ) { _, chunk ->
                ToolDetailChunk(text = chunk, isError = false)
            }
            if (resultVisible < resultChunks.size) {
                item(key = "result-more") {
                    ToolDetailLoadMore(
                        remainingChars = resultChunks.drop(resultVisible).sumOf { it.length },
                        onClick = { resultVisible += CHUNKS_PER_PAGE },
                    )
                }
            }
            if (detail?.resultTruncated == true) {
                item(key = "result-truncated") {
                    ToolDetailNote(
                        text = stringResource(
                            R.string.tool_detail_truncated,
                            detail.resultOriginalChars ?: resultText.orEmpty().length,
                            resultText.orEmpty().length,
                        ),
                    )
                }
            }
        }
        if (showExtraContent) {
            item(key = "extra") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    extraContent()
                }
            }
        }
    }
}

@Composable
private fun ToolDetailHeader(
    message: ToolActivityMessageUi,
    runningElapsedSeconds: Int?,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val statusColors = taskLineStatusColors(isDark)
    val (statusLabel, statusColor) = when (message.status) {
        ToolActivityStatusUi.Success ->
            stringResource(R.string.tool_detail_status_success) to statusColors.success
        ToolActivityStatusUi.Failed ->
            stringResource(R.string.tool_detail_status_failed) to statusColors.failure
        ToolActivityStatusUi.Running ->
            stringResource(R.string.tool_detail_status_running) to colors.primary
        ToolActivityStatusUi.Unknown ->
            stringResource(R.string.tool_detail_status_waiting) to
                colors.onSurfaceVariantSummary.copy(alpha = 0.72f)
        ToolActivityStatusUi.Skipped ->
            stringResource(R.string.tool_detail_status_skipped) to
                colors.onSurfaceVariantSummary.copy(alpha = 0.72f)
    }
    val durationText = message.detail?.durationMs?.let { durationMs ->
        stringResource(R.string.tool_detail_duration, formatToolDetailDuration(durationMs))
    } ?: runningElapsedSeconds?.takeIf {
        message.status == ToolActivityStatusUi.Running && it > 0
    }?.let { seconds ->
        stringResource(R.string.tool_detail_duration, formatToolDetailDuration(seconds * 1_000L))
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(statusColor),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = statusLabel,
                style = MiuixTheme.textStyles.body2,
                color = statusColor,
            )
            if (durationText != null) {
                Text(
                    text = " · $durationText",
                    style = MiuixTheme.textStyles.body2,
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }
        Text(
            text = message.toolName,
            style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
            color = colors.onSurfaceVariantSummary.copy(alpha = 0.75f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (message.argumentsSummary.isNotBlank()) {
            Text(
                text = message.argumentsSummary,
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ToolDetailSectionHeader(title: String, copyText: String?) {
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    var copied by remember(copyText) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
            modifier = Modifier.weight(1f),
        )
        if (!copyText.isNullOrEmpty()) IconButton(
            onClick = {
                @Suppress("DEPRECATION")
                clipboardManager.setText(AnnotatedString(copyText.orEmpty()))
                copied = true
            },
            minWidth = 32.dp,
            minHeight = 32.dp,
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = stringResource(
                    if (copied) R.string.copy_copied else R.string.tool_detail_copy_all,
                ),
                modifier = Modifier.size(14.dp),
                tint = if (copied) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.8f)
                },
            )
        }
    }
}

@Composable
private fun ToolDetailChunk(text: String, isError: Boolean) {
    val colors = MiuixTheme.colorScheme
    val failure = taskLineStatusColors(colors.surface.luminance() < 0.5f).failure
    SelectionContainer {
        // 1.5.6：长文本日志全部按 Markdown 格式显示。
        StaticMarkdown(
            content = text,
            tone = MarkdownTone.Answer,
            modifier = Modifier
                .fillMaxWidth()
                .squircleSurface(
                    color = if (isError) {
                        failure.copy(alpha = 0.08f)
                    } else {
                        colors.surfaceContainer
                    },
                    cornerRadius = 10.dp,
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun ToolDetailNote(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = 10.dp,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
private fun ToolDetailLoadMore(remainingChars: Int, onClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        TextButton(
            text = stringResource(R.string.tool_detail_load_more, remainingChars),
            onClick = onClick,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            minHeight = 36.dp,
            textStyle = MiuixTheme.textStyles.body2,
        )
    }
}

internal fun formatToolDetailDuration(durationMs: Long): String {
    val clamped = durationMs.coerceAtLeast(0L)
    return if (clamped < 1_000L) "$clamped ms" else formatStatDuration(clamped)
}

/**
 * 长文本按行边界切段：每段不超过 [maxChunkChars]，单行超长时硬切。
 * 段与段拼回即原文，复制走原文不走分段。
 */
internal fun chunkToolDetailText(text: String, maxChunkChars: Int = 3_000): List<String> {
    if (text.isEmpty()) return emptyList()
    if (text.length <= maxChunkChars) return listOf(text)
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(start + maxChunkChars, text.length)
        if (end < text.length) {
            val newline = text.lastIndexOf('\n', end - 1)
            if (newline > start) end = newline + 1
        }
        chunks += text.substring(start, end)
        start = end
    }
    return chunks
}

private const val INITIAL_VISIBLE_CHUNKS = 3
private const val CHUNKS_PER_PAGE = 6
