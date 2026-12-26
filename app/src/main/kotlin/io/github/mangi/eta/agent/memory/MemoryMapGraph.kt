package io.github.mangi.eta.agent.memory

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 记忆地图的纯逻辑层（无 Android/Compose 依赖，可单测）。
 *
 * 数据来自现有会话（标题+预览）与记忆要点：每个会话提炼为一个话题节点，
 * 每条记忆要点提炼为一个记忆节点；节点之间共享足够多的主题关键词才连线
 * （只连强关联，避免毛线团）。节点按确定性黄金角分布在单位球面上
 * （靠前的在正面），UI 拖动时整球原地自转、按深度投影缩放/淡化，
 * 同一份数据每次打开位置一致，不做物理模拟、不加第三方库。
 */
internal object MemoryMapGraph {

    enum class NodeKind { CONVERSATION, MEMORY }

    data class ConversationTopic(
        val conversationId: String,
        val title: String,
        val preview: String,
        val updatedAtMillis: Long,
    )

    data class Node(
        /** 会话节点为 conversationId；记忆节点为 "memory:<lineIndex>"。 */
        val id: String,
        val kind: NodeKind,
        val title: String,
        val keywords: List<String>,
        /**
         * 单位球面坐标：x 向右、y 向下、z 朝向观察者，x²+y²+z²=1。
         * UI 按当前自转角（yaw/pitch）投影，背面（z<0）节点画得更小更淡。
         */
        val sx: Float,
        val sy: Float,
        val sz: Float,
        /** 节点重要度 0..1（新近程度/连接数），UI 据此定半径。 */
        val weight: Float,
        val updatedAtMillis: Long,
        /** 详情卡正文：会话节点为预览，记忆节点为要点原文；仅透传现有数据。 */
        val detail: String = "",
    )

    data class Edge(
        val fromId: String,
        val toId: String,
        val sharedKeywords: List<String>,
    ) {
        val weight: Int get() = sharedKeywords.size
    }

    data class Graph(val nodes: List<Node>, val edges: List<Edge>)

    /** 球面上的一个点（单位向量，z 朝向观察者）。 */
    data class SpherePoint(val x: Float, val y: Float, val z: Float)

    /**
     * 投影结果：[x]/[y] 为归一化屏幕坐标（球心为原点、球半径为 1），
     * [depth] 为旋转后的 z（-1 背面中心 .. 1 正面中心），
     * [scale]/[alpha] 由深度导出，背面节点更小更淡。
     */
    data class ProjectedPoint(
        val x: Float,
        val y: Float,
        val depth: Float,
        val scale: Float,
        val alpha: Float,
    ) {
        val isFront: Boolean get() = depth > 0f
    }

    const val MAX_CONVERSATION_NODES = 40
    const val MAX_MEMORY_NODES = 20
    const val MAX_KEYWORDS_PER_NODE = 5
    /** 只连强关联：至少共享这么多主题词才画线。 */
    const val MIN_SHARED_KEYWORDS = 2
    const val MAX_EDGES_PER_NODE = 3
    private const val MAX_DETAIL_CHARS = 240
    private const val GOLDEN_ANGLE = 2.39996322972865332

    fun build(
        conversations: List<ConversationTopic>,
        memoryEntries: List<MemoryEntries.Entry>,
    ): Graph {
        val topics = conversations
            .filter { it.conversationId.isNotBlank() }
            .sortedByDescending { it.updatedAtMillis }
            .take(MAX_CONVERSATION_NODES)
        val memories = memoryEntries
            .sortedByDescending { it.lineIndex }
            .take(MAX_MEMORY_NODES)
        if (topics.isEmpty() && memories.isEmpty()) return Graph(emptyList(), emptyList())

        // 关键词按文档频率加权：被多个节点共享的词更能代表共同主题、也才连得上线；
        // 只在单个节点出现的生僻二元组不抢占名额。标题重复一次加重标题词。
        val documents = topics.map { "${it.title} ${it.title} ${it.preview}" } +
            memories.map { "${it.category} ${it.key} ${it.key} ${it.text}" }
        val docFrequency = mutableMapOf<String, Int>()
        val docTerms = documents.map { doc ->
            val terms = rawTerms(doc)
            terms.keys.forEach { docFrequency[it] = (docFrequency[it] ?: 0) + 1 }
            terms
        }
        fun keywords(index: Int): List<String> = docTerms[index].entries
            .map { (term, count) ->
                term to count * (1.0 + 0.6 * ((docFrequency[term] ?: 1) - 1))
            }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(MAX_KEYWORDS_PER_NODE)
            .map { it.first }

        val rawNodes = mutableListOf<Node>()
        topics.forEachIndexed { index, topic ->
            rawNodes += Node(
                id = topic.conversationId,
                kind = NodeKind.CONVERSATION,
                title = topic.title.ifBlank { topic.preview }.trim()
                    .ifBlank { "未命名对话" }.take(40),
                keywords = keywords(index),
                sx = 0f, sy = 0f, sz = 1f, weight = 0f,
                updatedAtMillis = topic.updatedAtMillis,
                detail = topic.preview.trim().take(MAX_DETAIL_CHARS),
            )
        }
        memories.forEachIndexed { offset, entry ->
            rawNodes += Node(
                id = "memory:${entry.lineIndex}",
                kind = NodeKind.MEMORY,
                title = (if (entry.key.isBlank()) entry.text else "${entry.category} · ${entry.key}")
                    .trim().take(40),
                keywords = keywords(topics.size + offset),
                sx = 0f, sy = 0f, sz = 1f, weight = 0f,
                updatedAtMillis = 0L,
                detail = entry.text.trim().take(MAX_DETAIL_CHARS),
            )
        }

        val edges = buildEdges(rawNodes)
        val degree = mutableMapOf<String, Int>()
        edges.forEach {
            degree[it.fromId] = (degree[it.fromId] ?: 0) + it.weight
            degree[it.toId] = (degree[it.toId] ?: 0) + it.weight
        }
        val maxDegree = (degree.values.maxOrNull() ?: 0).coerceAtLeast(1)
        val nodes = rawNodes.mapIndexed { index, node ->
            val point = spherePosition(index, rawNodes.size)
            node.copy(
                sx = point.x, sy = point.y, sz = point.z,
                weight = 0.35f + 0.65f * ((degree[node.id] ?: 0).toFloat() / maxDegree),
            )
        }
        return Graph(nodes, edges)
    }

