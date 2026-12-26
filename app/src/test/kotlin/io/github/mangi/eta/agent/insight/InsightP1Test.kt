package io.github.mangi.eta.agent.insight

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightP1Test {

    // ---- 上下文构成 ----

    @Test
    fun compositionClassifiesSegmentsAndExcludesImagePayload() {
        val messages = JSONArray()
            .put(msg("system", "你是助手。".repeat(50)))
            .put(msg("system", "持久记忆已启用。\n<memory_core>\n用户偏好简洁\n</memory_core>"))
            .put(msg("system", "已启用 Skills 索引（仅元信息，正文按需加载）：\n- id=ui-design"))
            .put(msg("user", "之前的问题".repeat(20)))
            .put(
                JSONObject().put("role", "assistant").put("content", "之前的回答".repeat(20))
                    .put("_eta_context_summary", true),
            )
            .put(
                JSONObject().put("role", "user").put(
                    "content",
                    JSONArray()
                        .put(JSONObject().put("type", "text").put("text", "看这张图"))
                        .put(
                            JSONObject().put("type", "image_url").put(
                                "image_url",
                                JSONObject().put("url", "data:image/png;base64," + "A".repeat(100_000)),
                            ),
                        ),
                ),
            )
        val tools = JSONArray().put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject().put("name", "read_file").put("description", "读取文件".repeat(30)),
            ),
        )
        val snapshot = ContextComposition.capture(
            sessionId = "s1",
            messages = messages,
            systemCount = 3,
            tools = tools,
            contextWindow = 128_000,
            capturedAtMs = 1L,
        )
        val byKind = snapshot.segments.associateBy { it.kind }
        assertTrue(byKind.getValue(ContextSegmentKind.SYSTEM).estimatedTokens > 0)
        assertTrue(byKind.getValue(ContextSegmentKind.MEMORY).estimatedTokens > 0)
        assertTrue(byKind.getValue(ContextSegmentKind.SKILLS).estimatedTokens > 0)
        assertTrue(byKind.getValue(ContextSegmentKind.TOOLS).estimatedTokens > 0)
        assertTrue(byKind.getValue(ContextSegmentKind.HISTORY).estimatedTokens > 0)
        val current = byKind.getValue(ContextSegmentKind.CURRENT)
        assertEquals(1, current.imageCount)
        // base64 载荷不进文本量：本轮估算 ≈ 一张图占位 + 短文本，远小于 100K 字符。
        assertTrue(current.estimatedTokens < ContextComposition.IMAGE_ESTIMATED_TOKENS + 100)
        assertEquals(1, snapshot.compactionSummaryCount)
        assertEquals(1, snapshot.toolCount)
    }

    @Test
    fun calibratedSegmentsSumToActual() {
        val messages = JSONArray()
            .put(msg("system", "系统".repeat(500)))
            .put(msg("user", "历史".repeat(500)))
            .put(msg("user", "本轮"))
        val snapshot = ContextComposition.capture("s", messages, 1, JSONArray(), null, 1L)
        val calibrated = snapshot.calibratedSegments(actualContextTokens = 10_000)
        assertEquals(10_000L, calibrated.sumOf { it.estimatedTokens })
        // 无实际值时保持估算。
        assertEquals(
            snapshot.estimatedTotalTokens,
            snapshot.calibratedSegments(null).sumOf { it.estimatedTokens },
        )
    }

    @Test
    fun estimateTokensWeightsCjkHigherThanAscii() {
        assertTrue(ContextComposition.estimateTokens("中文中文中文") > ContextComposition.estimateTokens("abcdefghij"))
        assertEquals(0L, ContextComposition.estimateTokens(""))
    }

    // ---- 用量与预算 ----

    @Test
    fun costNeedsPricingAndBudgetOnlyWarns() {
        val noPrice = InsightSettings(dailyBudgetCny = 5.0)
        assertNull(UsageBudget.estimateCostCny(UsageTotals(1_000_000, 0), noPrice))
        assertNull(
            UsageBudget.evaluate(noPrice, UsageTotals(9_000_000, 9_000_000), UsageTotals(), 0L),
        )

        val priced = InsightSettings(
            dailyBudgetCny = 5.0,
            monthlyBudgetCny = 100.0,
            budgetWarnPercent = 80,
            inputPriceCnyPerMillion = 2.0,
            outputPriceCnyPerMillion = 8.0,
        )
        // 今日费用 = 1M*2 + 0.25M*8 = ¥4.00 = 预算 80% → WARN。
        val warn = UsageBudget.evaluate(
            priced,
            UsageTotals(inputTokens = 1_000_000, outputTokens = 250_000),
            UsageTotals(),
            dailyTokenBudget = 0L,
        )
        assertEquals(BudgetAlertLevel.WARN, warn?.level)
        // 超预算 → EXCEEDED，且文案明说仅提醒不中断。
        val exceeded = UsageBudget.evaluate(
            priced,
            UsageTotals(inputTokens = 3_000_000, outputTokens = 0),
            UsageTotals(),
            dailyTokenBudget = 0L,
        )
        assertEquals(BudgetAlertLevel.EXCEEDED, exceeded?.level)
        assertTrue(exceeded!!.message.contains("仅提醒不中断"))
        // 总开关关掉 → 不告警。
        assertNull(
            UsageBudget.evaluate(
                priced.copy(budgetAlertEnabled = false),
                UsageTotals(inputTokens = 3_000_000),
                UsageTotals(),
                dailyTokenBudget = 0L,
            ),
        )
    }

    @Test
    fun dailyTokenBudgetFromAppearanceStillAlerts() {
        val alert = UsageBudget.evaluate(
            InsightSettings(),
            UsageTotals(inputTokens = 900_000, outputTokens = 200_000),
            UsageTotals(),
            dailyTokenBudget = 1_000_000L,
        )
        assertEquals(BudgetAlertLevel.EXCEEDED, alert?.level)
        assertTrue(alert!!.message.contains("今日 token"))
    }

    @Test
    fun settingsNormalizedClamps() {
        val normalized = InsightSettings(
            dailyBudgetCny = -1.0,
            budgetWarnPercent = 10,
            inputPriceCnyPerMillion = Double.NaN,
            visionBridgeMaxImages = 99,
            visionBridgeModelId = "  m1 ",
        ).normalized()
        assertEquals(0.0, normalized.dailyBudgetCny, 0.0)
        assertEquals(50, normalized.budgetWarnPercent)
        assertEquals(0.0, normalized.inputPriceCnyPerMillion, 0.0)
        assertEquals(8, normalized.visionBridgeMaxImages)
        assertEquals("m1", normalized.visionBridgeModelId)
    }

    // ---- MCP 健康诊断 ----

    @Test
    fun mcpDiagnoseReportsOkFailedDisabledAndSortsFailedFirst() = runBlocking {
        val ok = server("ok", "正常服务")
        val bad = server("bad", "坏服务")
        val off = server("off", "禁用服务", enabled = false)
        val report = McpHealth.diagnoseAll(
            servers = listOf(ok, bad, off),
            timeoutMs = 5_000,
            probe = { server ->
                if (server.id == "bad") throw IllegalStateException("连接被拒绝")
                server.copy(
                    tools = listOf(tool("t1"), tool("t2")),
                    enabledToolNames = setOf("t1"),
                    lastProtocolVersion = "2025-11-25",
                )
            },
            nowMs = { 1_000L },
        )
        assertEquals("bad", report.results.first().serverId)
        val byId = report.results.associateBy { it.serverId }
        assertEquals(McpHealthState.OK, byId.getValue("ok").state)
        assertEquals(2, byId.getValue("ok").toolCount)
        assertEquals(1, byId.getValue("ok").enabledToolCount)
        assertEquals(McpHealthState.FAILED, byId.getValue("bad").state)
        assertTrue(byId.getValue("bad").error!!.contains("连接被拒绝"))
        assertEquals(McpHealthState.DISABLED, byId.getValue("off").state)
        assertEquals(1, report.failedCount)
        assertTrue(report.summary.contains("1 个异常"))
    }

    @Test
    fun mcpDiagnoseTimeoutIsFailedNotHang() = runBlocking {
        val report = McpHealth.diagnoseAll(
            servers = listOf(server("slow", "慢服务")),
            timeoutMs = 50,
            probe = {
                kotlinx.coroutines.delay(10_000)
                it
            },
        )
        assertEquals(McpHealthState.FAILED, report.results.single().state)
        assertTrue(report.results.single().error!!.contains("超时"))
    }

    // ---- 图片理解桥 ----

    @Test
    fun pickBridgeModelPrefersVisionWithCredentials() {
        val textOnly = model("deepseek", vision = false)
        val visionNoKey = provider("p1", apiKey = "", models = listOf(model("v1", vision = true)))
        val vision = provider("p2", apiKey = "k", models = listOf(textOnly, model("v2", vision = true)))
        val picked = VisionBridge.pickBridgeModel(listOf(visionNoKey, vision), InsightSettings())
        assertEquals("v2", picked?.model?.id)
        // 指定模型不可用时不悄悄换别的。
        assertNull(
            VisionBridge.pickBridgeModel(
                listOf(vision),
                InsightSettings(visionBridgeModelId = "deepseek"),
            ),
        )
        // 指定可用模型时用指定的。
        assertEquals(
            "v2",
            VisionBridge.pickBridgeModel(
                listOf(vision),
                InsightSettings(visionBridgeModelId = "v2"),
            )?.model?.id,
        )
    }

    @Test
    fun composePromptMarksBridgeTranscription() {
        val described = VisionBridge.composePrompt(
            "图里写的什么？",
            VisionBridgeOutcome.Described("图中有文字「你好」", "视觉模型X", 1, 2),
        )
        assertTrue(described.contains("图片理解桥转述"))
        assertTrue(described.contains("视觉模型X"))
        assertTrue(described.contains("不是你亲眼所见"))
        assertTrue(described.contains("另有 2 张图片"))
        assertTrue(described.contains("图里写的什么？"))

        val unavailable = VisionBridge.composePrompt(
            "看图",
            VisionBridgeOutcome.Unavailable("未配置支持视觉的模型"),
        )
        assertTrue(unavailable.contains("图片未能转述"))
        assertTrue(unavailable.contains("不要臆测"))
    }

    @Test
    fun stripHistoryImagesReplacesPartsWithPlaceholder() {
        val withImage = AgentModelClient.ConversationMessage(
            role = "user",
            contentJson = JSONArray()
                .put(JSONObject().put("type", "text").put("text", "这张图"))
                .put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/png;base64,AAA")),
                )
                .toString(),
        )
        val plain = AgentModelClient.ConversationMessage(role = "assistant", content = "好的")
        val stripped = VisionBridge.stripHistoryImages(listOf(withImage, plain))
        assertTrue(!stripped[0].contentJson.contains("base64"))
        assertTrue(stripped[0].contentJson.contains("历史图片"))
        assertTrue(stripped[0].contentJson.contains("这张图"))
        assertEquals("好的", stripped[1].content)
        assertNotNull(stripped)
    }

    private fun msg(role: String, content: String): JSONObject =
        JSONObject().put("role", role).put("content", content)

    private fun server(id: String, name: String, enabled: Boolean = true) = McpServerSetting(
        id = id,
        name = name,
        url = "https://example.invalid/mcp",
        enabled = enabled,
    )

    private fun tool(name: String) = McpToolDefinition(
        name = name,
        inputSchemaJson = "{}",
    )

    private fun model(id: String, vision: Boolean) = Model(
        id = id,
        modelId = id,
        displayName = id,
        inputModalities = if (vision) listOf("text", "image") else listOf("text"),
        attachment = vision,
        source = ModelSource.CATALOG,
    )

    private fun provider(id: String, apiKey: String, models: List<Model>) =
        OpenAiCompatibleProviderSetting(
            id = id,
            name = id,
            baseUrl = "https://example.invalid/v1",
            apiKey = apiKey,
            models = models,
        )
}
