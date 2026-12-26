package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AgentRunStage
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.describeRunFailure
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E-006 复发回归：app_direct 自检时工具行与回答一起显示
 * 「模型请求失败，请重试或换一个模型」。根因是 loop 内任何不透明异常
 * 都被 AgentModelExecutionException 统一包装成该文案。失败必须按阶段
 * 归属：工具阶段带 tool/method/人话+虚拟屏回退，真模型请求才说模型失败。
 */
class AgentRunFailureStageTest {

    @Test
    fun toolStageFailureIsNotDisguisedAsModelFailure() {
        val message = describeRunFailure(
            RuntimeException("ph0"),
            AgentRunStage.TOOL_EXECUTION,
            toolName = "app_direct",
        )
        assertTrue(message, message.contains("app_direct"))
        assertTrue(message, message.contains("method=none"))
        assertTrue(message, message.contains("不是模型请求失败"))
        assertTrue(message, message.contains("虚拟屏"))
        assertTrue(message, message.contains("未切主屏"))
        assertFalse(message, message.contains("ph0"))
        assertFalse(message, message.startsWith("模型请求失败"))
    }

    @Test
    fun modelStageFailureKeepsProviderReasonAndCode() {
        val readable = describeRunFailure(
            AgentModelFailure("HTTP_401", false, "模型接口认证失败（HTTP 401），请检查 API Key。"),
            AgentRunStage.MODEL_REQUEST,
        )
        assertEquals("模型接口认证失败（HTTP 401），请检查 API Key。", readable)

        val opaque = describeRunFailure(
            AgentModelFailure("HTTP_503", true, "li0"),
            AgentRunStage.MODEL_REQUEST,
        )
        assertTrue(opaque, opaque.contains("模型请求失败"))
        assertTrue(opaque, opaque.contains("code=HTTP_503"))
        assertFalse(opaque, opaque.contains("li0"))

        val transport = describeRunFailure(SSLException("ph0"), AgentRunStage.MODEL_REQUEST)
        assertTrue(transport, transport.contains("模型请求阶段失败"))
        assertTrue(transport, transport.contains("安全连接失败"))
        assertFalse(transport, transport.contains("ph0"))
    }

    @Test
    fun compactionFailureIsNotMainModelFailure() {
        val message = describeRunFailure(
            RuntimeException("li0"),
            AgentRunStage.CONTEXT_COMPACTION,
        )
        assertTrue(message, message.contains("上下文压缩阶段失败"))
        assertTrue(message, message.contains("不是主模型请求失败"))
        assertFalse(message, message.contains("li0"))
    }

