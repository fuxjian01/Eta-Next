package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.allApiKeys
import io.github.mangi.eta.data.model.maskApiKey
import io.github.mangi.eta.data.model.normalizeExtraApiKeys
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderKeyRotationTest {

    @Test
    fun normalizeExtraKeysTrimsDedupesAndDropsPrimary() {
        assertEquals(
            listOf("k2", "k3"),
            normalizeExtraApiKeys("k1", listOf(" k2 ", "", "k1", "k2", "k3")),
        )
        assertEquals(8, normalizeExtraApiKeys("k1", (2..20).map { "k$it" }).size)
    }

    @Test
    fun allApiKeysOrdersPrimaryFirstAndSkipsOauth() {
        val provider = OpenAiCompatibleProviderSetting(
            id = "p1", name = "P", baseUrl = "https://example.invalid",
            apiKey = "k1", extraApiKeys = listOf("k2", "k1"),
        )
        assertEquals(listOf("k1", "k2"), provider.allApiKeys)
        assertEquals(
            emptyList<String>(),
            provider.copy(authMode = ProviderAuthModes.OPENAI_CHATGPT).allApiKeys,
        )
        assertEquals("abcd****wxyz", maskApiKey("abcd1234wxyz"))
    }

    @Test
    fun onlyKeyRelatedFailuresRotate() {
        assertTrue(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(401, "")))
        assertTrue(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(402, "")))
        assertTrue(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(403, "")))
        assertTrue(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(429, "")))
        assertTrue(
            ProviderKeyRotation.shouldRotate(
                AgentModelFailure.http(
                    429, """{"error":{"code":"insufficient_quota"}}""",
                ),
            ),
        )
        assertFalse(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(400, "")))
        assertFalse(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(404, "")))
        assertFalse(ProviderKeyRotation.shouldRotate(AgentModelFailure.http(500, "")))
    }

    @Test
    fun invalidPrimaryKeyRotatesToNextAndNotifies() {
        val seenKeys = mutableListOf<String>()
        val events = mutableListOf<AgentEvent>()
        val delays = mutableListOf<Long>()
        val result = complete(
            AgentModelRetry { _, delay -> delays += delay },
            provider { request, _ ->
                seenKeys += request.config.apiKey
                if (request.config.apiKey == "bad-key") {
                    throw AgentModelFailure.http(401, "")
                }
                response()
            },
            onEvent = { events += it },
        )
        assertEquals(listOf("bad-key", "good-key"), seenKeys)
        assertEquals(2, result.round)
        assertTrue(delays.isEmpty())
        val notice = events.filterIsInstance<AgentEvent.ModelRetryScheduled>().single()
        assertEquals(2, notice.keyIndex)
        assertEquals(2, notice.keyCount)
        assertTrue(notice.displayMessage.contains("已自动切换到第 2/2 个 Key"))
    }

    @Test
    fun quotaFailureRotatesBeforeBackoff() {
        val seenKeys = mutableListOf<String>()
        complete(
            AgentModelRetry { _, _ -> },
            provider { request, _ ->
                seenKeys += request.config.apiKey
                if (request.config.apiKey == "bad-key") {
                    throw AgentModelFailure.http(
                        429, """{"error":{"code":"insufficient_quota"}}""",
                    )
                }
                response()
            },
        )
        assertEquals(listOf("bad-key", "good-key"), seenKeys)
    }

    @Test
    fun balanceFailureRotatesToNextKey() {
        val seenKeys = mutableListOf<String>()
        complete(
            AgentModelRetry { _, _ -> },
            provider { request, _ ->
                seenKeys += request.config.apiKey
                if (request.config.apiKey == "bad-key") {
                    throw AgentModelFailure.http(
                        402, """{"error":{"message":"Insufficient balance"}}""",
                    )
                }
                response()
            },
        )
        assertEquals(listOf("bad-key", "good-key"), seenKeys)
    }

    @Test
    fun allKeysBalanceFailureNamesProviderAndModel() {
        val failure = assertThrows(AgentModelFailure::class.java) {
            complete(
                AgentModelRetry { _, _ -> },
                provider { _, _ ->
                    throw AgentModelFailure.http(
                        402, """{"error":{"message":"Insufficient balance for sk-secret123456789"}}""",
                    )
                },
                providerName = "小桥",
            )
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("供应商「小桥」模型「test-model」"))
        assertTrue(message.contains("余额或额度不足"))
        assertTrue(message.contains("Insufficient balance"))
        assertTrue(message.contains("已自动切换尝试全部 2 个 API Key"))
        assertFalse(message.contains("sk-secret"))
    }

    @Test
    fun allKeysFailingReportsEveryKeyWasTried() {
        val failure = assertThrows(AgentModelFailure::class.java) {
            complete(
                AgentModelRetry { _, _ -> },
                provider { _, _ -> throw AgentModelFailure.http(401, "") },
            )
        }
        assertTrue(failure.message.orEmpty().contains("已自动切换尝试全部 2 个 API Key"))
    }

    @Test
    fun parameterErrorDoesNotRotate() {
        var calls = 0
        assertThrows(AgentModelFailure::class.java) {
            complete(
                AgentModelRetry { _, _ -> },
                provider { _, _ -> calls++; throw AgentModelFailure.http(400, "") },
            )
        }
        assertEquals(1, calls)
    }

    private fun complete(
        retry: AgentModelRetry,
        provider: AgentProviderClient,
        onEvent: (AgentEvent) -> Unit = {},
        providerName: String = "",
    ) = retry.complete(
        initialRound = 1,
        request = ProviderRequest(
            AgentModelClient.ModelConfig(
                providerName = providerName,
                baseUrl = "https://example.invalid",
                apiKey = "bad-key",
                extraApiKeys = listOf("good-key"),
                model = "test-model",
                systemPrompt = "",
            ),
            JSONArray(), JSONArray(),
        ),
        provider = provider,
        controller = AgentRunController(),
        onEvent = onEvent,
        onProviderEvent = { _, _ -> },
        discardAttemptReasoning = {},
    )

    private fun response() =
        ProviderResponse(JSONObject().put("content", "完成").put("finish_reason", "stop"))

    private fun provider(action: (ProviderRequest, (ProviderEvent) -> Unit) -> ProviderResponse) =
        object : AgentProviderClient {
            override val id = "test"
            override val capabilities =
                ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, false, false, false)

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ) = action(request, onEvent)
        }
}
