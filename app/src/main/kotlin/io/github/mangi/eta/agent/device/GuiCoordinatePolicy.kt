package io.github.mangi.eta.agent.device

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * GUI 定位的纯数值策略（无 Android 依赖，可单测）。
 *
 * 定位优先顺序：节点编号（tap_element index）> 文本匹配（tap_element text）> 视觉坐标（tap）。
 * 坐标工具落点若落在某个可点击节点内，吸附到该节点可见区域中心，避免模型估算偏差擦边未点中。
 */
internal object GuiCoordinatePolicy {

    /** 归一化坐标上界：0–999，与主流 GUI 模型的输出习惯一致。 */
    const val NORMALIZED_MAX = 999

    /** 手势点击注入时长：过短（<60ms）部分应用/ROM 会吞掉，过长接近长按阈值。 */
    const val TAP_GESTURE_DURATION_MS = 90L

    data class PointI(val x: Int, val y: Int)

    data class BoundsI(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.toLong() * height.toLong()
        val isEmpty: Boolean get() = width <= 0 || height <= 0
        val center: PointI get() = PointI((left + right) / 2, (top + bottom) / 2)

        fun contains(point: PointI): Boolean =
            point.x in left until right && point.y in top until bottom

        /** 与屏幕矩形求交；完全在屏外返回 null。部分可见时中心取可见部分中心。 */
        fun clippedTo(screenWidth: Int, screenHeight: Int): BoundsI? {
            val clipped = BoundsI(
                left = left.coerceIn(0, screenWidth),
                top = top.coerceIn(0, screenHeight),
                right = right.coerceIn(0, screenWidth),
                bottom = bottom.coerceIn(0, screenHeight),
            )
            return clipped.takeUnless { it.isEmpty }
        }

        fun exceedsScreen(screenWidth: Int, screenHeight: Int): Boolean =
            left < 0 || top < 0 || right > screenWidth || bottom > screenHeight
    }

    /** 参与文本匹配/吸附/优选的节点投影；clickable/longClickable 为含可点击祖先的有效值。 */
    data class NodeCandidate(
        val index: Int,
        val text: String,
        val desc: String,
        val hint: String = "",
        val bounds: BoundsI,
        val clickable: Boolean,
        val longClickable: Boolean = false,
        val scrollable: Boolean = false,
        val editable: Boolean = false,
        val focused: Boolean = false,
        val enabled: Boolean = true,
        val checked: Boolean? = null,
    ) {
        val label: String get() = text.ifBlank { desc }.ifBlank { hint }
    }

    // ---------- 坐标换算：模型坐标系与注入坐标系统一为整屏像素 ----------

    /** normalized（0–999 相对整屏）→ 屏幕像素，四舍五入而非截断，消除系统性偏左上。 */
    fun normalizedToScreen(x: Int, y: Int, screenWidth: Int, screenHeight: Int): PointI {
        require(x in 0..NORMALIZED_MAX && y in 0..NORMALIZED_MAX) {
            "normalized 坐标必须在 0–$NORMALIZED_MAX 之间：($x,$y)"
        }
        require(screenWidth > 0 && screenHeight > 0) { "屏幕尺寸不可用" }
        return PointI(
            x = (x.toDouble() * (screenWidth - 1) / NORMALIZED_MAX).roundToInt(),
            y = (y.toDouble() * (screenHeight - 1) / NORMALIZED_MAX).roundToInt(),
        )
    }

    fun screenToNormalized(x: Int, y: Int, screenWidth: Int, screenHeight: Int): PointI {
        require(screenWidth > 1 && screenHeight > 1) { "屏幕尺寸不可用" }
        return PointI(
            x = (x.toDouble() * NORMALIZED_MAX / (screenWidth - 1)).roundToInt()
                .coerceIn(0, NORMALIZED_MAX),
            y = (y.toDouble() * NORMALIZED_MAX / (screenHeight - 1)).roundToInt()
                .coerceIn(0, NORMALIZED_MAX),
        )
    }

