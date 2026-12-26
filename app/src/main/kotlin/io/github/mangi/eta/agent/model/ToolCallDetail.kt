package io.github.mangi.eta.agent.model

import org.json.JSONObject

/**
 * 工具调用详情的用户可见投影：输入参数与输出结果在进入事件、界面与持久会话之前
 * 已由 [io.github.mangi.eta.agent.model.format.ToolDetailRedactor] 脱敏并限长，
 * 这里只保存脱敏后的文本，永不保存原始参数或原始结果。
 *
 * 体积上限：参数 [MAX_ARGUMENTS_CHARS]、结果 [MAX_RESULT_CHARS]、错误 [MAX_ERROR_CHARS]，
 * 超出时保留开头并记录原始字符数，界面据此提示截断；复制复制的是已保存的脱敏全文。
 * 敏感工具（见 [AgentSensitiveToolPolicy]）只保留 [sensitiveOmitted] 标记与耗时。
 */
data class ToolCallDetail(
    val argumentsText: String? = null,
    val argumentsTruncated: Boolean = false,
    val argumentsOriginalChars: Int? = null,
    val resultText: String? = null,
    val resultTruncated: Boolean = false,
    val resultOriginalChars: Int? = null,
    val errorText: String? = null,
    val durationMs: Long? = null,
    val sensitiveOmitted: Boolean = false,
) {
    val isEmpty: Boolean
        get() = argumentsText == null && resultText == null && errorText == null &&
            durationMs == null && !sensitiveOmitted

    /**
     * 合并开始事件（参数）与结束事件（结果/错误/耗时）。
     * 结束事件标记敏感时丢弃开始事件已带入的参数，避免原始敏感内容残留在界面与落库中。
     */
    fun mergedWith(finished: ToolCallDetail?): ToolCallDetail {
        if (finished == null) return this
        if (finished.sensitiveOmitted) {
            return ToolCallDetail(
                durationMs = finished.durationMs ?: durationMs,
                sensitiveOmitted = true,
            )
        }
        return copy(
            argumentsText = finished.argumentsText ?: argumentsText,
            argumentsTruncated = if (finished.argumentsText != null) {
                finished.argumentsTruncated
            } else {
                argumentsTruncated
            },
            argumentsOriginalChars = finished.argumentsOriginalChars ?: argumentsOriginalChars,
            resultText = finished.resultText ?: resultText,
            resultTruncated = if (finished.resultText != null) {
                finished.resultTruncated
            } else {
                resultTruncated
            },
            resultOriginalChars = finished.resultOriginalChars ?: resultOriginalChars,
            errorText = finished.errorText ?: errorText,
            durationMs = finished.durationMs ?: durationMs,
            sensitiveOmitted = sensitiveOmitted && finished.isEmpty,
        )
    }

    companion object {
        const val MAX_ARGUMENTS_CHARS = 16_000
        const val MAX_RESULT_CHARS = 64_000
        const val MAX_ERROR_CHARS = 4_000
    }
}

/**
 * 详情的 JSON 编解码：IPC 线缆与会话落库（复用工具行空闲的 tools_json 列）共用。
 * 解码时再次强制限长，旧版本写入的 "[]" 或损坏文本一律视为无详情。
 */
internal object ToolCallDetailCodec {
    fun encode(detail: ToolCallDetail?): String? {
        if (detail == null || detail.isEmpty) return null
        return JSONObject().apply {
            detail.argumentsText?.let { put("args", it) }
            if (detail.argumentsTruncated) put("args_truncated", true)
            detail.argumentsOriginalChars?.let { put("args_chars", it) }
            detail.resultText?.let { put("result", it) }
            if (detail.resultTruncated) put("result_truncated", true)
            detail.resultOriginalChars?.let { put("result_chars", it) }
            detail.errorText?.let { put("error", it) }
            detail.durationMs?.let { put("duration_ms", it) }
            if (detail.sensitiveOmitted) put("sensitive_omitted", true)
        }.toString()
    }

    fun decode(raw: String?): ToolCallDetail? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "[]") return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val detail = ToolCallDetail(
            argumentsText = json.optString("args").takeIf { it.isNotEmpty() }
                ?.take(ToolCallDetail.MAX_ARGUMENTS_CHARS),
            argumentsTruncated = json.optBoolean("args_truncated"),
            argumentsOriginalChars = json.optInt("args_chars").takeIf { it > 0 },
            resultText = json.optString("result").takeIf { it.isNotEmpty() }
                ?.take(ToolCallDetail.MAX_RESULT_CHARS),
            resultTruncated = json.optBoolean("result_truncated"),
            resultOriginalChars = json.optInt("result_chars").takeIf { it > 0 },
            errorText = json.optString("error").takeIf { it.isNotEmpty() }
                ?.take(ToolCallDetail.MAX_ERROR_CHARS),
            durationMs = if (json.has("duration_ms")) {
                json.optLong("duration_ms").coerceAtLeast(0L)
            } else {
                null
            },
            sensitiveOmitted = json.optBoolean("sensitive_omitted"),
        )
        return detail.takeUnless { it.isEmpty }
    }
}
