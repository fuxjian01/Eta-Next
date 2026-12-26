package io.github.mangi.eta.agent.model.provider

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** eta 增量分类与 Next 独有 402/中文额度提示的合并回归。 */
class AgentModelFailureTest {
    @Test
    fun contextOverflowCovers413AndGatewayWordingButNotThrottling() {
        assertEquals("CONTEXT_OVERFLOW", AgentModelFailure.http(413, "").code)
        assertEquals(
            "CONTEXT_OVERFLOW",
            AgentModelFailure.http(400, """{"error":{"message":"decoded body exceeds 50331648 bytes"}}""").code,
        )
        assertEquals(
            "CONTEXT_OVERFLOW",
            AgentModelFailure.http(400, """{"error":{"code":"model_context_window_exceeded"}}""").code,
        )
        // 限流文案中出现 "Too many tokens" 不得误判为 CONTEXT_OVERFLOW，而应保留 429 可重试属性。
        val throttled = AgentModelFailure.http(
            429,
            """{"error":{"message":"ThrottlingException: Too many tokens, please wait before trying again."}}""",
        )
        assertEquals("HTTP_429", throttled.code)
        assertTrue(throttled.retryable)
    }

    @Test
    fun streamTransientClassificationIsCaseInsensitiveAndMessageAware() {
        assertTrue(
            AgentModelFailure.stream(
                JSONObject().put("status", "resource_exhausted"),
                "限流",
            ).retryable,
        )
        assertTrue(
            AgentModelFailure.stream(
                JSONObject().put("message", "stream disconnected before completion"),
                "断流",
            ).retryable,
        )
        assertTrue(
            AgentModelFailure.stream(
                JSONObject().put("message", "socket hang up"),
                "断流",
            ).retryable,
        )
        assertFalse(
            AgentModelFailure.stream(
                JSONObject().put("type", "service_unavailable_error").put("code", "insufficient_quota"),
                "额度不足",
            ).retryable,
        )
        assertFalse(
            AgentModelFailure.stream(
                JSONObject().put("type", "FreeUsageLimitError")
                    .put("message", "The service is temporarily unavailable"),
                "套餐限额",
            ).retryable,
        )
    }

    @Test
    fun permanentQuotaAndNext402SemanticsSurvive() {
        val quota = AgentModelFailure.http(
            429,
            """{"error":{"type":"GoUsageLimitError","message":"usage limit reached"}}""",
        )
        assertFalse(quota.retryable)
        val balance = AgentModelFailure.http(402, """{"error":{"message":"余额不足"}}""")
        assertEquals("HTTP_402", balance.code)
        assertFalse(balance.retryable)
        assertFalse(AgentModelFailure.http(503, "secret request text").message.orEmpty().contains("secret"))
    }
}
