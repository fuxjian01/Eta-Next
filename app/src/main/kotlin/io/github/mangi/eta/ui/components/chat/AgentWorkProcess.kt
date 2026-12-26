package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import io.github.mangi.eta.agent.tasklist.AgentTaskListToolCatalog
import io.github.mangi.eta.agent.tasklist.TaskListSnapshot
import io.github.mangi.eta.agent.terminal.files.FileActivityPayload
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.chat.shell.resolveChatMessageCardBorder
import io.github.mangi.eta.ui.components.chat.shell.resolveChatMessageCardSurface
import io.github.mangi.eta.ui.markdown.StreamingMarkdownState
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.ToolSummaryMessageUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.TaskLineTone
import io.github.mangi.eta.ui.components.taskLineColor
import io.github.mangi.eta.ui.components.taskLineStatusColors
import io.github.mangi.eta.ui.components.taskLineToneColor
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.iconForTool
import io.github.mangi.eta.ui.components.label
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 把连续的思考与工具调用收束为一条可展开的工作过程：折叠时只是一行摘要，展开后是
 * 左侧带连线的时间线。工作过程与正文同样不加卡片外壳，让最终回答保持视觉主角。
 */
@Composable
internal fun AgentWorkProcess(
    id: String,
    messages: List<AgentChatMessageUi>,
    assistantOverlay: Boolean = false,
    mergeBottomWithAssistant: Boolean = false,
    onOpenBrowser: () -> Unit,
    currentBrowserMessageId: String?,
    retainedStreamingStates: Map<String, StreamingMarkdownState>,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val running = messages.any { message ->
        (message is ThinkingMessageUi && message.isStreaming) ||
            (message is ToolActivityMessageUi && message.status == ToolActivityStatusUi.Running)
    }
    val steps = remember(messages) { messages.toWorkSteps() }
    // null 表示自动模式；用户点过之后只认手动选择。
    var manualExpanded by rememberSaveable(id) { mutableStateOf<Boolean?>(null) }
    val onExpandItem = LocalOnChatItemExpand.current

    // 以“是否仍是本轮末尾的工作过程”判定收起，而不是 running：思考结束到工具开始之间
    // running 会短暂为 false，按它收起会造成反复开合。展开态在组合期同步推导，与正文
    // 条目插入落在同一帧，不经 LaunchedEffect 晚一帧收起。语音浮层空间有限，自动模式不展开。
    val bodyVisible = manualExpanded ?: (active && !assistantOverlay)

    val chatBg = LocalAppearanceSettings.current.chatBackground
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val cardSurface = if (assistantOverlay) null else resolveChatMessageCardSurface(chatBg, isDark)
    val cardBorder = if (assistantOverlay) Color.Transparent else resolveChatMessageCardBorder(chatBg, isDark)
    val borderPath = remember { Path() }
    val containerModifier = when {
        cardSurface != null && mergeBottomWithAssistant -> {
            val topJoinedShape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = 0.dp,
                bottomEnd = 0.dp,
            )
            modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 0.dp)
                .clip(topJoinedShape)
                .background(cardSurface, topJoinedShape)
                .drawBehind {
                    val r = 18.dp.toPx()
                    val stroke = 0.5.dp.toPx()
                    if (cardBorder.alpha > 0f) {
                        borderPath.rewind()
                        borderPath.apply {
                            moveTo(0f, size.height)
                            lineTo(0f, r)
                            quadraticTo(0f, 0f, r, 0f)
                            lineTo(size.width - r, 0f)
                            quadraticTo(size.width, 0f, size.width, r)
                            lineTo(size.width, size.height)
                        }
                        drawPath(borderPath, color = cardBorder, style = Stroke(width = stroke))
                        val inset = 16.dp.toPx()
                        if (size.width > inset * 2f) {
                            drawLine(
                                color = cardBorder.copy(alpha = cardBorder.alpha * 0.65f),
                                start = Offset(inset, size.height - stroke / 2f),
                                end = Offset(size.width - inset, size.height - stroke / 2f),
                                strokeWidth = stroke,
                            )
                        }
                    }
                }
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)
        }
        cardSurface != null -> {
            val cardShape = RoundedCornerShape(16.dp)
            modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .clip(cardShape)
                .background(cardSurface, cardShape)
                .border(0.5.dp, cardBorder, cardShape)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        }
        else -> {
            modifier
                .fillMaxWidth()
                .padding(horizontal = if (assistantOverlay) 16.dp else 20.dp, vertical = 2.dp)
        }
    }

    Column(
        modifier = containerModifier,
    ) {
        AgentWorkHeader(
            messages = messages,
            working = active || running,
            expanded = bodyVisible,
            onClick = {
                val nextExpanded = !bodyVisible
                if (nextExpanded) onExpandItem()
                manualExpanded = nextExpanded
            },
        )
        AnimatedVisibility(
            visible = bodyVisible,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            Column(modifier = Modifier.padding(bottom = 6.dp)) {
                steps.forEachIndexed { index, step ->
                    key(step.key) {
                        AgentWorkStepNode(
                            step = step,
                            previousTone = steps.getOrNull(index - 1)?.nodeTone(),
                            isLast = index == steps.lastIndex,
                            onOpenBrowser = onOpenBrowser,
                            currentBrowserMessageId = currentBrowserMessageId,
                            retainedStreamingStates = retainedStreamingStates,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentWorkHeader(
    messages: List<AgentChatMessageUi>,
    working: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val runningTool = messages.lastOrNull { message ->
        message is ToolActivityMessageUi && message.status == ToolActivityStatusUi.Running
    } as? ToolActivityMessageUi
    val summary = remember(messages) { messages.workSummary() }
    val text = when {
        runningTool != null -> {
            val runningPayload = remember(runningTool.command) {
                FileActivityPayload.decode(runningTool.command)
            }
            val actionLabel = if (runningPayload != null) {
                rememberFileActivityRowPresentation(
                    payload = runningPayload,
                    argumentsSummary = runningTool.argumentsSummary,
                    outcome = null,
                    running = true,
                    failed = false,
                ).title
            } else if (runningTool.isTerminalTool()) {
                extractTerminalFirstCommand(runningTool.command)?.let { cmd ->
                    "${toolDisplayName(runningTool.toolName)} · $cmd"
                } ?: runningTool.argumentsSummary.ifBlank { toolDisplayName(runningTool.toolName) }
            } else {
                runningTool.argumentsSummary.ifBlank { toolDisplayName(runningTool.toolName) }
            }
            pluralStringResource(
                R.plurals.work_processing_step,
                summary.toolCount,
                summary.toolCount,
            ) + " · " + actionLabel
        }
        working -> stringResource(R.string.work_analyzing)
        else -> workSummaryText(summary)
    }
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val mutedInk = colors.onSurface.copy(alpha = if (isDark) 0.56f else 0.52f)
    // 汇总行是整段工作过程的状态文字：进行中保持主题色+扫光，收尾后成功原样墨色、
    // 有失败红、只有未知/等待则灰，与下方节点同色。
    val headerTone = workHeaderTone(messages, working)
    val headerInk = if (working) mutedInk else taskLineToneColor(headerTone, isDark)
    // 成功只图标绿、文字不变色；失败文字仍红（1.7.7）。
    val headerTextInk = if (!working && headerTone == TaskLineTone.Success) mutedInk else headerInk
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WorkRowHeight)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(WorkGutterWidth), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = when {
                    runningTool != null -> iconForTool(runningTool.toolName)
                    working -> Icons.Rounded.Lightbulb
                    else -> Icons.Rounded.Checklist
                },
                contentDescription = null,
                modifier = Modifier.size(14.5.dp),
                tint = if (working) colors.primary else headerInk,
            )
        }
        Spacer(modifier = Modifier.width(WorkGutterGap))
        ShimmerText(
            text = text,
            active = working,
            style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp),
            color = headerTextInk,
            modifier = Modifier.weight(1f, fill = false),
        )
        ExpandChevron(
            expanded = expanded,
            contentDescription = stringResource(
                if (expanded) R.string.work_collapse else R.string.work_expand,
            ),
            modifier = Modifier.padding(start = 4.dp, end = 4.dp),
        )
    }
}

@Composable
private fun workSummaryText(summary: AgentWorkSummary): String {
    val parts = buildList {
        if (summary.thinkingCount > 0) {
            add(pluralStringResource(R.plurals.work_summary_thinking, summary.thinkingCount, summary.thinkingCount))
        }
        if (summary.toolCount > 0) {
            add(pluralStringResource(R.plurals.work_summary_tools, summary.toolCount, summary.toolCount))
        }
        if (summary.failedCount > 0) {
            add(pluralStringResource(R.plurals.work_summary_failed, summary.failedCount, summary.failedCount))
        }
    }
    return parts.joinToString(" · ").ifEmpty { stringResource(R.string.work_completed) }
}

@Composable
private fun AgentWorkStepNode(
    step: AgentWorkStep,
    previousTone: WorkNodeTone?,
    isLast: Boolean,
    onOpenBrowser: () -> Unit,
    currentBrowserMessageId: String?,
    retainedStreamingStates: Map<String, StreamingMarkdownState>,
) {
    when (step) {
        is AgentWorkStep.ToolGroup -> WorkTimelineNode(
            icon = iconForTool(step.toolName),
            tone = step.nodeTone(),
            previousTone = previousTone,
            isLast = isLast,
        ) {
            ToolGroupRow(group = step, onOpenBrowser = onOpenBrowser)
        }

        is AgentWorkStep.Single -> when (val message = step.message) {
            is ToolActivityMessageUi -> WorkTimelineNode(
                icon = iconForTool(message.toolName),
                tone = step.nodeTone(),
                previousTone = previousTone,
                isLast = isLast,
            ) {
                ToolActivityRow(
                    message = message,
                    onOpenBrowser = onOpenBrowser,
                    showBrowserShortcut = message.id == currentBrowserMessageId,
                )
            }

            is ThinkingMessageUi -> WorkTimelineNode(
                icon = Icons.Rounded.Lightbulb,
                tone = if (message.isStreaming) WorkNodeTone.Running else WorkNodeTone.Done,
                previousTone = previousTone,
                isLast = isLast,
            ) {
                ThinkingRow(
                    message = message,
                    retainedStreamingState = retainedStreamingStates[message.id],
                    compact = true,
                )
            }

            is ToolSummaryMessageUi -> WorkTimelineNode(
                icon = Icons.Rounded.Build,
                tone = WorkNodeTone.Done,
                previousTone = previousTone,
                isLast = isLast,
            ) {
                ChatMessageItem(
                    message = message,
                    onSuggestionClick = {},
                    onRunTraceClick = {},
                    onOpenBrowser = onOpenBrowser,
                    showBrowserShortcut = false,
                    compact = true,
                )
            }

            else -> Unit
        }
    }
}

internal enum class WorkNodeTone { Running, Done, Failed, Waiting }

internal fun ToolActivityStatusUi.nodeTone(): WorkNodeTone = when (this) {
    ToolActivityStatusUi.Running -> WorkNodeTone.Running
    ToolActivityStatusUi.Failed -> WorkNodeTone.Failed
    ToolActivityStatusUi.Success -> WorkNodeTone.Done
    // 未知/已取消不是成功：灰色等待态，不冒充完成。
    ToolActivityStatusUi.Unknown -> WorkNodeTone.Waiting
    // 插话跳过未执行：灰色等待态，不冒充失败也不冒充完成。
    ToolActivityStatusUi.Skipped -> WorkNodeTone.Waiting
}

/**
 * 工具节点的真实状态：任务清单与子代理的工具本身常是 Success，
 * 节点颜色要看快照内部结果，否则清单里有失败步骤节点却亮绿。
 */
internal fun ToolActivityMessageUi.nodeTone(): WorkNodeTone {
    when (toolName) {
        AgentTaskListToolCatalog.TOOL_NAME -> TaskListSnapshot.decode(command)?.let { snapshot ->
            return when {
                status == ToolActivityStatusUi.Running || snapshot.currentRunningItem != null ->
                    WorkNodeTone.Running
                snapshot.failedCount > 0 -> WorkNodeTone.Failed
                snapshot.isSettled -> WorkNodeTone.Done
                else -> WorkNodeTone.Waiting
            }
        }
        AgentSubagentToolCatalog.TOOL_NAME -> SubagentActivitySnapshot.decode(command)?.let { snapshot ->
            return when (snapshot.status) {
                SubagentActivitySnapshot.STATUS_RUNNING -> WorkNodeTone.Running
                SubagentActivitySnapshot.STATUS_FAILED -> WorkNodeTone.Failed
                SubagentActivitySnapshot.STATUS_COMPLETED -> WorkNodeTone.Done
                else -> WorkNodeTone.Waiting
            }
        }
    }
    return status.nodeTone()
}

/** 节点状态语义，供连线取上一节点颜色与徽章着色共用。 */
internal fun AgentWorkStep.nodeTone(): WorkNodeTone = when (this) {
    is AgentWorkStep.ToolGroup -> when {
        running -> WorkNodeTone.Running
        failedCount > 0 -> WorkNodeTone.Failed
        calls.all {
            it.status == ToolActivityStatusUi.Unknown || it.status == ToolActivityStatusUi.Skipped
        } -> WorkNodeTone.Waiting
        else -> WorkNodeTone.Done
    }
    is AgentWorkStep.Single -> when (val message = message) {
        is ToolActivityMessageUi -> message.nodeTone()
        is ThinkingMessageUi ->
            if (message.isStreaming) WorkNodeTone.Running else WorkNodeTone.Done
        is ToolSummaryMessageUi -> WorkNodeTone.Done
        else -> WorkNodeTone.Waiting
    }
}

internal fun WorkNodeTone.taskLineTone(): TaskLineTone = when (this) {
    WorkNodeTone.Running -> TaskLineTone.Running
    WorkNodeTone.Done -> TaskLineTone.Success
    WorkNodeTone.Failed -> TaskLineTone.Failed
    WorkNodeTone.Waiting -> TaskLineTone.Waiting
}

/** 汇总行状态：有失败红、全部收尾成功原样墨色、只有未知/等待灰。 */
internal fun workHeaderTone(messages: List<AgentChatMessageUi>, working: Boolean): TaskLineTone {
    if (working) return TaskLineTone.Running
    val tones = messages.toWorkSteps().map { it.nodeTone() }
    return when {
        WorkNodeTone.Failed in tones -> TaskLineTone.Failed
        WorkNodeTone.Done in tones -> TaskLineTone.Success
        else -> TaskLineTone.Waiting
    }
}

/**
 * 时间线节点：左侧固定宽度的槽位放轻量状态图标，细导引线在绘制阶段画出，不参与测量。
 * 已完成节点去掉灰底圆球外壳、图标原样墨色以降低视觉噪音；仅运行或失败态保留柔和光晕。
 */
@Composable
internal fun WorkTimelineNode(
    icon: ImageVector,
    tone: WorkNodeTone,
    isLast: Boolean,
    connectTop: Boolean = true,
    previousTone: WorkNodeTone? = null,
    content: @Composable () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    // 连线按状态着色：上半段承接上一节点、下半段延续本节点，状态交界落在节点处；
    // 颜色在组合期取好，绘制期只读捕获值，不进 Canvas lambda 调 @Composable。
    val topLineColor = taskLineColor((previousTone ?: tone).taskLineTone(), isDark)
    val bottomLineColor = taskLineColor(tone.taskLineTone(), isDark)
    val hasHalo = tone == WorkNodeTone.Running || tone == WorkNodeTone.Failed
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val x = WorkGutterWidth.toPx() / 2f
                val stroke = 1.dp.toPx()
                val visualSize = (if (hasHalo) WorkNodeHaloSize else WorkDoneIconSize).toPx()
                val gap = (if (hasHalo) 2.5.dp else 3.5.dp).toPx()
                val nodeTop = (WorkRowHeight.toPx() - visualSize) / 2f
                val nodeBottom = nodeTop + visualSize
                if (connectTop && nodeTop - gap > 0f) {
                    drawLine(
                        color = topLineColor,
                        start = Offset(x, 0f),
                        end = Offset(x, nodeTop - gap),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
                if (!isLast && size.height > nodeBottom + gap) {
                    drawLine(
                        color = bottomLineColor,
                        start = Offset(x, nodeBottom + gap),
                        end = Offset(x, size.height),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            },
    ) {
        Box(
            modifier = Modifier
                .width(WorkGutterWidth)
                .height(WorkRowHeight),
            contentAlignment = Alignment.Center,
        ) {
            WorkNodeBadge(icon = icon, tone = tone, isDark = isDark)
        }
        Spacer(modifier = Modifier.width(WorkGutterGap))
        Box(modifier = Modifier.weight(1f)) {
            content()
        }
    }
}

@Composable
private fun WorkNodeBadge(icon: ImageVector, tone: WorkNodeTone, isDark: Boolean) {
    val colors = MiuixTheme.colorScheme
    val pulse = rememberDrawPhasePulse(active = tone == WorkNodeTone.Running)
    when (tone) {
        WorkNodeTone.Running -> Box(
            modifier = Modifier
                .size(WorkNodeHaloSize)
                .graphicsLayer { alpha = pulse?.value ?: 1f }
                .clip(CircleShape)
                .background(taskLineStatusColors(isDark).success.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = taskLineStatusColors(isDark).success,
            )
        }
        WorkNodeTone.Failed -> Box(
            modifier = Modifier
                .size(WorkNodeHaloSize)
                .clip(CircleShape)
                .background(taskLineStatusColors(isDark).failure.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = taskLineStatusColors(isDark).failure,
            )
        }
        // 成功完成：图标原样墨色（不加光晕）；等待/未知/跳过保持灰。
        WorkNodeTone.Done -> Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(WorkDoneIconSize),
            tint = taskLineStatusColors(isDark).success,
        )
        // 等待节点与成功节点统一天蓝色，与竖线同色（失败仍红）。
        WorkNodeTone.Waiting -> Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(WorkDoneIconSize),
            tint = taskLineStatusColors(isDark).success,
        )
    }
}

/** 呼吸动画只返回 State，由调用方在 graphicsLayer 中读取，帧间不触发重组。 */
@Composable
internal fun rememberDrawPhasePulse(active: Boolean): State<Float>? {
    if (!active) return null
    val transition = rememberInfiniteTransition(label = "work_node_pulse")
    return transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(820, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "work_node_pulse_alpha",
    )
}

/**
 * 进行中的标题用一道扫过的高光提示“正在发生”。高光在绘制阶段以 SrcAtop 叠在字形上，
 * 动画只使绘制失效；离屏层限定在这一行文字范围内。
 */
@Composable
internal fun ShimmerText(
    text: String,
    active: Boolean,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val shimmerModifier = if (active) {
        val highlight = MiuixTheme.colorScheme.onSurface
        val transition = rememberInfiniteTransition(label = "work_shimmer")
        val progress = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1_600, easing = LinearEasing),
            ),
            label = "work_shimmer_progress",
        )
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val band = maxOf(size.width * 0.35f, 72.dp.toPx())
                val center = -band + (size.width + band * 2f) * progress.value
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, highlight, Color.Transparent),
                        startX = center - band,
                        endX = center + band,
                    ),
                    blendMode = BlendMode.SrcAtop,
                )
            }
    } else {
        Modifier
    }
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.then(shimmerModifier),
    )
}

@Composable
internal fun ExpandChevron(
    expanded: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MotionTokens.spatial(),
        label = "expand_chevron",
    )
    Icon(
        imageVector = Icons.Rounded.ChevronRight,
        contentDescription = contentDescription,
        modifier = modifier
            .size(13.dp)
            .graphicsLayer { rotationZ = rotation },
        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.5f),
    )
}

/** 时间线标题行与节点槽位共用的几何尺寸，保证图标中心与首行文字中线对齐。 */
internal val WorkRowHeight: Dp = 30.dp
internal val WorkGutterWidth: Dp = 18.dp
internal val WorkGutterGap: Dp = 8.dp
private val WorkNodeHaloSize: Dp = 18.dp
private val WorkDoneIconSize: Dp = 13.5.dp

/**
 * 用户点击展开列表中的折叠项（工作过程、思考或工具详情）时触发，
 * 让聊天列表立即释放底部自动跟底，避免展开块被拉到底部而向上顶飞。
 */
internal val LocalOnChatItemExpand = staticCompositionLocalOf<() -> Unit> { {} }

internal val ExpandDownEnter: EnterTransition = MotionTokens.ExpandEnter

internal val CollapseUpExit: ExitTransition = MotionTokens.CollapseExit
