package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.tool.device.ToolSelfHealPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分工模式指挥官误调 terminal 的自愈：自动转派 coder、不红色报错。
 * 回归背景：指挥官目录故意无 terminal，旧路径 TOOL_NOT_AVAILABLE 开局标红。
 */
class CommanderAutoDispatchTest {

    @Test
    fun commanderTerminalCallAutoDispatchesToCoder() {
        val events = mutableListOf<AgentEvent>()
        val executed = mutableListOf<AgentModelClient.ToolCall>()
        var secondRoundMessages = ""
        var firstRoundTools = ""
        var firstRoundSystem = ""
        val provider = ScriptedProvider(listOf(
            { request, _ ->
                firstRoundTools = request.tools.toString()
                firstRoundSystem = request.messages.toString()
                assistant(
                    finishReason = "tool_calls",
                    toolCalls = listOf(
                        toolCall("t1", "terminal", """{"command":"ls -la /workspace","environment":"linux"}"""),
                    ),
                )
            },
            { request, _ ->
                secondRoundMessages = request.messages.toString()
                assistant(content = "coder 已执行并回结果", finishReason = "stop")
            },
        ))
        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "看看工作区",
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                executed += call
                AgentModelClient.ToolResult(
                    JSONObject()
                        .put("ok", true)
                        .put("subagent_type", "coder")
                        .put("summary", "ls 成功，退出码 0")
                        .toString(),
                )
            },
            provider = provider,
            additionalTools = JSONArray().also { AgentSubagentToolCatalog.appendSchemas(it) },
            armorActive = false,
            commanderActive = true,
            usePlanner = false,
            onEvent = events::add,
        )

        // 指挥官目录仍无 terminal（分工不破坏），但有 subagent 可转派。
        assertFalse(firstRoundTools.contains("\"name\":\"terminal\""))
        assertTrue(firstRoundTools.contains("\"name\":\"subagent\""))
        // 提示词不再宣称可直接调用 terminal，改为派 coder。
        assertFalse(firstRoundSystem.contains("普通命令调用 terminal"))
        assertTrue(firstRoundSystem.contains("subagent_type=\\\"coder\\\"") ||
            firstRoundSystem.contains("派 coder"))
        // 执行层收到的是改写后的 coder 派发，原命令原样携带。
        assertEquals(1, executed.size)
        assertEquals("subagent", executed.single().name)
        val args = JSONObject(executed.single().argumentsJson)
        assertEquals("coder", args.getString("subagent_type"))
        assertTrue(args.getString("prompt").contains("ls -la /workspace"))
        assertTrue(args.getString("prompt").contains("terminal"))
        // 回指挥官的结果带自愈标记，无 TOOL_NOT_AVAILABLE 红色报错。
        assertTrue(secondRoundMessages.contains("self_healed"))
        assertTrue(secondRoundMessages.contains("auto_dispatched_to"))
        assertFalse(secondRoundMessages.contains("TOOL_NOT_AVAILABLE"))
        // UI 行是成功的子代理行，不是失败的 terminal 行。
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertEquals("subagent", finished.name)
        assertEquals(true, finished.success)
        assertFalse(finished.skipped)
    }

    @Test
    fun oversizedCommanderWriteGetsRedirectReceiptNotRedFailure() {
        val events = mutableListOf<AgentEvent>()
        var secondRoundMessages = ""
        val bigContent = "x".repeat(CommanderAutoDispatchPolicy.MAX_AUTO_DISPATCH_ARGUMENT_CHARS + 100)
        val provider = ScriptedProvider(listOf(
            { _, _ ->
                assistant(
                    finishReason = "tool_calls",
                    toolCalls = listOf(
                        toolCall(
                            "w1", "write_file",
                            JSONObject().put("path", "/workspace/a.txt").put("content", bigContent).toString(),
                        ),
                    ),
                )
            },
            { request, _ ->
                secondRoundMessages = request.messages.toString()
                assistant(content = "改派 coder", finishReason = "stop")
            },
        ))
        AgentModelClient.complete(
            config = modelConfig(),
            prompt = "写文件",
            toolExecutor = AgentModelClient.ToolExecutor { error("超大参数不应自动转派执行") },
            provider = provider,
            additionalTools = JSONArray().also { AgentSubagentToolCatalog.appendSchemas(it) },
            armorActive = false,
            commanderActive = true,
            usePlanner = false,
            onEvent = events::add,
        )
        assertTrue(secondRoundMessages.contains(CommanderAutoDispatchPolicy.REDIRECT_CODE))
        assertTrue(secondRoundMessages.contains("coder"))
        assertFalse(secondRoundMessages.contains("TOOL_NOT_AVAILABLE"))
        // UI 按 skipped 呈现，不标红失败。
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertTrue(finished.skipped)
        assertEquals("已转派 coder 执行", finished.resultSummary)
    }

    @Test
    fun nonCommanderUnavailableTerminalStillReportsNotAvailable() {
        var secondRoundMessages = ""
        val provider = ScriptedProvider(listOf(
            { _, _ ->
                assistant(
                    finishReason = "tool_calls",
                    toolCalls = listOf(toolCall("t1", "terminal", """{"command":"id"}""")),
                )
            },
            { request, _ ->
                secondRoundMessages = request.messages.toString()
                assistant(content = "完成", finishReason = "stop")
            },
        ))
        AgentModelClient.complete(
            config = modelConfig().copy(terminalTools = false),
            prompt = "跑命令",
            toolExecutor = AgentModelClient.ToolExecutor { error("不应执行目录外工具") },
            provider = provider,
            armorActive = false,
            commanderActive = false,
            usePlanner = false,
        )
        assertTrue(secondRoundMessages.contains("TOOL_NOT_AVAILABLE"))
    }

    @Test
    fun policyGuards() {
        val terminal = AgentModelClient.ToolCall("1", "terminal", """{"command":"id"}""")
        assertTrue(
            CommanderAutoDispatchPolicy.shouldAutoDispatch(true, terminal, setOf("subagent")),
        )
        // 非分工模式不转派；subagent 不在目录不转派；工具已在目录不转派；非执行类不转派。
        assertFalse(
            CommanderAutoDispatchPolicy.shouldAutoDispatch(false, terminal, setOf("subagent")),
        )
        assertFalse(
            CommanderAutoDispatchPolicy.shouldAutoDispatch(true, terminal, emptySet()),
        )
        assertFalse(
            CommanderAutoDispatchPolicy.shouldAutoDispatch(true, terminal, setOf("subagent", "terminal")),
        )
        assertFalse(
            CommanderAutoDispatchPolicy.shouldAutoDispatch(
                true,
                AgentModelClient.ToolCall("2", "memory_get", "{}"),
                setOf("subagent"),
            ),
        )
        // terminal_daemon 在指挥官白名单内，不属于转派面。
        assertFalse(CommanderAutoDispatchPolicy.isExecutionTool("terminal_daemon"))
        assertTrue(CommanderAutoDispatchPolicy.isExecutionTool("read_file"))
    }

    @Test
    fun redirectCodesAreSkippedAndSelfHealAdviceDispatchesCoder() {
        val formatter = AgentTraceFormatter()
        for (code in listOf("COMMANDER_TOOL_REDIRECT", "COMMANDER_TOOL_NOT_ALLOWED")) {
            val result = AgentModelClient.ToolResult(
                JSONObject().put("ok", false).put("code", code).put("message", "派 coder").toString(),
            )
            assertTrue(formatter.isSkippedResult(result))
            assertEquals(
                "已转派 coder 执行",
                formatter.summarizeResult("terminal", result),
            )
            val advice = ToolSelfHealPolicy.classifyFailure("terminal", code, "派 coder")
            assertTrue(advice.alternativePath.contains("coder"))
            assertFalse(advice.retrySamePath)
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
            terminalTools = true,
            subagentTools = true,
        )

    private fun assistant(
        content: String = "",
        finishReason: String,
        toolCalls: List<JSONObject> = emptyList(),
    ): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", content)
            .put("finish_reason", finishReason)
            .also { message ->
                if (toolCalls.isNotEmpty()) message.put("tool_calls", JSONArray(toolCalls))
            }

    private fun toolCall(id: String, name: String, arguments: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", arguments))

    private class ScriptedProvider(
        private val responses: List<(ProviderRequest, AgentRunController) -> JSONObject>,
    ) : AgentProviderClient {
        override val id: String = "scripted-commander"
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
            // 模拟文本块事件，避免上层等待块结束。
            val json = response(request, runController)
            if (json.optString("content").isNotEmpty()) {
                onEvent(ProviderEvent.BlockStart(AssistantBlockKind.TEXT, 0))
                onEvent(ProviderEvent.BlockDelta(AssistantBlockKind.TEXT, 0, json.optString("content")))
                onEvent(ProviderEvent.BlockEnd(AssistantBlockKind.TEXT, 0, content = json.optString("content")))
            }
            return ProviderResponse(json)
        }
    }
}
