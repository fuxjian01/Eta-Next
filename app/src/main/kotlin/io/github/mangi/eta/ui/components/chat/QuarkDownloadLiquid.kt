package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.cloudlink.CloudDirectDownloader
import io.github.mangi.eta.agent.cloudlink.CloudDownloadStatus
import io.github.mangi.eta.agent.quark.QuarkDownloadEngine
import io.github.mangi.eta.agent.quark.QuarkDownloadStatus
import kotlin.math.PI
import kotlin.math.sin

internal data class QuarkLiquidProgress(
    val fraction: Float,
    val label: String,
    val active: Boolean,
)

/** 夸克下载聚合进度：只喂标题模型胶囊的浅蓝液态填充（1.7.3 起不再有浮在气泡上的下载胶囊）。 */
@Composable
internal fun rememberQuarkLiquidProgress(): QuarkLiquidProgress? {
    val tasks by QuarkDownloadEngine.tasks.collectAsStateWithLifecycle()
    val cloudTasks by CloudDirectDownloader.tasks.collectAsStateWithLifecycle()
    return remember(tasks, cloudTasks) {
        val active = tasks.filter {
            it.status == QuarkDownloadStatus.RUNNING ||
                it.status == QuarkDownloadStatus.QUEUED ||
                it.status == QuarkDownloadStatus.PAUSED
        }
        val cloudActive = cloudTasks.filter {
            it.status == CloudDownloadStatus.RUNNING ||
                it.status == CloudDownloadStatus.QUEUED
        }
        if (active.isEmpty() && cloudActive.isEmpty()) {
            null
        } else {
            val total = active.sumOf { it.totalBytes.coerceAtLeast(0L) } +
                cloudActive.sumOf { it.totalBytes.coerceAtLeast(0L) }
            val done = active.sumOf { it.downloadedBytes.coerceAtLeast(0L) } +
                cloudActive.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
            val fraction = if (total > 0) {
                (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            } else {
                0.08f
            }
            val firstName = active.firstOrNull()?.name ?: cloudActive.first().name
            val percent = if (total > 0) " ${(fraction * 100).toInt()}%" else ""
            QuarkLiquidProgress(
                fraction = fraction,
                label = "下载 $firstName$percent",
                active = active.any { it.status == QuarkDownloadStatus.RUNNING } ||
                    cloudActive.any { it.status == CloudDownloadStatus.RUNNING },
            )
        }
    }
}

/**
 * 很浅的蓝色液态填充：进度平滑动画 + 右缘正弦波浪，只在绘制阶段读动画值，
 * 不重组胶囊内容；无下载时不挂动画、不占帧。
 */
@Composable
internal fun Modifier.quarkLiquidFill(progress: QuarkLiquidProgress?): Modifier {
    if (progress == null) return this
    val animatedFraction by animateFloatAsState(
        targetValue = progress.fraction,
        animationSpec = tween(durationMillis = 700, easing = LinearEasing),
        label = "quarkLiquidFraction",
    )
    val wavePhase = if (progress.active) {
        val transition = rememberInfiniteTransition(label = "quarkLiquidWave")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "quarkLiquidWavePhase",
        ).value
    } else {
        0f
    }
    val liquid = Color(0xFFA8D8F8)
    return this.drawBehind {
        val fraction = animatedFraction.coerceIn(0f, 1f)
        if (fraction <= 0f) return@drawBehind
        val edgeX = size.width * fraction
        val amplitude = if (fraction >= 1f) 0f else 3.dp.toPx()
        val path = Path().apply {
            moveTo(0f, 0f)
            val steps = 24
            for (i in 0..steps) {
                val y = size.height * i / steps
                val x = edgeX + amplitude * sin(wavePhase + y / size.height * 2f * PI.toFloat())
                lineTo(x.coerceIn(0f, size.width), y)
            }
            lineTo(0f, size.height)
            close()
        }
        drawPath(path, liquid.copy(alpha = 0.55f))
        drawPath(path, liquid.copy(alpha = 0.25f))
    }
}
