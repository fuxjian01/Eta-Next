package io.github.mangi.eta.agent.overlay

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 胶囊 ↔ 小球 morph 的纯数值策略（无 Android / Compose 依赖，可单测）。
 *
 * 锚点：用窗口在可移动行程中的相对位置作为锚点分数——贴左时分数为 0，
 * 收缩后小球左边缘与胶囊左边缘重合；贴右时分数为 1，右边缘重合；居中时
 * 分数为 0.5，中心重合。分数连续变化，没有阈值切换带来的跳动，且
 * 胶囊 → 小球 → 胶囊往返严格回到原位置（见 [targetX] 的互逆性）。
 *
 * 内容 alpha：收缩时胶囊文字/图标/计时先淡出、表面后淡出，小球表面与
 * 图标/计时在后半程淡入，两段有重叠避免中间出现空白；展开时同一组
 * 曲线反向播放。alpha 只由 morph 进度（0 = 胶囊，1 = 小球）决定，
 * 调用方在绘制阶段读取进度，不触发整胶囊重组。
 */
internal object CapsuleMorphPolicy {

    /**
     * 悬浮形态形变完整时长（ms）：1.0.18 由 420 拉长到 560，所有悬浮
     * morph（胶囊↔小球↔舞台、舞台缩窗、表面/表头交叉淡入）共用，
     * 缓动同 MotionTokens.Easing（FastOutSlowIn）平滑缓出。只作用于
     * 悬浮层，不改全局 MotionTokens 强调档（应用内动画不受影响）。
     */
    const val MORPH_DURATION_MS = 560

