package io.github.mangi.eta.agent.armor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommanderOrchestrationTest {

    private fun input(
        commanderOn: Boolean = true,
        splitPlanningOn: Boolean = false,
        subagentToolsOn: Boolean = true,
        modelsLoaded: Boolean = true,
        availableModelIds: Set<String> = setOf("chat", "strong", "fast", "planner"),
        chatModelId: String = "chat",
        commanderModelId: String = "",
        workerModelId: String = "",
        plannerModelId: String = "",
    ) = CommanderOrchestration.Input(
        commanderOn = commanderOn,
        splitPlanningOn = splitPlanningOn,
        subagentToolsOn = subagentToolsOn,
        modelsLoaded = modelsLoaded,
        availableModelIds = availableModelIds,
        chatModelId = chatModelId,
        commanderModelId = commanderModelId,
        workerModelId = workerModelId,
        plannerModelId = plannerModelId,
    )

    @Test
    fun singleModelPresetIsReadyWithChatModelEverywhere() {
        val status = CommanderOrchestration.evaluate(input())
        assertTrue(status.commanderReady)
        assertFalse(status.plannerWillRun)
        assertEquals(emptyList<CommanderOrchestration.Issue>(), status.issues)
        assertEquals("chat", status.effectiveCommanderId)
        assertEquals("chat", status.effectiveWorkerId)
    }

    @Test
    fun strongCommanderFastWorkerAreEffective() {
        val status = CommanderOrchestration.evaluate(
            input(commanderModelId = "strong", workerModelId = "fast"),
        )
        assertTrue(status.commanderReady)
        assertEquals("strong", status.effectiveCommanderId)
        assertEquals("fast", status.effectiveWorkerId)
    }

    @Test
    fun commanderOffAndSubagentOffAreReported() {
        val off = CommanderOrchestration.evaluate(input(commanderOn = false))
        assertFalse(off.commanderReady)
        assertEquals(
            listOf(CommanderOrchestration.Issue.CommanderOff),
            off.issues,
        )

        val blocked = CommanderOrchestration.evaluate(input(subagentToolsOn = false))
        assertFalse(blocked.commanderReady)
        assertEquals(
            listOf(CommanderOrchestration.Issue.SubagentToolsOff),
            blocked.issues,
        )
    }

    @Test
    fun missingModelsFallBackToChatAndAreReported() {
        val status = CommanderOrchestration.evaluate(
            input(commanderModelId = "gone", workerModelId = "also-gone"),
        )
        // 回退后仍可运行，但必须指出失效槽位，不能假装原模型还在指挥/干活。
        assertTrue(status.commanderReady)
        assertEquals("chat", status.effectiveCommanderId)
        assertEquals("chat", status.effectiveWorkerId)
        assertEquals(
            listOf(
                CommanderOrchestration.Issue.CommanderModelMissing,
                CommanderOrchestration.Issue.WorkerModelMissing,
            ),
            status.issues,
        )
    }

    @Test
    fun plannerOnlyRunsWithDifferentValidModel() {
        val running = CommanderOrchestration.evaluate(
            input(
                splitPlanningOn = true,
                commanderModelId = "strong",
                plannerModelId = "planner",
            ),
        )
        assertTrue(running.plannerWillRun)
        assertEquals(emptyList<CommanderOrchestration.Issue>(), running.issues)

        // 未指定规划模型 = 跟随指挥官，运行时跳过，必须提前指出。
        val follow = CommanderOrchestration.evaluate(input(splitPlanningOn = true))
        assertFalse(follow.plannerWillRun)
        assertEquals(
            listOf(CommanderOrchestration.Issue.PlannerSameAsCommander),
            follow.issues,
        )

        // 规划模型与指挥官相同同样不运行。
        val same = CommanderOrchestration.evaluate(
            input(
                splitPlanningOn = true,
                commanderModelId = "strong",
                plannerModelId = "strong",
            ),
        )
        assertFalse(same.plannerWillRun)
        assertEquals(
            listOf(CommanderOrchestration.Issue.PlannerSameAsCommander),
            same.issues,
        )

        val missing = CommanderOrchestration.evaluate(
            input(splitPlanningOn = true, plannerModelId = "gone"),
        )
        assertFalse(missing.plannerWillRun)
        assertEquals(
            listOf(CommanderOrchestration.Issue.PlannerModelMissing),
            missing.issues,
        )
    }

    @Test
    fun plannerCanRunStandaloneWithoutCommander() {
        // 规划层与分工开关独立：只开规划时方案供对话模型参考。
        val status = CommanderOrchestration.evaluate(
            input(
                commanderOn = false,
                splitPlanningOn = true,
                plannerModelId = "planner",
            ),
        )
        assertFalse(status.commanderReady)
        assertTrue(status.plannerWillRun)
        assertEquals(
            listOf(CommanderOrchestration.Issue.CommanderOff),
            status.issues,
        )
    }

    @Test
    fun noModelsAndNotLoadedAreDistinguished() {
        val none = CommanderOrchestration.evaluate(
            input(availableModelIds = emptySet(), chatModelId = ""),
        )
        assertFalse(none.commanderReady)
        assertEquals(
            listOf(CommanderOrchestration.Issue.NoModels),
            none.issues,
        )

        // 列表未加载完时不误报失效/无模型。
        val loading = CommanderOrchestration.evaluate(
            input(modelsLoaded = false, availableModelIds = emptySet()),
        )
        assertEquals(emptyList<CommanderOrchestration.Issue>(), loading.issues)
    }

    @Test
    fun directiveStatesSingleCommanderGoalAndFailureRules() {
        val directive = CommanderDirective.build()
        assertTrue(directive.contains("唯一的决策者"))
        assertTrue(directive.contains("目标锚定"))
        assertTrue(directive.contains("汇总前校验"))
        assertTrue(directive.contains("禁止原样重试"))
        assertTrue(directive.contains("最多重派 2 次"))
        // 指挥官没有执行工具，不能再出现「亲自做」技术活的矛盾说法。
        assertFalse(directive.contains("或亲自做"))
    }

    @Test
    fun toolPolicyKeepsExecutionToolsOutOfCommanderHands() {
        assertTrue(CommanderToolPolicy.allows("subagent"))
        assertTrue(CommanderToolPolicy.allows("ask_user_question"))
        assertTrue(CommanderToolPolicy.allows("update_task_list"))
        assertFalse(CommanderToolPolicy.allows("terminal"))
        assertFalse(CommanderToolPolicy.allows("write_file"))
        // 浏览器会话绑定主会话、子代理全禁，指挥官亲自完成网页链路（1.2.9）。
        assertTrue(CommanderToolPolicy.allows("browser_use"))
        assertTrue(CommanderToolPolicy.allows("web_search"))
        assertTrue(CommanderToolPolicy.allows("fetch_url"))
    }
}
