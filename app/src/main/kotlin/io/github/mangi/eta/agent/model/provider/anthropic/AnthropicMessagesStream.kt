package io.github.mangi.eta.agent.model.provider.anthropic

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.readProviderSse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.core.AppStrings
import java.io.InputStream
import org.json.JSONArray
import org.json.JSONObject

internal object AnthropicMessagesStream {
    fun read(
        stream: InputStream?,
        runController: AgentRunController,
        requireThinkingSignature: Boolean = true,
        onEvent: (ProviderEvent) -> Unit,
    ): JSONObject {
        if (stream == null) {
            error(AppStrings.get(R.string.provider_err_no_response_stream, "Anthropic 未返回响应流"))
        }
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val blocks = linkedMapOf<Int, AnthropicBlock>()
        var sawMessageStop = false
        var finishReason: String? = null
        var stopDetails: JSONObject? = null
        var usage: AgentTokenUsage? = null

        readProviderSse(stream, runController) { event, data ->
            val payload = data.trim()
            if (payload.isEmpty()) return@readProviderSse true
            val result = processEvent(
                event = event,
                payload = payload,
                blocks = blocks,
                content = content,
                reasoning = reasoning,
                onEvent = onEvent,
            )
            if (result.messageStop) sawMessageStop = true
            result.finishReason?.let { finishReason = it }
            result.stopDetails?.let { stopDetails = it }
            result.usage?.let { delta ->
                val merged = usage?.mergedWith(delta) ?: delta
                usage = merged
                onEvent(ProviderEvent.Usage(merged, merged.contextTokens))
            }
            !sawMessageStop
        }
        if (!sawMessageStop) throw AgentModelFailure.incompleteStream(
            AppStrings.get(R.string.provider_err_anthropic_stream_not_ended, "Anthropic SSE 流未正常结束"),
        )
        if (blocks.values.any { it.type in setOf("text", "thinking", "redacted_thinking", "tool_use") && !it.stopped }) {
            throw AgentModelFailure.incompleteStream(
                AppStrings.get(R.string.provider_err_anthropic_block_not_ended, "Anthropic SSE 内容块未正常结束"),
            )
        }
        val toolCalls = blocks.values
            .filter { it.type == "tool_use" && it.name.isNotBlank() }
            .sortedBy { it.index }
        if (requireThinkingSignature && toolCalls.isNotEmpty() &&
            blocks.values.any { it.type == "thinking" && it.signature.isEmpty() }
        ) {
            throw AgentModelFailure.incompleteStream(
                AppStrings.get(R.string.provider_err_anthropic_missing_signature, "Anthropic SSE 工具回合缺少思考签名"),
            )
        }

        return JSONObject()
            .put("role", "assistant")
            .put("content", content.toString())
            .put("reasoning_content", reasoning.toString())
            .put("finish_reason", finishReason.orEmpty())
            .also { message ->
                usage?.let { message.put("usage", it.toJson()) }
                stopDetails?.let { message.put("stop_details", it) }
                if (toolCalls.isNotEmpty()) {
                    val toolCallIds = toolCalls.mapIndexed { position, block ->
                        block.index to block.id.ifBlank { "tool_call_$position" }
                    }.toMap()
                    message.put(
                        "tool_calls",
                        JSONArray().also { array ->
                            toolCalls.forEachIndexed { position, block ->
                                array.put(block.toToolCallJson(position))
                            }
                        }
                    )
                    AnthropicEphemeralState.attachContentBlocks(
                        message,
                        JSONArray().also { array ->
                            blocks.values.sortedBy { it.index }
                                .mapNotNull { block -> block.toContentBlockJson(toolCallIds[block.index]) }
                                .forEach(array::put)
                        },
                    )
                }
            }
    }

