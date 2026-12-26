package io.github.mangi.eta.agent.insight

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

/** 上下文构成的段：与实际注入结构一一对应，面板按此顺序展示。 */
internal enum class ContextSegmentKind(val label: String) {
    SYSTEM("系统提示"),
    MEMORY("记忆注入"),
    SKILLS("技能索引"),
    TOOLS("工具定义"),
    HISTORY("历史对话"),
    CURRENT("本轮输入"),
}

internal data class ContextSegment(
    val kind: ContextSegmentKind,
    /** 该段文本字符数（图片不计字符，见 imageCount）。 */
    val chars: Int,
    val imageCount: Int = 0,
    /** 估算 token；面板展示时若有服务商实际 contextTokens 会按比例校准。 */
    val estimatedTokens: Long,
)

internal data class ContextCompositionSnapshot(
    val sessionId: String,
    val capturedAtMs: Long,
    val segments: List<ContextSegment>,
    val contextWindow: Int?,
    /** 历史中已压缩摘要条数（本轮请求里实际带上的）。 */
    val compactionSummaryCount: Int,
    val toolCount: Int,
) {
    val estimatedTotalTokens: Long get() = segments.sumOf { it.estimatedTokens }

    /**
     * 展示口径：有服务商回报的实际上下文 token 时，各段按估算占比缩放，
     * 使合计与实际注入量对得上；没有实际值时原样返回估算。
     */
    fun calibratedSegments(actualContextTokens: Int?): List<ContextSegment> {
        val actual = actualContextTokens?.takeIf { it > 0 }?.toLong() ?: return segments
        val estimated = estimatedTotalTokens
        if (estimated <= 0L) return segments
        var assigned = 0L
        return segments.mapIndexed { index, segment ->
            val tokens = if (index == segments.lastIndex) {
                (actual - assigned).coerceAtLeast(0L)
            } else {
                (segment.estimatedTokens.toDouble() * actual / estimated).roundToLong()
                    .also { assigned += it }
            }
            segment.copy(estimatedTokens = tokens)
        }
    }
}

/** 最近一次真实请求组装的构成快照；只存计数，不存任何正文。 */
internal object ContextCompositionStore {
    private val _latest = MutableStateFlow<ContextCompositionSnapshot?>(null)
    val latest: StateFlow<ContextCompositionSnapshot?> = _latest.asStateFlow()

    fun publish(snapshot: ContextCompositionSnapshot) {
        _latest.value = snapshot
    }

    fun clear() {
        _latest.value = null
    }
}

/**
 * 按真实组装好的 messages + tools 计算构成（在 AgentModelClient.complete
 * 组装完成、发请求前捕获），不是按 UI 消息猜。
 *
 * token 为启发式估算：CJK 字符约 0.8 token、其余非空白约 0.25、空白约 0.05，
 * 每张图片按 [IMAGE_ESTIMATED_TOKENS] 占位。图片的 data URL/远程地址不计入
 * 文本字符，避免 base64 把估算撑爆。
 */
internal object ContextComposition {
    const val IMAGE_ESTIMATED_TOKENS = 1024L

    fun estimateTokens(text: String): Long {
        var score = 0.0
        for (ch in text) {
            score += when {
                ch.isWhitespace() -> 0.05
                isCjk(ch) -> 0.8
                else -> 0.25
            }
        }
        return score.roundToLong()
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || // CJK 统一汉字
            code in 0x3400..0x4DBF || // 扩展 A
            code in 0x3040..0x30FF || // 日文假名
            code in 0xAC00..0xD7AF // 韩文音节
    }

    /**
     * @param messages 已组装的完整请求消息（系统段在前 [systemCount] 条，
     *   末条为本轮用户输入，中间为历史）。
     * @param tools 本轮实际公开的工具定义数组。
     */
    fun capture(
        sessionId: String,
        messages: JSONArray,
        systemCount: Int,
        tools: JSONArray,
        contextWindow: Int?,
        capturedAtMs: Long = System.currentTimeMillis(),
    ): ContextCompositionSnapshot {
        val buckets = linkedMapOf<ContextSegmentKind, Bucket>()
        fun bucket(kind: ContextSegmentKind) = buckets.getOrPut(kind) { Bucket() }

        val systemEnd = systemCount.coerceIn(0, messages.length())
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            val kind = when {
                index < systemEnd -> classifySystemMessage(message)
                index == messages.length() - 1 -> ContextSegmentKind.CURRENT
                else -> ContextSegmentKind.HISTORY
            }
            val measured = measureMessage(message)
            bucket(kind).add(measured)
        }
        // 工具定义整体序列化后估算；JSON 结构字符占比高，系数与正文相同即可比。
        val toolsText = if (tools.length() == 0) "" else tools.toString()
        bucket(ContextSegmentKind.TOOLS).add(Measured(toolsText.length, estimateTokens(toolsText), 0))

        val compactionCount = (systemEnd until messages.length()).count { index ->
            messages.optJSONObject(index)?.optBoolean("_eta_context_summary") == true
        }
        return ContextCompositionSnapshot(
            sessionId = sessionId,
            capturedAtMs = capturedAtMs,
            segments = ContextSegmentKind.entries.map { kind ->
                val bucket = buckets[kind] ?: Bucket()
                ContextSegment(
                    kind = kind,
                    chars = bucket.chars,
                    imageCount = bucket.images,
                    estimatedTokens = bucket.tokens + bucket.images * IMAGE_ESTIMATED_TOKENS,
                )
            },
            contextWindow = contextWindow?.takeIf { it > 0 },
            compactionSummaryCount = compactionCount,
            toolCount = tools.length(),
        )
    }

    /** 记忆/技能系统消息按其固定开头识别，其余系统消息归系统提示。 */
    internal fun classifySystemMessage(message: JSONObject): ContextSegmentKind {
        val content = message.optString("content")
        return when {
            content.startsWith("持久记忆已启用") || content.contains("<memory_core>") ->
                ContextSegmentKind.MEMORY
            content.startsWith("已启用 Skills 索引") -> ContextSegmentKind.SKILLS
            else -> ContextSegmentKind.SYSTEM
        }
    }

    internal data class Measured(val chars: Int, val tokens: Long, val images: Int)

    /** 递归收集消息文本；图片部件只计数，其 URL/base64 不进文本量。 */
    internal fun measureMessage(message: JSONObject): Measured {
        var chars = 0
        var tokens = 0L
        var images = 0
        fun addText(text: String) {
            chars += text.length
            tokens += estimateTokens(text)
        }
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> {
                    val type = value.optString("type")
                    if (type in IMAGE_PART_TYPES || value.has("image_url") && type.isEmpty()) {
                        images += 1
                        return
                    }
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        // 内部标记与图片载荷不占模型上下文文本量。
                        if (key.startsWith("_eta_")) continue
                        walk(value.opt(key))
                    }
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
                is String -> addText(value)
                is Number, is Boolean -> addText(value.toString())
                else -> Unit
            }
        }
        walk(message.opt("content"))
        // 工具调用参数同样进上下文。
        message.optJSONArray("tool_calls")?.let { walk(it) }
        val reasoning = message.optString("reasoning_content")
        if (reasoning.isNotEmpty()) addText(reasoning)
        return Measured(chars, tokens, images)
    }

    private val IMAGE_PART_TYPES = setOf("image_url", "input_image", "image")

    private class Bucket {
        var chars: Int = 0
        var tokens: Long = 0L
        var images: Int = 0
        fun add(measured: Measured) {
            chars += measured.chars
            tokens += measured.tokens
            images += measured.images
        }
    }
}