    @Test
    fun appDirectExecutorErrorBecomesHumanToolResultNotRunFailure() {
        var toolMessage = ""
        val provider = ScriptedProvider(
            { assistantToolCall("app_direct", """{"goal":"打开抖音人民日报博主主页"}""") },
            { request ->
                toolMessage = request.messages.toString()
                assistantText("已改走虚拟屏手动路径")
            },
        )
        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "打开抖音人民日报博主主页",
            toolExecutor = AgentModelClient.ToolExecutor { throw LinkageError("li0") },
            provider = provider,
        )
        assertEquals("已改走虚拟屏手动路径", result.content)
        assertTrue(toolMessage, toolMessage.contains("APP_DIRECT_FAILED"))
        assertTrue(toolMessage, toolMessage.contains("method"))
        assertTrue(toolMessage, toolMessage.contains("虚拟屏"))
        assertTrue(toolMessage, toolMessage.contains("launch_app"))
        assertTrue(toolMessage, toolMessage.contains("点搜索"))
        assertTrue(toolMessage, toolMessage.contains("目标卡片"))
        assertFalse(toolMessage, toolMessage.contains("li0"))
        assertFalse(toolMessage, toolMessage.contains("组件版本不兼容"))
        assertFalse(toolMessage, toolMessage.contains("模型请求失败"))
    }

    @Test
    fun fatalToolErrorReportsToolStageWithMethod() {
        val provider = ScriptedProvider(
            { assistantToolCall("app_direct", """{"goal":"打开抖音人民日报博主主页"}""") },
        )
        val failure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config = modelConfig(),
                prompt = "打开抖音人民日报博主主页",
                toolExecutor = AgentModelClient.ToolExecutor { throw StackOverflowError("ph0") },
                provider = provider,
            )
        }
        assertEquals(AgentRunStage.TOOL_EXECUTION, failure.stage)
        assertEquals("app_direct", failure.toolName)
        val message = failure.message.orEmpty()
        assertTrue(message, message.contains("method=none"))
        assertTrue(message, message.contains("不是模型请求失败"))
        assertTrue(message, message.contains("虚拟屏"))
        assertFalse(message, message.contains("ph0"))
    }

    @Test
    fun toolEventChannelFailureDoesNotKillRun() {
        val provider = ScriptedProvider(
            { assistantToolCall("app_direct", """{"goal":"打开抖音人民日报博主主页"}""") },
            { assistantText("直达完成") },
        )
        val result = AgentModelClient.complete(
            config = modelConfig(),
            prompt = "打开抖音人民日报博主主页",
            toolExecutor = AgentModelClient.ToolExecutor {
                AgentModelClient.ToolResult("""{"ok":true,"tool":"app_direct","method":"path"}""")
            },
            provider = provider,
            onEvent = { event ->
                if (event is AgentEvent.ToolStarted || event is AgentEvent.ToolFinished) {
                    throw RuntimeException("ph0")
                }
            },
        )
        assertEquals("直达完成", result.content)
    }

    @Test
    fun modelFailureAfterToolSuccessReportsModelStage() {
        val provider = ScriptedProvider(
            { assistantToolCall("app_direct", """{"goal":"打开抖音人民日报博主主页"}""") },
            { throw SSLException("ph0") },
        )
        val failure = assertThrows(AgentModelExecutionException::class.java) {
            AgentModelClient.complete(
                config = modelConfig(),
                prompt = "打开抖音人民日报博主主页",
                toolExecutor = AgentModelClient.ToolExecutor {
                    AgentModelClient.ToolResult("""{"ok":true,"tool":"app_direct","method":"path"}""")
                },
                provider = provider,
            )
        }
        assertEquals(AgentRunStage.MODEL_REQUEST, failure.stage)
        val message = failure.message.orEmpty()
        assertTrue(message, message.contains("模型请求阶段失败"))
        assertTrue(message, message.contains("安全连接失败"))
        assertTrue(message, message.contains("此前完成的工具结果已保留"))
        assertFalse(message, message.contains("ph0"))
    }

    private class ScriptedProvider(
        private val responses: List<(ProviderRequest) -> JSONObject>,
    ) : AgentProviderClient {
        constructor(vararg responses: (ProviderRequest) -> JSONObject) : this(responses.toList())

        override val id: String = "scripted-stage"
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            streamingText = true,
            streamingToolCalls = true,
            imageInput = true,
            toolResultImages = false,
            strictTools = false,
            parallelToolCalls = false,
        )
        private var index = 0

        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ): ProviderResponse {
            val response = responses.getOrNull(index)
                ?: error("缺少第 ${index + 1} 个 scripted response")
            index += 1
            return ProviderResponse(response(request))
        }
    }

    private fun modelConfig(): AgentModelClient.ModelConfig =
        AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "test-model",
            contextWindow = 128_000,
            systemPrompt = "",
            browserTools = false,
        )

    private fun assistantText(content: String): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", content)
            .put("finish_reason", "stop")

    private fun assistantToolCall(name: String, arguments: String): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", "")
            .put("finish_reason", "tool_calls")
            .put(
                "tool_calls",
                JSONArray().put(
                    JSONObject()
                        .put("id", "call-1")
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject().put("name", name).put("arguments", arguments),
                        ),
                ),
            )
}
