package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.agent.model.ChatToolCallHistory
import io.github.mangi.eta.agent.model.provider.OpenAiChatProtocolCompat
import io.github.mangi.eta.agent.model.provider.OpenAiChatThinkingFormat
import io.github.mangi.eta.agent.model.provider.OpenAiChatToolCallIdFormat
import io.github.mangi.eta.agent.model.provider.providerMessageText
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * 将 Next 会话消息投影为 OpenAI-compatible 请求所需的消息与系统指令结构。
 *
 * Eta 4.0.2 增量（适配 JSONArray）：官方 OpenAI 推理模型用 developer 角色、
 * 按同源流式观测格式回放思考（reasoning_details / 原字段 / 结构化 thinking 块）、
 * DeepSeek 强制 reasoning_content、opencode 字段归一化、Mistral 9 位 tool_call_id。
 */
internal object OpenAiRequestMessages {
    fun forChatCompletions(
        source: JSONArray,
        compat: OpenAiChatProtocolCompat = DEFAULT_CHAT_COMPAT,
        reasoningReplayField: String? = null,
        targetSourceType: String = "",
        targetModel: String = "",
    ): JSONArray {
        val system = collectInstructions(source, SYSTEM_ROLES)
        val copied = JSONArray().also { messages ->
            for (index in 0 until source.length()) {
                val item = source.opt(index)
                messages.put(if (item is JSONObject) JSONObject(item.toString()) else item)
            }
        }
        // system 合并前保留原始边界，不能把跨消息的工具结果误配为完整批次。
        ChatToolCallHistory.repairCompleteBatches(copied)
        normalizeToolCallIds(copied, compat.toolCallIdFormat)
        val instructionRole = if (compat.supportsDeveloperRole) "developer" else "system"
        return JSONArray().also { messages ->
            if (system.isNotBlank()) {
                messages.put(JSONObject().put("role", instructionRole).put("content", system))
            }
            for (index in 0 until copied.length()) {
                val message = copied.optJSONObject(index) ?: continue
                if (message.optString("role") in SYSTEM_ROLES) continue
                messages.put(
                    message.apply {
                        remove("_eta_context_summary")
                        remove("_eta_compacted_users")
                        remove("_eta_summary_through_user")
                        remove("_eta_compaction_archive_id")
                        remove("_eta_compaction_prompt")
                        remove("_eta_observation")
                        remove("_eta_steering")
                        remove("_eta_message_id")
                        remove("_eta_character_profile")
                        remove("_eta_assistant_screen_context")
                        remove("_eta_anthropic_content_blocks")
                        remove("_eta_responses_output_items")
                        remove("_eta_gemini_steps")
                        remove("_eta_vertex_parts")
                        remove("_eta_gemini_run_start")
                        if (optString("role") == "assistant") {
                            applyReasoningReplay(
                                message = this,
                                compat = compat,
                                reasoningReplayField = reasoningReplayField,
                                targetSourceType = targetSourceType,
                                targetModel = targetModel,
                            )
                        } else {
                            remove(OpenAiChatEphemeralState.REASONING_FIELD_KEY)
                            remove(OpenAiChatEphemeralState.REASONING_DETAILS_KEY)
                            remove(OpenAiChatEphemeralState.CONTENT_THINKING_CHUNKS_KEY)
                            remove(OpenAiChatEphemeralState.ORIGIN_SOURCE_KEY)
                            remove(OpenAiChatEphemeralState.ORIGIN_MODEL_KEY)
                        }
                    },
                )
            }
        }
    }

    fun responsesInstructions(source: JSONArray): String =
        collectInstructions(source, RESPONSES_INSTRUCTION_ROLES)

    fun referencedWireIds(messages: JSONArray?): Set<String> {
        messages ?: return emptySet()
        return buildSet {
            for (index in 0 until messages.length()) {
                val message = messages.optJSONObject(index) ?: continue
                when (message.optString("role")) {
                    "assistant" -> {
                        val calls = message.optJSONArray("tool_calls") ?: continue
                        for (callIndex in 0 until calls.length()) {
                            calls.optJSONObject(callIndex)?.optString("id")
                                ?.takeIf(String::isNotBlank)?.let(::add)
                        }
                    }
                    "tool" -> message.optString("tool_call_id")
                        .takeIf(String::isNotBlank)?.let(::add)
                }
            }
        }
    }

