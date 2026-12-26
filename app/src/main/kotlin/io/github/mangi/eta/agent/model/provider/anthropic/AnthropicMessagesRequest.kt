package io.github.mangi.eta.agent.model.provider.anthropic

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.CustomBodyFilter
import io.github.mangi.eta.agent.model.provider.DataUrlImage
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.RequestBodyMerge
import io.github.mangi.eta.agent.model.provider.providerMessageText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

/**
 * Anthropic Messages 请求构建（Eta 4.0.2 拆分适配 Next 的 JSONArray 消息）。
 *
 * 与上游一致的增量：ProtocolCompat 缓存断点门控（DeepSeek 不下发 cache_control、
 * Fireworks 不在 tools 上标记）、compat 默认 max_tokens、temperature 门控、
 * 按上下文收紧 max_tokens、工具结果图片与 is_error、CustomBodyFilter.sanitize。
 */
internal object AnthropicMessagesRequest {
    private val TOP_LEVEL_COMBINATORS = listOf("oneOf", "anyOf", "allOf")
    private const val ERROR_TOOL_IMAGE_PLACEHOLDER =
        "[Images from this error tool result are attached after all tool results.]"

    fun build(
        config: AgentModelClient.ModelConfig,
        messages: JSONArray,
        tools: JSONArray = JSONArray(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject {
        val compat = ProtocolCompat.anthropic(config)
        val useCacheBreakpoints = compat.supportsCacheControl

        val systemParts = mutableListOf<String>()
        val turns = mutableListOf<PendingTurn>()
        // 当前轮（最后一条真实用户消息之后）的助手消息都原样带回签名块：工具循环中逐轮保持
        // 同一前缀，缓存才能在每一轮续用；压缩指令与运行内 steering 补充不推进当前轮起点，
        // 以免剥离此前已缓存轮次的思考签名导致前缀缓存失效。
        val currentTurnStart = (messages.length() - 1 downTo 0).firstOrNull { index ->
            messages.optJSONObject(index)?.let {
                it.optString("role") == "user" &&
                    !it.optBoolean("_eta_observation") &&
                    !it.optBoolean("_eta_compaction_prompt") &&
                    !it.optBoolean("_eta_steering")
            } == true
        } ?: -1

        var index = 0
        while (index < messages.length()) {
            val message = messages.optJSONObject(index)
            if (message == null) {
                index++
                continue
            }
            when (message.optString("role")) {
                "system" -> {
                    providerMessageText(message.opt("content"))
                        .takeIf { it.isNotBlank() }
                        ?.let(systemParts::add)
                    index++
                }
                "user" -> {
                    appendTurn(
                        turns = turns,
                        role = "user",
                        blocks = convertUserContent(
                            message.opt("content"),
                            isTransient = message.optBoolean("_eta_observation") ||
                                message.optBoolean("_eta_compaction_prompt"),
                        ),
                    )
                    index++
                }
                "assistant" -> {
                    appendTurn(
                        turns = turns,
                        role = "assistant",
                        blocks = convertAssistantContent(message, index > currentTurnStart)
                            .map { PendingBlock(it) },
                    )
                    index++
                }
                "tool" -> {
                    // 同一批连续工具结果统一合并到同一条 user 消息前端；若报错结果附带图片，
                    // 按 Anthropic 约束将图片拆到全部 tool_result 块之后。
                    val resultBlocks = mutableListOf<PendingBlock>()
                    val trailingErrorImageBlocks = mutableListOf<PendingBlock>()
                    while (index < messages.length() &&
                        messages.optJSONObject(index)?.optString("role") == "tool"
                    ) {
                        val toolMsg = messages.getJSONObject(index)
                        val callId = toolMsg.optString("tool_call_id")
                        val content = providerMessageText(toolMsg.opt("content"))
                        val images = toolResultImages[callId].orEmpty()
                        val isError = isStructuredErrorPayload(content)
                        if (isError && images.isNotEmpty()) {
                            val text = if (content.isBlank()) {
                                ERROR_TOOL_IMAGE_PLACEHOLDER
                            } else {
                                "$content\n$ERROR_TOOL_IMAGE_PLACEHOLDER"
                            }
                            resultBlocks += PendingBlock(
                                json = JSONObject()
                                    .put("type", "tool_result")
                                    .put("tool_use_id", callId)
                                    .put("content", text)
                                    .put("is_error", true),
                                isToolResult = true,
                            )
                            trailingErrorImageBlocks += PendingBlock(
                                json = JSONObject().put("type", "text")
                                    .put("text", "Images from the error result of tool call $callId:"),
                                isTransient = true,
                            )
                            images.mapNotNull { convertImageReference(it.reference) }.forEach { img ->
                                trailingErrorImageBlocks += PendingBlock(json = img, isTransient = true)
                            }
                        } else {
                            resultBlocks += PendingBlock(
                                json = buildToolResultBlock(callId, content, images, isError),
                                // 携带瞬态观察截图的 tool_result 下一轮会恢复为纯文本，不能把缓存断点打在它上面。
                                isTransient = images.isNotEmpty(),
                                isToolResult = true,
                            )
                        }
                        index++
                    }
                    appendTurn(
                        turns = turns,
                        role = "user",
                        blocks = resultBlocks + trailingErrorImageBlocks,
                    )
                }
                else -> index++
            }
        }

        val anthropicMessages = serializeTurns(turns, markCacheBreakpoint = useCacheBreakpoints)

        // Anthropic 修改 tool_choice 会使整个 messages 缓存失效；压缩主路径保持与对话一致的 tool_choice，
        // 靠指令禁止调用工具并在流中拦截，从而兼顾 tools/system/messages 全链路缓存命中。
        val customBody = CustomBodyFilter.sanitize(config.customBody)
        return JSONObject()
            .put("model", config.model)
            .put("max_tokens", compat.defaultMaxTokens)
            .put("stream", true)
            .put("messages", anthropicMessages)
            .also { request ->
                val system = systemParts.joinToString("\n\n").trim()
                if (system.isNotBlank()) {
                    val systemBlock = JSONObject().put("type", "text").put("text", system)
                    if (useCacheBreakpoints) cacheBreakpoint(systemBlock)
                    request.put("system", JSONArray().put(systemBlock))
                }
                val convertedTools = convertTools(tools)
                if (convertedTools != null) {
                    if (compat.supportsCacheControlOnTools) {
                        convertedTools.optJSONObject(convertedTools.length() - 1)?.let(::cacheBreakpoint)
                    }
                    request.put("tools", convertedTools)
                }
                RequestBodyMerge.mergeCustomBody(request, customBody)
                val explicitMaxTokens = request.opt("max_tokens")
                    .takeIf { customBody.any { body -> body.key == "max_tokens" } }
                ProviderReasoning.applyAnthropicRequest(request, config)
                if (!compat.supportsTemperature) {
                    request.remove("temperature")
                }
                if (explicitMaxTokens != null) {
                    request.put("max_tokens", explicitMaxTokens)
                } else {
                    val estimatedInput = estimateAnthropicInputTokens(system, anthropicMessages, convertedTools)
                    request.put(
                        "max_tokens",
                        ProtocolCompat.clampMaxTokensToContext(
                            requestedMaxTokens = request.optInt("max_tokens", compat.defaultMaxTokens),
                            contextWindow = config.knownContextWindow,
                            estimatedInputTokens = estimatedInput,
                        ),
                    )
                }
            }
    }

    private fun buildToolResultBlock(
        callId: String,
        content: String,
        images: List<AgentModelClient.ModelImage>,
        isError: Boolean,
    ): JSONObject {
        val imageBlocks = images.mapNotNull { convertImageReference(it.reference) }
        val block = JSONObject()
            .put("type", "tool_result")
            .put("tool_use_id", callId)
        if (imageBlocks.isEmpty()) {
            block.put("content", content)
        } else {
            val inner = JSONArray()
            val text = content.ifBlank { "(see attached image)" }
            inner.put(JSONObject().put("type", "text").put("text", text))
            imageBlocks.forEach(inner::put)
            block.put("content", inner)
        }
        if (isError) {
            block.put("is_error", true)
        }
        return block
    }

    private fun isStructuredErrorPayload(content: String): Boolean = try {
        (Json.parseToJsonElement(content) as? JsonObject)?.get("ok") == JsonPrimitive(false)
    } catch (_: IllegalArgumentException) {
        false
    }

    /**
     * Anthropic 只缓存显式标记的前缀。工具目录与系统提示各设一个断点，跨会话复用；
     * 最后一条消息再设一个随轮前移的断点，下一轮按最长匹配前缀读取，覆盖整个工具循环。
     */
    private fun cacheBreakpoint(block: JSONObject): JSONObject =
        block.put("cache_control", JSONObject().put("type", "ephemeral"))

    private fun estimateAnthropicInputTokens(
        system: String,
        messages: JSONArray,
        tools: JSONArray?,
    ): Int {
        var chars = system.length + (tools?.toString()?.length ?: 0)
        var imageCount = 0
        for (turnIndex in 0 until messages.length()) {
            val content = messages.optJSONObject(turnIndex)?.optJSONArray("content") ?: continue
            for (blockIndex in 0 until content.length()) {
                val block = content.optJSONObject(blockIndex) ?: continue
                when (block.optString("type")) {
                    "image" -> imageCount++
                    "tool_result" -> {
                        val inner = block.opt("content")
                        if (inner is JSONArray) {
                            for (i in 0 until inner.length()) {
                                val item = inner.optJSONObject(i) ?: continue
                                if (item.optString("type") == "image") {
                                    imageCount++
                                } else {
                                    chars += item.toString().length
                                }
                            }
                        } else if (inner != null) {
                            chars += inner.toString().length
                        }
                    }
                    else -> chars += block.toString().length
                }
            }
        }
        return (chars + 2) / 3 + imageCount * 1_600
    }

    private data class PendingBlock(
        val json: JSONObject,
        val isTransient: Boolean = false,
        val isToolResult: Boolean = false,
    )

    private class PendingTurn(
        val role: String,
        val blocks: MutableList<PendingBlock>,
    )

    /**
     * 同一批工具结果、随后的观察图片与用户补充必须落在同一条 user 消息里，且 tool_result 在前。
     * 官方接口会合并连续同角色消息，但兼容端点不一定这样做，会把第二条 tool_result 判为孤立块。
     */
    private fun appendTurn(
        turns: MutableList<PendingTurn>,
        role: String,
        blocks: List<PendingBlock>,
    ) {
        if (blocks.isEmpty()) return
        val previous = turns.lastOrNull()
        if (previous?.role != role) {
            turns += PendingTurn(role, blocks.toMutableList())
            return
        }
        previous.blocks += blocks
        if (role == "user" && previous.blocks.any { it.isToolResult }) {
            val toolResults = previous.blocks.filter { it.isToolResult }
            val others = previous.blocks.filterNot { it.isToolResult }
            previous.blocks.clear()
            previous.blocks += toolResults
            previous.blocks += others
        }
    }

    private fun serializeTurns(
        turns: List<PendingTurn>,
        markCacheBreakpoint: Boolean,
    ): JSONArray {
        if (markCacheBreakpoint && turns.isNotEmpty()) {
            // 观察截图与一次性压缩指令只活本轮，断点回落到它们之前的最后一个稳定历史块上，
            // 既命中热缓存又避免为一次性指令支付 cache write 费用；思考块不可标记，空文本标记会被拒绝。
            val target = turns.asReversed().firstNotNullOfOrNull { turn ->
                turn.blocks.lastOrNull { pending ->
                    !pending.isTransient && when (pending.json.optString("type")) {
                        "text" -> pending.json.optString("text").isNotEmpty()
                        "image", "tool_result", "tool_use", "document" -> true
                        else -> false
                    }
                }
            }
            target?.let { cacheBreakpoint(it.json) }
        }
        return JSONArray().also { out ->
            turns.forEach { turn ->
                val content = JSONArray().also { arr ->
                    turn.blocks.forEach { arr.put(it.json) }
                }
                out.put(JSONObject().put("role", turn.role).put("content", content))
            }
        }
    }

    private fun convertUserContent(content: Any?, isTransient: Boolean): List<PendingBlock> =
        when (content) {
            is JSONArray -> buildList {
                for (index in 0 until content.length()) {
                    val item = content.optJSONObject(index) ?: continue
                    when (item.optString("type")) {
                        "text" -> item.optString("text")
                            .takeIf { it.isNotBlank() }
                            ?.let {
                                add(
                                    PendingBlock(
                                        JSONObject().put("type", "text").put("text", it),
                                        isTransient = isTransient,
                                    ),
                                )
                            }
                        "image_url" -> convertImageBlock(item)?.let {
                            add(PendingBlock(it, isTransient = isTransient))
                        }
                    }
                }
                if (isEmpty()) {
                    add(
                        PendingBlock(
                            JSONObject().put("type", "text").put("text", ""),
                            isTransient = isTransient,
                        ),
                    )
                }
            }
            else -> listOf(
                PendingBlock(
                    JSONObject().put("type", "text").put("text", providerMessageText(content)),
                    isTransient = isTransient,
                ),
            )
        }

    private fun convertAssistantContent(message: JSONObject, preserveOpaque: Boolean): List<JSONObject> {
        if (preserveOpaque) {
            AnthropicEphemeralState.contentBlocks(message)?.let { blocks ->
                return (0 until blocks.length()).mapNotNull { index ->
                    blocks.optJSONObject(index)?.let { JSONObject(it.toString()) }
                }.ifEmpty { listOf(JSONObject().put("type", "text").put("text", "")) }
            }
        }
        val content = mutableListOf<JSONObject>()
        providerMessageText(message.opt("content"))
            .takeIf { it.isNotBlank() && it != "null" }
            ?.let { content += JSONObject().put("type", "text").put("text", it) }
        val toolCalls = message.optJSONArray("tool_calls")
        if (toolCalls != null) {
            for (index in 0 until toolCalls.length()) {
                val toolCall = toolCalls.optJSONObject(index) ?: continue
                val function = toolCall.optJSONObject("function") ?: continue
                content += JSONObject()
                    .put("type", "tool_use")
                    .put("id", toolCall.optString("id").ifBlank { "tool_call_$index" })
                    .put("name", function.optString("name"))
                    .put("input", parseJsonObject(function.optString("arguments")))
            }
        }
        if (content.isEmpty()) {
            content += JSONObject().put("type", "text").put("text", "")
        }
        return content
    }

    private fun convertTools(tools: JSONArray): JSONArray? {
        if (tools.length() == 0) return null
        val converted = JSONArray()
        for (index in 0 until tools.length()) {
            val item = tools.optJSONObject(index) ?: continue
            val function = item.optJSONObject("function") ?: continue
            val name = function.optString("name")
            if (name.isBlank()) continue
            converted.put(
                JSONObject()
                    .put("name", name)
                    .put("description", function.optString("description"))
                    .put("input_schema", inputSchema(function.optJSONObject("parameters"))),
            )
        }
        return converted.takeIf { it.length() > 0 }
    }

    /**
     * input_schema 顶层不接受 oneOf/anyOf/allOf，否则整个请求 400。只在发送副本上移除；
     * 参数交给对应工具执行，执行结果随工具回合返回模型。
     */
    private fun inputSchema(parameters: JSONObject?): JSONObject {
        parameters ?: return JSONObject().put("type", "object")
        if (TOP_LEVEL_COMBINATORS.none(parameters::has)) return parameters
        return JSONObject(parameters.toString()).apply { TOP_LEVEL_COMBINATORS.forEach(::remove) }
    }

    private fun convertImageBlock(item: JSONObject): JSONObject? {
        val url = item.optJSONObject("image_url")?.optString("url").orEmpty()
        return convertImageReference(url)
    }

    private fun convertImageReference(url: String): JSONObject? {
        val parsed = DataUrlImage.parseBase64(url) ?: return null
        return JSONObject()
            .put("type", "image")
            .put(
                "source",
                JSONObject()
                    .put("type", "base64")
                    .put("media_type", parsed.mimeType)
                    .put("data", parsed.base64Data),
            )
    }

    private fun parseJsonObject(raw: String): JSONObject =
        runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
}