    /** 只连强关联（共享词达到门槛）；每节点只保留权重最高的几条，避免毛线团。 */
    private fun buildEdges(nodes: List<Node>): List<Edge> {
        val candidates = mutableListOf<Edge>()
        for (i in nodes.indices) {
            for (j in i + 1 until nodes.size) {
                val shared = nodes[i].keywords.intersect(nodes[j].keywords.toSet())
                if (shared.size >= MIN_SHARED_KEYWORDS) {
                    candidates += Edge(nodes[i].id, nodes[j].id, shared.sorted())
                }
            }
        }
        val kept = mutableListOf<Edge>()
        val perNode = mutableMapOf<String, Int>()
        candidates
            .sortedWith(
                compareByDescending<Edge> { it.weight }
                    .thenBy { it.fromId }.thenBy { it.toId },
            )
            .forEach { edge ->
                val fromCount = perNode[edge.fromId] ?: 0
                val toCount = perNode[edge.toId] ?: 0
                if (fromCount < MAX_EDGES_PER_NODE && toCount < MAX_EDGES_PER_NODE) {
                    kept += edge
                    perNode[edge.fromId] = fromCount + 1
                    perNode[edge.toId] = toCount + 1
                }
            }
        return kept
    }

    /**
     * 黄金角球面分布（Fibonacci sphere）：z 从正面均匀排到背面，
     * 靠前（越新）的节点在正面、靠后的转到背面，球面覆盖均匀不扎堆。
     */
    fun spherePosition(index: Int, total: Int): SpherePoint {
        if (total <= 1) return SpherePoint(0f, 0f, 1f)
        val z = 1.0 - 2.0 * (index + 0.5) / total
        val ringRadius = sqrt((1.0 - z * z).coerceAtLeast(0.0))
        val angle = index * GOLDEN_ANGLE
        return SpherePoint(
            x = (ringRadius * cos(angle)).toFloat(),
            y = (ringRadius * sin(angle)).toFloat(),
            z = z.toFloat(),
        )
    }

    /**
     * 角度归一化到 [-π, π]：球体可无限制旋转滚动（yaw/pitch 都不钳制），
     * 只把累积角折回一圈内防浮点漂移，转过整圈与原角度等价。
     */
    fun normalizeAngle(angle: Float): Float {
        val twoPi = (2.0 * Math.PI).toFloat()
        var wrapped = angle % twoPi
        if (wrapped > Math.PI.toFloat()) wrapped -= twoPi
        if (wrapped < -Math.PI.toFloat()) wrapped += twoPi
        return wrapped
    }

    /**
     * 球面点投影：先绕 Y 轴自转 [yaw]，再绕 X 轴俯仰 [pitch]（均不钳制，可整圈滚动）。
     * 深度决定缩放与透明度：正面中心 scale≈1.12/alpha=1，
     * 背面中心 scale≈0.52/alpha≈0.16，层次一眼可分。
     */
    fun project(point: SpherePoint, yaw: Float, pitch: Float): ProjectedPoint {
        val out = FloatArray(PROJECTED_SIZE)
        val normalizedPitch = normalizeAngle(pitch)
        projectInto(
            point.x, point.y, point.z,
            cos(yaw), sin(yaw), cos(normalizedPitch), sin(normalizedPitch),
            out, 0,
        )
        return ProjectedPoint(out[0], out[1], out[2], out[3], out[4])
    }