    private fun applyReasoningReplay(
        message: JSONObject,
        compat: OpenAiChatProtocolCompat,
        reasoningReplayField: String?,
        targetSourceType: String,
        targetModel: String,
    ) {
        val streamedField = message.optString(OpenAiChatEphemeralState.REASONING_FIELD_KEY)
            .takeIf(String::isNotBlank)
        val detailsJson = message.optString(OpenAiChatEphemeralState.REASONING_DETAILS_KEY)
            .takeIf(String::isNotBlank)
        val contentThinkingChunks =
            message.optBoolean(OpenAiChatEphemeralState.CONTENT_THINKING_CHUNKS_KEY)
        // 读取原始思考要在剥离字段之前完成；message 上的同名字段只用于白名单回放。
        val reasoning = (message.opt("reasoning_content") as? String).orEmpty()
        val originSource = message.optString(OpenAiChatEphemeralState.ORIGIN_SOURCE_KEY).trim()
        val originModel = message.optString(OpenAiChatEphemeralState.ORIGIN_MODEL_KEY).trim()
        val replayStatePresent = streamedField != null || detailsJson != null || contentThinkingChunks
        // 目标端点或流式来源已知时按 Eta ProviderReplayOrigin 语义剥离跨源思考；
        // 两者都未知（例如直接投影白名单消息）时沿用历史字段不动，避免破坏调用方输入。
        val originKnown = targetSourceType.isNotBlank() || targetModel.isNotBlank() ||
            originSource.isNotBlank() || originModel.isNotBlank() || replayStatePresent
        val sameOrigin = originSource.isBlank() || targetSourceType.isBlank() ||
            originSource.equals(targetSourceType.trim(), ignoreCase = true)
        val sameModel = originModel.isBlank() || targetModel.isBlank() ||
            originModel.equals(targetModel.trim(), ignoreCase = true)
        message.remove(OpenAiChatEphemeralState.REASONING_FIELD_KEY)
        message.remove(OpenAiChatEphemeralState.REASONING_DETAILS_KEY)
        message.remove(OpenAiChatEphemeralState.CONTENT_THINKING_CHUNKS_KEY)
        message.remove(OpenAiChatEphemeralState.ORIGIN_SOURCE_KEY)
        message.remove(OpenAiChatEphemeralState.ORIGIN_MODEL_KEY)

        if (originKnown) {
            // 原始消息里的思考字段只是上一轮展示内容，不能无条件回放；仅下面按流式观测格式重建。
            message.remove("reasoning_content")
            message.remove("reasoning")
            message.remove("reasoning_details")
        }
        if (!sameOrigin || !sameModel) {
            if (compat.requiresReasoningContentOnAssistantMessages && !message.has("reasoning_content")) {
                message.put("reasoning_content", "")
            }
            return
        }

        val detailsArray = detailsJson
            ?.let { raw -> runCatching { JSONArray(raw) }.getOrNull() }
            ?.takeIf { it.length() > 0 }
        when {
            contentThinkingChunks && reasoning.isNotBlank() -> {
                val text = providerMessageText(message.opt("content"))
                val parts = JSONArray().put(
                    JSONObject()
                        .put("type", "thinking")
                        .put(
                            "thinking",
                            JSONArray().put(JSONObject().put("type", "text").put("text", reasoning)),
                        ),
                )
                if (text.isNotEmpty()) {
                    parts.put(JSONObject().put("type", "text").put("text", text))
                }
                message.put("content", parts)
                message.remove("reasoning_content")
            }
            detailsArray != null -> {
                message.put("reasoning_details", detailsArray)
                message.remove("reasoning_content")
            }
            reasoning.isNotBlank() -> {
                // 仅按同源流式观测到的线协议格式回放思考；目录声明的 reasoningField 作为兜底，
                // reasoning_details 是结构化数组，不能用纯文本冒充。
                val rawField = streamedField
                    ?: reasoningReplayField?.takeIf { it != "reasoning_details" }
                if (rawField != null) {
                    val field = if (compat.normalizeOpencodeReasoningField && rawField == "reasoning") {
                        "reasoning_content"
                    } else {
                        rawField
                    }
                    message.put(field, reasoning)
                }
            }
            else -> message.remove("reasoning_content")
        }
        if (compat.requiresReasoningContentOnAssistantMessages && !message.has("reasoning_content")) {
            message.put("reasoning_content", "")
        }
    }

