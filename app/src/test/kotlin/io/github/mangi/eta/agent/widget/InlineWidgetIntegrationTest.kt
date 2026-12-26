package io.github.mangi.eta.agent.widget

import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.ToolLoadPolicy
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRuntimeRunExecutor
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.ui.components.chat.AgentTimelineEntry
import io.github.mangi.eta.ui.components.chat.isWidgetCard
import io.github.mangi.eta.ui.components.chat.toTimelineEntries
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Maple 3.1.1 InlineWidgetIntegrationTest 按 Next 等价接线适配（工具发现/工作指导在 Next 分别是 ToolLoadPolicy/AgentPromptBuilder）。 */
class InlineWidgetIntegrationTest {
    private val arguments = JSONObject().put("title", "曲柄滑槽机构").put("widget_code", InlineWidgetTest.SAMPLE).toString()

    @Test
    fun widgetToolIsOnlyInInteractiveRunCatalogsAndRespectsTheToolSwitch() {
        fun catalog(include: Boolean, enabled: Boolean = true) = AgentRuntimeRunExecutor.buildRunTools(
            mcpTools = JSONArray(), subagentAllowed = false, includeHistoryTool = false,
            includeCharacterMemoryTools = false, includeWidgetTool = include, isToolEnabled = { enabled },
        )
        assertEquals(0, catalog(false).length())
        assertEquals(0, catalog(true, enabled = false).length())
        val function = catalog(true).getJSONObject(0).getJSONObject("function")
        assertEquals(InlineWidget.TOOL_NAME, function.getString("name"))
        val parameters = function.getJSONObject("parameters")
        assertEquals("[\"title\",\"widget_code\"]", parameters.getJSONArray("required").toString())
        assertEquals(InlineWidget.MAX_CODE_CHARS, parameters.getJSONObject("properties").getJSONObject("widget_code").getInt("maxLength"))
    }

    @Test
    fun descriptionTellsTheModelWhenToUseItWithoutBeingAskedAndHowToRecover() {
        val function = InlineWidgetToolCatalog.schema().getJSONObject("function")
        val purpose = function.getString("description")
        val fragment = function.getJSONObject("parameters").getJSONObject("properties").getJSONObject("widget_code").getString("description")
        val description = "$purpose\n$fragment"
        listOf(
            "on your own initiative, without being asked",
            "picture of a physics, math or engineering problem",
            "both ends of each slider and full 360° rotations",
            "data-drag",
            "public HTTPS direct URLs",
            "standalone HTML file",
            "ok=false",
            "Never paste the widget code into your reply",
        ).forEach { phrase -> assertTrue("missing: $phrase", description.contains(phrase)) }
    }

    @Test
    fun widgetToolIsInCoreToolsSoTheModelNeverHasToSearchForIt() {
        assertTrue(InlineWidget.TOOL_NAME in ToolLoadPolicy.CORE_TOOLS)
    }

    @Test
    fun systemPromptAsksForProactiveVisualsAndForbidsHtmlFileSubstitute() {
        val config = AgentModelClient.ModelConfig(baseUrl = "https://example.invalid", apiKey = "", model = "test-model", systemPrompt = "")
        val slim = AgentPromptBuilder.buildSystemMessages(
            config, SkillContext.EMPTY, AgentMemoryContext.DISABLED, rootAvailable = false,
            armorActive = false, slimChat = true,
        ).toString()
        val full = AgentPromptBuilder.buildSystemMessages(
            config, SkillContext.EMPTY, AgentMemoryContext.DISABLED, rootAvailable = false,
            armorActive = false, slimChat = false,
        ).toString()
        listOf(slim, full).forEach { prompt ->
            assertTrue(prompt.contains("不必等用户要求"))
            assertTrue(prompt.contains("禁止改写独立 HTML 文件代替"))
            assertTrue(prompt.contains(InlineWidgetDesign.guidance.take(40)))
        }
        assertTrue("Keep optional design guidance compact", InlineWidgetDesign.guidance.length <= 1_000)
    }

    @Test
    fun traceCarriesTheFullSnapshotAndAReadableSummary() {
        val formatter = AgentTraceFormatter()
        val call = AgentModelClient.ToolCall("call-1", InlineWidget.TOOL_NAME, arguments)
        val snapshot = InlineWidgetSnapshot.decode(formatter.displayCommand(call))!!
        assertEquals(InlineWidgetTest.SAMPLE.trim(), snapshot.code)
        assertEquals("交互图示 · 曲柄滑槽机构", formatter.summarizeArguments(call))
        assertNull(formatter.displayCommand(call.copy(argumentsJson = "{}")))
        val shown = AgentModelClient.ToolResult(JSONObject().put("ok", true).put("message", "已显示交互图示").toString())
        assertEquals("已显示交互图示", formatter.summarizeResult(InlineWidget.TOOL_NAME, shown))
    }

    @Test
    fun shownWidgetsAreStandaloneCardsWhileFailedAttemptsStayInTheWorkProcess() {
        val command = InlineWidgetSnapshot.initial(arguments)!!.encode()
        fun widget(id: String, status: ToolActivityStatusUi, command: String? = null) = ToolActivityMessageUi(
            id = id, toolName = InlineWidget.TOOL_NAME, status = status, argumentsSummary = "交互图示", command = command,
        )
        val running = widget("running", ToolActivityStatusUi.Running, command)
        val failed = widget("failed", ToolActivityStatusUi.Failed, command)
        val shown = widget("shown", ToolActivityStatusUi.Success, command)
        val restored = widget("restored", ToolActivityStatusUi.Unknown, command)
        val invalid = widget("invalid", ToolActivityStatusUi.Running, command = null)
        assertTrue(running.isWidgetCard())
        assertFalse(failed.isWidgetCard())
        assertTrue(shown.isWidgetCard())
        assertFalse("Unknown includes interrupted checks and must not run a widget", restored.isWidgetCard())
        assertFalse(shown.copy(toolName = "other").isWidgetCard())
        assertFalse(invalid.isWidgetCard())

        val entries = listOf(UserMessageUi("u", "这个机构怎么动？"), failed, shown, AgentMessageUi("a", "拖动 φ 看 BC 的速度。"))
            .toTimelineEntries()
        assertEquals(4, entries.size)
        assertTrue(entries[1] is AgentTimelineEntry.WorkProcess)
        assertEquals("failed", (entries[1] as AgentTimelineEntry.WorkProcess).messages.single().id)
        assertEquals("shown", ((entries[2] as AgentTimelineEntry.Message).message).id)
    }
}