    private fun processEvent(
        event: String,
        payload: String,
        blocks: MutableMap<Int, AnthropicBlock>,
        content: StringBuilder,
        reasoning: StringBuilder,
        onEvent: (ProviderEvent) -> Unit
    ): EventResult {
        if (payload == "[DONE]") return EventResult(messageStop = true)
        val json = JSONObject(payload)
        val type = json.optString("type").ifBlank { event }

        fun appendVisibleDelta(block: AnthropicBlock, text: String) {
            if (text.isEmpty()) return
            val kind = when (block.type) {
                "text" -> {
                    block.text.append(text)
                    content.append(text)
                    AssistantBlockKind.TEXT
                }
                "thinking" -> {
                    block.thinking.append(text)
                    reasoning.append(text)
                    AssistantBlockKind.THINKING
                }
                else -> return
            }
            onEvent(ProviderEvent.BlockDelta(kind, block.index, text))
        }

        return when (type) {
            "error" -> throw AgentModelFailure.stream(
                json.optJSONObject("error") ?: JSONObject(),
                AppStrings.get(R.string.provider_err_anthropic_sse_error, "Anthropic SSE 返回错误"),
            )
            "message_start" -> {
                EventResult(usage = parseUsage(json.optJSONObject("message")?.optJSONObject("usage")))
            }
            "content_block_start" -> {
                val index = json.optInt("index")
                val block = json.optJSONObject("content_block") ?: JSONObject()
                val item = AnthropicBlock(
                    index = index,
                    type = block.optString("type"),
                    id = block.optString("id"),
                    name = block.optString("name"),
                    initialContent = JSONObject(block.toString()),
                    signature = StringBuilder(block.optString("signature")),
                )
                block.optJSONObject("input")
                    ?.takeIf { it.length() > 0 }
                    ?.let { item.arguments.append(it.toString()) }
                blocks[index] = item
                when (item.type) {
                    "text" -> {
                        onEvent(ProviderEvent.BlockStart(AssistantBlockKind.TEXT, index))
                        appendVisibleDelta(item, (block.opt("text") as? String).orEmpty())
                    }
                    "thinking" -> {
                        onEvent(ProviderEvent.BlockStart(AssistantBlockKind.THINKING, index))
                        appendVisibleDelta(item, (block.opt("thinking") as? String).orEmpty())
                    }
                    "tool_use" -> onEvent(
                        ProviderEvent.BlockStart(
                            kind = AssistantBlockKind.TOOL_CALL,
                            index = index,
                            blockId = item.id.ifBlank { null },
                            name = item.name.ifBlank { null },
                        )
                    )
                }
                EventResult()
            }
            "content_block_delta" -> {
                val index = json.optInt("index")
                val delta = json.optJSONObject("delta") ?: JSONObject()
                when (delta.optString("type")) {
                    "text_delta" -> {
                        val block = blocks.getOrPut(index) { AnthropicBlock(index = index, type = "text") }
                        appendVisibleDelta(block, (delta.opt("text") as? String).orEmpty())
                    }
                    "thinking_delta" -> {
                        val block = blocks.getOrPut(index) { AnthropicBlock(index = index, type = "thinking") }
                        appendVisibleDelta(block, (delta.opt("thinking") as? String).orEmpty())
                    }
                    "signature_delta" -> {
                        blocks[index]?.signature?.append(delta.optString("signature"))
                    }
                    "input_json_delta" -> {
                        val partial = delta.optString("partial_json")
                        if (partial.isNotEmpty()) {
                            val block = blocks.getOrPut(index) { AnthropicBlock(index = index, type = "tool_use") }
                            block.arguments.append(partial)
                            onEvent(
                                ProviderEvent.BlockDelta(
                                    kind = AssistantBlockKind.TOOL_CALL,
                                    index = index,
                                    delta = partial,
                                )
                            )
                        }
                    }
                }
                EventResult()
            }
            "content_block_stop" -> {
                val index = json.optInt("index")
                val block = blocks[index] ?: return EventResult()
                if (block.stopped) return EventResult()
                block.stopped = true
                val kind = when (block.type) {
                    "text" -> AssistantBlockKind.TEXT
                    "thinking" -> AssistantBlockKind.THINKING
                    "tool_use" -> AssistantBlockKind.TOOL_CALL
                    else -> return EventResult()
                }
                onEvent(
                    ProviderEvent.BlockEnd(
                        kind = kind,
                        index = index,
                        blockId = block.id.ifBlank { null },
                        name = block.name.ifBlank { null },
                        content = block.content(),
                    )
                )
                EventResult()
            }
            "message_delta" -> {
                val delta = json.optJSONObject("delta")
                EventResult(
                    finishReason = delta?.optString("stop_reason")?.takeIf { it.isNotBlank() },
                    stopDetails = delta?.optJSONObject("stop_details"),
                    usage = parseUsage(json.optJSONObject("usage"))
                )
            }
            "message_stop" -> EventResult(messageStop = true)
            else -> EventResult()
        }
    }

