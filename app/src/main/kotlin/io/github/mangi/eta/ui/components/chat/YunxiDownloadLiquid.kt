package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * 云析直达下载的胶囊液体（2.1.8）：下载时余额让位，胶囊变成蓝青渐变液体——
 * 波浪液面（右缘正弦波动）+ 上升气泡 + 左侧下载箭头 + 百分比；
 * 完成整颗变绿✓、失败变红，短暂停留后由引擎清状态恢复余额。
 */

private val YunxiBlue = Color(0xFF2E9BFF)
private val YunxiCyan = Color(0xFF22D3C5)
private val YunxiGreen = Color(0xFF2FBF71)
private val YunxiRed = Color(0xFFF0524F)

@Composable
internal fun Modifier.yunxiLiquidFill(state: YunxiChatDownload.UiState?): Modifier {
    if (state == null) return this
    val active = state.phase == YunxiChatDownload.Phase.Downloading ||
        state.phase == YunxiChatDownload.Phase.Resolving
    val targetFraction = when (state.phase) {
        YunxiChatDownload.Phase.Completed -> 1f
        YunxiChatDownload.Phase.Failed -> state.fraction ?: 1f
        else -> state.fraction ?: 0.12f
    }
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 700, easing = LinearEasing),
        label = "yunxiLiquidFraction",
    )
    val phase = if (active) {
        val transition = rememberInfiniteTransition(label = "yunxiLiquidWave")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "yunxiLiquidPhase",
        ).value
    } else {
        0f
    }
    // 气泡种子固定，位置只随相位上升，不每帧随机跳。
    val bubbles = remember {
        val rnd = Random(218)
        List(14) {
            Triple(rnd.nextFloat(), rnd.nextFloat(), 1.5f + rnd.nextFloat() * 2.5f)
        }
    }
    val colors = when (state.phase) {
        YunxiChatDownload.Phase.Completed -> listOf(YunxiGreen, YunxiCyan)
        YunxiChatDownload.Phase.Failed -> listOf(YunxiRed, Color(0xFFFF8A5C))
        else -> listOf(YunxiBlue, YunxiCyan)
    }
    return this.drawBehind {
        val fraction = animatedFraction.coerceIn(0f, 1f)
        if (fraction <= 0f) return@drawBehind
        val edgeX = size.width * fraction
        val amplitude = if (fraction >= 1f || !active) 0f else 3.5.dp.toPx()
        val path = Path().apply {
            moveTo(0f, 0f)
            val steps = 28
            for (i in 0..steps) {
                val y = size.height * i / steps
                val x = edgeX + amplitude * sin(
                    phase + y / size.height * 2f * PI.toFloat(),
                )
                lineTo(x.coerceIn(0f, size.width), y)
            }
            lineTo(0f, size.height)
            close()
        }
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(
                colors = colors.map { it.copy(alpha = 0.42f) },
                startX = 0f,
                endX = size.width,
            ),
        )
        // 液面高光线：沿波浪右缘描一笔更亮的青色。
        if (amplitude > 0f) {
            val surface = Path().apply {
                val steps = 28
                for (i in 0..steps) {
                    val y = size.height * i / steps
                    val x = (edgeX + amplitude * sin(
                        phase + y / size.height * 2f * PI.toFloat(),
                    )).coerceIn(0f, size.width)
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
            drawPath(
                path = surface,
                color = YunxiCyan.copy(alpha = 0.75f),
                style = Stroke(width = 1.6.dp.toPx()),
            )
        }
        // 气泡：在液体区域内缓慢上升、到顶消失循环。
        if (active) {
            val rise = (phase / (2f * PI.toFloat())).coerceIn(0f, 1f)
            for ((bx, by, radiusDp) in bubbles) {
                val x = bx * edgeX
                if (x <= 0f) continue
                val progress = (by + rise) % 1f
                val y = size.height * (1f - progress)
                val alpha = (1f - progress) * 0.5f
                drawCircle(
                    color = Color.White.copy(alpha = alpha),
                    radius = radiusDp.dp.toPx() * 0.5f,
                    center = Offset(x, y),
                )
            }
        }
    }
}

