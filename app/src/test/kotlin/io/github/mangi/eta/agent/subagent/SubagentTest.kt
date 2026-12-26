package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.model.AgentLoop
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubagentTest {
    @Test
    fun builtinProfilesEnforceReadOnlyAndForbidRecursiveOrGuiTools() {
        val fullCatalog = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            memoryTools = true,
            capabilities = AgentToolCapabilities(rootAvailable = true),
        ).also { it.put(AgentSubagentToolCatalog.schema()) }

        SubagentProfile.BUILTIN_PROFILES.forEach { profile ->
            val allowed = profile.filterTools(fullCatalog).toolNames()
            assertFalse("subagent" in allowed)
            assertFalse("observe_screen" in allowed)
            assertFalse("tap_element" in allowed)
            assertFalse("type_text" in allowed)
            assertFalse("browser_use" in allowed)
            assertFalse("memory_write" in allowed)
            assertTrue("filtered tools must not be empty for ${profile.name}", allowed.isNotEmpty())
            // device-inspector 按最小权限只给设备只读工具，不给文件/联网；file-organizer 不联网。
            if (profile.name != "device-inspector") {
                assertTrue("read_file" in allowed)
                assertTrue("glob_files" in allowed)
                assertTrue("grep_files" in allowed)
            }
            if (profile.name != "device-inspector" && profile.name != "file-organizer") {
                assertTrue("web_search" in allowed)
            }
        }

        val exploreTools = SubagentProfile.EXPLORE.filterTools(fullCatalog).toolNames()
        assertFalse("write_file" in exploreTools)
        assertFalse("edit_file" in exploreTools)
        assertFalse("terminal" in exploreTools)

        val planTools = SubagentProfile.PLAN.filterTools(fullCatalog).toolNames()
        assertFalse("write_file" in planTools)
        assertFalse("edit_file" in planTools)
        assertFalse("terminal" in planTools)

        val coderTools = SubagentProfile.CODER.filterTools(fullCatalog).toolNames()
        assertTrue("write_file" in coderTools)
        assertTrue("edit_file" in coderTools)
        assertTrue("terminal" in coderTools)
    }

    @Test
    fun builtinCatalogIsCompleteUniqueWellFormedAndAdvertised() {
        // 长任务常见分工的内置清单：调研/规划/代码/写作/数据/文件/终端运维/手机只读巡检/审查验收。
        val expected = listOf(
            "explore", "researcher", "plan", "coder", "writer", "data-analyst",
            "file-organizer", "terminal-ops", "device-inspector", "bug-hunter",
            "code-reviewer", "verifier", "test-runner", "release-verifier", "regression-guard",
        )
        assertEquals(expected, SubagentProfile.BUILTIN_PROFILES.map { it.name })
        assertEquals(expected.toSet(), SubagentProfile.BUILTIN_NAMES)

        val guidance = SubagentDispatchPolicy.systemGuidance()
        val schemaText = AgentSubagentToolCatalog.schema(SubagentProfile.BUILTIN_PROFILES).toString()
        SubagentProfile.BUILTIN_PROFILES.forEach { profile ->
            assertTrue(profile.builtin)
            assertTrue("summary blank: ${profile.name}", profile.summary.isNotBlank())
            assertTrue("whenToUse blank: ${profile.name}", profile.whenToUse.isNotBlank())
            assertTrue("roleInstruction blank: ${profile.name}", profile.roleInstruction.isNotBlank())
            assertNotNull("summaryRes missing (i18n): ${profile.name}", profile.summaryRes)
            assertTrue("toolHighlights empty: ${profile.name}", profile.toolHighlights.isNotEmpty())
            // 高亮工具必须真的在白名单内（personal_data 是 explore 的伪工具名，代表个人数据只读集）。
            profile.toolHighlights.filter { it != "personal_data" }.forEach { tool ->
                assertTrue("${profile.name} highlight not allowed: $tool", profile.isToolAllowed(tool))
            }
            assertTrue(profile.buildSystemPrompt().contains(profile.roleInstruction))
            // 派发指导与工具 Schema 必须能看到每个内置预设，避免新增后主模型不知道能派。
            assertTrue("guidance missing ${profile.name}", guidance.contains(profile.name))
            assertTrue("schema missing ${profile.name}", schemaText.contains(profile.name))
            // 按名解析必须命中内置定义本身，而不是生成临时专职。
            val resolved = SubagentProfile.resolve(
                name = profile.name,
                catalog = SubagentProfile.BUILTIN_PROFILES,
            )
            assertEquals(profile.name, resolved.name)
            assertTrue(resolved.builtin)
        }
    }

    @Test
    fun builtinProfilesRespectReadWriteAndSensitiveBoundaries() {
        fun profile(name: String) = SubagentProfile.BUILTIN_PROFILES.first { it.name == name }

        // 全体红线：递归派发、GUI/虚拟屏、浏览器、记忆写、守护进程、向用户提问、任务清单、凭证读取。
        SubagentProfile.BUILTIN_PROFILES.forEach { builtin ->
            SubagentProfile.FORBIDDEN_TOOLS.forEach { tool ->
                assertFalse("${builtin.name} must forbid $tool", builtin.isToolAllowed(tool))
            }
            assertFalse("${builtin.name} ask_user_question", builtin.isToolAllowed("ask_user_question"))
            assertFalse("${builtin.name} update_task_list", builtin.isToolAllowed("update_task_list"))
            assertFalse(
                "${builtin.name} read_credentials",
                builtin.isToolAllowed("read_credentials", """{"kind":"sms_code"}"""),
            )
            assertFalse(
                "${builtin.name} device_control",
                builtin.isToolAllowed("device_control", """{"action":"volume","stream":"media","percent":50}"""),
            )
        }

        // researcher：只读调研，不碰个人数据与终端。
        val researcher = profile("researcher")
        assertTrue(researcher.isToolAllowed("web_search"))
        assertTrue(researcher.isToolAllowed("fetch_url"))
        assertTrue(researcher.isToolAllowed("image_search"))
        assertFalse(researcher.isToolAllowed("write_file"))
        assertFalse(researcher.isToolAllowed("edit_file"))
        assertFalse(researcher.isToolAllowed("terminal"))
        assertFalse(researcher.isToolAllowed("personal_search", """{"source":"bills"}"""))
        assertFalse(researcher.isToolAllowed("calendar", """{"action":"search","query":"周会"}"""))

        // writer：可写成稿，无终端。
        val writer = profile("writer")
        assertTrue(writer.isToolAllowed("write_file"))
        assertTrue(writer.isToolAllowed("edit_file"))
        assertFalse(writer.isToolAllowed("terminal"))
        assertFalse(writer.isToolAllowed("personal_search", """{"source":"messages"}"""))

        // data-analyst：终端+产物可写，个人数据收窄到账单/订单/日程只读。
        val analyst = profile("data-analyst")
        assertTrue(analyst.isToolAllowed("terminal"))
        assertTrue(analyst.isToolAllowed("write_file"))
        assertTrue(analyst.isToolAllowed("summarize_bills"))
        assertTrue(analyst.isToolAllowed("personal_search", """{"source":"bills"}"""))
        assertFalse(analyst.isToolAllowed("personal_search", """{"source":"messages"}"""))
        assertFalse(analyst.isToolAllowed("personal_search", """{"source":"contacts"}"""))
        assertTrue(analyst.isToolAllowed("calendar", """{"action":"search","query":"差旅"}"""))
        assertFalse(analyst.isToolAllowed("calendar", """{"action":"create","title":"差旅"}"""))

        // file-organizer：可整理文件，不联网、不查个人数据（仅文件搜索）。
        val organizer = profile("file-organizer")
        assertTrue(organizer.isToolAllowed("terminal"))
        assertTrue(organizer.isToolAllowed("write_file"))
        assertTrue(organizer.isToolAllowed("personal_search", """{"source":"files"}"""))
        assertFalse(organizer.isToolAllowed("personal_search", """{"source":"bills"}"""))
        assertFalse(organizer.isToolAllowed("web_search"))

        // terminal-ops / verifier：有终端做处置/验证，但无文件编辑工具。
        listOf("terminal-ops", "verifier").forEach { name ->
            val ops = profile(name)
            assertTrue("$name terminal", ops.isToolAllowed("terminal"))
            assertFalse("$name write_file", ops.isToolAllowed("write_file"))
            assertFalse("$name edit_file", ops.isToolAllowed("edit_file"))
            assertFalse("$name terminal_daemon", ops.isToolAllowed("terminal_daemon"))
        }
        assertTrue(profile("terminal-ops").isToolAllowed("device_info", """{"target":"logcat"}"""))
        assertTrue(profile("verifier").isToolAllowed("read_image"))

        // device-inspector：手机只读巡检，无文件/联网/终端/GUI，闹钟只读不写。
        val inspector = profile("device-inspector")
        assertTrue(inspector.isToolAllowed("device_info", """{"target":"status"}"""))
        assertTrue(inspector.isToolAllowed("alarm", """{"action":"list_alarms"}"""))
        assertFalse(inspector.isToolAllowed("alarm", """{"action":"create_alarm","hour":8,"minute":0}"""))
        assertFalse(inspector.isToolAllowed("read_file"))
        assertFalse(inspector.isToolAllowed("web_search"))
        assertFalse(inspector.isToolAllowed("terminal"))
        assertFalse(inspector.isToolAllowed("write_file"))
        assertFalse(inspector.isToolAllowed("launch_app"))
        assertFalse(inspector.isToolAllowed("observe_screen"))
        assertFalse(inspector.isToolAllowed("personal_search", """{"source":"messages"}"""))
        assertTrue(inspector.isToolAllowed("personal_search", """{"source":"active_notifications"}"""))

        // 只读预设经 resolve 附加 tools 仍不能提权（新预设与 explore/plan 同规则）。
        val escalated = SubagentProfile.resolve(
            name = "researcher",
            catalog = SubagentProfile.BUILTIN_PROFILES,
            customTools = listOf("terminal", "write_file", "*"),
        )
        assertFalse(escalated.isToolAllowed("terminal"))
        assertFalse(escalated.isToolAllowed("write_file"))
        assertTrue(escalated.isToolAllowed("web_search"))
    }

    @Test
    fun customSubagentProfileCanBeSavedDiscoveredAndFilteredSafely() {
        val tempDir = java.nio.file.Files.createTempDirectory("eta-subagent-test").toFile()
        try {
            val saved = SubagentProfileCatalog.saveCustomProfile(
                name = "bill-analyzer",
                description = "专门检索与汇总个人账单与订单",
                whenToUse = "当用户需要统计账单或查询订单时使用",
                tools = listOf("summarize_bills", "search_personal_orders", "observe_screen", "subagent"),
                prompt = "你是专门负责账单分析的 Subagent。",
                agentsDir = tempDir,
            )
            assertFalse(saved.builtin)
            assertEquals("bill-analyzer", saved.name)
            assertTrue(saved.isToolAllowed("summarize_bills"))
            assertTrue(saved.isToolAllowed("search_personal_orders"))
            assertFalse(saved.isToolAllowed("observe_screen"))
            assertFalse(saved.isToolAllowed("subagent"))
            assertFalse(saved.isToolAllowed("subagent_profile"))
            assertFalse(saved.isToolAllowed("write_file"))

            val all = SubagentProfileCatalog.listAll(tempDir)
            assertTrue(all.any { it.name == "bill-analyzer" && !it.builtin })
            val schemaText = AgentSubagentToolCatalog.schema(all).toString()
            assertTrue(schemaText.contains("bill-analyzer"))

            assertTrue(SubagentProfileCatalog.deleteCustomProfile("bill-analyzer", tempDir))
            assertFalse(SubagentProfileCatalog.listAll(tempDir).any { it.name == "bill-analyzer" })

            // 未保存在磁盘的任意 subagent_type 可直接当场生成临时专职 Subagent 运行，不落盘
            val ephemeral = SubagentProfile.resolve(
                name = "ad-hoc-auditor",
                catalog = SubagentProfileCatalog.listAll(tempDir),
                customRole = "专门核对近三天通知与日程冲突",
                customTools = listOf("search_calendar_events", "recent_notifications", "observe_screen"),
            )
            assertEquals("ad-hoc-auditor", ephemeral.name)
            assertTrue(ephemeral.isToolAllowed("search_calendar_events"))
            assertTrue(ephemeral.isToolAllowed("recent_notifications"))
            assertFalse(ephemeral.isToolAllowed("observe_screen"))
            assertFalse(ephemeral.isToolAllowed("write_file"))
            assertFalse(SubagentProfileCatalog.listAll(tempDir).any { it.name == "ad-hoc-auditor" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun agentLoopExecutesMultipleSubagentCallsInParallelAndPreservesOrder() {
        val startedLatch = CountDownLatch(2)
        val releaseLatch = CountDownLatch(1)
        val events = mutableListOf<AgentEvent>()

        val provider = object : AgentProviderClient {
            override val id: String = "fake-provider"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                streamingText = true,
                streamingToolCalls = true,
                imageInput = false,
                toolResultImages = false,
                strictTools = false,
                parallelToolCalls = true,
            )
            private var callCount = 0
            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                callCount += 1
                if (callCount == 1) {
                    val toolCalls = JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "call_1")
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "subagent")
                                        .put(
                                            "arguments",
                                            JSONObject()
                                                .put("subagent_type", "explore")
                                                .put("description", "检索日历")
                                                .put("prompt", "查找本周日历")
                                                .toString(),
                                        ),
                                ),
                        )
                        .put(
                            JSONObject()
                                .put("id", "call_2")
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject()
                                        .put("name", "subagent")
                                        .put(
                                            "arguments",
                                            JSONObject()
                                                .put("subagent_type", "coder")
                                                .put("description", "检查日志")
                                                .put("prompt", "分析错误日志")
                                                .toString(),
                                        ),
                                ),
                        )
                    return ProviderResponse(
                        assistantMessage = JSONObject()
                            .put("role", "assistant")
                            .put("content", "")
                            .put("finish_reason", "tool_calls")
                            .put("tool_calls", toolCalls),
                    )
                }
                return ProviderResponse(
                    assistantMessage = JSONObject()
                        .put("role", "assistant")
                        .put("content", "汇总完成")
                        .put("finish_reason", "stop"),
                )
            }
        }

        val tools = JSONArray().put(AgentSubagentToolCatalog.schema())
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "开始"))
        val loop = AgentLoop(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.com/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
            ),
            messages = messages,
            tools = tools,
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                startedLatch.countDown()
                // 只有两个调用真正并发进入时，startedLatch 才能归零。
                assertTrue(
                    "Multiple subagent tool calls in the same turn must run concurrently",
                    startedLatch.await(3, TimeUnit.SECONDS),
                )
                releaseLatch.countDown()
                val snapshot = SubagentActivitySnapshot(
                    subagentId = "sub_${call.id}",
                    subagentType = "explore",
                    description = call.id,
                    status = SubagentActivitySnapshot.STATUS_COMPLETED,
                    output = "result-${call.id}",
                ).encode()
                AgentModelClient.ToolResult(
                    content = JSONObject()
                        .put("ok", true)
                        .put("tool_calls", 2)
                        .put("summary", "result-${call.id}")
                        .toString(),
                    command = snapshot,
                )
            },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = { synchronized(events) { events += it } },
        )

        val result = loop.run()
        assertEquals("汇总完成", result.content)
        val toolMessages = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .filter { it.optString("role") == "tool" }
        assertEquals(listOf("call_1", "call_2"), toolMessages.map { it.optString("tool_call_id") })

        val finishedEvents = events.filterIsInstance<AgentEvent.ToolFinished>()
        assertEquals(2, finishedEvents.size)
        finishedEvents.forEach { finished ->
            assertNotNull(SubagentActivitySnapshot.decode(finished.command))
        }
    }

    @Test
    fun subagentProgressEventRoundTripsThroughRuntimeWire() {
        val snapshot = SubagentActivitySnapshot(
            subagentId = "sub_1",
            subagentType = "explore",
            description = "检索近期便签",
            prompt = "查找最近 7 天的便签记录",
            model = "GPT-5.4 Mini",
            status = SubagentActivitySnapshot.STATUS_RUNNING,
            currentAction = "正在调用 search_notes",
            steps = listOf(
                SubagentStepSnapshot(
                    id = "tool-1-tc1",
                    kind = SubagentStepSnapshot.KIND_TOOL,
                    title = "查询便签",
                    detail = "",
                    status = SubagentStepSnapshot.STATUS_RUNNING,
                    toolName = "search_notes",
                ),
            ),
        )
        val event = AgentEvent.SubagentProgress(
            round = 2,
            toolCallId = "call_99",
            subagentId = "sub_1",
            subagentType = "explore",
            snapshotJson = snapshot.encode(),
        )
        val bundle = AgentRuntimeWire.eventToBundle(event)
        val decoded = AgentRuntimeWire.eventFromBundle(bundle) as? AgentEvent.SubagentProgress
        assertEquals(event, decoded)
        assertEquals(snapshot, SubagentActivitySnapshot.decode(decoded?.snapshotJson))
    }

    @Test
    fun subagentUsageSnapshotRoundTripsInsideActivitySnapshot() {
        val snapshot = SubagentActivitySnapshot(
            subagentId = "sub_2",
            subagentType = "explore",
            description = "统计",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            usage = SubagentUsageSnapshot(
                inputTokens = 12_000,
                cachedTokens = 9_600,
                cacheWriteTokens = 800,
                outputTokens = 450,
                reasoningTokens = 120,
                llmMs = 2_400L,
            ),
        )
        val decoded = SubagentActivitySnapshot.decode(snapshot.encode())
        assertEquals(snapshot, decoded)
    }

    @Test
    fun oversizedSnapshotEncodesWithinWireBudgetAndPreservesTotalsAndSurrogates() {
        val emojiUnit = "🚀🔥"
        val steps = (1..48).map { index ->
            SubagentStepSnapshot(
                id = "tool-1-call_$index",
                kind = if (index % 3 == 0) SubagentStepSnapshot.KIND_THINKING else SubagentStepSnapshot.KIND_TOOL,
                title = "步骤 $index \"引号\" \\ 反斜杠 $emojiUnit",
                detail = ("详情内容$index\\\"\n$emojiUnit").repeat(160),
                status = SubagentStepSnapshot.STATUS_SUCCESS,
                toolName = if (index % 3 == 0) "" else "read_file",
            )
        }
        val expectedToolSteps = steps.count { it.kind == SubagentStepSnapshot.KIND_TOOL }
        val usage = SubagentUsageSnapshot(
            inputTokens = 48_000,
            cachedTokens = 36_000,
            cacheWriteTokens = 1_200,
            outputTokens = 2_400,
            reasoningTokens = 600,
            llmMs = 15_200L,
        )
        val huge = SubagentActivitySnapshot(
            subagentId = "sub_oversized",
            subagentType = "coder",
            description = "长任务压力测试 $emojiUnit",
            prompt = ("任务要求 $emojiUnit\n").repeat(600),
            model = "Test Model",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            currentAction = "完成 · $expectedToolSteps 次工具调用",
            steps = steps,
            output = ("汇报行 \"quoted\" $emojiUnit\n").repeat(600),
            usage = usage,
        )

        val encoded = huge.encodeForWire()
        assertTrue(
            "encodeForWire length=${encoded.length} must stay within WIRE_BUDGET_CHARS",
            encoded.length <= SubagentActivitySnapshot.WIRE_BUDGET_CHARS,
        )
        assertFalse("UTF-16 surrogate pair must not be split", hasUnpairedSurrogate(encoded))

        val decoded = SubagentActivitySnapshot.decode(encoded)
        assertNotNull(decoded)
        assertEquals(SubagentActivitySnapshot.STATUS_COMPLETED, decoded!!.status)
        assertEquals(usage, decoded.usage)
        assertEquals(expectedToolSteps, decoded.toolStepCount)
        assertTrue("Earlier steps should be recorded as omitted when trimmed", decoded.omittedSteps > 0 || decoded.steps.size == steps.size)
        if (decoded.steps.isNotEmpty()) {
            assertEquals(steps.last().id, decoded.steps.last().id)
        }
    }

    @Test
    fun runtimeWireSanitizesOversizedSubagentSnapshotsWithoutCorruptingJson() {
        val steps = (1..24).map { index ->
            SubagentStepSnapshot(
                id = "tool-$index",
                kind = SubagentStepSnapshot.KIND_TOOL,
                title = "读取文件 $index",
                detail = "x".repeat(1_800),
                status = SubagentStepSnapshot.STATUS_SUCCESS,
                toolName = "read_file",
            )
        }
        val usage = SubagentUsageSnapshot(inputTokens = 20_000, cachedTokens = 15_000, outputTokens = 800, llmMs = 4_200L)
        val rawOversizedJson = SubagentActivitySnapshot(
            subagentId = "sub_wire",
            subagentType = "explore",
            description = "跨进程超限兜底",
            status = SubagentActivitySnapshot.STATUS_COMPLETED,
            steps = steps,
            output = "总结内容".repeat(2_000),
            usage = usage,
        ).encode()
        assertTrue("Raw snapshot must exceed 16_000 chars to exercise wire guard", rawOversizedJson.length > 16_000)

        val progressBundle = AgentRuntimeWire.eventToBundle(
            AgentEvent.SubagentProgress(
                round = 1,
                toolCallId = "call_progress",
                subagentId = "sub_wire",
                subagentType = "explore",
                snapshotJson = rawOversizedJson,
            ),
        )
        val decodedProgress = AgentRuntimeWire.eventFromBundle(progressBundle) as? AgentEvent.SubagentProgress
        val progressSnapshot = SubagentActivitySnapshot.decode(decodedProgress?.snapshotJson)
        assertNotNull(progressSnapshot)
        assertEquals(24, progressSnapshot!!.toolStepCount)
        assertEquals(usage, progressSnapshot.usage)

        val finishedBundle = AgentRuntimeWire.eventToBundle(
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_progress",
                name = AgentSubagentToolCatalog.TOOL_NAME,
                resultSummary = "完成 · 24 次工具调用",
                imageCount = 0,
                imageBytes = 0,
                success = true,
                command = rawOversizedJson,
            ),
        )
        val decodedFinished = AgentRuntimeWire.eventFromBundle(finishedBundle) as? AgentEvent.ToolFinished
        val finishedSnapshot = SubagentActivitySnapshot.decode(decodedFinished?.command)
        assertNotNull(finishedSnapshot)
        assertEquals(24, finishedSnapshot!!.toolStepCount)
        assertEquals(usage, finishedSnapshot.usage)
    }

    @Test
    fun readOnlyPresetsCannotBeEscalatedAndDefaultWildcardExcludesDeviceWriteTools() {
        val escalatedExplore = SubagentProfile.resolve(
            name = "explore",
            customTools = listOf("terminal", "write_file", "*"),
        )
        assertFalse(escalatedExplore.isToolAllowed("terminal"))
        assertFalse(escalatedExplore.isToolAllowed("write_file"))
        assertTrue(escalatedExplore.isToolAllowed("read_file"))

        val narrowedExplore = SubagentProfile.resolve(
            name = "explore",
            customTools = listOf("read_file", "terminal"),
        )
        assertTrue(narrowedExplore.isToolAllowed("read_file"))
        assertFalse(narrowedExplore.isToolAllowed("glob_files"))
        assertFalse(narrowedExplore.isToolAllowed("terminal"))

        val defaultEphemeral = SubagentProfile.resolve(name = "log-auditor")
        assertTrue(defaultEphemeral.isToolAllowed("read_file"))
        assertTrue(defaultEphemeral.isToolAllowed("terminal"))
        assertFalse(defaultEphemeral.isToolAllowed("set_setting"))
        assertFalse(defaultEphemeral.isToolAllowed("set_volume"))
        assertFalse(defaultEphemeral.isToolAllowed("app_state_control"))
        assertFalse(defaultEphemeral.isToolAllowed("observe_screen"))

        val explicitAlarm = SubagentProfile.resolve(
            name = "alarm-helper",
            customTools = listOf("set_alarm", "observe_screen"),
        )
        assertTrue(explicitAlarm.isToolAllowed("set_alarm"))
        assertFalse(explicitAlarm.isToolAllowed("observe_screen"))
    }

    @Test
    fun customProfileYamlQuotesAndBackslashesRoundTripWithoutDuplication() {
        val tempDir = java.nio.file.Files.createTempDirectory("eta-subagent-yaml-test").toFile()
        try {
            val description = "专门解析 \"JSON\" 与路径 C:\\work\\logs: 快速定位"
            val whenToUse = "当需要分析 \"错误\" 或 C:\\temp 下的日志时"
            val first = SubagentProfileCatalog.saveCustomProfile(
                name = "quote-tester",
                description = description,
                whenToUse = whenToUse,
                prompt = "请直接返回结论。",
                agentsDir = tempDir,
            )
            assertEquals(description, first.summary)
            assertEquals(whenToUse, first.whenToUse)

            // 模拟设置页二次编辑保存，确认反斜杠不会翻倍。
            val second = SubagentProfileCatalog.saveCustomProfile(
                name = first.name,
                description = first.summary,
                whenToUse = first.whenToUse,
                prompt = first.roleInstruction,
                agentsDir = tempDir,
            )
            assertEquals(description, second.summary)
            assertEquals(whenToUse, second.whenToUse)
            assertTrue(SubagentProfileCatalog.existsCustomProfile("quote-tester", tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sessionStoreBoundsHistoryAtUserBoundaryAndClearsByConversation() {
        val key = "conv-subagent-bound-test"
        SubagentSessionStore.clearConversation(key)
        try {
            val entry = SubagentSessionStore.create(key, SubagentProfile.EXPLORE)
            val messages = (1..40).flatMap { index ->
                listOf(
                    AgentModelClient.ConversationMessage(role = "user", content = "q-$index"),
                    AgentModelClient.ConversationMessage(role = "assistant", content = "a-$index"),
                )
            }
            SubagentSessionStore.complete(key, entry.subagentId, messages)
            val stored = SubagentSessionStore.get(key, entry.subagentId)
            assertNotNull(stored)
            assertTrue(stored!!.history.size <= 64)
            assertEquals("user", stored.history.first().role)
            assertEquals("a-40", stored.history.last().content)

            SubagentSessionStore.clearConversation(key)
            assertEquals(null, SubagentSessionStore.get(key, entry.subagentId))
        } finally {
            SubagentSessionStore.clearConversation(key)
        }
    }

    @Test
    fun consolidatedToolsAreNarrowedForExploreAndMappedForLegacyAllowlists() {
        val fullCatalog = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            memoryTools = true,
            capabilities = AgentToolCapabilities(rootAvailable = true, lsposedAvailable = true),
        )

        val exploreFiltered = SubagentProfile.EXPLORE.filterTools(fullCatalog)
        val exploreNames = exploreFiltered.toolNames()
        assertFalse("device_control" in exploreNames)
        assertTrue("calendar" in exploreNames)
        assertTrue("alarm" in exploreNames)
        assertTrue("note" in exploreNames)
        assertTrue(SubagentProfile.EXPLORE.isToolAllowed("calendar", """{"action":"search","query":"周会"}"""))
        assertFalse(SubagentProfile.EXPLORE.isToolAllowed("calendar", """{"action":"create","title":"周会"}"""))
        assertFalse(SubagentProfile.EXPLORE.isToolAllowed("device_control", """{"action":"volume","stream":"media","percent":50}"""))

        val legacyScoped = SubagentProfile.resolve(
            name = "legacy-scoped",
            catalog = emptyList(),
            customRole = "仅允许查日程和账单",
            customTools = listOf("search_calendar_events", "summarize_bills"),
        )
        val legacyFiltered = legacyScoped.filterTools(fullCatalog)
        assertTrue("calendar" in legacyFiltered.toolNames())
        assertTrue("summarize_bills" in legacyFiltered.toolNames())
        assertFalse("note" in legacyFiltered.toolNames())
        assertTrue(legacyScoped.isToolAllowed("calendar", """{"action":"search","query":"差旅"}"""))
        assertFalse(legacyScoped.isToolAllowed("calendar", """{"action":"create","title":"差旅"}"""))

        val personalOnly = SubagentProfile.resolve(
            name = "personal-only",
            catalog = emptyList(),
            customRole = "仅允许个人数据只读",
            customTools = listOf("personal_data"),
        )
        assertTrue(personalOnly.isToolAllowed("personal_search", """{"source":"bills"}"""))
        assertTrue(personalOnly.isToolAllowed("calendar", """{"action":"read","event_id":"1"}"""))
        assertFalse(personalOnly.isToolAllowed("calendar", """{"action":"delete","event_id":"1"}"""))
        assertFalse(personalOnly.isToolAllowed("device_control", """{"action":"volume","stream":"media","percent":20}"""))
    }

    @Test
    fun dispatchPolicyCapsParallelBatchAndSummaryWithGuidance() {
        assertEquals(3, SubagentDispatchPolicy.MAX_PARALLEL)
        assertEquals(8, SubagentDispatchPolicy.MAX_PER_BATCH)
        assertEquals(0, SubagentDispatchPolicy.acceptedCount(0))
        assertEquals(3, SubagentDispatchPolicy.acceptedCount(3))
        assertEquals(8, SubagentDispatchPolicy.acceptedCount(20))
        assertFalse(SubagentDispatchPolicy.isQueued(2))
        assertTrue(SubagentDispatchPolicy.isQueued(3))
        assertEquals(0, SubagentDispatchPolicy.queuePosition(2))
        assertEquals(1, SubagentDispatchPolicy.queuePosition(3))
        assertEquals(5, SubagentDispatchPolicy.queuePosition(7))
        // 单份重试上限 1 次：首次失败可重试，第二次失败/取消不可重试。
        assertEquals(1, SubagentDispatchPolicy.MAX_RETRIES)
        assertTrue(SubagentDispatchPolicy.isRetryable(1, cancelled = false))
        assertFalse(SubagentDispatchPolicy.isRetryable(2, cancelled = false))
        assertFalse(SubagentDispatchPolicy.isRetryable(1, cancelled = true))

        val (short, shortTruncated) = SubagentDispatchPolicy.truncateSummary("结论")
        assertEquals("结论", short)
        assertFalse(shortTruncated)
        val (long, longTruncated) =
            SubagentDispatchPolicy.truncateSummary("x".repeat(SubagentDispatchPolicy.MAX_SUMMARY_CHARS + 10))
        assertTrue(longTruncated)
        assertEquals(SubagentDispatchPolicy.MAX_SUMMARY_CHARS, long.length)

        val guidance = SubagentDispatchPolicy.systemGuidance()
        // 何时派 / 何时不派 / 数量粒度 / 汇总 / 失败重试，缺一不可。
        listOf(
            "无需用户手动开启分工", "何时派", "何时不派", "强顺序", "需要用户拍板",
            "通常派 2–3 个", "最多 3 个并行", "单轮最多 8 个", "禁止并行改同一文件",
            "白烧 token", "batch_acceptance", "标注分歧点", "单独重试这一份", "summary_truncated",
            "你是协调者", "单个子代理失败不影响其他子代理", "最多重试 1 次",
        ).forEach { assertTrue("guidance missing: $it", guidance.contains(it)) }

        val schemaText = AgentSubagentToolCatalog.schema().toString()
        assertTrue(schemaText.contains("at most 3 concurrently"))
        assertTrue(schemaText.contains("at most 8 per turn"))
        assertFalse(schemaText.contains("as many specialized"))
    }

    @Test
    fun parallelBatchCapsConcurrencyRejectsOverflowAndIsolatesFailure() {
        val current = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val executed = AtomicInteger(0)
        val events = mutableListOf<AgentEvent>()
        var callCount = 0
        val provider = object : AgentProviderClient {
            override val id: String = "fake-provider"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                streamingText = true,
                streamingToolCalls = true,
                imageInput = false,
                toolResultImages = false,
                strictTools = false,
                parallelToolCalls = true,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse {
                callCount += 1
                if (callCount > 1) {
                    return ProviderResponse(
                        assistantMessage = JSONObject()
                            .put("role", "assistant")
                            .put("content", "汇总完成")
                            .put("finish_reason", "stop"),
                    )
                }
                val toolCalls = JSONArray()
                repeat(10) { index ->
                    toolCalls.put(
                        JSONObject()
                            .put("id", "call_${index + 1}")
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", "subagent")
                                    .put(
                                        "arguments",
                                        JSONObject()
                                            .put("subagent_type", "explore")
                                            .put("description", "子任务${index + 1}")
                                            .put("prompt", "执行子任务${index + 1}")
                                            .toString(),
                                    ),
                            ),
                    )
                }
                return ProviderResponse(
                    assistantMessage = JSONObject()
                        .put("role", "assistant")
                        .put("content", "")
                        .put("finish_reason", "tool_calls")
                        .put("tool_calls", toolCalls),
                )
            }
        }
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "开始"))
        val loop = AgentLoop(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.com/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
            ),
            messages = messages,
            tools = JSONArray().put(AgentSubagentToolCatalog.schema()),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                executed.incrementAndGet()
                val now = current.incrementAndGet()
                maxConcurrent.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                try {
                    Thread.sleep(60)
                    if (call.id == "call_3") throw RuntimeException("模拟单个子代理失败")
                    AgentModelClient.ToolResult(
                        content = JSONObject().put("ok", true)
                            .put("summary", "result-${call.id}").toString(),
                    )
                } finally {
                    current.decrementAndGet()
                }
            },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = { synchronized(events) { events += it } },
        )

        assertEquals("汇总完成", loop.run().content)
        // 单批上限 8：只执行 8 个，超额 2 个拒绝；并发永不超过默认 3 路。
        assertEquals(8, executed.get())
        assertTrue("maxConcurrent=${maxConcurrent.get()}", maxConcurrent.get() in 2..3)

        val toolMessages = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .filter { it.optString("role") == "tool" }
        assertEquals((1..10).map { "call_$it" }, toolMessages.map { it.optString("tool_call_id") })
        val results = toolMessages.map { JSONObject(it.optString("content")) }
        // 单个失败隔离：call_3 失败可重试，其余已执行者成功，主任务照常汇总。
        assertFalse(results[2].optBoolean("ok"))
        assertTrue(results[2].optBoolean("retryable"))
        assertTrue(results.filterIndexed { i, _ -> i != 2 && i < 8 }.all { it.optBoolean("ok") })
        assertEquals("SUBAGENT_BATCH_LIMIT", results[8].optString("code"))
        assertEquals("SUBAGENT_BATCH_LIMIT", results[9].optString("code"))

        // 第 4 个起的已接受调用启动行应显示排队状态与排队位。
        val started = events.filterIsInstance<AgentEvent.ToolStarted>()
            .filter { it.name == "subagent" }
        val queued = started.mapNotNull { SubagentActivitySnapshot.decode(it.command) }
            .filter { it.status == SubagentActivitySnapshot.STATUS_QUEUED }
        assertEquals(5, queued.size)
        assertTrue(queued.all { it.currentAction.contains("排队") })
        assertEquals((1..5).toList(), queued.map { it.queuePosition })

        // 验收清单附在最后一份结果上：点名成功/失败/超额与只重试失败份。
        val acceptance = results.last().optString("batch_acceptance")
        assertTrue(acceptance.contains("成功 7 份"))
        assertTrue(acceptance.contains("失败 1 份"))
        assertTrue(acceptance.contains("超额未执行 2 份"))
        assertTrue(acceptance.contains("可单独重试这一份"))
        assertTrue(acceptance.contains("标注分歧点"))
    }

    @Test
    fun batchAcceptanceNoteCountsTruncationAndNonRetryableFailure() {
        // 单份不生成清单，避免给简单派发加噪音。
        assertEquals(null, SubagentDispatchPolicy.batchAcceptanceNote(listOf(JSONObject().put("ok", true))))

        val note = SubagentDispatchPolicy.batchAcceptanceNote(
            listOf(
                JSONObject().put("ok", true).put("description", "查甲")
                    .put("summary_truncated", true),
                JSONObject().put("ok", false).put("description", "查乙")
                    .put("code", "SUBAGENT_FAILED").put("retryable", false),
                JSONObject().put("ok", false).put("code", "SUBAGENT_BATCH_LIMIT"),
            ),
        )!!
        assertTrue(note.contains("成功 1 份"))
        assertTrue(note.contains("失败 1 份"))
        assertTrue(note.contains("超额未执行 1 份"))
        assertTrue(note.contains("查乙"))
        assertTrue(note.contains("不可再重试"))
        assertTrue(note.contains("摘要被截断份：查甲"))
        assertTrue(note.contains("不得说成已完成"))
    }

    @Test
    fun sessionStoreCountsRunsAndFailuresForRetryLimit() {
        val key = "retry-limit-test"
        try {
            val entry = SubagentSessionStore.create(key, SubagentProfile.EXPLORE)
            assertEquals(1, SubagentSessionStore.beginRun(key, entry.subagentId))
            assertEquals(1, SubagentSessionStore.recordFailure(key, entry.subagentId))
            assertTrue(SubagentDispatchPolicy.isRetryable(entry.failures.get(), cancelled = false))
            // resume 单独重试这一份：attempt 递增，第二次失败后不可再重试。
            assertEquals(2, SubagentSessionStore.beginRun(key, entry.subagentId))
            assertEquals(2, SubagentSessionStore.recordFailure(key, entry.subagentId))
            assertFalse(SubagentDispatchPolicy.isRetryable(entry.failures.get(), cancelled = false))
        } finally {
            SubagentSessionStore.clearConversation(key)
        }
    }

    @Test
    fun snapshotTracksQueueAttemptElapsedRetryableAndDecodesLegacy() {
        val snapshot = SubagentActivitySnapshot(
            subagentId = "sub_1",
            description = "查甲",
            status = SubagentActivitySnapshot.STATUS_FAILED,
            queuePosition = 2,
            attempt = 2,
            elapsedMs = 12_345L,
            retryable = true,
        )
        val decoded = SubagentActivitySnapshot.decode(snapshot.encodeForWire())!!
        assertEquals(2, decoded.queuePosition)
        assertEquals(2, decoded.attempt)
        assertEquals(12_345L, decoded.elapsedMs)
        assertTrue(decoded.retryable)

        // 旧版快照缺新字段时回退默认值，不丢状态。
        val legacy = SubagentActivitySnapshot.decode(
            """{"subagentId":"sub_9","subagentType":"explore","description":"旧任务","status":"completed"}""",
        )!!
        assertEquals(0, legacy.queuePosition)
        assertEquals(1, legacy.attempt)
        assertEquals(0L, legacy.elapsedMs)
        assertFalse(legacy.retryable)
    }

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (Character.isHighSurrogate(ch)) {
                if (index + 1 >= text.length || !Character.isLowSurrogate(text[index + 1])) return true
                index += 2
            } else if (Character.isLowSurrogate(ch)) {
                return true
            } else {
                index += 1
            }
        }
        return false
    }

    private fun JSONArray.toolNames(): Set<String> =
        (0 until length()).mapTo(linkedSetOf()) { index ->
            getJSONObject(index).getJSONObject("function").getString("name")
        }
}