    private fun normalizeToolCallIds(messages: JSONArray, format: OpenAiChatToolCallIdFormat) {
        val idMap = mutableMapOf<String, String>()
        val reserved = mutableSetOf<String>()
        fun mapId(original: String): String {
            if (original.isBlank()) return original
            return idMap.getOrPut(original) {
                when (format) {
                    OpenAiChatToolCallIdFormat.ALNUM_9 -> allocateUniqueAlnum9Id(original, reserved)
                    OpenAiChatToolCallIdFormat.STANDARD -> {
                        val candidate = normalizeChatCompletionsToolCallId(original)
                        allocateUniqueNormalizedId(candidate, original, reserved, CHAT_MAX_PIPE_TOOL_ID_LEN)
                    }
                }
            }
        }
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            when (message.optString("role")) {
                "assistant" -> {
                    val calls = message.optJSONArray("tool_calls") ?: continue
                    for (callIndex in 0 until calls.length()) {
                        val call = calls.optJSONObject(callIndex) ?: continue
                        val id = call.optString("id")
                        if (id.isNotBlank()) call.put("id", mapId(id))
                    }
                }
                "tool" -> {
                    val id = message.optString("tool_call_id")
                    if (id.isNotBlank()) message.put("tool_call_id", mapId(id))
                }
            }
        }
    }

    private fun allocateUniqueNormalizedId(
        candidate: String,
        original: String,
        reserved: MutableSet<String>,
        maxLength: Int,
    ): String {
        if (reserved.add(candidate)) return candidate
        val hash = shortHexHash(original)
        var attempt = 0
        while (true) {
            val suffix = if (attempt == 0) "_$hash" else "_${hash}_$attempt"
            val maxPrefix = (maxLength - suffix.length).coerceAtLeast(1)
            val basePrefix = candidate.take(maxPrefix).trimEnd('_')
                .ifEmpty { "call".take(maxPrefix) }
            val candidateWithHash = basePrefix + suffix
            if (reserved.add(candidateWithHash)) return candidateWithHash
            attempt++
        }
    }

    internal fun normalizeChatCompletionsToolCallId(id: String): String {
        if (!id.contains('|')) return id
        val callId = id.substringBefore('|').replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_')
        val itemId = id.substringAfter('|').replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_')
        val combined = when {
            callId.isNotEmpty() && itemId.isNotEmpty() -> "${callId}_$itemId"
            callId.isNotEmpty() -> callId
            itemId.isNotEmpty() -> itemId
            else -> "call"
        }
        if (combined.length <= CHAT_MAX_PIPE_TOOL_ID_LEN) return combined
        val hash = shortHexHash(id)
        val prefix = (callId.ifEmpty { combined })
            .take((CHAT_MAX_PIPE_TOOL_ID_LEN - hash.length - 1).coerceAtLeast(1))
            .trimEnd('_')
            .ifEmpty { "call" }
        return "${prefix}_$hash"
    }

    private fun allocateUniqueAlnum9Id(
        original: String,
        reserved: MutableSet<String>,
    ): String {
        var attempt = 0
        while (true) {
            val candidate = normalizeAlnum9ToolCallId(original, attempt)
            if (reserved.add(candidate)) return candidate
            attempt++
        }
    }

    internal fun normalizeAlnum9ToolCallId(id: String, attempt: Int = 0): String {
        if (attempt == 0 && ALNUM_9_TOOL_ID_REGEX.matches(id)) return id
        val input = if (attempt == 0) id else "$id#$attempt"
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(9) {
            for (i in 0 until 9) {
                val value = digest[i].toInt() and 0xff
                append(ALNUM_ALPHABET[value % ALNUM_ALPHABET.length])
            }
        }
    }

    private fun shortHexHash(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(8) {
            for (i in 0 until 4) {
                append(String.format("%02x", digest[i].toInt() and 0xff))
            }
        }
    }

    private fun collectInstructions(source: JSONArray, roles: Set<String>): String =
        buildList {
            for (index in 0 until source.length()) {
                val message = source.optJSONObject(index) ?: continue
                if (message.optString("role") !in roles) continue
                providerMessageText(message.opt("content"))
                    .trim()
                    .takeIf(String::isNotEmpty)
                    ?.let(::add)
            }
        }.joinToString("\n\n")

    private val DEFAULT_CHAT_COMPAT = OpenAiChatProtocolCompat(
        sourceType = "",
        dialectLabel = "OpenAI",
        thinkingFormat = OpenAiChatThinkingFormat.OPENAI_EFFORT,
    )
    private val SYSTEM_ROLES = setOf("system")
    private val RESPONSES_INSTRUCTION_ROLES = setOf("system", "developer")
    private val ALNUM_9_TOOL_ID_REGEX = Regex("^[a-zA-Z0-9]{9}$")
    private const val ALNUM_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val CHAT_MAX_PIPE_TOOL_ID_LEN = 40
}
