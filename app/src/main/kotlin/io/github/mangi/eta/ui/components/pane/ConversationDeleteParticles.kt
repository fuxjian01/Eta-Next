package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * 会话列表删除粒子消散的纯数值策略（可单测）。
 *
 * 删除一行时，行原位置的粒子从行矩形内随机出生，向外散开、轻微上飘
 * 并淡出，像整行化成粒子散掉。性能克制：单行 [COUNT] 粒、时长
 * [DURATION_MS]、参数预分配 FloatArray、绘制期零分配；同时最多
 * [MAX_BURSTS] 行一起消散（批量删除超出部分直接消失不播动画）。
 * 动画只是视觉反馈，删除本身先行完成，不被动画阻塞。
 */
internal object ConversationDeleteParticlePolicy {

    /** 单行粒子数（1.0.18 由 90 增至 180，消散更密实）。 */
    const val COUNT = 180

    /** 消散时长（ms）。 */
    const val DURATION_MS = 720L

    /** 同时消散的最大行数（批量删除封顶，超出直接消失）。 */
    const val MAX_BURSTS = 6

    /** 性能上限：同屏粒子总数封顶，绘制期预分配、零分配。 */
    const val MAX_TOTAL_PARTICLES = COUNT * MAX_BURSTS

    /** 预分配粒子场：每粒子 6 个 Float，绘制期只读。 */
    class Field internal constructor(
        /** 出生点在行矩形内的横向比例（0–1）。 */
        val startXFraction: FloatArray,
        /** 出生点在行矩形内的纵向比例（0–1）。 */
        val startYFraction: FloatArray,
        /** 散开方向角（弧度）。 */
        val angle: FloatArray,
        /** 散开距离（dp，进度 1 时达到）。 */
        val distanceDp: FloatArray,
        /** 粒子半径（dp）。 */
        val radiusDp: FloatArray,
        /** 基础不透明度（0–1）。 */
        val baseAlpha: FloatArray,
    ) {
        val count: Int get() = startXFraction.size
    }

    /** 确定性生成粒子场（LCG，同种子同场，单测可断言分布）。 */
    fun createField(count: Int = COUNT, seed: Long = 0x2545F4914F6CDD1DL): Field {
        val startX = FloatArray(count)
        val startY = FloatArray(count)
        val angle = FloatArray(count)
        val distance = FloatArray(count)
        val radius = FloatArray(count)
        val alpha = FloatArray(count)
        var state = seed
        fun nextFloat(): Float {
            state = state * 6364136223846793005L + 1442695040888963407L
            return ((state ushr 40).toFloat() / (1L shl 24).toFloat())
                .coerceIn(0f, 0.999999f)
        }
        for (i in 0 until count) {
            startX[i] = nextFloat()
            // 纵向向行中心聚集，粒子主要从文字带散开。
            startY[i] = 0.5f + (nextFloat() - 0.5f) * 0.8f
            angle[i] = nextFloat() * (PI.toFloat() * 2f)
            distance[i] = 18f + 54f * nextFloat().pow(1.4f)
            // 粒子翻倍后半径略收，避免糊成一团。
            radius[i] = 0.8f + 1.7f * nextFloat()
            alpha[i] = 0.35f + 0.6f * nextFloat()
        }
        return Field(startX, startY, angle, distance, radius, alpha)
    }

    /** 散开进度曲线：先快后慢（easeOutCubic），粒子冲出后缓停淡出。 */
    fun spreadAt(progress: Float): Float {
        val u = progress.coerceIn(0f, 1f)
        val v = 1f - u
        return 1f - v * v * v
    }

    /** 粒子不透明度：出生即显形，随进度淡出到 0。 */
    fun alphaAt(progress: Float, baseAlpha: Float): Float {
        val u = progress.coerceIn(0f, 1f)
        return (baseAlpha * (1f - u) * (1f - u * 0.35f)).coerceIn(0f, 1f)
    }

    /** 粒子半径随进度缩小（化掉的感觉）。 */
    fun radiusAt(progress: Float, radiusDp: Float): Float =
        radiusDp * (1f - 0.55f * progress.coerceIn(0f, 1f))
}

/** 一次删除消散：行在侧栏内的矩形（px，相对侧栏左上角）+ 开始时刻。 */
internal data class ConversationDeleteBurst(
    val id: String,
    val bounds: Rect,
    val startedAtMs: Long,
)

/**
 * 删除粒子覆盖层：画在侧栏最上层、触摸穿透（Canvas 不接手势）。
 * 只在有消散进行时跑帧循环，全部结束回调 [onFinished] 清理。
 * 粒子颜色取主题 onSurface 与 error 混合，浅深色都可见。
 */
@Composable
internal fun ConversationDeleteParticleOverlay(
    bursts: List<ConversationDeleteBurst>,
    color: Color,
    onFinished: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (bursts.isEmpty()) return
    val fields = remember(bursts.map { it.id }) {
        bursts.associate { burst ->
            burst.id to ConversationDeleteParticlePolicy.createField(
                seed = burst.id.hashCode().toLong() * 2654435761L + 97L,
            )
        }
    }
    var frameMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(bursts.map { it.id }) {
        while (true) {
            withFrameMillis { frameMs = it }
            val done = bursts.filter {
                frameMs - it.startedAtMs >= ConversationDeleteParticlePolicy.DURATION_MS
            }.map { it.id }
            if (done.isNotEmpty()) onFinished(done)
            if (done.size == bursts.size) break
        }
    }
    if (frameMs == 0L) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val density = this.density
        for (burst in bursts) {
            val progress = ((frameMs - burst.startedAtMs).toFloat() /
                ConversationDeleteParticlePolicy.DURATION_MS.toFloat())
                .coerceIn(0f, 1f)
            if (progress >= 1f) continue
            val field = fields[burst.id] ?: continue
            val spread = ConversationDeleteParticlePolicy.spreadAt(progress)
            // 轻微上飘：整体随进度上移一小段。
            val risePx = 10f * density * spread
            for (i in 0 until field.count) {
                val alpha = ConversationDeleteParticlePolicy.alphaAt(
                    progress, field.baseAlpha[i],
                )
                if (alpha <= 0.003f) continue
                val startX = burst.bounds.left +
                    field.startXFraction[i] * burst.bounds.width
                val startY = burst.bounds.top +
                    field.startYFraction[i] * burst.bounds.height
                val distPx = field.distanceDp[i] * density * spread
                val x = startX + cos(field.angle[i]) * distPx
                val y = startY + sin(field.angle[i]) * distPx * 0.62f - risePx
                drawCircle(
                    color = color,
                    radius = ConversationDeleteParticlePolicy.radiusAt(
                        progress, field.radiusDp[i],
                    ) * density,
                    center = Offset(x, y),
                    alpha = alpha,
                )
            }
        }
    }
}
