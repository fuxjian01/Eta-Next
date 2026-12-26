package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.tasklist.TaskListItemSnapshot
import io.github.mangi.eta.agent.tasklist.TaskListItemStatus
import io.github.mangi.eta.agent.tasklist.TaskListSnapshot
import io.github.mangi.eta.data.model.ChatBackgroundType
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.taskLineStatusColors
import io.github.mangi.eta.ui.components.taskLineWaitingInk
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 底部固定的实时任务进度条。
 *
 * 交互模型刻意保持克制：默认折叠成一行胶囊摘要，点一下向上展开完整清单，再点收起。
 * 折叠态把「做到第几步 / 当前在做什么」压进一行，展开态才占用纵向空间——
 * 聊天流是主舞台，任务进度不该长期霸占视线。
 *
 * 展开方向：本组件通常贴在聊天列表底部，卡片底边固定，因此新增内容会**向上**生长；
 * 这里仍按「摘要在上、清单在下」的组织方式来写，视觉上就是向上平滑展开。
 */
@Composable
internal fun LiveTaskProgressBar(
    snapshot: TaskListSnapshot,
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    var expanded by rememberSaveable(snapshot.title) { mutableStateOf(false) }

    val total = snapshot.totalCount
    val completed = snapshot.completedCount
    val fraction = if (total > 0) {
        ((completed + snapshot.skippedCount).toFloat() / total.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val statusColors = taskLineStatusColors(isDark)
    val hasFailure = snapshot.failedCount > 0 && snapshot.currentRunningItem == null
    val progressColor = when {
        hasFailure -> statusColors.failure
        snapshot.isSettled -> statusColors.success
        else -> colors.primary
    }

    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MotionTokens.spatial(),
        label = "live_task_arrow",
    )

    val shellShape = RoundedCornerShape(18.dp)
    val isCustomImage = LocalAppearanceSettings.current.chatBackground.type == ChatBackgroundType.CUSTOM_IMAGE
    val bgColor = if (isCustomImage) palette.surfaceElevated.copy(alpha = 0.92f) else palette.surfaceElevated
    Column(
        modifier = modifier
            // 阴影统一（2.1.8）：余额胶囊同款同参数，且必须在 clip 之前绘制。
            .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
            .balanceCapsuleDropShadow(cornerRadius = 18.dp, elevationDp = 6f)
            .clip(shellShape)
            .background(bgColor, shellShape)
            .border(0.5.dp, palette.borderSubtle, shellShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Checklist,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = progressColor,
            )
            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = summaryText(snapshot),
                style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp),
                // 摘要是状态文字：收尾成功原样墨色、有失败红，进行中保持主墨色。
                color = if (snapshot.isSettled || hasFailure) progressColor else palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Spacer(modifier = Modifier.width(10.dp))
            MiniProgressBar(
                fraction = fraction,
                color = progressColor,
                isDark = isDark,
            )
            Spacer(modifier = Modifier.width(6.dp))

            Icon(
                imageVector = Icons.Rounded.KeyboardArrowUp,
                contentDescription = stringResource(
                    if (expanded) R.string.task_list_collapse else R.string.task_list_expand,
                ),
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = arrowRotation },
                tint = palette.textSecondary,
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = ExpandDownEnter,
            exit = CollapseUpExit,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(palette.borderSubtle),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    snapshot.items.forEach { item ->
                        key(item.id) {
                            TaskListItemRow(item = item, isDark = isDark)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun summaryText(snapshot: TaskListSnapshot): String {
    val running = snapshot.currentRunningItem
    val completed = snapshot.completedCount
    val total = snapshot.totalCount
    return when {
        running != null -> stringResource(
            R.string.task_list_progress_running,
            completed,
            total,
            running.title,
        )
        snapshot.isSettled -> stringResource(
            R.string.task_list_progress_completed,
            completed,
            total,
        )
        else -> stringResource(
            R.string.task_list_progress_paused,
            completed,
            total,
            snapshot.title ?: snapshot.items.firstOrNull()?.title.orEmpty(),
        )
    }
}

/** 摘要行右侧的迷你进度：36dp 宽的胶囊轨道，只是提示「还差多少」，不承载读数。 */
@Composable
private fun MiniProgressBar(
    fraction: Float,
    color: Color,
    isDark: Boolean,
) {
    val track = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f)
    val shape = CircleShape
    Box(
        modifier = Modifier
            .width(36.dp)
            .height(4.dp)
            .clip(shape)
            .background(track, shape),
    ) {
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(color, shape),
            )
        }
    }
}

/**
 * 单个任务步骤行：进度条展开区与「工作过程」归档卡片共用，保证两处视觉完全一致。
 *
 * 四种状态各用一套自绘标记，而不是复用 Material 图标——
 * 圆环 / 双环的线宽与直径需要精确控制，图标字体在 14dp 下会糊。
 */
@Composable
internal fun TaskListItemRow(
    item: TaskListItemSnapshot,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val primary = MiuixTheme.colorScheme.primary
    val statusColors = taskLineStatusColors(isDark)
    val secondaryInk = taskLineWaitingInk(isDark)
    val normalInk = if (isDark) Color(0xFFF2F2F2) else Color(0xFF0D0D0D)
    val pendingRing = if (isDark) {
        Color.White.copy(alpha = 0.30f)
    } else {
        Color.Black.copy(alpha = 0.26f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 1.5.dp)
                .size(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            TaskStatusMark(
                status = item.status,
                accent = primary,
                successColor = statusColors.success,
                errorColor = statusColors.failure,
                pendingRing = pendingRing,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    fontWeight = if (item.status == TaskListItemStatus.IN_PROGRESS) {
                        FontWeight.SemiBold
                    } else {
                        FontWeight.Normal
                    },
                    textDecoration = if (item.status == TaskListItemStatus.SKIPPED) {
                        androidx.compose.ui.text.style.TextDecoration.LineThrough
                    } else {
                        null
                    },
                ),
                // 步骤文字与左侧标记同色：完成绿、失败红、等待/跳过灰、进行中主墨色。
                color = when (item.status) {
                    TaskListItemStatus.PENDING,
                    TaskListItemStatus.SKIPPED -> secondaryInk
                    TaskListItemStatus.FAILED -> statusColors.failure
                    TaskListItemStatus.COMPLETED -> statusColors.success
                    TaskListItemStatus.IN_PROGRESS -> normalInk
                },
            )
            if (!item.detail.isNullOrBlank()) {
                Text(
                    text = item.detail,
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                    ),
                    color = secondaryInk,
                )
            }
        }
    }
}

