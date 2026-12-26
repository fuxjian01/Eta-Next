package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.CustomBody
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolCompatCustomBodyTest {
    @Test
    fun customBodyFilterStripsProtectedKeysAndParsesObjects() {
        val sanitized = CustomBodyFilter.sanitize(
            listOf(
                CustomBody("model", JsonPrimitive("evil")),
                CustomBody("temperature", JsonPrimitive(0.5)),
            ),
        )
        assertEquals(listOf("temperature"), sanitized.map { it.key })

        val parsed = CustomBodyFilter.parseJsonObject("""{"top_p":0.9}""")
        assertTrue(parsed is CustomBodyFilter.ParseResult.Valid)
        assertEquals(
            listOf("top_p"),
            (parsed as CustomBodyFilter.ParseResult.Valid).entries.map { it.key },
        )
        assertTrue(
            CustomBodyFilter.parseJsonObject("[1,2]") is CustomBodyFilter.ParseResult.Invalid,
        )
        assertTrue(CustomBodyFilter.isThinkingKey("reasoning-effort"))
    }

    @Test
    fun apiProtocolOverrideNormalization() {
        assertEquals(
            ApiProtocol.GEMINI_GENERATE_CONTENT,
            ApiProtocol.normalizeOverride("gemini_generate_content"),
        )
        assertEquals(null, ApiProtocol.normalizeOverride("gemini_vertex_ai"))
        assertEquals(null, ApiProtocol.normalizeOverride("nonsense"))
    }

    @Test
    fun providerUrlsAvoidDuplicateV1AndBuildGenerateContent() {
        assertEquals(
            "https://api.example.com/v1/messages",
            ProviderUrls.anthropicMessagesUrl("https://api.example.com/v1"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
            ProviderUrls.geminiStreamGenerateContentUrl(
                "https://generativelanguage.googleapis.com",
                "gemini-2.5-flash",
            ),
        )
        assertTrue(ProviderUrls.isValidHttpBaseUrl("https://api.example.com/v1"))
        assertTrue(!ProviderUrls.isValidHttpBaseUrl("ftp://api.example.com"))
    }
}