    /**
     * 窗口左边缘在可移动行程 [0, screenWidthPx - windowWidthPx] 中的相对位置。
     * 行程为 0（窗口与屏幕同宽）时取中心锚点。
     */
    fun anchorFraction(xPx: Int, screenWidthPx: Int, windowWidthPx: Int): Float {
        val travelPx = screenWidthPx - windowWidthPx
        if (travelPx <= 0) return 0.5f
        return (xPx.toFloat() / travelPx.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 宽度从 [fromWidthPx] 变到 [toWidthPx] 后保持锚点不动的新左边缘。
     * 胶囊→小球与小球→胶囊共用同一公式且互逆：小球被拖到新位置后展开，
     * 胶囊以小球当前行程分数为锚展开（贴边侧不动）。
     */
    fun targetX(xPx: Int, screenWidthPx: Int, fromWidthPx: Int, toWidthPx: Int): Int {
        val fraction = anchorFraction(xPx, screenWidthPx, fromWidthPx)
        val target = xPx + fraction * (fromWidthPx - toWidthPx)
        return target.roundToInt().coerceIn(0, (screenWidthPx - toWidthPx).coerceAtLeast(0))
    }

    /** 高度变化时保持垂直中心不动，并钳位到 [minYPx, maxYPx] 安全区。 */
    fun targetY(yPx: Int, fromHeightPx: Int, toHeightPx: Int, minYPx: Int, maxYPx: Int): Int {
        val target = yPx + (fromHeightPx - toHeightPx) / 2f
        return target.roundToInt().coerceIn(minYPx, maxYPx.coerceAtLeast(minYPx))
    }

    /**
     * 中途反向时按剩余距离等比缩短时长，保持速度感且宿主窗口动画与
     * Compose 内容动画同步结束；完整行程即 [fullDurationMs]。
     */
    fun scaledDurationMs(fullDurationMs: Int, fromProgress: Float, toProgress: Float): Long {
        val distance = abs(toProgress - fromProgress).coerceIn(0f, 1f)
        return (fullDurationMs * distance).roundToLong().coerceAtLeast(1L)
    }

    /** 胶囊内容（状态文字、图标、计时、回对话按钮）：前半程淡出。 */
    fun capsuleContentAlpha(progress: Float): Float =
        1f - smoothStep(progress, start = 0.05f, end = 0.75f)

    /** 胶囊表面（底色/描边/阴影）：后半程才淡出，让尺寸收拢先被看见。 */
    fun capsuleSurfaceAlpha(progress: Float): Float =
        1f - smoothStep(progress, start = 0.55f, end = 1f)

    /** 小球内容（应用图标 + 已用时）：后半程淡入，落定前已可辨识。 */
    fun ballContentAlpha(progress: Float): Float =
        smoothStep(progress, start = 0.25f, end = 0.85f)

    /** 小球表面：与胶囊表面交叉淡入淡出，避免双层底色叠加过深。 */
    fun ballSurfaceAlpha(progress: Float): Float =
        smoothStep(progress, start = 0.45f, end = 0.95f)

    private fun smoothStep(progress: Float, start: Float, end: Float): Float {
        val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * 舞台被吸入角落黑洞 + 小球弹性弹出的纯数值策略（可单测）。
 *
 * 松手触发吸入 morph（进度 0 = 舞台，1 = 小球吸附角落）分两段：
 * - 吸入段（进度 0–[SUCK_END]）：舞台先朝角落方向拉长（横向 scale
 *   先 >1）、纵向挤压、轻微扭转（rotation），随后整体收缩并淡入
 *   角落，像被黑洞拉变形吸进去；变换原点在角落一侧的顶角。
 * - 弹出段（进度 [SUCK_END]–1）：小球从角落以 easeOutBack 弹性弹出，
 *   scale 过冲到约 1.12 再回弹落定 1，吸附在角落。
 */
internal object SuckInPolicy {

    /** 吸入段结束 / 弹出段开始的 morph 进度。 */
    const val SUCK_END = 0.6f

    /**
     * 吸入 morph 完整时长（ms）：1.0.18 由 680 拉长到 1000，吸入段
     * （0–[SUCK_END]，约 600ms）与小球弹性弹出段（约 400ms）都放慢，
     * 能看清拉伸、扭曲、收缩与回弹全过程；舞台吸入顶部中心变胶囊同此长。
     */
    const val SUCK_DURATION_MS = 1000

    private fun suckProgress(progress: Float): Float =
        (progress / SUCK_END).coerceIn(0f, 1f)

    /**
     * 舞台横向（朝角落方向）scale：先拉长（峰值约 1.14）再收缩到
     * 0.12 被吸没。拉长段是「被黑洞扯变形」的关键，不只是等比缩小。
     */
    fun stageScaleX(progress: Float): Float {
        val u = suckProgress(progress)
        val shrink = 1f - 0.88f * u * u * u
        val stretch = 1f + 1.2f * u * (1f - u)
        return shrink * stretch
    }

    /** 舞台纵向 scale：持续挤压到 0.18，与横向拉长形成扭曲感。 */
    fun stageScaleY(progress: Float): Float {
        val u = suckProgress(progress)
        return 1f - 0.82f * u * u
    }

    /** 舞台扭转角（度，绝对值）：吸入中段最大、两端为 0，方向由角落决定。 */
    fun stageRotationDegrees(progress: Float): Float {
        val u = suckProgress(progress)
        return 36f * u * (1f - u)
    }

    /** 舞台不透明度：吸入后段淡入角落，吸入结束时完全消失。 */
    fun stageAlpha(progress: Float): Float {
        val u = suckProgress(progress)
        return (1f - u * u).coerceIn(0f, 1f)
    }

    /**
     * 小球弹出 scale：easeOutBack（过冲系数 2.2），从 0 弹到约 1.12
     * 再回弹落定 1；吸入段内为 0（小球尚未出现）。
     */
    fun ballPopScale(progress: Float): Float {
        val v = ((progress - SUCK_END) / (1f - SUCK_END)).coerceIn(0f, 1f)
        if (v <= 0f) return 0f
        val s = 2.2f
        val t = v - 1f
        return 1f + (s + 1f) * t * t * t + s * t * t
    }

    /** 小球弹出不透明度：弹出初段快速显形。 */
    fun ballPopAlpha(progress: Float): Float {
        val v = ((progress - SUCK_END) / (1f - SUCK_END)).coerceIn(0f, 1f)
        return (v * 3f).coerceIn(0f, 1f)
    }
}
