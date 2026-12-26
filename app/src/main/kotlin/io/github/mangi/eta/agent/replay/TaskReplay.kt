package io.github.mangi.eta.agent.replay

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 任务回放模型（纯 JVM，可单测）。
 *
 * 不是录屏：只把虚拟屏 / 浏览器关键步骤的压缩截图与文字说明按时间线落盘，
 * 任务详情里按帧回放。敏感步骤只留文字占位，绝不存截图与原始参数。
 */
@Serializable
internal data class TaskReplayFrame(
    val id: String,
    val toolName: String,
    val label: String,
    val detail: String = "",
    val timestampMs: Long,
    /** 同目录下的缩略图文件名；null 表示纯文字帧或敏感跳过。 */
    val imageFile: String? = null,
    /** 聊天流工具消息 id，详情抽屉据此找到所属任务的时间线。 */
    val toolMessageId: String = "",
    val toolCallId: String = "",
    val sensitiveSkipped: Boolean = false,
    val success: Boolean? = null,
)

@Serializable
internal data class TaskReplayTimeline(
    val version: Int = VERSION,
    val runId: String,
    val conversationId: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val frames: List<TaskReplayFrame> = emptyList(),
) {
    fun encode(): String = codec.encodeToString(this)

    companion object {
        const val VERSION = 1
        private val codec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun decode(raw: String?): TaskReplayTimeline? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching { codec.decodeFromString<TaskReplayTimeline>(trimmed) }
                .getOrNull()
                ?.takeIf { it.runId.isNotBlank() }
        }
    }
}

/** 回放存储上限与清理策略（纯函数，清理顺序可单测）。 */
internal object TaskReplayPolicy {
    const val MAX_RUNS = 24
    const val MAX_TOTAL_BYTES = 48L * 1024L * 1024L
    const val MAX_FRAMES_PER_RUN = 120
    const val MAX_LABEL_CHARS = 64
    const val MAX_DETAIL_CHARS = 160

    data class RunMeta(
        val runId: String,
        val updatedAt: Long,
        val bytes: Long,
    )

    /**
     * 返回应删除的旧回放 runId（最旧优先），直到数量与总字节都回到上限内。
     * [keepRunId] 是正在写入的当前任务，永不删除；它自身超限时靠单任务帧数上限兜底。
     */
    fun prunePlan(
        runs: List<RunMeta>,
        maxRuns: Int = MAX_RUNS,
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
        keepRunId: String? = null,
    ): List<String> {
        if (runs.isEmpty()) return emptyList()
        val oldestFirst = runs.sortedWith(compareBy<RunMeta> { it.updatedAt }.thenBy { it.runId })
        var remainingCount = runs.size
        var remainingBytes = runs.sumOf { it.bytes.coerceAtLeast(0L) }
        val delete = mutableListOf<String>()
        for (run in oldestFirst) {
            if (remainingCount <= maxRuns && remainingBytes <= maxTotalBytes) break
            if (run.runId == keepRunId) continue
            delete += run.runId
            remainingCount -= 1
            remainingBytes -= run.bytes.coerceAtLeast(0L)
        }
        return delete
    }

    /** 帧数超限时保留最新帧，返回被淘汰的旧帧（调用方删其图片文件）。 */
    fun trimFrames(frames: List<TaskReplayFrame>): Pair<List<TaskReplayFrame>, List<TaskReplayFrame>> {
        if (frames.size <= MAX_FRAMES_PER_RUN) return frames to emptyList()
        val dropCount = frames.size - MAX_FRAMES_PER_RUN
        return frames.drop(dropCount) to frames.take(dropCount)
    }
}

/** 从工具结果提炼一行回放说明；只取白名单字段，原始参数与正文不落盘。 */
internal object TaskReplaySummary {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class Summary(val detail: String, val success: Boolean?)

    fun summarize(content: String): Summary {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return Summary("", null)
        val root = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return Summary(firstLine(trimmed), null)
        val ok = (root["ok"] as? JsonPrimitive)?.booleanOrNull
        val parts = listOf(
            "message", "note", "app_name", "package_name", "foreground_package",
            "host", "url", "action", "status", "code",
        ).mapNotNull { key ->
            (root[key] as? JsonPrimitive)?.contentOrNull
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 80 }
        }.distinct()
        val detail = when {
            parts.isNotEmpty() -> parts.joinToString(" · ")
            ok == true -> "已完成"
            ok == false -> "未成功"
            else -> ""
        }
        return Summary(detail.take(TaskReplayPolicy.MAX_DETAIL_CHARS), ok)
    }

    private fun firstLine(text: String): String =
        text.lineSequence().firstOrNull { it.isNotBlank() }
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
            .take(TaskReplayPolicy.MAX_DETAIL_CHARS)
}
