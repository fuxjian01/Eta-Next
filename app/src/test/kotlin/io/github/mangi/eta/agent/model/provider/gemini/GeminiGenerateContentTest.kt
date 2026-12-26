package io.github.mangi.eta.agent.model.provider.gemini

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.SignedToolContext
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import io.github.mangi.eta.data.provider.GeminiProviderSetting
import io.github.mangi.eta.data.provider.GeminiEndpointMode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * Gemini GenerateContent 与 Vertex 共用流解析，但签名门槛不同（eta 语义）：
 * Vertex 首个工具调用必须带 thoughtSignature；Gemini 2.5/网关无签名工具调用正常放行，
 * 且无签名工具链不锁定上下文压缩，带签名才锁定。
 */
class GeminiGenerateContentTest {
    private fun sseChunk(json: String): String = "data: $json\n\n"

    @Test
    fun requestEncodesDiscreteThinkingLevelBudgetZeroDisableAndSanitizesTemperature() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "系统提示"))
            .put(JSONObject().put("role", "user").put("content", "开始分析"))
        val tools = JSONArray().put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "lookup")
                        .put("description", "查询")
                        .put("parameters", JSONObject().put("type", "object")),
                ),
        )

        // Gemini 3/4 使用离散 thinkingLevel。
        val gemini4Caps = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-4-argon"))
        val gemini4Body = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-4-argon").copy(
                reasoningCapabilities = gemini4Caps,
                reasoningEffort = ReasoningEffort.HIGH,
                maxOutputTokens = 65_536,
            ),
            messages = messages,
            tools = tools,
        )
        val gemini4Gen = gemini4Body.getJSONObject("generationConfig")
        assertEquals(65_536, gemini4Gen.getInt("maxOutputTokens"))
        val gemini4Thinking = gemini4Gen.getJSONObject("thinkingConfig")
        assertTrue(gemini4Thinking.getBoolean("includeThoughts"))
        assertEquals("HIGH", gemini4Thinking.getString("thinkingLevel"))
        assertFalse(gemini4Thinking.has("thinkingBudget"))

        // 不带 4 的 Gemini Helium 以及未来任意新命名模型默认走离散 thinkingLevel（仅旧代 1.x/2.x 走 thinkingBudget）。
        val heliumCaps = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-helium"))
        val heliumBody = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-helium").copy(
                reasoningCapabilities = heliumCaps,
                reasoningEffort = ReasoningEffort.MINIMAL,
            ),
            messages = messages,
            tools = tools,
        )
        val heliumThinking = heliumBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(heliumThinking.getBoolean("includeThoughts"))
        assertEquals("MINIMAL", heliumThinking.getString("thinkingLevel"))
        assertFalse(heliumThinking.has("thinkingBudget"))

        val futureBody = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-lithium").copy(
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH,
            ),
            messages = messages,
            tools = tools,
        )
        val futureThinking = futureBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(futureThinking.getBoolean("includeThoughts"))
        assertEquals("HIGH", futureThinking.getString("thinkingLevel"))
        assertFalse(futureThinking.has("thinkingBudget"))

        // Gemini 2.5 Flash 支持通过 thinkingBudget 编码推理强度，并在关闭时发送 thinkingBudget = 0。
        val flashCaps = GeminiModelCapabilities.resolveGenerateContentReasoning(catalogModel("gemini-2.5-flash"))
        val flashActive = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-2.5-flash").copy(
                reasoningCapabilities = flashCaps,
                reasoningEffort = ReasoningEffort.MEDIUM,
            ),
            messages = messages,
            tools = tools,
        )
        val flashThinking = flashActive.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertTrue(flashThinking.getBoolean("includeThoughts"))
        assertEquals(8_192, flashThinking.getInt("thinkingBudget"))
        assertFalse(flashThinking.has("thinkingLevel"))

        val flashDisabled = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-2.5-flash").copy(
                reasoningCapabilities = flashCaps,
                thinkingEnabled = false,
                reasoningEffort = ReasoningEffort.OFF,
            ),
            messages = messages,
            tools = tools,
        )
        val disabledThinking = flashDisabled.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals(0, disabledThinking.getInt("thinkingBudget"))
        assertFalse(disabledThinking.has("includeThoughts"))

        // 非推理模型与 supportsTemperature=false：不注入 thinkingConfig，并清理自定义 temperature。
        val plainBody = GeminiGenerateContentRequest.build(
            config = baseConfig("gemini-2.0-flash").copy(
                thinkingEnabled = false,
                reasoningEffort = ReasoningEffort.OFF,
                reasoningCapabilities = null,
                supportsTemperature = false,
                customBody = listOf(CustomBody("temperature", JsonPrimitive(0.7))),
            ),
            messages = messages,
            tools = tools,
        )
        assertFalse(plainBody.has("temperature"))
        val plainGen = plainBody.optJSONObject("generationConfig")
        assertTrue(plainGen == null || !plainGen.has("thinkingConfig") && !plainGen.has("temperature"))
    }

    @Test
    fun unsignedToolCallPassesForGenerateContentButNotVertex() {
        val unsignedSse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"先查一下"},{"functionCall":{"id":"call-u1","name":"lookup","args":{"q":"eta"}}}]},"finishReason":"STOP"}]}""",
        )
        val assistant = VertexGenerateContentStream(
            onEvent = {},
            requireFirstToolSignature = false,
        ).read(unsignedSse.byteInputStream(), AgentRunController())
        assertEquals("先查一下", assistant.getString("reasoning_content"))
        assertEquals("lookup", AgentConversationCodec.parseToolCalls(assistant).single().name)
        assertFalse(
            SignedToolContext.hasPendingResponse(
                JSONArray()
                    .put(JSONObject().put("role", "user").put("content", "查"))
                    .put(assistant),
            ),
        )

        val failure = assertThrows(AgentModelFailure::class.java) {
            VertexGenerateContentStream(onEvent = {})
                .read(unsignedSse.byteInputStream(), AgentRunController())
        }
        assertEquals("GEMINI_INVALID_TOOL_CALL", failure.code)
    }

    @Test
    fun signedToolCallLocksSignedToolChain() {
        val signedSse = sseChunk(
            """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"call-s1","name":"lookup","args":{"q":"eta"}},"thoughtSignature":"sig-g4"}]},"finishReason":"STOP"}]}""",
        )
        val assistant = VertexGenerateContentStream(
            onEvent = {},
            requireFirstToolSignature = false,
        ).read(signedSse.byteInputStream(), AgentRunController())
        assertTrue(
            SignedToolContext.hasPendingResponse(
                JSONArray()
                    .put(JSONObject().put("role", "user").put("content", "查"))
                    .put(assistant),
            ),
        )
    }

    private fun catalogModel(modelId: String): Model = Model(
        id = modelId,
        modelId = modelId,
        displayName = modelId,
    )

    private fun baseConfig(model: String) = AgentModelClient.ModelConfig(
        providerId = "gemini-gen-test",
        providerName = "Gemini GenerateContent",
        providerType = ProviderTypes.GEMINI,
        geminiEndpointMode = GeminiEndpointMode.GENERATE_CONTENT,
        baseUrl = GeminiProviderSetting.DEFAULT_BASE_URL,
        apiKey = "AIza-fixture",
        model = model,
        systemPrompt = "",
        thinkingEnabled = true,
        reasoningEffort = ReasoningEffort.DEFAULT,
    )
}
