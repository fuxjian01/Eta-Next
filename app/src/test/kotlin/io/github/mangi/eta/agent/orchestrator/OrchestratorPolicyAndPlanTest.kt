// 移植自 eta-flat v4.7.0 双阶段编排器（GPL-3.0），保留原版权与许可声明；Next 同为 GPL-3.0。
package io.github.mangi.eta.agent.orchestrator

import io.github.mangi.eta.agent.model.AgentToolProfile
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.tasklist.TaskListItemStatus
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchestratorPolicyAndPlanTest {
    @Test
    fun filterPlannerToolsKeepsOnlyReadOnlyAndHandoff() {
        val allTools = JSONArray()
            .put(tool("read_file"))
            .put(tool("grep_files"))
            .put(tool("write_file"))
            .put(tool("edit_file"))
            .put(tool("terminal"))
            .put(tool("tap"))
            .put(tool("subagent"))
            .put(tool("ask_user_question"))
            .put(tool(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME))
            .put(tool(AgentOrchestratorToolCatalog.REPORT_TOOL_NAME))

        val filtered = toolNames(OrchestratorPlannerPolicy.filterPlannerTools(allTools))
        assertTrue("read_file" in filtered)
        assertTrue("grep_files" in filtered)
        assertTrue("subagent" in filtered)
        assertTrue("ask_user_question" in filtered)
        assertTrue(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME in filtered)
        assertFalse("write_file" in filtered)
        assertFalse("edit_file" in filtered)
        assertFalse("terminal" in filtered)
        assertFalse("tap" in filtered)
        assertFalse(AgentOrchestratorToolCatalog.REPORT_TOOL_NAME in filtered)
    }

    @Test
    fun validatePlannerToolCallEnforcesReadOnlyAndExploreSubagent() {
        val writeDecision = OrchestratorPlannerPolicy.validatePlannerToolCall(
            AgentModelClient.ToolCall("1", "write_file", """{"path":"/tmp/a"}"""),
        ) { false }
        assertTrue(writeDecision is OrchestratorPlannerPolicy.PlannerToolDecision.Reject)
        assertEquals("PLAN_MODE_READ_ONLY", (writeDecision as OrchestratorPlannerPolicy.PlannerToolDecision.Reject).code)

        val terminalDecision = OrchestratorPlannerPolicy.validatePlannerToolCall(
            AgentModelClient.ToolCall("2", "terminal", """{"command":"ls"}"""),
        ) { false }
        assertTrue(terminalDecision is OrchestratorPlannerPolicy.PlannerToolDecision.Reject)

        val generalSubagentDecision = OrchestratorPlannerPolicy.validatePlannerToolCall(
            AgentModelClient.ToolCall("3", "subagent", """{"subagent_type":"general","prompt":"x","description":"y"}"""),
        ) { false }
        assertTrue(generalSubagentDecision is OrchestratorPlannerPolicy.PlannerToolDecision.Reject)

        val blankSubagentDecision = OrchestratorPlannerPolicy.validatePlannerToolCall(
            AgentModelClient.ToolCall("4", "subagent", """{"prompt":"找文件","description":"探查"}"""),
        ) { false }
        assertTrue(blankSubagentDecision is OrchestratorPlannerPolicy.PlannerToolDecision.Allow)
        val patchedArgs = JSONObject((blankSubagentDecision as OrchestratorPlannerPolicy.PlannerToolDecision.Allow).effectiveCall.argumentsJson)
        assertEquals("explore", patchedArgs.optString("subagent_type"))

        val resumeExplore = OrchestratorPlannerPolicy.validatePlannerToolCall(
            AgentModelClient.ToolCall("5", "subagent", """{"resume":"sub_1","prompt":"继续"}"""),
        ) { it == "sub_1" }
        assertTrue(resumeExplore is OrchestratorPlannerPolicy.PlannerToolDecision.Allow)

        val resumeCoder = OrchestratorPlannerPolicy.validatePlannerToolCall(
            AgentModelClient.ToolCall("6", "subagent", """{"resume":"sub_2","prompt":"继续"}"""),
        ) { false }
        assertTrue(resumeCoder is OrchestratorPlannerPolicy.PlannerToolDecision.Reject)
    }

    @Test
    fun filterExecutorToolsRemovesForbiddenToolsAndKeepsWriteAndReport() {
        val allTools = JSONArray()
            .put(tool("read_file"))
            .put(tool("write_file"))
            .put(tool("terminal"))
            .put(tool("update_task_list"))
            .put(tool("subagent"))
            .put(tool("subagent_profile"))
            .put(tool("ask_user_question"))
            .put(tool(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME))
            .put(tool(AgentOrchestratorToolCatalog.REPORT_TOOL_NAME))

        val filtered = toolNames(OrchestratorPlannerPolicy.filterExecutorTools(allTools))
        assertTrue("read_file" in filtered)
        assertTrue("write_file" in filtered)
        assertTrue("terminal" in filtered)
        assertTrue("update_task_list" in filtered)
        assertTrue(AgentOrchestratorToolCatalog.REPORT_TOOL_NAME in filtered)
        assertFalse("subagent" in filtered)
        assertFalse("subagent_profile" in filtered)
        assertFalse("ask_user_question" in filtered)
        assertFalse(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME in filtered)
    }

    @Test
    fun planSpecFallbackStepsSnapshotsAndFrozenPrompt() {
        val fallbackSpec = OrchestratorPlanSpec.fromArgumentsJson(
            """{"goal":"修复解析器","plan":"改 Parser.kt 第 42 行","verification":"运行单测"}""",
        )
        assertNotNull(fallbackSpec)
        assertEquals(2, fallbackSpec!!.steps.size)
        val initSnap = fallbackSpec.toInitialTaskListSnapshot(cycleIndex = 1)
        assertEquals("编排 · 修复解析器", initSnap.title)
        assertEquals(TaskListItemStatus.IN_PROGRESS, initSnap.items[0].status)
        assertEquals(TaskListItemStatus.PENDING, initSnap.items[1].status)

        val okSnap = fallbackSpec.toTerminalTaskListSnapshot(
            cycleIndex = 1,
            succeeded = true,
            latestSnapshot = initSnap,
            failureDetail = null,
        )
        assertEquals(TaskListItemStatus.COMPLETED, okSnap.items[0].status)

        val failSnap = fallbackSpec.toTerminalTaskListSnapshot(
            cycleIndex = 2,
            succeeded = false,
            latestSnapshot = initSnap,
            failureDetail = "文件不存在",
        )
        assertEquals(TaskListItemStatus.FAILED, failSnap.items[0].status)
        assertEquals("文件不存在", failSnap.items[0].detail)

        val frozen = fallbackSpec.toFrozenSystemPrompt(cycleIndex = 1, maxCycles = 3)
        assertTrue(frozen.contains("<frozen_execution_plan cycle=\"1/3\">"))
        assertTrue(frozen.contains("改 Parser.kt 第 42 行"))
        assertNull(OrchestratorPlanSpec.fromArgumentsJson("""{"goal":"","plan":"x"}"""))
    }

    @Test
    fun resolveExecutorConfigDownshiftsPrimaryModelOnlyWhenNoSecondaryOrExplicitEffort() {
        val caps = ModelReasoningCapabilities(
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            canDisable = true,
        )
        val primary = AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "k",
            model = "flagship",
            systemPrompt = "",
            reasoningCapabilities = caps,
            reasoningEffort = ReasoningEffort.HIGH,
            thinkingEnabled = true,
            subagentTools = true,
        )
        val autoDownshifted = RuntimeConfigRepository.resolveExecutorConfig(
            primaryConfig = primary,
            resolvedBase = primary,
            hasExplicitSecondaryModel = false,
            explicitEffort = null,
        )
        assertEquals(ReasoningEffort.LOW, autoDownshifted.effectiveReasoningEffort)
        assertFalse(autoDownshifted.subagentTools)

        val secondaryBase = primary.copy(model = "fast-flash", reasoningEffort = ReasoningEffort.MEDIUM)
        val withSecondary = RuntimeConfigRepository.resolveExecutorConfig(
            primaryConfig = primary,
            resolvedBase = secondaryBase,
            hasExplicitSecondaryModel = true,
            explicitEffort = null,
        )
        assertEquals("fast-flash", withSecondary.model)
        assertEquals(ReasoningEffort.MEDIUM, withSecondary.effectiveReasoningEffort)

        val withExplicit = RuntimeConfigRepository.resolveExecutorConfig(
            primaryConfig = primary,
            resolvedBase = primary,
            hasExplicitSecondaryModel = false,
            explicitEffort = ReasoningEffort.HIGH,
        )
        assertEquals(ReasoningEffort.HIGH, withExplicit.effectiveReasoningEffort)
    }


    /**
     * 全工具暴露审计（2.1.7）：静态目录全开 + 附加工具样本，逐个断言规划/执行归属，
     * 防白名单漏加或写工具误入只读集（指挥官 E-005 同类）。
     */
    @Test
    fun fullToolExposureAuditPlannerReadOnlyExecutorNoForbidden() {
        val catalog = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            skillGitHubDiscovery = true,
            skillGitHubInstall = true,
            memoryTools = true,
            memoryWritable = true,
            capabilities = AgentToolCapabilities(rootAvailable = true),
            localWebSearch = true,
            appInspectTools = true,
            appInspectAdvanced = true,
        )
        val all = JSONArray(catalog.toString())
        // 附加工具样本：子代理/历史/定时/生图/视频/组件/MCP/插件/编排两工具。
        listOf(
            "subagent", "subagent_profile", "conversation_history",
            "scheduled_task_manage", "scheduled_task_self_run",
            "generate_image", "generate_video", "show_widget",
            "mcp_sample_tool", "plugin_sample_tool",
            AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME,
            AgentOrchestratorToolCatalog.REPORT_TOOL_NAME,
        ).forEach { all.put(tool(it)) }

        val allNames = toolNames(all)
        assertTrue("目录不应为空", allNames.size > 40)

        val plannerNames = toolNames(OrchestratorPlannerPolicy.filterPlannerTools(all))
        val executorNames = toolNames(OrchestratorPlannerPolicy.filterExecutorTools(all))

        // 规划侧 = 只读集 ∩ 全部 + handoff，不多不少。
        assertEquals(
            (AgentToolProfile.READ_ONLY_PLAN_TOOLS intersect allNames) +
                AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME,
            plannerNames,
        )
        // 执行侧 = 全部 - 禁令集。
        assertEquals(
            allNames - setOf(
                AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME,
                "ask_user_question", "subagent", "subagent_profile",
            ),
            executorNames,
        )
        // 已知写/副作用工具绝不进规划侧。
        val writeTools = setOf(
            "write_file", "edit_file", "terminal", "terminal_job", "terminal_daemon",
            "tap", "tap_element", "swipe", "type_text", "launch_app", "browser_use",
            "memory_write", "skills_install_from_github", "skills_delete",
            "quark_drive", "cloud_link", "generate_image", "show_widget",
            "mcp_sample_tool", "plugin_sample_tool",
            AgentOrchestratorToolCatalog.REPORT_TOOL_NAME,
        )
        assertTrue(
            "写工具误入规划侧: ${plannerNames intersect writeTools}",
            (plannerNames intersect writeTools).isEmpty(),
        )
        // 每个已注册工具在规划执行层都有明确归属：只读/handoff 放行，其余拒绝。
        allNames.forEach { name ->
            val decision = OrchestratorPlannerPolicy.validatePlannerToolCall(
                AgentModelClient.ToolCall("audit-$name", name, "{}"),
            ) { false }
            val expectAllow = name in AgentToolProfile.READ_ONLY_PLAN_TOOLS ||
                name == AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME
            assertEquals("工具 $name 规划归属", expectAllow, decision is OrchestratorPlannerPolicy.PlannerToolDecision.Allow)
        }
        // 开发档白名单含编排两工具，纯聊档零工具。
        assertTrue(AgentToolProfile.FOCUS_DEV.isToolAllowed(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME))
        assertTrue(AgentToolProfile.FOCUS_DEV.isToolAllowed(AgentOrchestratorToolCatalog.REPORT_TOOL_NAME))
        assertFalse(AgentToolProfile.PURE_CHAT.isToolAllowed(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME))
    }

    private fun tool(name: String): JSONObject = AgentToolSchema.function(
        name = name,
        description = name,
        parameters = JSONObject().put("type", "object").put("properties", JSONObject()),
    )

    private fun toolNames(array: JSONArray): Set<String> = buildSet {
        for (i in 0 until array.length()) {
            val name = array.optJSONObject(i)?.optJSONObject("function")?.optString("name").orEmpty()
            if (name.isNotBlank()) add(name)
        }
    }
}