@Composable
private fun TaskStatusMark(
    status: TaskListItemStatus,
    accent: Color,
    successColor: Color,
    errorColor: Color,
    pendingRing: Color,
) {
    when (status) {
        TaskListItemStatus.COMPLETED -> Canvas(modifier = Modifier.size(14.dp)) {
            drawCircle(color = successColor, radius = size.minDimension / 2f)
            val w = size.width
            val h = size.height
            val stroke = size.minDimension * 0.16f
            drawLine(
                color = Color.White,
                start = Offset(w * 0.26f, h * 0.52f),
                end = Offset(w * 0.44f, h * 0.70f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = Color.White,
                start = Offset(w * 0.44f, h * 0.70f),
                end = Offset(w * 0.75f, h * 0.32f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }

        TaskListItemStatus.IN_PROGRESS -> Canvas(modifier = Modifier.size(14.dp)) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            // 外环：半透明，给「正在转动」留出呼吸感
            drawCircle(
                color = accent.copy(alpha = 0.24f),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = accent.copy(alpha = 0.55f),
                radius = radius * 0.58f,
                center = center,
            )
            drawCircle(
                color = accent,
                radius = radius * 0.30f,
                center = center,
            )
        }

        TaskListItemStatus.PENDING -> Canvas(modifier = Modifier.size(14.dp)) {
            val inset = 1.5f
            drawCircle(
                color = pendingRing,
                radius = size.minDimension / 2f - inset,
                center = Offset(size.width / 2f, size.height / 2f),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }

        TaskListItemStatus.SKIPPED -> Canvas(modifier = Modifier.size(14.dp)) {
            // 空心环 + 横线：已放弃/跳过，区别于待执行的空环与失败的红底感叹号。
            val inset = 1.5f
            drawCircle(
                color = pendingRing,
                radius = size.minDimension / 2f - inset,
                center = Offset(size.width / 2f, size.height / 2f),
                style = Stroke(width = 1.5.dp.toPx()),
            )
            drawLine(
                color = pendingRing,
                start = Offset(size.width * 0.30f, size.height * 0.50f),
                end = Offset(size.width * 0.70f, size.height * 0.50f),
                strokeWidth = size.minDimension * 0.13f,
                cap = StrokeCap.Round,
            )
        }

        TaskListItemStatus.FAILED -> Canvas(modifier = Modifier.size(14.dp)) {
            drawCircle(color = errorColor, radius = size.minDimension / 2f)
            val w = size.width
            val h = size.height
            val stroke = size.minDimension * 0.16f
            drawLine(
                color = Color.White,
                start = Offset(w * 0.5f, h * 0.24f),
                end = Offset(w * 0.5f, h * 0.56f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = Color.White,
                radius = size.minDimension * 0.085f,
                center = Offset(w * 0.5f, h * 0.74f),
            )
        }
    }
}
