package io.github.mangi.eta.agent.model.provider.gemini

import org.json.JSONArray
import org.json.JSONObject

/** 签名与搜索步骤只属于当前 run；稳定会话 codec 不读取这些字段。 */
internal object GeminiEphemeralState {
    private const val STEPS = "_eta_gemini_steps"
    private const val VERTEX_PARTS = "_eta_vertex_parts"
    private const val RUN_START = "_eta_gemini_run_start"

    fun steps(message: JSONObject): JSONArray? = message.optJSONArray(STEPS)

    fun attachSteps(message: JSONObject, steps: JSONArray) {
        message.put(STEPS, JSONArray(steps.toString()))
    }

    fun vertexParts(message: JSONObject): JSONArray? = message.optJSONArray(VERTEX_PARTS)

    fun attachVertexParts(message: JSONObject, parts: JSONArray) {
        message.put(VERTEX_PARTS, JSONArray(parts.toString()))
    }

    fun copyAssistantState(source: JSONObject, target: JSONObject) {
        steps(source)?.let { attachSteps(target, it) }
        vertexParts(source)?.let { attachVertexParts(target, it) }
    }

    fun markRunStart(message: JSONObject) {
        message.put(RUN_START, true)
    }

    fun isRunStart(message: JSONObject): Boolean = message.optBoolean(RUN_START)

    fun hasPendingToolResponse(messages: JSONArray): Boolean {
        for (index in messages.length() - 1 downTo 0) {
            val message = messages.optJSONObject(index) ?: continue
            if (message.optString("role") == "assistant") {
                val steps = steps(message)
                if (steps != null) {
                    return (0 until steps.length()).any {
                        steps.optJSONObject(it)?.optString("type") == "function_call"
                    }
                }
                val parts = vertexParts(message) ?: return false
                // 只有带 thoughtSignature 的工具链才锁定压缩：Vertex 首调用强制带签名，
                // Gemini GenerateContent 无签名工具调用（如 2.5/网关）不锁定，与 eta 语义一致。
                return (0 until parts.length()).any { index ->
                    val part = parts.optJSONObject(index)
                    part?.optJSONObject("functionCall") != null &&
                        part.optString("thoughtSignature").isNotEmpty()
                }
            }
        }
        return false
    }

    fun withoutState(message: JSONObject): JSONObject =
        if (!message.has(STEPS) && !message.has(VERTEX_PARTS) && !message.has(RUN_START)) {
            message
        } else {
            JSONObject(message.toString()).apply {
                remove(STEPS)
                remove(VERTEX_PARTS)
                remove(RUN_START)
            }
        }
}