    /** [projectInto] 写入的字段数：x、y、depth、scale、alpha。 */
    const val PROJECTED_SIZE = 5

    /**
     * [project] 的零分配版：结果写入 [out] 的 [offset] 起 5 个槽位，
     * 供 Canvas 绘制期逐节点复用同一组数组（绘制期零分配）。
     * 调用方预先算好 yaw/pitch 的 cos/sin，整帧只算一次三角函数。
     * pitch 任意角度均可，cos/sin 周期性保证整圈滚动连续。
     */
    fun projectInto(
        sx: Float, sy: Float, sz: Float,
        cosYaw: Float, sinYaw: Float,
        cosPitch: Float, sinPitch: Float,
        out: FloatArray, offset: Int,
    ) {
        val rotatedX = sx * cosYaw + sz * sinYaw
        val rotatedZ = -sx * sinYaw + sz * cosYaw
        // 符号取「正面点跟随手指」：yaw 增大正面点右移，pitch 增大正面点下移。
        val rotatedY = sy * cosPitch + rotatedZ * sinPitch
        val depth = (-sy * sinPitch + rotatedZ * cosPitch).coerceIn(-1f, 1f)
        val depth01 = (depth + 1f) * 0.5f
        out[offset] = rotatedX
        out[offset + 1] = rotatedY
        out[offset + 2] = depth
        out[offset + 3] = 0.52f + 0.60f * depth01
        out[offset + 4] = 0.16f + 0.84f * depth01 * depth01
    }

    /**
     * 连线透明度系数（0 表示不画）：两端都在背面直接不画，
     * 一端在背面只留极淡的一笔，正面连线也随深度变淡。
     */
    fun edgeAlphaFactor(fromDepth: Float, toDepth: Float): Float {
        if (fromDepth < 0f && toDepth < 0f) return 0f
        val nearer = maxOf(fromDepth, toDepth)
        val farther = minOf(fromDepth, toDepth)
        val base = 0.25f + 0.75f * ((nearer + 1f) * 0.5f)
        return if (farther < 0f) base * 0.30f else base
    }

    /** 惯性自转衰减：角速度按指数衰减，[dtSeconds] 为帧间隔。 */
    fun decayedVelocity(velocity: Float, dtSeconds: Float): Float {
        if (dtSeconds <= 0f) return velocity
        val decayed = velocity * exp(-1.9f * dtSeconds)
        return if (kotlin.math.abs(decayed) < 0.002f) 0f else decayed
    }

    /**
     * 主题词提炼：英文/数字按词（去停用词），中文按二元组（去高频虚词组），
     * 返回词频。标题与预览拼在一起调用，标题词在原文中只出现一次，
     * 靠文档频率加权仍能排到前面。
     */
    fun rawTerms(text: String): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        val lower = text.lowercase()
        Regex("[a-z][a-z0-9_]{1,}").findAll(lower).forEach { match ->
            val word = match.value
            if (word !in EN_STOP_WORDS) counts[word] = (counts[word] ?: 0) + 1
        }
        Regex("[\\u4e00-\\u9fff]+").findAll(lower).forEach { match ->
            val run = match.value
            if (run.length == 1) {
                if (run !in ZH_STOP_CHARS) counts[run] = (counts[run] ?: 0) + 1
            } else {
                for (i in 0 until run.length - 1) {
                    val bigram = run.substring(i, i + 2)
                    if (bigram !in ZH_STOP_BIGRAMS &&
                        bigram.none { it.toString() in ZH_STOP_CHARS }
                    ) {
                        counts[bigram] = (counts[bigram] ?: 0) + 1
                    }
                }
            }
        }
        return counts
    }

    private val EN_STOP_WORDS = setOf(
        "the", "and", "for", "with", "this", "that", "from", "have", "will",
        "you", "your", "are", "was", "were", "been", "can", "could", "should",
        "what", "when", "where", "which", "how", "why", "not", "but", "all",
        "any", "its", "into", "than", "then", "them", "they", "there",
    )
    private val ZH_STOP_CHARS = setOf(
        "的", "了", "是", "在", "和", "与", "及", "我", "你", "他", "她", "它",
        "这", "那", "就", "也", "都", "而", "把", "被", "让", "给", "对", "从",
        "到", "为", "以", "于", "之", "不", "没", "有", "要", "会", "能", "可",
    )
    private val ZH_STOP_BIGRAMS = setOf(
        "我们", "你们", "他们", "这个", "那个", "一个", "什么", "怎么", "为什么",
        "可以", "需要", "进行", "使用", "通过", "然后", "已经", "没有", "帮我",
        "请帮", "一下", "现在", "还是", "或者", "如果", "因为", "所以", "但是",
        "应该", "就是", "还有", "之后", "之前", "时候", "问题", "事情", "东西",
    )
}