@Composable
internal fun YunxiDownloadCollapsed(
    state: YunxiChatDownload.UiState,
    foreground: Color,
) {
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when (state.phase) {
                YunxiChatDownload.Phase.Completed -> Icons.Rounded.Check
                YunxiChatDownload.Phase.Failed -> Icons.Rounded.Close
                YunxiChatDownload.Phase.Paused -> Icons.Rounded.Pause
                else -> Icons.Rounded.Download
            },
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = when (state.phase) {
                YunxiChatDownload.Phase.Completed -> YunxiGreen
                YunxiChatDownload.Phase.Failed -> YunxiRed
                else -> foreground
            },
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = when (state.phase) {
                YunxiChatDownload.Phase.Resolving -> "解析中"
                YunxiChatDownload.Phase.Completed -> "✓"
                YunxiChatDownload.Phase.Failed -> "下载失败"
                YunxiChatDownload.Phase.Paused ->
                    "已暂停 ${percentText(state)}".trim()
                YunxiChatDownload.Phase.Downloading -> percentText(state)
                    .ifBlank { "下载中" }
            },
            style = MiuixTheme.textStyles.body2.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = when (state.phase) {
                YunxiChatDownload.Phase.Completed -> YunxiGreen
                YunxiChatDownload.Phase.Failed -> YunxiRed
                else -> foreground
            },
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun percentText(state: YunxiChatDownload.UiState): String =
    state.fraction?.let { "${(it * 100).toInt().coerceIn(0, 100)}%" }.orEmpty()

@Composable
internal fun YunxiDownloadDetail(
    state: YunxiChatDownload.UiState,
    foreground: Color,
    secondaryForeground: Color,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .widthIn(min = 220.dp, max = 280.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = when (state.phase) {
                    YunxiChatDownload.Phase.Completed -> Icons.Rounded.Check
                    YunxiChatDownload.Phase.Failed -> Icons.Rounded.Close
                    else -> Icons.Rounded.Download
                },
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = when (state.phase) {
                    YunxiChatDownload.Phase.Completed -> YunxiGreen
                    YunxiChatDownload.Phase.Failed -> YunxiRed
                    else -> foreground
                },
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        state.fileName.isNotBlank() -> state.fileName
                        state.phase == YunxiChatDownload.Phase.Resolving ->
                            "正在解析${state.platformName}分享…"
                        else -> "${state.platformName}下载"
                    },
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detailLine(state),
                    style = MiuixTheme.textStyles.footnote1,
                    color = secondaryForeground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (state.phase) {
                YunxiChatDownload.Phase.Downloading -> {
                    YunxiActionButton("暂停", foreground) { YunxiChatDownload.pause() }
                    Spacer(modifier = Modifier.width(8.dp))
                    YunxiActionButton("取消", YunxiRed) { YunxiChatDownload.cancel() }
                }
                YunxiChatDownload.Phase.Paused -> {
                    YunxiActionButton("继续", foreground) { YunxiChatDownload.resume() }
                    Spacer(modifier = Modifier.width(8.dp))
                    YunxiActionButton("取消", YunxiRed) { YunxiChatDownload.cancel() }
                }
                YunxiChatDownload.Phase.Resolving -> {
                    YunxiActionButton("取消", YunxiRed) { YunxiChatDownload.cancel() }
                }
                YunxiChatDownload.Phase.Completed -> {
                    if (state.savePaths.isNotEmpty()) {
                        YunxiActionButton("打开文件", YunxiGreen) {
                            YunxiChatDownload.openFile(context, state.savePaths.first())
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    YunxiActionButton("关闭", foreground) { YunxiChatDownload.dismiss() }
                }
                YunxiChatDownload.Phase.Failed -> {
                    YunxiActionButton("关闭", foreground) { YunxiChatDownload.dismiss() }
                }
            }
        }
    }
}

@Composable
private fun YunxiActionButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(color.copy(alpha = 0.14f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
        )
    }
}

private fun detailLine(state: YunxiChatDownload.UiState): String = when (state.phase) {
    YunxiChatDownload.Phase.Resolving -> "识别为${state.platformName}，正在取直链"
    YunxiChatDownload.Phase.Completed ->
        if (state.fileCount > 1) "${state.fileCount} 个文件已下载完成" else "已下载完成"
    YunxiChatDownload.Phase.Failed -> state.error ?: "下载失败"
    else -> buildList {
        if (state.fileCount > 1) add("${state.fileCount} 个文件")
        percentText(state).takeIf { it.isNotBlank() }?.let { add(it) }
        if (state.totalBytes > 0) {
            add("${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)}")
        }
        if (state.speedBps > 0) add("${formatBytes(state.speedBps)}/s")
        if (state.remainMs > 0) add("剩 ${formatRemain(state.remainMs)}")
        if (state.phase == YunxiChatDownload.Phase.Paused) add("已暂停")
    }.joinToString(" · ").ifBlank { "下载中" }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "${bytes}B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024
    var i = 0
    while (value >= 1024 && i < units.lastIndex) {
        value /= 1024
        i++
    }
    return if (value >= 100) {
        "${value.toInt()}${units[i]}"
    } else {
        String.format("%.1f%s", value, units[i])
    }
}

private fun formatRemain(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(1)
    return when {
        seconds < 60 -> "${seconds}秒"
        seconds < 3600 -> "${seconds / 60}分${seconds % 60}秒"
        else -> "${seconds / 3600}小时${(seconds % 3600) / 60}分"
    }
}