    /**
     * 截图像素 → 屏幕像素。按像素中心对齐：截图第 x 列中心对应屏幕 (x+0.5)*scale-0.5，
     * 避免截图被缩放时边缘系统性偏移半个缩放像素。
     */
    fun screenshotToScreen(
        x: Int,
        y: Int,
        screenshotWidth: Int,
        screenshotHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): PointI {
        require(x in 0 until screenshotWidth && y in 0 until screenshotHeight) {
            "截图坐标超出范围：($x,$y) not in ${screenshotWidth}x$screenshotHeight"
        }
        require(screenWidth > 0 && screenHeight > 0) { "屏幕尺寸不可用" }
        return PointI(
            x = ((x + 0.5) * screenWidth / screenshotWidth - 0.5).roundToInt()
                .coerceIn(0, screenWidth - 1),
            y = ((y + 0.5) * screenHeight / screenshotHeight - 0.5).roundToInt()
                .coerceIn(0, screenHeight - 1),
        )
    }

    /** 放大区域（zoom）内 normalized（0–999 相对区域）→ 屏幕像素。 */
    fun zoomToScreen(x: Int, y: Int, region: BoundsI): PointI {
        require(x in 0..NORMALIZED_MAX && y in 0..NORMALIZED_MAX) {
            "zoom 坐标必须在 0–$NORMALIZED_MAX 之间：($x,$y)"
        }
        require(!region.isEmpty) { "放大区域为空" }
        return PointI(
            x = region.left + (x.toDouble() * (region.width - 1) / NORMALIZED_MAX).roundToInt(),
            y = region.top + (y.toDouble() * (region.height - 1) / NORMALIZED_MAX).roundToInt(),
        )
    }

    /** 校验并换算 zoom_region（normalized 整屏坐标）为屏幕像素矩形；不合法返回 null。 */
    fun zoomRegionToScreen(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): BoundsI? {
        if (listOf(x1, y1, x2, y2).any { it !in 0..NORMALIZED_MAX }) return null
        val first = normalizedToScreen(minOf(x1, x2), minOf(y1, y2), screenWidth, screenHeight)
        val second = normalizedToScreen(maxOf(x1, x2), maxOf(y1, y2), screenWidth, screenHeight)
        // 区域太小放大后仍看不清且坐标误差被放大；至少覆盖约 5% 屏宽/高。
        if (second.x - first.x < screenWidth / 20 || second.y - first.y < screenHeight / 20) {
            return null
        }
        return BoundsI(first.x, first.y, second.x + 1, second.y + 1)
            .clippedTo(screenWidth, screenHeight)
    }

    // ---------- 文本匹配：模型给文本，软件在节点树里精确定位 ----------

    sealed interface TextMatch {
        data class Found(val candidate: NodeCandidate, val matchKind: String) : TextMatch
        data class Ambiguous(val candidates: List<NodeCandidate>) : TextMatch
        data object NotFound : TextMatch
    }

    /**
     * 在观察快照内按文本/描述/提示匹配目标节点。
     * 精确 > 前缀 > 包含；可点击加分；同分且位置相距较远视为歧义，交回候选让模型改用编号，
     * 不擅自猜一个点。父容器与子文本同名时优先可点击者，其次面积小者。
     */
    fun matchByText(
        candidates: List<NodeCandidate>,
        query: String,
        longPress: Boolean = false,
    ): TextMatch {
        val needle = normalize(query)
        if (needle.isEmpty()) return TextMatch.NotFound
        val scored = candidates
            .filter { it.enabled && !it.bounds.isEmpty }
            .mapNotNull { candidate ->
                val score = textScore(candidate, needle, longPress) ?: return@mapNotNull null
                candidate to score
            }
            .sortedWith(
                compareByDescending<Pair<NodeCandidate, Int>> { it.second }
                    .thenBy { it.first.bounds.area }
                    .thenBy { it.first.index },
            )
        val best = scored.firstOrNull() ?: return TextMatch.NotFound
        val rivals = scored.filter { (candidate, score) ->
            candidate !== best.first &&
                score >= best.second - AMBIGUITY_SCORE_GAP &&
                centerDistance(candidate.bounds.center, best.first.bounds.center) >
                AMBIGUITY_MIN_CENTER_DISTANCE_PX
        }
        if (rivals.isNotEmpty()) {
            return TextMatch.Ambiguous(
                (listOf(best) + rivals).take(MAX_AMBIGUOUS_CANDIDATES).map { it.first },
            )
        }
        val kind = when {
            normalize(best.first.text) == needle || normalize(best.first.desc) == needle -> "exact"
            normalize(best.first.text).startsWith(needle) ||
                normalize(best.first.desc).startsWith(needle) -> "prefix"
            else -> "contains"
        }
        return TextMatch.Found(best.first, kind)
    }

