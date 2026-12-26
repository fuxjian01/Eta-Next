package io.github.mangi.eta.agent.model.provider.openai

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import kotlinx.serialization.json.JsonPrimitive
import io.github.mangi.eta.agent.runtime.AgentRunController
import java.io.OutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose

class OpenAiChatCompletionsProviderTest {
    @Test
    fun thinkingStreamsBeforeDoneAndClosesBeforeTheUsageTail() {
        val firstDelta = CountDownLatch(1)
        val textEnded = CountDownLatch(1)
        val endedBeforeTail = AtomicBoolean(false)
        withSseServer(
            body = "",
            writeBody = { output ->
                output.write(sseChunk(JSONObject().put("reasoning_content", "先分析，")).toByteArray())
                output.flush()
                check(firstDelta.await(5, TimeUnit.SECONDS))
                output.write(sseChunk(
                    JSONObject().put("reasoning_content", "再回答。").put("content", "最终答案"),
                    finishReason = "stop",
                ).toByteArray())
                output.flush()
                endedBeforeTail.set(textEnded.await(5, TimeUnit.SECONDS))
                check(endedBeforeTail.get())
                output.write((usageChunk(JSONObject().put("total_tokens", 18)) + "data: [DONE]\n\n").toByteArray())
            },
        ) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(providerRequest(baseUrl), AgentRunController()) { event ->
                events += event
                if (event is ProviderEvent.BlockDelta && event.kind == AssistantBlockKind.THINKING) {
                    firstDelta.countDown()
                }
                if (event is ProviderEvent.BlockEnd && event.kind == AssistantBlockKind.TEXT) {
                    textEnded.countDown()
                }
            }

            assertEquals("先分析，再回答。", response.assistantMessage.getString("reasoning_content"))
            assertTrue(endedBeforeTail.get())
            assertEquals("最终答案", response.assistantMessage.getString("content"))
            assertEquals(listOf("先分析，", "再回答。"), events.filterIsInstance<ProviderEvent.BlockDelta>()
                .filter { it.kind == AssistantBlockKind.THINKING }.map { it.delta })
            assertEquals(listOf(AssistantBlockKind.THINKING, AssistantBlockKind.TEXT),
                events.filterIsInstance<ProviderEvent.BlockEnd>().map { it.kind })
            assertEquals(18, events.filterIsInstance<ProviderEvent.Usage>().single().usage.contextTokens)
        }
    }

    @Test
    fun reasoningAliasesAndStructuredDetailsDisplayOnceWithoutOpaqueFields() {
        val body = buildString {
            append(sseChunk(JSONObject().put("reasoning_content", "第一段")
                .put("reasoning", "第一段").put("reasoning_details", JSONArray().put(
                    JSONObject().put("type", "reasoning.text").put("text", "第一段"),
                ))))
            append(sseChunk(JSONObject().put("reasoning_content", JSONObject.NULL).put("reasoning", "第二段")))
            append(sseChunk(JSONObject().put("reasoning_content", "").put("reasoning", JSONObject.NULL)
                .put("reasoning_details", JSONArray()
                    .put(JSONObject().put("type", "reasoning.text").put("text", "第三段").put("signature", "opaque-signature"))
                    .put(JSONObject().put("type", "reasoning.encrypted").put("data", "opaque-data"))
                    .put(JSONObject().put("type", "reasoning.summary").put("summary", "摘要")))))
            append(sseChunk(JSONObject().put("content", "答案"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }
        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)

            assertEquals("第一段第二段第三段摘要", response.assistantMessage.getString("reasoning_content"))
            assertEquals(listOf("第一段", "第二段", "第三段摘要"), events.filterIsInstance<ProviderEvent.BlockDelta>()
                .filter { it.kind == AssistantBlockKind.THINKING }.map { it.delta })
            assertEquals("第一段第二段第三段摘要", events.filterIsInstance<ProviderEvent.BlockEnd>()
                .single { it.kind == AssistantBlockKind.THINKING }.content)
        }
    }

    @Test
    fun multilineDataFramesPreserveThinkingAndText() {
        val payload = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject()
            .put("reasoning_content", "分析\n继续").put("content", "答案")))).toString(2)
        val body = ": keepalive\r\n\r\n" +
            payload.lines().joinToString("\r\n") { "data: $it" } + "\r\n\r\ndata: [DONE]\r\n\r\n"
        withSseServer(body) { baseUrl ->
            val response = OpenAiChatCompletionsProvider.complete(providerRequest(baseUrl), AgentRunController())
            assertEquals("分析\n继续", response.assistantMessage.getString("reasoning_content"))
            assertEquals("答案", response.assistantMessage.getString("content"))
        }
    }

    @Test
    fun completeParsesTextDeltasWithDoneSentinel() {
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "Hel")))
            append(sseChunk(JSONObject().put("content", "lo"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl),
                runController = AgentRunController(),
                onEvent = events::add
            )

            assertEquals("Hello", response.assistantMessage.getString("content"))
            assertEquals(
                "Hello",
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.TEXT }
                    .joinToString("") { it.delta }
            )
        }
    }

    @Test
    fun completeSplitsVisibleBlocksWhenDeltaTypeChanges() {
        val body = buildString {
            append(sseChunk(JSONObject().put("reasoning_content", "先分析")))
            append(sseChunk(JSONObject().put("content", "先说明")))
            append(sseChunk(JSONObject().put("reasoning_content", "再确认")))
            append(sseChunk(JSONObject().put("content", "最终回答"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl),
                runController = AgentRunController(),
                onEvent = events::add,
            )

            assertEquals(
                listOf(
                    "start:THINKING:0",
                    "delta:THINKING:0:先分析",
                    "end:THINKING:0",
                    "start:TEXT:1",
                    "delta:TEXT:1:先说明",
                    "end:TEXT:1",
                    "start:THINKING:2",
                    "delta:THINKING:2:再确认",
                    "end:THINKING:2",
                    "start:TEXT:3",
                    "delta:TEXT:3:最终回答",
                    "end:TEXT:3",
                ),
                events.mapNotNull { event ->
                    when (event) {
                        is ProviderEvent.BlockStart -> "start:${event.kind}:${event.index}"
                        is ProviderEvent.BlockDelta -> "delta:${event.kind}:${event.index}:${event.delta}"
                        is ProviderEvent.BlockEnd -> "end:${event.kind}:${event.index}"
                        else -> null
                    }
                },
            )
        }
    }

    @Test
    fun completeAcceptsFinishReasonWhenServerClosesWithoutDone() {
        val usage = JSONObject()
            .put("prompt_tokens", 10)
            .put("completion_tokens", 2)
            .put("total_tokens", 12)
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "完成")))
            append(sseChunk(null, finishReason = "stop"))
            append(usageChunk(usage))
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl),
                runController = AgentRunController(),
                onEvent = events::add
            )

            assertEquals("完成", response.assistantMessage.getString("content"))
            assertEquals(
                12,
                events.filterIsInstance<ProviderEvent.Usage>().single().usage.contextTokens
            )
        }
    }

    @Test
    fun completeRejectsOpenRouterMidStreamError() {
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "部分内容")))
            append(
                sseErrorChunk(
                    code = 502,
                    message = "Provider disconnected unexpectedly",
                    errorType = "provider_unavailable",
                )
            )
        }

        withSseServer(body) { baseUrl ->
            val thrown = runCatching {
                OpenAiChatCompletionsProvider.complete(
                    request = providerRequest(baseUrl) {
                        it.copy(providerSourceType = "openrouter")
                    },
                    runController = AgentRunController()
                )
            }.exceptionOrNull()

            assertNotNull(thrown)
            assertTrue(thrown is IllegalStateException)
            assertTrue(thrown?.message.orEmpty().contains("Provider disconnected unexpectedly"))
            assertTrue(thrown?.message.orEmpty().contains("provider_unavailable"))
        }
    }

    @Test
    fun completeDoesNotRequestDeprecatedOpenRouterUsageOption() {
        val requestBody = AtomicReference<String>()
        val body = buildString {
            append(": OPENROUTER PROCESSING\n\n")
            append(sseChunk(JSONObject().put("content", "ok"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }

        withSseServer(body, onRequest = { requestBody.set(it) }) { baseUrl ->
            OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl) {
                    it.copy(providerSourceType = "openrouter")
                },
                runController = AgentRunController(),
            )

            assertTrue(!JSONObject(requestBody.get()).has("stream_options"))
        }
    }

    @Test
    fun requestMergesSystemMessagesAtTheBeginningForStrictChatTemplates() {
        val requestBody = AtomicReference<String>()
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "ok"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }

        withSseServer(body, onRequest = requestBody::set) { baseUrl ->
            val request = providerRequest(baseUrl).copy(
                messages = JSONArray()
                    .put(JSONObject().put("role", "system").put("content", "基础约束"))
                    .put(JSONObject().put("role", "user").put("content", "旧问题"))
                    .put(JSONObject().put("role", "system").put("content", "动态上下文"))
                    .put(JSONObject().put("role", "assistant").put("content", "旧回答"))
                    .put(JSONObject().put("role", "user").put("content", "当前问题")),
            )

            OpenAiChatCompletionsProvider.complete(request, AgentRunController())
        }

        val sent = JSONObject(requestBody.get()).getJSONArray("messages")
        assertEquals(listOf("system", "user", "assistant", "user"), sent.roles())
        assertEquals("基础约束\n\n动态上下文", sent.getJSONObject(0).getString("content"))
    }

    @Test
    fun completeAccumulatesChunkedToolCalls() {
        val body = buildString {
            append(sseChunk(JSONObject().put("reasoning_content", "需要调用工具。")))
            append(
                sseChunk(
                    JSONObject().put(
                        "tool_calls",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("id", "call_1")
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "term")
                                        .put("arguments", "{\"a\"")
                                )
                        )
                    )
                )
            )
            append(
                sseChunk(
                    JSONObject().put(
                        "tool_calls",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "inal")
                                        .put("arguments", ":1}")
                                )
                        )
                    ),
                    finishReason = "tool_calls"
                )
            )
            append("data: [DONE]\n\n")
        }

        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl),
                runController = AgentRunController(),
                onEvent = events::add
            )

            val toolCall = response.assistantMessage
                .getJSONArray("tool_calls")
                .getJSONObject(0)
            assertEquals("call_1", toolCall.getString("id"))
            assertEquals("terminal", toolCall.getJSONObject("function").getString("name"))
            assertEquals("{\"a\":1}", toolCall.getJSONObject("function").getString("arguments"))
            assertEquals("需要调用工具。", response.assistantMessage.getString("reasoning_content"))
            assertEquals(
                "需要调用工具。",
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.THINKING }
                    .joinToString("") { it.delta }
            )
            assertEquals(2, events.filterIsInstance<ProviderEvent.BlockDelta>().count { it.kind == AssistantBlockKind.TOOL_CALL })
        }
    }

    @Test
    fun completeParsesReasoningUsageAndMergesExtraBody() {
        val usage = JSONObject()
            .put("prompt_tokens", 10)
            .put("completion_tokens", 8)
            .put("total_tokens", 18)
            .put(
                "completion_tokens_details",
                JSONObject().put("reasoning_tokens", 5)
            )
            .put(
                "prompt_tokens_details",
                JSONObject().put("cached_tokens", 3)
            )
        val body = buildString {
            append(sseChunk(JSONObject().put("reasoning_content", "先分析")))
            append(sseChunk(JSONObject().put("content", "结果"), finishReason = "stop"))
            append(usageChunk(usage))
            append("data: [DONE]\n\n")
        }

        val requestBody = AtomicReference<String>()
        withSseServer(body, onRequest = { requestBody.set(it) }) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(
                request = providerRequest(
                    baseUrl = baseUrl,
                    configTransform = {
                        it.copy(
                            thinkingEnabled = true,
                            extraBodyJson = """{"enable_thinking":false,"thinking_budget":50}"""
                        )
                    }
                ),
                runController = AgentRunController(),
                onEvent = events::add
            )

            assertEquals("结果", response.assistantMessage.getString("content"))
            assertEquals("先分析", response.assistantMessage.getString("reasoning_content"))
            val parsedUsage = events.filterIsInstance<ProviderEvent.Usage>().single().usage
            assertEquals(18, parsedUsage.contextTokens)
            assertEquals(10, parsedUsage.inputTokens)
            assertEquals(8, parsedUsage.outputTokens)
            assertEquals(5, parsedUsage.reasoningTokens)
            assertEquals(3, parsedUsage.cachedTokens)

            val request = JSONObject(requestBody.get())
            assertEquals(false, request.getBoolean("enable_thinking"))
            assertEquals(50, request.getInt("thinking_budget"))
            assertTrue(
                request.getJSONObject("stream_options").getBoolean("include_usage")
            )
        }
    }

    @Test
    fun completeRejectsStreamThatEndsBeforeDone() {
        val body = sseChunk(JSONObject().put("content", "partial"))

        withSseServer(body) { baseUrl ->
            val thrown = runCatching {
                OpenAiChatCompletionsProvider.complete(
                    request = providerRequest(baseUrl),
                    runController = AgentRunController()
                )
            }.exceptionOrNull()

            assertNotNull(thrown)
            assertTrue(thrown is IllegalStateException)
            assertTrue(thrown?.message.orEmpty().contains("未正常结束"))
        }
    }

    @Test
    fun completeBuildsDeepSeekThinkingRequest() {
        val requestBody = AtomicReference<String>()
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "ok"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }

        withSseServer(body, onRequest = { requestBody.set(it) }) { baseUrl ->
            OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl) {
                    it.copy(
                        providerSourceType = "deepseek",
                        model = "deepseek-v4-pro",
                        thinkingEnabled = true,
                        reasoningEffort = io.github.mangi.eta.data.model.ReasoningEffort.HIGH,
                    )
                },
                runController = AgentRunController(),
            )

            val request = JSONObject(requestBody.get())
            assertEquals("enabled", request.getJSONObject("thinking").getString("type"))
            assertEquals("high", request.getString("reasoning_effort"))
        }
    }

    @Test
    fun completeBuildsKimiPreservedThinkingRequest() {
        val requestBody = AtomicReference<String>()
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "ok"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }

        withSseServer(body, onRequest = { requestBody.set(it) }) { baseUrl ->
            OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl) {
                    it.copy(
                        providerSourceType = "moonshot",
                        model = "kimi-k2.6",
                        thinkingEnabled = true,
                    )
                },
                runController = AgentRunController(),
            )

            val thinking = JSONObject(requestBody.get()).getJSONObject("thinking")
            assertEquals("enabled", thinking.getString("type"))
            assertEquals("all", thinking.getString("keep"))
        }
    }

    @Test
    fun parseUsageCapturesDeepSeekCacheMissAndCacheWriteTokens() {
        val usage = JSONObject()
            .put("prompt_cache_hit_tokens", 9_000)
            .put("prompt_cache_miss_tokens", 1_000)
            .put("cache_creation_input_tokens", 250)
            .put("completion_tokens", 120)
        val body = buildString {
            append(sseChunk(JSONObject().put("content", "ok"), finishReason = "stop"))
            append(usageChunk(usage))
            append("data: [DONE]\n\n")
        }
        withSseServer(body) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            OpenAiChatCompletionsProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
            val parsed = events.filterIsInstance<ProviderEvent.Usage>().single().usage
            assertEquals(10_000, parsed.inputTokens)
            assertEquals(9_000, parsed.cachedTokens)
            assertEquals(250, parsed.cacheWriteTokens)
            assertEquals(120, parsed.outputTokens)
        }
    }

    @Test
    fun openRouterAnthropicCompactionCacheBreakpointSkipsTrailingPrompt() {
        // OpenRouter Anthropic 路由发起 COMPACTION 时，断点落在历史末条，不给一次性压缩指令写入 cache_control。
        val request = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "openrouter",
                baseUrl = "https://openrouter.ai/api/v1",
                apiKey = "fixture",
                model = "anthropic/claude-sonnet-5",
                systemPrompt = "系统指令",
            ),
            messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", "系统指令"))
                .put(JSONObject().put("role", "user").put("content", "分析代码"))
                .put(JSONObject().put("role", "assistant").put("content", "分析完成"))
                .put(
                    JSONObject().put("role", "user").put("content", "请生成摘要")
                        .put("_eta_compaction_prompt", true),
                ),
            tools = JSONArray().put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject().put("name", "read_file")
                        .put("parameters", JSONObject().put("type", "object")),
                ),
            ),
            purpose = ProviderRequestPurpose.COMPACTION,
        )
        val messages = request.getJSONArray("messages")
        val historyAssistantContent = messages.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("ephemeral", historyAssistantContent.getJSONObject("cache_control").getString("type"))
        assertTrue(messages.getJSONObject(3).opt("content") is String)
    }

    @Test
    fun openRouterAnthropicChatCacheBreakpointsCoverSystemToolsAndHistory() {
        val openRouterClaude = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "openrouter",
                baseUrl = "https://openrouter.ai/api/v1",
                apiKey = "fixture",
                model = "anthropic/claude-sonnet-5",
                systemPrompt = "系统指令",
            ),
            messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", "系统指令"))
                .put(JSONObject().put("role", "user").put("content", "分析代码")),
            tools = JSONArray().put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject().put("name", "read_file")
                        .put("parameters", JSONObject().put("type", "object")),
                ),
            ),
        )
        val orMessages = openRouterClaude.getJSONArray("messages")
        assertEquals(
            "ephemeral",
            orMessages.getJSONObject(0).getJSONArray("content").getJSONObject(0)
                .getJSONObject("cache_control").getString("type"),
        )
        assertEquals(
            "ephemeral",
            orMessages.getJSONObject(1).getJSONArray("content").getJSONObject(0)
                .getJSONObject("cache_control").getString("type"),
        )
        assertEquals(
            "ephemeral",
            openRouterClaude.getJSONArray("tools").getJSONObject(0)
                .getJSONObject("cache_control").getString("type"),
        )
    }

    @Test
    fun mistralOmitsStreamOptionsAndExtraReasoningFieldsAndNormalizesToolCallIds() {
        val persistedAssistant = JSONObject().put("role", "assistant").put("content", "第一轮回答")
            .put("reasoning_content", "仅用于历史展示的旧思考")
            .put(
                "tool_calls",
                JSONArray().put(
                    JSONObject().put("id", "call_openai_long_1").put("type", "function")
                        .put("function", JSONObject().put("name", "lookup").put("arguments", "{}")),
                ),
            )
        val foreignAssistant = JSONObject().put("role", "assistant").put("content", "其他模型回答")
            .put("reasoning_content", "其他模型的思考")
            .put("_eta_chat_reasoning_field", "reasoning_content")
            .put("_eta_chat_origin_source", "deepseek")
            .put("_eta_chat_origin_model", "deepseek-reasoner")

        val request = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "custom",
                baseUrl = "https://api.mistral.ai/v1",
                apiKey = "test-key",
                model = "mistral-large-latest",
                systemPrompt = "系统约束",
            ),
            messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", "系统约束"))
                .put(JSONObject().put("role", "user").put("content", "第一轮"))
                .put(persistedAssistant)
                .put(JSONObject().put("role", "tool").put("tool_call_id", "call_openai_long_1").put("content", "{\"ok\":true}"))
                .put(foreignAssistant)
                .put(JSONObject().put("role", "user").put("content", "第二轮")),
            tools = JSONArray(),
        )

        assertTrue(!request.has("stream_options"))
        val sentMessages = request.getJSONArray("messages")
        val firstAssistant = sentMessages.getJSONObject(2)
        val toolMessage = sentMessages.getJSONObject(3)
        val secondAssistant = sentMessages.getJSONObject(4)
        for (assistantJson in listOf(firstAssistant, secondAssistant)) {
            assertTrue(!assistantJson.has("reasoning_content"))
            assertTrue(!assistantJson.has("reasoning"))
            assertTrue(!assistantJson.has("reasoning_details"))
        }
        val normalizedId = firstAssistant.getJSONArray("tool_calls").getJSONObject(0).getString("id")
        assertTrue(Regex("^[a-zA-Z0-9]{9}$").matches(normalizedId))
        assertEquals(normalizedId, toolMessage.getString("tool_call_id"))
    }

    @Test
    fun structuredContentThinkingChunksStreamAndReplayNativelyWithoutReasoningContent() {
        val body = buildString {
            append(
                sseChunk(
                    JSONObject().put(
                        "content",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "thinking")
                                .put("thinking", JSONArray().put(JSONObject().put("type", "text").put("text", "先分析，"))),
                        ),
                    ),
                ),
            )
            append(
                sseChunk(
                    JSONObject().put(
                        "content",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("type", "thinking")
                                    .put("thinking", JSONArray().put(JSONObject().put("type", "text").put("text", "再调用工具"))),
                            )
                            .put(JSONObject().put("type", "text").put("text", "马上查询")),
                    ),
                ),
            )
            append(
                sseChunk(
                    JSONObject().put(
                        "tool_calls",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("id", "AbC123xYz")
                                .put("type", "function")
                                .put("function", JSONObject().put("name", "lookup").put("arguments", "{}")),
                        ),
                    ),
                    finishReason = "tool_calls",
                ),
            )
            append("data: [DONE]\n\n")
        }

        lateinit var assistant: JSONObject
        withSseServer(body) { baseUrl ->
            assistant = OpenAiChatCompletionsProvider.complete(
                request = providerRequest(baseUrl) {
                    it.copy(providerSourceType = "mistral", model = "magistral-medium-latest")
                },
                runController = AgentRunController(),
            ).assistantMessage
        }

        assertEquals("先分析，再调用工具", assistant.getString("reasoning_content"))
        assertEquals("马上查询", assistant.getString("content"))
        assertEquals(true, assistant.getBoolean("_eta_chat_content_thinking_chunks"))

        val sameOriginFollowUp = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "mistral",
                baseUrl = "https://api.mistral.ai/v1",
                apiKey = "test-key",
                model = "magistral-medium-latest",
                systemPrompt = "",
            ),
            messages = JSONArray()
                .put(JSONObject().put("role", "user").put("content", "查一下"))
                .put(assistant)
                .put(JSONObject().put("role", "tool").put("tool_call_id", "AbC123xYz").put("content", "{\"ok\":true}")),
            tools = JSONArray(),
        )
        val replayedAssistant = sameOriginFollowUp.getJSONArray("messages").getJSONObject(1)
        assertTrue(!replayedAssistant.has("reasoning_content"))
        val contentParts = replayedAssistant.getJSONArray("content")
        assertEquals(2, contentParts.length())
        assertEquals("thinking", contentParts.getJSONObject(0).getString("type"))
        assertEquals(
            "先分析，再调用工具",
            contentParts.getJSONObject(0).getJSONArray("thinking").getJSONObject(0).getString("text"),
        )
        assertEquals("text", contentParts.getJSONObject(1).getString("type"))
        assertEquals("马上查询", contentParts.getJSONObject(1).getString("text"))

        val crossOriginFollowUp = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "openai",
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                model = "gpt-5.4",
                systemPrompt = "",
            ),
            messages = JSONArray()
                .put(JSONObject().put("role", "user").put("content", "查一下"))
                .put(assistant)
                .put(JSONObject().put("role", "tool").put("tool_call_id", "AbC123xYz").put("content", "{\"ok\":true}")),
            tools = JSONArray(),
        )
        val strippedAssistant = crossOriginFollowUp.getJSONArray("messages").getJSONObject(1)
        assertEquals("马上查询", strippedAssistant.getString("content"))
        assertTrue(!strippedAssistant.has("reasoning_content"))
    }

    @Test
    fun chatCompletionsNormalizesShorthandRootOneOfToolSchemasForRelays() {
        val rawSchema = JSONObject(
            """{
                "type":"object",
                "properties":{
                    "url":{"type":"string"},
                    "document_id":{"type":"string"}
                },
                "oneOf":[{"required":["url"]},{"required":["document_id"]}],
                "additionalProperties":false
            }""",
        )
        val tool = JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", "mcp_fetch")
                    .put("description", "外部工具")
                    .put("parameters", rawSchema),
            )

        val request = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "custom",
                baseUrl = "https://relay.example.test/v1",
                apiKey = "test-key",
                model = "grok-4.7",
                systemPrompt = "",
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "读取网页")),
            tools = JSONArray().put(tool),
        )

        val sentParameters = request.getJSONArray("tools")
            .getJSONObject(0)
            .getJSONObject("function")
            .getJSONObject("parameters")
        val branches = sentParameters.getJSONArray("oneOf")
        assertEquals(2, branches.length())
        for (index in 0 until branches.length()) {
            val branch = branches.getJSONObject(index)
            assertEquals("object", branch.getString("type"))
            assertEquals(false, branch.getBoolean("additionalProperties"))
            assertTrue(branch.getJSONObject("properties").has("url"))
            assertTrue(branch.getJSONObject("properties").has("document_id"))
        }
        assertTrue(!rawSchema.getJSONArray("oneOf").getJSONObject(0).has("type"))
    }

    @Test
    fun chatCompletionsProtectsCoreFieldsWhileInjectingCustomThinkingOnDefaultEffort() {
        val request = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "custom",
                baseUrl = "https://relay.example.test/v1",
                apiKey = "test-key",
                model = "deepseek-v4.1-flash",
                systemPrompt = "",
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.DEFAULT,
                reasoningCapabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH),
                    canDisable = true,
                ),
                customBody = listOf(
                    CustomBody("model", JsonPrimitive("hijacked")),
                    CustomBody("stream", JsonPrimitive(false)),
                    CustomBody("messages", JsonPrimitive("broken")),
                    CustomBody("tools", JsonPrimitive("broken")),
                    CustomBody("tool_choice", JsonPrimitive("none")),
                    CustomBody("stream_options", JsonPrimitive("broken")),
                    CustomBody("temperature", JsonPrimitive(0.3)),
                    CustomBody(
                        "thinking",
                        kotlinx.serialization.json.JsonObject(mapOf("type" to JsonPrimitive("enabled"))),
                    ),
                ),
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "你好")),
            tools = JSONArray().put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject().put("name", "lookup").put("description", "查询")
                        .put("parameters", JSONObject().put("type", "object")),
                ),
            ),
        )

        assertEquals("deepseek-v4.1-flash", request.getString("model"))
        assertEquals(true, request.getBoolean("stream"))
        assertEquals(1, request.getJSONArray("messages").length())
        assertEquals(1, request.getJSONArray("tools").length())
        assertEquals("auto", request.getString("tool_choice"))
        assertEquals(true, request.getJSONObject("stream_options").getBoolean("include_usage"))
        assertEquals(0.3, request.getDouble("temperature"), 0.0001)
        assertEquals("enabled", request.getJSONObject("thinking").getString("type"))
    }

    @Test
    fun chatCompletionsSelectsDialectMaxTokensFieldClampsToContextAndRespectsCustomBody() {
        val officialOpenAi = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "openai",
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                model = "gpt-5.4",
                systemPrompt = "",
                contextWindow = 128_000,
                maxOutputTokens = 32_768,
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "你好")),
            tools = JSONArray(),
        )
        assertEquals(32_768, officialOpenAi.getInt("max_completion_tokens"))
        assertTrue(!officialOpenAi.has("max_tokens"))

        val deepSeek = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "deepseek",
                baseUrl = "https://api.deepseek.com",
                apiKey = "test-key",
                model = "deepseek-chat",
                systemPrompt = "",
                contextWindow = 10_000,
                maxOutputTokens = 10_000,
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "a".repeat(24_000))),
            tools = JSONArray(),
        )
        assertTrue(!deepSeek.has("max_completion_tokens"))
        assertTrue(deepSeek.getInt("max_tokens") in 1_024 until 5_000)

        val customOverride = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "openai",
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                model = "gpt-5.4",
                systemPrompt = "",
                maxOutputTokens = 32_768,
                customBody = listOf(CustomBody("max_completion_tokens", JsonPrimitive(4_096))),
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "你好")),
            tools = JSONArray(),
        )
        assertEquals(4_096, customOverride.getInt("max_completion_tokens"))

        val unset = OpenAiChatCompletionsProvider.buildRequestJson(
            config = AgentModelClient.ModelConfig(
                providerSourceType = "custom",
                baseUrl = "https://relay.example.test/v1",
                apiKey = "test-key",
                model = "custom-model",
                systemPrompt = "",
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "你好")),
            tools = JSONArray(),
        )
        assertTrue(!unset.has("max_tokens"))
        assertTrue(!unset.has("max_completion_tokens"))
    }

    private fun providerRequest(
        baseUrl: String,
        configTransform: (AgentModelClient.ModelConfig) -> AgentModelClient.ModelConfig = { it }
    ): ProviderRequest =
        ProviderRequest(
            config = configTransform(
                AgentModelClient.ModelConfig(
                    providerSourceType = "custom",
                    baseUrl = baseUrl,
                    apiKey = "test-key",
                    model = "test-model",
                    systemPrompt = "",
                    terminalTools = true
                )
            ),
            messages = JSONArray().put(JSONObject().put("role", "user").put("content", "hi")),
            tools = JSONArray()
        )

    @Test
    fun ignoresWhitespaceOnlyReasoningWithoutEatingInternalWhitespace() {
        val blankOnly = buildString {
            append(sseChunk(JSONObject().put("reasoning_content", " ")))
            append(sseChunk(JSONObject().put("content", "正文前段")))
            append(sseChunk(JSONObject().put("reasoning_content", "\n")))
            append(sseChunk(JSONObject().put("content", "正文后段"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }
        withSseServer(blankOnly) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            val response = OpenAiChatCompletionsProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
            assertTrue(events.filterIsInstance<ProviderEvent.BlockStart>().none { it.kind == AssistantBlockKind.THINKING })
            assertEquals(1, events.filterIsInstance<ProviderEvent.BlockStart>().count { it.kind == AssistantBlockKind.TEXT })
            assertTrue(response.assistantMessage.getString("reasoning_content").isEmpty())
            assertEquals("正文前段正文后段", response.assistantMessage.getString("content"))
        }

        val withInternalWhitespace = buildString {
            append(sseChunk(JSONObject().put("reasoning_content", " \n")))
            append(sseChunk(JSONObject().put("reasoning_content", "第一段")))
            append(sseChunk(JSONObject().put("reasoning_content", " ")))
            append(sseChunk(JSONObject().put("reasoning_content", "\n")))
            append(sseChunk(JSONObject().put("reasoning_content", "第二段")))
            append(sseChunk(JSONObject().put("content", "完成"), finishReason = "stop"))
            append("data: [DONE]\n\n")
        }
        withSseServer(withInternalWhitespace) { baseUrl ->
            val events = mutableListOf<ProviderEvent>()
            OpenAiChatCompletionsProvider.complete(providerRequest(baseUrl), AgentRunController(), events::add)
            assertEquals(
                listOf("第一段", " ", "\n", "第二段"),
                events.filterIsInstance<ProviderEvent.BlockDelta>()
                    .filter { it.kind == AssistantBlockKind.THINKING }
                    .map { it.delta },
            )
        }
    }

    private fun sseChunk(delta: JSONObject?, finishReason: String? = null): String {
        val choice = JSONObject()
            .put("delta", delta ?: JSONObject.NULL)
            .put("finish_reason", finishReason ?: JSONObject.NULL)
        return "data: ${JSONObject().put("choices", JSONArray().put(choice))}\n\n"
    }

    private fun usageChunk(usage: JSONObject): String =
        "data: ${JSONObject().put("choices", JSONArray()).put("usage", usage)}\n\n"

    private fun sseErrorChunk(
        code: Int,
        message: String,
        errorType: String,
    ): String =
        "data: ${JSONObject()
            .put("error", JSONObject()
                .put("code", code)
                .put("message", message)
                .put("metadata", JSONObject().put("error_type", errorType)))
            .put("choices", JSONArray().put(
                JSONObject()
                    .put("delta", JSONObject().put("content", ""))
                    .put("finish_reason", "error")
            ))}\n\n"

    private fun withSseServer(
        body: String,
        onRequest: (String) -> Unit = {},
        writeBody: ((OutputStream) -> Unit)? = null,
        block: (String) -> Unit
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor()
        server.executor = executor
        server.createContext("/chat/completions") { exchange ->
            onRequest(exchange.requestBody.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            })
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, if (writeBody == null) bytes.size.toLong() else 0)
            exchange.responseBody.use { output ->
                if (writeBody == null) output.write(bytes) else writeBody(output)
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun JSONArray.roles(): List<String> =
        (0 until length()).map { index -> getJSONObject(index).getString("role") }
}
