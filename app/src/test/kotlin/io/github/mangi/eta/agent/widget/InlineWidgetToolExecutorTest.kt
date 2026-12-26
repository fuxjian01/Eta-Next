package io.github.mangi.eta.agent.widget

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineWidgetToolExecutorTest {

    private fun call(code: String) = AgentModelClient.ToolCall(
        id = "1",
        name = "show_widget",
        argumentsJson = JSONObject()
            .put("title", "抛物线")
            .put("widget_code", code)
            .toString(),
    )

    @Test
    fun unverifiedCheckStillShowsCardAfterInternalRetry() {
        var verifyCount = 0
        val executor = InlineWidgetToolExecutor(
            verifier = InlineWidgetVerifier { _, _ ->
                verifyCount++
                InlineWidgetCheck(
                    InlineWidgetCheck.Status.UNVERIFIED,
                    detail = "WebView check timed out",
                )
            },
        )
        val result = JSONObject(executor.execute(call("<div>hi</div>")).content)
        assertEquals(2, verifyCount)
        assertTrue(result.getBoolean("ok"))
        assertEquals("WIDGET_SHOWN_UNVERIFIED", result.getString("code"))
        assertTrue(result.getString("next").contains("standalone HTML"))
    }

    @Test
    fun scriptFailureDirectsRetryAndForbidsHtmlFile() {
        val executor = InlineWidgetToolExecutor(
            verifier = InlineWidgetVerifier { _, _ ->
                InlineWidgetCheck(
                    InlineWidgetCheck.Status.FAILED,
                    errors = listOf(InlineWidgetIssue("x is not defined", line = 3)),
                )
            },
        )
        val result = JSONObject(executor.execute(call("<script>x()</script>")).content)
        assertEquals("WIDGET_SCRIPT_ERROR", result.getString("code"))
        val next = result.getString("next")
        assertTrue(next.contains("MUST call show_widget again"))
        assertTrue(next.contains("standalone HTML file"))
        assertTrue(next.contains("attempt 1 of 4"))
    }

    @Test
    fun invalidArgumentsDirectRetry() {
        val executor = InlineWidgetToolExecutor(
            verifier = InlineWidgetVerifier { _, _ ->
                InlineWidgetCheck(InlineWidgetCheck.Status.PASSED)
            },
        )
        val result = JSONObject(
            executor.execute(
                AgentModelClient.ToolCall("1", "show_widget", "{\"title\":\"t\"}"),
            ).content,
        )
        assertEquals("EMPTY_WIDGET", result.getString("code"))
        assertTrue(result.getString("next").contains("MUST call show_widget again"))
    }
}
