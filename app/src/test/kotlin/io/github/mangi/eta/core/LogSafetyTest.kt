package io.github.mangi.eta.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogSafetyTest {

    @Test
    fun safeStackTracePreservesLocationsWithoutMessagesOrSuppressedPayloads() {
        val cause = IllegalArgumentException("private-conversation-content")
        val failure = IllegalStateException("private-api-key", cause).apply {
            stackTrace = arrayOf(StackTraceElement("io.github.mangi.eta.Store", "save", "Store.kt", 42))
            addSuppressed(IllegalStateException("private-path"))
        }
        val rendered = failure.safeStackTrace()
        assertTrue(rendered.contains("Store.save(Store.kt:42)"))
        assertTrue(rendered.contains("IllegalArgumentException"))
        assertFalse(rendered.contains("private-"))
    }

    @Test
    fun safeStackTraceBoundsDeepStacksAndStopsCauseCycles() {
        val first = IllegalStateException("secret")
        val second = IllegalArgumentException("secret")
        first.initCause(second)
        second.initCause(first)
        first.stackTrace = Array(1000) { StackTraceElement("Class".repeat(100), "method", "File.kt", it) }
        val rendered = first.safeStackTrace()
        assertTrue(rendered.length < 20_000)
        assertTrue(rendered.contains("IllegalStateException"))
        assertFalse(rendered.contains("secret"))
    }

    @Test
    fun safeLogType_returnsTypeWithoutExceptionMessage() {
        val secret = "sensitive-runtime-message"

        val rendered = IllegalStateException(secret).safeLogType()

        assertEquals("IllegalStateException", rendered)
        assertFalse(rendered.contains(secret))
    }

    @Test
    fun toSafeLogToken_acceptsStableAsciiTokens() {
        assertEquals("tool.read_file-1", "tool.read_file-1".toSafeLogToken())
        assertEquals("RESULT_OK", "RESULT_OK".toSafeLogToken())
    }

    @Test
    fun toSafeLogToken_rejectsUntrustedOrHighCardinalityValues() {
        assertEquals("unknown", null.toSafeLogToken())
        assertEquals("unknown", "".toSafeLogToken())
        assertEquals("unknown", "tool\nforged-entry".toSafeLogToken())
        assertEquals("unknown", "包含用户内容".toSafeLogToken())
        assertEquals("unknown", "a".repeat(65).toSafeLogToken())
    }

    @Test
    fun readableErrorMessage_hidesOpaqueObfuscatedCodes() {
        // 真机 li0/ph0：混淆代号绝不外露，换人话兜底。
        assertEquals("运行失败，请重试", readableErrorMessage("li0", "运行失败，请重试"))
        assertEquals("运行失败，请重试", readableErrorMessage("ph0", "运行失败，请重试"))
        assertEquals("兜底", readableErrorMessage(null, "兜底"))
        assertEquals("兜底", readableErrorMessage("  ", "兜底"))
        assertEquals("兜底", RuntimeException("li0").readableMessage("兜底"))
    }

    @Test
    fun humanFailureReason_classifiesOpaqueCodesWithoutLeakingThem() {
        assertEquals("内部异常", RuntimeException("ph0").humanFailureReason())
        assertEquals(
            "安全连接失败（证书或加密握手异常）",
            javax.net.ssl.SSLException("li0").humanFailureReason(),
        )
        assertEquals("等待超时", java.net.SocketTimeoutException("ph0").humanFailureReason())
        // LinkageError 不是版本判定，文案不得误导为设备/组件不兼容。
        assertEquals("组件加载异常", LinkageError("li0").humanFailureReason())
        assertEquals("内部数据缺失", NullPointerException("li0").humanFailureReason())
        assertEquals(
            "直达路由异常，请重试",
            IllegalStateException("直达路由异常，请重试").humanFailureReason(),
        )
    }

    @Test
    fun readableErrorMessage_stripsOpaqueSegmentFromHistorySummary() {
        // 历史回执「失败 · ph0 · code=TOOL_ERROR」展示时不得再外露代号。
        val rendered = readableErrorMessage(
            "失败 · ph0 · code=TOOL_ERROR", "执行异常，请重试",
        )
        assertFalse(rendered.contains("ph0"))
        assertEquals("执行异常，请重试", rendered)
        assertEquals(
            "失败 · 直达未执行 · code=TOOL_ERROR",
            readableErrorMessage("失败 · 直达未执行 · code=TOOL_ERROR", "兜底"),
        )
    }

    @Test
    fun readableErrorMessage_keepsReadableText() {
        assertEquals("直达未执行，请重试", readableErrorMessage("直达未执行，请重试", "兜底"))
        assertEquals(
            "Connection timed out after 30 seconds",
            readableErrorMessage("Connection timed out after 30 seconds", "兜底"),
        )
    }
}