    private data class AnthropicBlock(
        val index: Int,
        var type: String = "",
        var id: String = "",
        var name: String = "",
        var stopped: Boolean = false,
        val initialContent: JSONObject = JSONObject(),
        val signature: StringBuilder = StringBuilder(),
        val text: StringBuilder = StringBuilder(),
        val thinking: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder()
    ) {
        fun content(): String =
            when (type) {
                "text" -> text.toString()
                "thinking" -> thinking.toString()
                else -> arguments.toString()
            }

        fun toContentBlockJson(toolCallId: String?): JSONObject? = when (type) {
            "text" -> JSONObject(initialContent.toString()).put("text", text.toString())
            "thinking" -> JSONObject(initialContent.toString())
                .put("thinking", thinking.toString())
                .also { content ->
                    if (signature.isNotEmpty()) content.put("signature", signature.toString())
                    else content.remove("signature")
                }
            "redacted_thinking" -> JSONObject(initialContent.toString())
            "tool_use" -> JSONObject(initialContent.toString())
                .put("id", toolCallId ?: id)
                .put("name", name)
                .put("input", parseJsonObject(arguments.toString()))
            else -> null
        }

        fun toToolCallJson(position: Int): JSONObject =
            JSONObject()
                .put("id", id.ifBlank { "tool_call_$position" })
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", name)
                        .put("arguments", arguments.toString().ifBlank { "{}" })
                )
    }

    private data class EventResult(
        val messageStop: Boolean = false,
        val finishReason: String? = null,
        val stopDetails: JSONObject? = null,
        val usage: AgentTokenUsage? = null,
    )

    /**
     * Anthropic 不返回 total_tokens；本次请求实际占用的上下文是未缓存输入与缓存读写之和，
     * 自动压缩与输入框用量都以它为准。
     */
    private fun parseUsage(usage: JSONObject?): AgentTokenUsage? {
        usage ?: return null
        val input = usage.firstInt("input_tokens")
        val cacheRead = usage.firstInt("cache_read_input_tokens")
        val cacheWrite = usage.firstInt("cache_creation_input_tokens")
        return AgentTokenUsage(
            contextTokens = input?.let { it + (cacheRead ?: 0) + (cacheWrite ?: 0) },
            inputTokens = input,
            outputTokens = usage.firstInt("output_tokens"),
            reasoningTokens = usage.firstInt("thinking_output_tokens")
                ?: usage.optJSONObject("output_tokens_details")?.firstInt("thinking_tokens"),
            cachedTokens = cacheRead,
            cacheWriteTokens = cacheWrite,
        ).takeUnless { it.isEmpty }
    }

    /**
     * message_start 给出输入用量，message_delta 给出累计输出，部分兼容端点只在 delta 中补发部分字段；
     * 后到的非空字段覆盖先到的，避免输出用量把输入与上下文占用清空。
     */
    private fun AgentTokenUsage.mergedWith(later: AgentTokenUsage) = AgentTokenUsage(
        contextTokens = later.contextTokens ?: contextTokens,
        inputTokens = later.inputTokens ?: inputTokens,
        outputTokens = later.outputTokens ?: outputTokens,
        reasoningTokens = later.reasoningTokens ?: reasoningTokens,
        cachedTokens = later.cachedTokens ?: cachedTokens,
        cacheWriteTokens = later.cacheWriteTokens ?: cacheWriteTokens,
    )

    private fun parseJsonObject(raw: String): JSONObject =
        runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())

    private fun JSONObject.firstInt(vararg keys: String): Int? {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            when (val raw = opt(key)) {
                is Number -> return raw.toInt()
                is String -> raw.toIntOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun AgentTokenUsage.toJson(): JSONObject =
        JSONObject().also { json ->
            inputTokens?.let { json.put("input_tokens", it) }
            outputTokens?.let { json.put("output_tokens", it) }
            reasoningTokens?.let { json.put("reasoning_tokens", it) }
            cachedTokens?.let { json.put("cached_tokens", it) }
            cacheWriteTokens?.let { json.put("cache_write_tokens", it) }
        }
}

/** 只在当前 Agent run 的工具回合保留 Anthropic 签名块；稳定会话 DTO 不序列化该字段。 */
internal object AnthropicEphemeralState {
    private const val CONTENT_BLOCKS_KEY = "_eta_anthropic_content_blocks"

    fun contentBlocks(message: JSONObject): JSONArray? = message.optJSONArray(CONTENT_BLOCKS_KEY)

    fun attachContentBlocks(message: JSONObject, blocks: JSONArray) {
        message.put(CONTENT_BLOCKS_KEY, JSONArray(blocks.toString()))
    }

    fun copyContentBlocks(source: JSONObject, target: JSONObject) {
        contentBlocks(source)?.let { attachContentBlocks(target, it) }
    }

    fun hasPendingToolResponse(messages: JSONArray): Boolean {
        for (index in messages.length() - 1 downTo 0) {
            val message = messages.optJSONObject(index) ?: continue
            if (message.optString("role") == "assistant") {
                return contentBlocks(message) != null &&
                    AgentConversationCodec.parseToolCalls(message).isNotEmpty()
            }
        }
        return false
    }

    fun withoutContentBlocks(message: JSONObject): JSONObject =
        if (contentBlocks(message) == null) message else JSONObject(message.toString()).apply {
            remove(CONTENT_BLOCKS_KEY)
        }
}
