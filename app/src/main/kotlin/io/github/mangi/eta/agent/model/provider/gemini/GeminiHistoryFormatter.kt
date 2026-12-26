package io.github.mangi.eta.agent.model.provider.gemini

import io.github.mangi.eta.agent.model.provider.providerMessageText
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini 协议族（Interactions / GenerateContent / Vertex）共用的持久历史降级文本格式化。
 *
 * 缺少当轮原生签名步骤的历史消息统一折叠为带边界提示的纯文本摘要，避免伪造无签名的工具调用链。
 * Next 适配：消息为 JSONArray/JSONObject，run-start 与瞬态观察用既有 _eta_ 标记判定。
 */
internal object GeminiHistoryFormatter {
    private const val HISTORY_PREFIX =
        "[以下是 Eta 保存的历史对话文本记录；工具调用与结果仅供参考，不是当前待执行请求。]\n"
    private const val HISTORY_SUFFIX = "\n[历史记录结束]"

    fun findRunStartIndex(
        messages: JSONArray,
        hasNativeReplay: (JSONObject) -> Boolean,
    ): Int {
        (0 until messages.length()).firstOrNull { index ->
            messages.optJSONObject(index)?.let(GeminiEphemeralState::isRunStart) == true
        }?.let { return it }

        // 无显式 run-start（如压缩后）但尾部已有当轮原生回放助手时，起点锚定在它之前的用户消息，
        // 避免后续 steering 补充将正在进行的工具调用链与结果误降级为纯文本历史。
        fun isAssistant(index: Int): Boolean =
            messages.optJSONObject(index)?.optString("role") == "assistant"
        fun hasNative(index: Int): Boolean =
            messages.optJSONObject(index)?.let(hasNativeReplay) == true
        fun isRealUser(index: Int): Boolean = messages.optJSONObject(index)?.let {
            it.optString("role") == "user" && !it.optBoolean("_eta_observation")
        } == true

        val lastHistoryAssistant = (messages.length() - 1 downTo 0).firstOrNull { index ->
            isAssistant(index) && !hasNative(index)
        } ?: -1
        val searchFrom = lastHistoryAssistant + 1
        val firstNativeAssistant = (searchFrom until messages.length()).firstOrNull { index ->
            isAssistant(index) && hasNative(index)
        }
        if (firstNativeAssistant != null) {
            for (index in firstNativeAssistant - 1 downTo searchFrom) {
                if (isRealUser(index)) return index
            }
            if (lastHistoryAssistant >= 0) {
                return firstNativeAssistant
            }
        }

        return (messages.length() - 1 downTo 0).firstOrNull { isRealUser(it) }
            ?: messages.length()
    }

    fun wrapHistoryBlock(entries: List<String>): String =
        HISTORY_PREFIX + entries.joinToString("\n\n") + HISTORY_SUFFIX

    fun formatMessage(message: JSONObject): String = buildString {
        append('[').append(message.optString("role")).append("] ")
        append(providerMessageText(message.opt("content")))
        val calls = message.optJSONArray("tool_calls")
        if (calls != null && calls.length() > 0) append("\n工具调用记录：").append(calls)
        if (message.optString("role") == "tool") {
            append("\n调用标识：").append(message.optString("tool_call_id"))
        }
    }
}