    private fun textScore(candidate: NodeCandidate, needle: String, longPress: Boolean): Int? {
        val fields = listOf(
            normalize(candidate.text) to 100,
            normalize(candidate.desc) to 100,
            normalize(candidate.hint) to 88,
        )
        var best: Int? = null
        for ((value, exactScore) in fields) {
            if (value.isEmpty()) continue
            val score = when {
                value == needle -> exactScore
                value.startsWith(needle) -> exactScore - 18
                value.contains(needle) -> exactScore - 38
                else -> continue
            }
            if (best == null || score > best) best = score
        }
        val base = best ?: return null
        var score = base
        if (if (longPress) candidate.longClickable else candidate.clickable) score += 15
        if (candidate.editable) score += 6
        if (candidate.focused) score += 3
        // 巨型容器（如整页 WebView 的 desc 含目标词）不应压过具体控件。
        if (candidate.bounds.area > LARGE_CONTAINER_AREA_PX) score -= 12
        return score
    }

    private fun normalize(value: String): String =
        value.trim().replace(WHITESPACE, " ").lowercase()

    private fun centerDistance(a: PointI, b: PointI): Int =
        maxOf(abs(a.x - b.x), abs(a.y - b.y))

    // ---------- 坐标吸附：视觉坐标落入可点击节点时改点其可见中心 ----------

    data class SnapResult(val candidate: NodeCandidate, val point: PointI)

    /**
     * 落点位于某个可点击节点内时吸附到其可见区域中心，取面积最小者（子按钮优先于父卡片）。
     * 不吸附：输入框（光标位置有意义）、巨型容器（地图/画布/整页，位置本身即意图）、
     * 仅可滚动节点。整行列表项（宽但矮）允许吸附，中心仍在同一行。
     */
    fun snapTarget(
        point: PointI,
        candidates: List<NodeCandidate>,
        screenWidth: Int,
        screenHeight: Int,
        longPress: Boolean = false,
    ): SnapResult? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val screenArea = screenWidth.toLong() * screenHeight.toLong()
        val match = candidates
            .filter { candidate ->
                candidate.enabled && !candidate.editable &&
                    (if (longPress) candidate.longClickable else candidate.clickable)
            }
            .mapNotNull { candidate ->
                val visible = candidate.bounds.clippedTo(screenWidth, screenHeight)
                    ?: return@mapNotNull null
                if (!visible.contains(point)) return@mapNotNull null
                val rowLike = visible.height <= screenHeight * 12 / 100
                val compact = visible.width <= screenWidth * 60 / 100 &&
                    visible.height <= screenHeight * 35 / 100
                if (!rowLike && !compact) return@mapNotNull null
                if (visible.area > screenArea * 20 / 100) return@mapNotNull null
                candidate to visible
            }
            .minByOrNull { it.second.area }
            ?: return null
        return SnapResult(match.first, match.second.center)
    }

    // ---------- 节点优选：截断时优先保留可操作节点 ----------

    /**
     * 从收集到的节点中选出至多 [limit] 个的下标（保持原始顺序）。
     * 可点击/可编辑/可滚动优先，纯文本次之；位置越靠前（DFS 序）衰减越小，
     * 避免屏底按钮把屏顶正文全部挤掉。返回下标为入参列表下标。
     */
    fun selectCandidatePositions(candidates: List<NodeCandidate>, limit: Int): List<Int> {
        if (limit <= 0) return emptyList()
        if (candidates.size <= limit) return candidates.indices.toList()
        val scored = candidates.mapIndexed { position, candidate ->
            val positionDecay = position * 20 / candidates.size
            position to (priorityScore(candidate) - positionDecay)
        }
        return scored
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
            .sorted()
    }

    private fun priorityScore(candidate: NodeCandidate): Int {
        var score = 0
        if (candidate.clickable) score += if (candidate.label.isNotBlank()) 90 else 78
        if (candidate.editable) score += 85
        if (candidate.longClickable) score += 40
        if (candidate.scrollable) score += 55
        if (candidate.focused) score += 45
        if (candidate.checked != null) score += 35
        if (candidate.label.isNotBlank()) score += 50
        if (!candidate.enabled) score -= 25
        return score
    }

    private const val AMBIGUITY_SCORE_GAP = 5
    private const val AMBIGUITY_MIN_CENTER_DISTANCE_PX = 48
    private const val MAX_AMBIGUOUS_CANDIDATES = 5
    private const val LARGE_CONTAINER_AREA_PX = 1_200_000L
    private val WHITESPACE = Regex("\\s+")
}
