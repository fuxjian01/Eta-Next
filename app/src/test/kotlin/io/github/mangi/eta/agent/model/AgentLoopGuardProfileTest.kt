package io.github.mangi.eta.agent.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopGuardProfileTest {
    private fun obs(
        ok: Boolean,
        name: String = "read_file",
        sig: String = "{}",
        errorCode: String? = if (ok) null else "E_FAIL",
        timedOut: Boolean = false,
    ) = AgentLoopGuard.ToolObservation(name, sig, ok, timedOut = timedOut, errorCode = errorCode)

    @Test
    fun repeatedFailureHardStopsOnlyAtWidenedThreshold() {
        // 2.1.8：同工具同参同错无推进重复 4 次才硬熔断（旧阈值 2 次误停自检）。
        val guard = AgentLoopGuard()
        repeat(3) { round ->
            val decision = guard.onToolBatchCompleted(round + 1, listOf(obs(false)))
            assertTrue(
                "第 ${round + 1} 次不应暂停",
                decision !is AgentLoopGuard.GuardDecision.HardStop,
            )
        }
        val fourth = guard.onToolBatchCompleted(4, listOf(obs(false)))
        assertTrue(fourth is AgentLoopGuard.GuardDecision.HardStop)
        assertEquals(
            AgentLoopGuard.REASON_REPEATED_FAILURE,
            (fourth as AgentLoopGuard.GuardDecision.HardStop).reasonCode,
        )
    }

    @Test
    fun successResetsFailureStreak() {
        val guard = AgentLoopGuard()
        guard.onToolBatchCompleted(1, listOf(obs(false, sig = "{\"a\":1}")))
        guard.onToolBatchCompleted(2, listOf(obs(true)))
        val decision = guard.onToolBatchCompleted(3, listOf(obs(false, sig = "{\"a\":2}")))
        assertTrue(decision is AgentLoopGuard.GuardDecision.Continue)
    }

    @Test
    fun observeSuccessBetweenRetriesClearsHardRepeatCount() {
        // 截图场景：type_text 失败→观察成功→重试仍失败，不应累计到暂停。
        val guard = AgentLoopGuard()
        var round = 0
        repeat(5) {
            val fail = guard.onToolBatchCompleted(
                ++round,
                listOf(obs(false, name = "type_text", errorCode = "NO_FOCUSED_EDITABLE")),
            )
            assertTrue(fail !is AgentLoopGuard.GuardDecision.HardStop)
            val observed = guard.onToolBatchCompleted(
                ++round,
                listOf(obs(true, name = "observe_screen")),
            )
            assertTrue(observed !is AgentLoopGuard.GuardDecision.HardStop)
        }
    }

    @Test
    fun differentErrorCodeDoesNotCountAsSameRepeat() {
        // 关掉连败熔断单独验证「同工具同参不同错不合并计数」。
        val guard = AgentLoopGuard(
            AgentLoopGuard.Config(hardConsecutiveFailures = 99, hardStopRound = 99),
        )
        listOf("E1", "E2", "E1", "E2", "E1", "E2").forEachIndexed { index, code ->
            val decision = guard.onToolBatchCompleted(
                index + 1,
                listOf(obs(false, name = "type_text", errorCode = code)),
            )
            assertTrue(decision !is AgentLoopGuard.GuardDecision.HardStop)
        }
    }

    @Test
    fun observationFailuresDoNotCountTowardStreaks() {
        val guard = AgentLoopGuard()
        repeat(8) { round ->
            val decision = guard.onToolBatchCompleted(
                round + 1,
                listOf(
                    obs(false, name = "observe_screen"),
                    obs(false, name = "app_inspect"),
                    obs(false, name = "screenshot"),
                ),
            )
            assertTrue(decision !is AgentLoopGuard.GuardDecision.HardStop)
        }
    }

    @Test
    fun consecutiveFailuresHardStopAtSixRounds() {
        val guard = AgentLoopGuard()
        repeat(5) { round ->
            val decision = guard.onToolBatchCompleted(
                round + 1,
                listOf(obs(false, sig = "{\"a\":$round}")),
            )
            assertTrue(decision !is AgentLoopGuard.GuardDecision.HardStop)
        }
        val sixth = guard.onToolBatchCompleted(6, listOf(obs(false, sig = "{\"a\":9}")))
        assertTrue(sixth is AgentLoopGuard.GuardDecision.HardStop)
    }

    @Test
    fun roundCapExtendsWhileProgressingButStopsWhenStuck() {
        val progressing = AgentLoopGuard()
        var decision: AgentLoopGuard.GuardDecision = AgentLoopGuard.GuardDecision.Continue
        for (round in 1..40) {
            decision = progressing.onToolBatchCompleted(
                round,
                listOf(obs(true, name = "write_file", sig = "{\"a\":$round}")),
            )
        }
        // 第 40 轮仍在推进：延长而非暂停。
        assertTrue(decision is AgentLoopGuard.GuardDecision.SoftRemind)
        val afterExtension = progressing.onToolBatchCompleted(
            41,
            listOf(obs(true, name = "write_file", sig = "{\"a\":41}")),
        )
        assertTrue(afterExtension !is AgentLoopGuard.GuardDecision.HardStop)

        val stuck = AgentLoopGuard()
        var stuckDecision: AgentLoopGuard.GuardDecision = AgentLoopGuard.GuardDecision.Continue
        for (round in 1..40) {
            // 纯观察成功不算推进，轮次耗尽仍硬熔断。
            stuckDecision = stuck.onToolBatchCompleted(
                round,
                listOf(obs(true, name = "observe_screen")),
            )
        }
        assertTrue(stuckDecision is AgentLoopGuard.GuardDecision.HardStop)
        assertEquals(
            AgentLoopGuard.REASON_MAX_ROUNDS,
            (stuckDecision as AgentLoopGuard.GuardDecision.HardStop).reasonCode,
        )
    }

    @Test
    fun pureChatHasNoToolsAndDevFilters() {
        fun tool(name: String) = JSONObject().put("function", JSONObject().put("name", name))
        val tools = JSONArray()
            .put(tool("read_file"))
            .put(tool("terminal"))
            .put(tool("launch_app"))
            .put(tool("plugin_list"))
            .put(tool("plugin_demo_tool"))
            .put(tool("skills_list"))
            .put(tool("skills_read"))
            .put(tool("mcp_demo"))
            .put(tool("generate_image"))
        assertEquals(0, AgentToolProfile.PURE_CHAT.filterTools(tools).length())
        assertEquals(9, AgentToolProfile.ALL.filterTools(tools).length())
        val dev = AgentToolProfile.FOCUS_DEV.filterTools(tools)
        val devNames = (0 until dev.length()).map {
            dev.getJSONObject(it).getJSONObject("function").getString("name")
        }
        // 开发档只留开发面：插件/技能/MCP 附加工具不入目录。
        assertEquals(listOf("read_file", "terminal"), devNames)
    }

    @Test
    fun dispatchRejectionByProfile() {
        assertTrue(AgentToolProfile.PURE_CHAT.rejectionJson("read_file")!!.contains("TOOL_PROFILE_NOT_ALLOWED"))
        assertTrue(AgentToolProfile.PURE_CHAT.rejectionJson("plugin_list")!!.contains("纯聊档"))
        assertTrue(AgentToolProfile.FOCUS_DEV.rejectionJson("plugin_list")!!.contains("开发档"))
        assertTrue(AgentToolProfile.FOCUS_DEV.rejectionJson("skills_list") != null)
        assertTrue(AgentToolProfile.FOCUS_DEV.rejectionJson("mcp_demo") != null)
        assertEquals(null, AgentToolProfile.FOCUS_DEV.rejectionJson("read_file"))
        assertEquals(null, AgentToolProfile.ALL.rejectionJson("plugin_list"))
    }
}
