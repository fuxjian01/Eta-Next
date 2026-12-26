package io.github.mangi.eta.agent.model.provider.gemini

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.SignedToolContext
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gemini GenerateContent 与 Vertex 共用流解析，但签名门槛不同（eta 语义）：
 * Vertex 首个工具调用必须带 thoughtSignature；Gemini 2.5/网关无签名工具调用正常放行，
 * 且无签名工具链不锁定上下文压缩，带签名才锁定。
 */
class GeminiGenerateContentTest {
    private fun sseChunk(json: String): String = "data: $json\n\n"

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
}
