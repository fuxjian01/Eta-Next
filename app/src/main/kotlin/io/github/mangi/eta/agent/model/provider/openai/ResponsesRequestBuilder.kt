package io.github.mangi.eta.agent.model.provider.openai

import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.CustomBodyFilter
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.RequestBodyMerge

internal object ResponsesRequestBuilder {
    private const val DEFAULT_PROMPT_CACHE_KEY_MAX_LENGTH = 64

    fun build(
        config: AgentModelClient.ModelConfig,
        messages: JSONArray,
        tools: JSONArray,
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        sessionId: String = "",
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject {
        val compat = ProtocolCompat.openAiResponses(config)
        val input = buildInput(messages, toolResultImages)
        val responseTools = buildTools(tools, config.usesHostedWebSearch, config.usesHostedImageGeneration)
        val instructions = OpenAiRequestMessages.responsesInstructions(messages)
            .ifBlank { config.systemPrompt }
        val request = JSONObject()
        mergeExtraBody(request, config.extraBodyJson)
        RequestBodyMerge.mergeCustomBody(request, CustomBodyFilter.sanitize(config.customBody))

        // 这些字段决定协议正确性、隐私边界和 Eta 本轮行为，必须由运行时最终写入。
        if (purpose == ProviderRequestPurpose.COMPACTION) {
            listOf("messages", "system", "system_instruction").forEach(request::remove)
        }
        request.put("model", config.model)
        request.put("instructions", instructions)
        request.put("input", input)
        request.put("stream", true)
        request.put("store", false)
        if (responseTools.length() > 0) {
            request.put("tools", responseTools)
            request.put("tool_choice", if (purpose == ProviderRequestPurpose.COMPACTION) "none" else "auto")
        } else {
            request.remove("tools")
            request.remove("tool_choice")
        }
        request.remove("previous_response_id")
        request.remove("reasoning")
        ProviderReasoning.applyResponsesRequest(request, config)
        SubscriptionResponsesRequest.configure(request, config)
        if (compat.supportsMaxOutputTokens && !request.has("max_output_tokens")) {
            val estimatedChars = instructions.length + input.toString().length + responseTools.toString().length
            ProtocolCompat.resolveMaxOutputTokens(
                requestedMaxTokens = config.knownMaxOutputTokens,
                contextWindow = config.knownContextWindow,
                estimatedInputChars = estimatedChars,
                minFloor = ProtocolCompat.OPENAI_RESPONSES_MIN_OUTPUT_TOKENS,
            )?.let { limit ->
                request.put("max_output_tokens", limit)
            }
        }
        val sentEffort = request.optJSONObject("reasoning")?.optString("effort")?.takeIf(String::isNotBlank)
        if (!ProtocolCompat.allowsTemperature(compat.supportsTemperature, sentEffort)) {
            request.remove("temperature")
        }

        // store=false 无状态多轮调用中，启用标准 reasoning 时显式请求 encrypted_content，保持多轮思考连续性。
        val activeReasoning = request.optJSONObject("reasoning")
        if (compat.requestsEncryptedReasoningInStatelessMode &&
            activeReasoning != null &&
            activeReasoning.optString("effort") != "none"
        ) {
            ensureEncryptedReasoningIncluded(request)
        }

        // 会话级提示缓存亲和键：仅在非订阅连接、存在稳定会话 ID 且用户未显式覆盖时附加。
        if (
            compat.supportsPromptCacheKey &&
            sessionId.isNotBlank() &&
            (purpose == ProviderRequestPurpose.CHAT || purpose == ProviderRequestPurpose.COMPACTION) &&
            !request.has("prompt_cache_key")
        ) {
            request.put("prompt_cache_key", clampPromptCacheKey(sessionId, compat.promptCacheKeyMaxLength))
        }
        return request
    }

    internal fun clampPromptCacheKey(
        sessionId: String,
        maxLength: Int = DEFAULT_PROMPT_CACHE_KEY_MAX_LENGTH,
    ): String {
        val codePoints = sessionId.codePoints().toArray()
        if (codePoints.size <= maxLength) return sessionId
        return String(codePoints, 0, maxLength)
    }

    private fun ensureEncryptedReasoningIncluded(request: JSONObject) {
        val include = request.optJSONArray("include") ?: JSONArray()
        if ((0 until include.length()).none { include.optString(it) == "reasoning.encrypted_content" }) {
            include.put("reasoning.encrypted_content")
        }
        request.put("include", include)
    }

    private fun buildInput(
        messages: JSONArray,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONArray = JSONArray().also { input ->
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            ResponsesEphemeralState.outputItems(message)?.let { items ->
                for (itemIndex in 0 until items.length()) input.put(deepCopy(items.opt(itemIndex)))
                continue
            }
            when (message.optString("role")) {
                "tool" -> input.put(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", message.optString("tool_call_id"))
                        .put("output", convertToolResultOutput(message, toolResultImages)),
                )
                "assistant" -> appendAssistantInput(input, message)
                "system", "developer" -> Unit
                else -> input.put(
                    JSONObject()
                        .put("type", "message")
                        .put("role", "user")
                        .put("content", convertUserContent(message.opt("content"))),
                )
            }
        }
    }

    private fun convertToolResultOutput(
        message: JSONObject,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>>,
    ): Any {
        val images = toolResultImages[message.optString("tool_call_id")].orEmpty()
        if (images.isEmpty()) return message.optString("content")
        return JSONArray().also { output ->
            val text = message.optString("content").ifBlank { "(see attached image)" }
            output.put(JSONObject().put("type", "input_text").put("text", text))
            images.forEach { image ->
                if (image.reference.isNotBlank()) {
                    output.put(JSONObject().put("type", "input_image").put("image_url", image.reference))
                }
            }
        }
    }

    private fun appendAssistantInput(input: JSONArray, message: JSONObject) {
        val content = message.optString("content")
        if (content.isNotBlank() && content != "null") {
            input.put(
                JSONObject()
                    .put("type", "message")
                    .put("role", "assistant")
                    .put("content", content),
            )
        }
        val calls = message.optJSONArray("tool_calls") ?: return
        for (index in 0 until calls.length()) {
            val call = calls.optJSONObject(index) ?: continue
            val function = call.optJSONObject("function") ?: continue
            input.put(
                JSONObject()
                    .put("type", "function_call")
                    .put("call_id", call.optString("id").ifBlank { "tool_call_$index" })
                    .put("name", function.optString("name"))
                    .put("arguments", function.optString("arguments").ifBlank { "{}" }),
            )
        }
    }

    private fun convertUserContent(raw: Any?): Any {
        if (raw is String) return raw
        val source = raw as? JSONArray ?: return ""
        return JSONArray().also { content ->
            for (index in 0 until source.length()) {
                val part = source.optJSONObject(index) ?: continue
                when (part.optString("type")) {
                    "text", "input_text" -> content.put(
                        JSONObject().put("type", "input_text").put("text", part.optString("text")),
                    )
                    "image_url", "input_image" -> {
                        val url = part.optJSONObject("image_url")?.optString("url")
                            ?: part.optString("image_url")
                        if (url.isNotBlank()) {
                            content.put(JSONObject().put("type", "input_image").put("image_url", url))
                        }
                    }
                }
            }
        }
    }

    private fun buildTools(tools: JSONArray, hostedWebSearchEnabled: Boolean, hostedImageGenerationEnabled: Boolean = false): JSONArray =
        JSONArray().also { result ->
            for (index in 0 until tools.length()) {
                val function = tools.optJSONObject(index)?.optJSONObject("function") ?: continue
                if (hostedWebSearchEnabled && function.optString("name") == "web_search") continue
                if (hostedImageGenerationEnabled && function.optString("name") == "generate_image") continue
                result.put(
                    JSONObject()
                        .put("type", "function")
                        .put("name", function.optString("name"))
                        .put("description", function.optString("description"))
                        .put("parameters", OpenAiToolSchema.normalize(function.optJSONObject("parameters") ?: JSONObject()))
                        .put("strict", false),
                )
            }
            if (hostedWebSearchEnabled) result.put(JSONObject().put("type", "web_search"))
            if (hostedImageGenerationEnabled) {
                result.put(JSONObject().put("type", "image_generation"))
            }
        }

    private fun mergeExtraBody(request: JSONObject, extraBodyJson: String) {
        if (extraBodyJson.isBlank()) return
        val extra = JSONObject(extraBodyJson)
        extra.keys().forEach { key -> request.put(key, extra.get(key)) }
    }

    private fun deepCopy(value: Any?): Any = when (value) {
        is JSONObject -> JSONObject(value.toString())
        is JSONArray -> JSONArray(value.toString())
        null -> JSONObject.NULL
        else -> JSONObject.wrap(value) ?: JSONObject.NULL
    }
}
