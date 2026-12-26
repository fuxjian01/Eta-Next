package io.github.mangi.eta.agent.model.format

import io.github.mangi.eta.agent.model.ToolCallDetail
import io.github.mangi.eta.agent.model.ToolCallDetailCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDetailRedactorTest {
    @Test
    fun jsonSensitiveKeysAreMaskedRecursively() {
        val detail = ToolDetailRedactor.argumentsDetail(
            """
            {
              "url": "https://example.com/path",
              "api_key": "sk-live-secret-value",
              "headers": {"Authorization": "Bearer abcdefghijklmnop", "X-Trace": "keep-me"},
              "nested": [{"password": "hunter2-secret"}, {"token": "tok-secret"}],
              "cookie": "session=cookie-secret",
              "max_tokens": 4096,
              "token_count": 12
            }
            """.trimIndent(),
        )
        val text = detail.argumentsText.orEmpty()
        listOf(
            "sk-live-secret-value", "abcdefghijklmnop", "hunter2-secret",
            "tok-secret", "cookie-secret",
        ).forEach { secret -> assertFalse(secret, text.contains(secret)) }
        assertTrue(text.contains(ToolDetailRedactor.MASK))
        assertTrue(text.contains("https://example.com/path"))
        assertTrue(text.contains("keep-me"))
        // token 计数类键不是秘密，保留原值。
        assertTrue(text.contains("4096"))
        assertTrue(text.contains("12"))
        assertFalse(detail.argumentsTruncated)
    }

    @Test
    fun chineseSensitiveKeysAndNumericPasswordAreMasked() {
        val text = ToolDetailRedactor.redactJsonOrText(
            """{"密码": "cn-secret", "验证码": "123456", "password": 987654, "query": "天气"}""",
        )
        assertFalse(text.contains("cn-secret"))
        assertFalse(text.contains("123456"))
        assertFalse(text.contains("987654"))
        assertTrue(text.contains("天气"))
    }

    @Test
    fun plainTextSecretsAreMasked() {
        val text = ToolDetailRedactor.redactText(
            """
            curl -H "Authorization: Bearer abcdefghijklmnop" https://example.com/?token=url-secret&x=1
            API_KEY=env-secret run --password flag-secret --verbose
            key is sk-abcdefghijklmnopqrstuv and "api_key": "json-secret"
            -----BEGIN PRIVATE KEY-----
            pem-secret-body
            -----END PRIVATE KEY-----
            """.trimIndent(),
        )
        listOf(
            "abcdefghijklmnop", "url-secret", "env-secret", "flag-secret",
            "sk-abcdefghijklmnopqrstuv", "json-secret", "pem-secret-body",
        ).forEach { secret -> assertFalse(secret, text.contains(secret)) }
        assertTrue(text.contains("https://example.com/"))
        assertTrue(text.contains("--verbose"))
    }

    @Test
    fun dataUriAndLongBase64AreCollapsed() {
        val dataUri = "data:image/png;base64," + "A".repeat(2_000)
        val text = ToolDetailRedactor.redactJsonOrText(
            """{"image": "$dataUri", "name": "pic"}""",
        )
        assertFalse(text.contains("A".repeat(100)))
        assertTrue(text.contains("data URI"))
        assertTrue(text.contains("pic"))
    }

    @Test
    fun argumentsAndResultAreBoundedWithOriginalChars() {
        val longArgs = """{"content": "${"x!".repeat(20_000)}"}"""
        val args = ToolDetailRedactor.argumentsDetail(longArgs)
        assertTrue(args.argumentsTruncated)
        assertEquals(longArgs.length, args.argumentsOriginalChars)
        assertEquals(
            ToolCallDetail.MAX_ARGUMENTS_CHARS,
            args.argumentsText.orEmpty().length,
        )

        val longResult = "y!".repeat(50_000)
        val result = ToolDetailRedactor.resultDetail(
            content = longResult,
            errorText = "failed with token=error-secret",
            durationMs = 1_234L,
        )
        assertTrue(result.resultTruncated)
        assertEquals(longResult.length, result.resultOriginalChars)
        assertEquals(ToolCallDetail.MAX_RESULT_CHARS, result.resultText.orEmpty().length)
        assertEquals(1_234L, result.durationMs)
        assertFalse(result.errorText.orEmpty().contains("error-secret"))
    }

    @Test
    fun codecRoundTripsAndRejectsLegacyOrBrokenValues() {
        val detail = ToolCallDetail(
            argumentsText = """{"q": "天气"}""",
            resultText = "结果全文",
            errorText = "code=TOOL_ERROR",
            durationMs = 42L,
        )
        assertEquals(detail, ToolCallDetailCodec.decode(ToolCallDetailCodec.encode(detail)))
        assertNull(ToolCallDetailCodec.encode(null))
        assertNull(ToolCallDetailCodec.decode(null))
        assertNull(ToolCallDetailCodec.decode("[]"))
        assertNull(ToolCallDetailCodec.decode("not json"))
        // 解码再次限长，防旧数据或异常写入撑爆界面。
        val oversized = ToolCallDetailCodec.decode(
            """{"result": "${"z".repeat(ToolCallDetail.MAX_RESULT_CHARS + 10)}"}""",
        )
        assertEquals(
            ToolCallDetail.MAX_RESULT_CHARS,
            oversized?.resultText.orEmpty().length,
        )
    }

    @Test
    fun mergingSensitiveFinishDropsArguments() {
        val started = ToolCallDetail(argumentsText = """{"q": "x"}""")
        val merged = started.mergedWith(
            ToolCallDetail(durationMs = 7L, sensitiveOmitted = true),
        )
        assertTrue(merged.sensitiveOmitted)
        assertNull(merged.argumentsText)
        assertNull(merged.resultText)
        assertEquals(7L, merged.durationMs)

        val normal = started.mergedWith(
            ToolCallDetail(resultText = "ok", durationMs = 9L),
        )
        assertEquals("""{"q": "x"}""", normal.argumentsText)
        assertEquals("ok", normal.resultText)
        assertEquals(9L, normal.durationMs)
    }

    @Test
    fun detailErrorTextExtractsCodeMessageAndTerminalStderr() {
        val formatter = AgentTraceFormatter()
        val failure = formatter.detailErrorText(
            AgentModelClient.ToolCall("1", "web_search", "{}"),
            AgentModelClient.ToolResult(
                """{"ok": false, "code": "NETWORK", "message": "连接失败"}""",
            ),
        )
        assertEquals("code=NETWORK · 连接失败", failure)

        val terminal = formatter.detailErrorText(
            AgentModelClient.ToolCall("2", "terminal", """{"command": "false"}"""),
            AgentModelClient.ToolResult(
                """{"ok": false, "exit_code": 3, "stderr": "boom"}""",
            ),
        )
        assertEquals("exit_code=3\nboom", terminal)

        val success = formatter.detailErrorText(
            AgentModelClient.ToolCall("3", "terminal", """{"command": "true"}"""),
            AgentModelClient.ToolResult(
                """{"ok": true, "exit_code": 0, "stdout": "done"}""",
            ),
        )
        assertNull(success)
    }
}
