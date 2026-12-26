package io.github.mangi.eta.ui.components.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.replay.TaskReplayFrame
import io.github.mangi.eta.agent.replay.TaskReplayRecorder
import io.github.mangi.eta.agent.replay.TaskReplayStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 任务详情内的回放查看：关键步骤压缩截图 + 文字时间线，可步进/自动播放。
 * 只在详情抽屉打开时读盘；无回放或设置关闭时不占位。
 */
@Composable
internal fun TaskReplaySection(
    toolMessageId: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible || !TaskReplayRecorder.isEnabled()) return
    val context = LocalContext.current
    val loaded by produceState<TaskReplayStore.Loaded?>(
        initialValue = null,
        toolMessageId,
    ) {
        value = withContext(Dispatchers.IO) {
            TaskReplayStore.loadForToolMessage(
                TaskReplayStore.rootDir(context.applicationContext.filesDir),
                toolMessageId,
            )
        }
    }
    val timeline = loaded?.timeline ?: return
    val frames = timeline.frames
    if (frames.isEmpty()) return
    val colors = MiuixTheme.colorScheme

    var selectedIndex by remember(toolMessageId, frames.size) {
        mutableIntStateOf(
            frames.indexOfFirst { it.toolMessageId == toolMessageId }
                .takeIf { it >= 0 } ?: frames.lastIndex,
        )
    }
    var playing by remember(toolMessageId) { mutableStateOf(false) }
    LaunchedEffect(playing, frames.size) {
        if (!playing) return@LaunchedEffect
        while (true) {
            delay(1_200L)
            if (selectedIndex >= frames.lastIndex) {
                playing = false
                break
            }
            selectedIndex += 1
        }
    }
    val selected = frames[selectedIndex.coerceIn(0, frames.lastIndex)]

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.task_replay_title),
                style = MiuixTheme.textStyles.footnote2,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariantSummary,
            )
            Text(
                text = "${selectedIndex + 1}/${frames.size}",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
        }
        // 当前帧大图预览：截图居中完整显示，不裁切关键区域。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            val imageFile = loaded?.imageFile(selected)
            val bitmap = remember(imageFile?.absolutePath) {
                imageFile?.let { file ->
                    runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                }
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = selected.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    if (selected.sensitiveSkipped) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = colors.onSurfaceVariantSummary,
                        )
                        Text(
                            text = stringResource(R.string.task_replay_sensitive_hidden),
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                    Text(
                        text = selected.label,
                        fontSize = 13.sp,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = buildString {
                append(formatReplayTime(selected.timestampMs))
                append(" · ")
                append(selected.label)
                if (selected.detail.isNotBlank()) {
                    append(" · ")
                    append(selected.detail)
                }
            },
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariantSummary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            IconButton(
                onClick = {
                    playing = false
                    selectedIndex = (selectedIndex - 1).coerceAtLeast(0)
                },
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = stringResource(R.string.task_replay_previous),
                    tint = if (selectedIndex > 0) {
                        colors.onSurface
                    } else {
                        colors.onSurfaceVariantSummary.copy(alpha = 0.4f)
                    },
                )
            }
            IconButton(
                onClick = {
                    if (!playing && selectedIndex >= frames.lastIndex) {
                        selectedIndex = 0
                    }
                    playing = !playing
                },
            ) {
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(
                        if (playing) R.string.task_replay_pause else R.string.task_replay_play,
                    ),
                )
            }
            IconButton(
                onClick = {
                    playing = false
                    selectedIndex = (selectedIndex + 1).coerceAtMost(frames.lastIndex)
                },
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.task_replay_next),
                    tint = if (selectedIndex < frames.lastIndex) {
                        colors.onSurface
                    } else {
                        colors.onSurfaceVariantSummary.copy(alpha = 0.4f)
                    },
                )
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 4.dp),
        ) {
            itemsIndexed(items = frames, key = { _, frame -> frame.id + frame.timestampMs }) { index, frame ->
                ReplayThumb(
                    frame = frame,
                    imagePath = loaded?.imageFile(frame)?.absolutePath,
                    selected = index == selectedIndex,
                    onClick = {
                        playing = false
                        selectedIndex = index
                    },
                )
            }
        }
    }
}

@Composable
private fun ReplayThumb(
    frame: TaskReplayFrame,
    imagePath: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .width(92.dp)
            .squircleSurface(color = colors.surfaceContainer, cornerRadius = 10.dp)
            .squircleBorder(
                width = if (selected) 1.2.dp else 0.5.dp,
                color = if (selected) {
                    colors.primary
                } else {
                    colors.outline.copy(alpha = 0.35f)
                },
                cornerRadius = 10.dp,
            )
            .clickable(onClick = onClick)
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = remember(imagePath) {
                imagePath?.let { path ->
                    runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
                }
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = frame.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (frame.sensitiveSkipped) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = colors.onSurfaceVariantSummary,
                )
            }
        }
        Text(
            text = frame.label,
            fontSize = 10.sp,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = formatReplayTime(frame.timestampMs),
            fontSize = 9.5.sp,
            color = colors.onSurfaceVariantSummary,
            maxLines = 1,
        )
    }
}

private fun formatReplayTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
