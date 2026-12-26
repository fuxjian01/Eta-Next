package io.github.mangi.eta.agent.tool

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeEntry
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeStore
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * app_direct / app_knowledge_record 执行层回归单测（E-006 复发防线）。
 *
 * 1.3.4 只测了纯逻辑（AppKnowledgeTest），执行层从未被测：record/knowledge
 * 无兜底、direct 重抛 InterruptedException，异常逃逸到通用层变裸 TOOL_ERROR
 * 无 method，record 未落盘。1.3.5 真机 app_direct 三次、record 两次复现。
 * 这里用假设备真跑 direct/record 全链路：抖音人民日报搜索路径复跑+verify、
 * record 落盘读回复用、以及全部失败路径必须带 method+人话、绝不裸 TOOL_ERROR。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AppKnowledgeToolsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = cleanUserKnowledge()

    @After
    fun tearDown() = cleanUserKnowledge()

    private fun cleanUserKnowledge() {
        AppKnowledgeStore.userDirs(context).forEach { it.deleteRecursively() }
        AppKnowledgeStore.invalidate()
    }

    /** step_diagnostics 原始文本：JSONArray.toString() 会把 / 转义成 \/，不能直接断言 URL/路径。 */
    private fun diagnosticsText(json: JSONObject): String =
        json.optJSONArray("step_diagnostics")?.let { array ->
            (0 until array.length()).joinToString("\n") { array.optString(it) }
        }.orEmpty()

    private fun tools(
        device: AppDirectDevice = FakeDouyinDevice(),
        ctx: Context = context,
        uidResolver: ((String, MutableList<String>) ->
            AppKnowledgeTools.Companion.DouyinUidResolution?)? = null,
    ) = AppKnowledgeTools(
        context = ctx,
        device = device,
        guiGeneration = { 1L },
        clearObservation = {},
        uidResolver = uidResolver,
    )

    private fun assertHumanFailure(json: JSONObject, expectedMethod: String) {
        assertFalse(json.toString(), json.optBoolean("ok"))
        assertEquals(json.toString(), expectedMethod, json.optString("method"))
        assertFalse(json.toString(), json.optString("code") == "TOOL_ERROR")
        assertFalse(json.toString(), json.toString().contains("ph0"))
        assertTrue(
            json.toString(),
            json.optString("message").any { it.code > 127 },
        )
    }

    @Test
    fun directDouyinProfileByNameReplaysSearchPathVerifiesAndRecords() {
        val device = FakeDouyinDevice()
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("path_search", result.optString("method"))
        assertTrue(result.toString(), result.optBoolean("confirmed"))
        assertTrue(result.toString(), result.optBoolean("success_recorded"))
        // 真走搜索路径：点搜索→输入人民日报→点用户→点人民日报卡片。
        assertEquals(
            listOf(
                // 1.6.9 搜索深链探测（三种形态均未落搜索页，回退 path_search）
                "openuri:snssdk1128://search?keyword=%E4%BA%BA%E6%B0%91%E6%97%A5%E6%8A%A5",
                "openuri:snssdk1128://search/tabs?keyword=%E4%BA%BA%E6%B0%91%E6%97%A5%E6%8A%A5",
                "openuri:snssdk1128://search/result?keyword=%E4%BA%BA%E6%B0%91%E6%97%A5%E6%8A%A5",
                "tap:搜索",
                // 输入前读搜索框验证为空（透视读框）
                "inspect:com.ss.android.ugc.aweme",
                "type:人民日报",
                // 写入后读框核对一致再提交
                "inspect:com.ss.android.ugc.aweme",
                "key:ENTER",
                "tap:用户",
                // 透视选卡不可用时读透视树判定，退回节点点卡片
                "inspect:com.ss.android.ugc.aweme",
                "tap:人民日报",
            ),
            device.actions,
        )
        // 成功路径已落盘且下次可读回复用（用户知识覆盖内置）。
        AppKnowledgeStore.invalidate()
        val reread = AppKnowledgeStore.find(context, "douyin")!!
        assertEquals(AppKnowledgeEntry.SOURCE_USER, reread.source)
        val profile = reread.routes.first { it.id == "profile" }
        assertTrue(profile.successCount >= 1)
        assertEquals(
            listOf("搜索", "输入:{query}", "用户", "{query}"),
            profile.pathSteps,
        )
        // 第二次直达复用已记录路径同样走通。
        val again = JSONObject(
            tools(FakeDouyinDevice()).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页").put("app", "抖音"),
            ),
        )
        assertTrue(again.toString(), again.optBoolean("ok"))
        assertEquals("path_search", again.optString("method"))
    }

    @Test
    fun recordRoundTripIsReusableByDirect() {
        val recorded = JSONObject(
            tools().record(
                JSONObject()
                    .put("app", "抖音")
                    .put("route_id", "profile")
                    .put("title", "博主主页")
                    .put("query", "人民日报")
                    .put(
                        "path_steps",
                        JSONArray(listOf("搜索", "输入:人民日报", "用户", "人民日报")),
                    ),
            ),
        )
        assertTrue(recorded.toString(), recorded.optBoolean("ok"))
        assertEquals("record", recorded.optString("method"))
        assertTrue(recorded.toString(), recorded.optBoolean("verified"))
        assertTrue(File(recorded.optString("user_knowledge_file")).isFile)
        // 实际名字已模板化，下次换人也能复跑；知识查询能读回。
        val knowledge = JSONObject(
            tools().knowledge(JSONObject().put("app", "抖音")),
        )
        assertTrue(knowledge.toString(), knowledge.optBoolean("ok"))
        assertTrue(knowledge.toString().contains("输入:{query}"))
        val direct = JSONObject(
            tools(FakeDouyinDevice()).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("query", "人民日报"),
            ),
        )
        assertTrue(direct.toString(), direct.optBoolean("ok"))
        assertEquals("path_search", direct.optString("method"))
    }

    @Test
    fun recordWriteFailureIsHumanWithMethodAndNotToolError() {
        // 主/备用目录都被同名文件占用：写不进必须人话说明未落盘+method。
        val blockedRoot = File(context.cacheDir, "blocked-${System.nanoTime()}")
        blockedRoot.mkdirs()
        val blocked = File(blockedRoot, "app_knowledge").apply { writeText("占位") }
        val blockedContext = object : ContextWrapper(context) {
            override fun getFilesDir(): File = blockedRoot
            override fun getNoBackupFilesDir(): File = blockedRoot
            override fun getApplicationContext(): Context = this
        }
        try {
            val result = JSONObject(
                tools(ctx = blockedContext).record(
                    JSONObject()
                        .put("app", "抖音")
                        .put("route_id", "profile")
                        .put("path_steps", JSONArray(listOf("搜索", "输入:{query}"))),
                ),
            )
            assertHumanFailure(result, "record")
            assertEquals("RECORD_FAILED", result.optString("code"))
            assertTrue(result.toString(), result.optString("message").contains("未落盘"))
            assertTrue(blocked.isFile)
        } finally {
            blockedRoot.deleteRecursively()
        }
    }

    @Test
    fun recordInvalidArgumentsHaveMethod() {
        val noPackage = JSONObject(
            tools().record(
                JSONObject()
                    .put("app", "不存在的应用XYZ")
                    .put("path_steps", JSONArray(listOf("首页"))),
            ),
        )
        assertHumanFailure(noPackage, "record")
        assertEquals("INVALID_ARGUMENT", noPackage.optString("code"))

        val noSteps = JSONObject(
            tools().record(JSONObject().put("app", "抖音").put("route_id", "profile")),
        )
        assertHumanFailure(noSteps, "record")
        assertEquals("INVALID_ARGUMENT", noSteps.optString("code"))
    }

    @Test
    fun directInterruptedDuringReplayReturnsPartialNotBareToolError() {
        // 插话/接管中断观察等待：原先 InterruptedException 重抛变裸 TOOL_ERROR。
        val device = FakeDouyinDevice(interruptOnObserve = true)
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页").put("app", "抖音"),
            ),
        )
        assertHumanFailure(result, "path_search")
        assertEquals("APP_DIRECT_PARTIAL", result.optString("code"))
        assertTrue(result.toString(), result.optString("message").contains("打断"))
    }

    @Test
    fun directOpaqueDeviceExceptionFallsBackHumanWithMethod() {
        val device = FakeDouyinDevice(launchError = RuntimeException("ph0"))
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页").put("app", "抖音"),
            ),
        )
        assertHumanFailure(result, "launch_fallback")
        assertEquals("APP_DIRECT_FALLBACK", result.optString("code"))
    }

    @Test
    fun directLinkageErrorOnLaunchAutoFallsBackToManualSearchProfile() {
        // 真机「组件版本不兼容」回归：直达启动抛 LinkageError 时不得整轮报红，
        // 自动改走虚拟屏手动路径（打开应用→搜索→输入→点用户→点卡片）走通主页。
        val device = FakeDouyinDevice(
            launchError = LinkageError("li0"),
            launchFailuresBeforeSuccess = 1,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页").put("app", "抖音"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("path_search", result.optString("method"))
        assertTrue(result.toString(), result.optBoolean("self_healed"))
        assertEquals(
            listOf(
                // 直达启动抛 LinkageError 前，已先走搜索深链探测（三种形态均失败）
                "openuri:snssdk1128://search?keyword=%E4%BA%BA%E6%B0%91%E6%97%A5%E6%8A%A5",
                "openuri:snssdk1128://search/tabs?keyword=%E4%BA%BA%E6%B0%91%E6%97%A5%E6%8A%A5",
                "openuri:snssdk1128://search/result?keyword=%E4%BA%BA%E6%B0%91%E6%97%A5%E6%8A%A5",
                "tap:搜索",
                "inspect:com.ss.android.ugc.aweme",
                "type:人民日报",
                "inspect:com.ss.android.ugc.aweme",
                "key:ENTER",
                "tap:用户",
                "inspect:com.ss.android.ugc.aweme",
                "tap:人民日报",
            ),
            device.actions,
        )
        assertFalse(result.toString(), result.toString().contains("li0"))
        assertFalse(result.toString(), result.toString().contains("组件版本不兼容"))
    }

    @Test
    fun directDeeplinkLinkageErrorAutoFallsBackToManualSearchProfile() {
        // 深链通道抛 LinkageError：同样自动手动搜索点用户卡片，不报红、不切主屏。
        val device = FakeDouyinDevice(openUriError = LinkageError("li0"))
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("uid", "123456"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("path_search", result.optString("method"))
        assertTrue(result.toString(), result.optBoolean("self_healed"))
        assertEquals("virtual", result.optString("canvas"))
        assertEquals(
            listOf(
                // 深链 user/profile/123456 抛 LinkageError 前无搜索深链探测
                // （uid 已解析，直接走主页深链，未进入 1.5 搜索深链分支）
                "tap:搜索",
                "inspect:com.ss.android.ugc.aweme",
                "type:人民日报",
                "inspect:com.ss.android.ugc.aweme",
                "key:ENTER",
                "tap:用户",
                "inspect:com.ss.android.ugc.aweme",
                "tap:人民日报",
            ),
            device.actions,
        )
        assertFalse(result.toString(), result.toString().contains("li0"))
        assertFalse(result.toString(), result.toString().contains("组件版本不兼容"))
        // 1.6.9：深链抛异常进手动回退，深链诊断不许丢失，
        // direct_error_reason 写具体失败环节而非笼统暂时不可用。
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("深链发起 snssdk1128://user/profile/123456"))
        assertTrue(diag, diag.contains("uid解析结果：uid=123456"))
        val reason = result.optString("direct_error_reason")
        assertTrue(reason, reason.contains("深链发起 snssdk1128://user/profile/123456"))
        assertTrue(reason, reason.contains("LinkageError"))
        assertFalse(reason, reason.contains("暂时不可用"))
    }

    @Test
    fun directVerifyFailureIsPartialAndNotRecorded() {
        // 走完路径但目标页特征不全（没进主页）：不报成功、不记录。
        val device = FakeDouyinDevice(profileVerified = false)
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页").put("app", "抖音"),
            ),
        )
        assertHumanFailure(result, "path_search")
        assertEquals("APP_DIRECT_PARTIAL", result.optString("code"))
        AppKnowledgeStore.invalidate()
        val entry = AppKnowledgeStore.find(context, "douyin")!!
        assertEquals(AppKnowledgeEntry.SOURCE_BUILTIN, entry.source)
    }

    @Test
    fun directNotFoundAndMissingGoalHaveMethod() {
        val notFound = JSONObject(
            tools().direct(
                JSONObject()
                    .put("goal", "打开不存在的应用XYZ")
                    .put("app", "不存在的应用XYZ"),
            ),
        )
        assertHumanFailure(notFound, "none")
        assertEquals("APP_KNOWLEDGE_NOT_FOUND", notFound.optString("code"))

        val noGoal = JSONObject(tools().direct(JSONObject()))
        assertHumanFailure(noGoal, "none")
        assertEquals("INVALID_ARGUMENT", noGoal.optString("code"))
    }

    @Test
    fun directEmptySearchTreeUsesCoordinateFallbackToProfile() {
        // 1.3.9 真机：搜索页节点树 empty，自动输入中断停 partial 靠模型手动补。
        // 1.4.0：坐标点搜索框聚焦输入、跳过「用户」标签、坐标点首卡，一键到位。
        val device = FakeDouyinDevice(emptySearchTree = true)
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("query", "人民日报"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("path_search", result.optString("method"))
        assertTrue(
            device.actions.toString(),
            device.actions.any { it.startsWith("coord:") },
        )
        assertTrue(device.actions.contains("type:人民日报"))
        assertTrue(result.toString(), result.optBoolean("success_recorded"))
    }

    @Test
    fun directEmptyTreePasteInputFallbackToProfile() {
        // 真机根因：空节点树下 replaceText 找不到 focused editable，
        // 坐标聚焦后仍写不进。剪贴板+PASTE+ENTER 应走通。
        val device = FakeDouyinDevice(emptySearchTree = true, typeAlwaysFails = true)
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("query", "人民日报"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertTrue(device.actions.toString(), device.actions.contains("paste:人民日报"))
        assertTrue(result.toString(), result.has("step_diagnostics"))
    }

    @Test
    fun directAlreadyOnSearchPageStillReachesProfile() {
        // 应用任务保留在搜索页时「搜索」步找不到入口，不得停 partial。
        val device = FakeDouyinDevice(emptySearchTree = true, startPage = "search")
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("query", "人民日报"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
    }

    @Test
    fun directInputFailsButDefaultCardStillReachesProfile() {
        // 输入全失败但搜索页默认结果卡已出现：中间步失败继续点卡+verify。
        val device = FakeDouyinDevice(
            emptySearchTree = true,
            typeAlwaysFails = true,
            pasteWorks = false,
            defaultCardOnSearch = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("query", "人民日报"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
    }

    @Test
    fun `停错视频页后透视选粉丝卡到主页且不重点错卡`() {
        val device = FakeDouyinDevice(wrongCardFirst = true, inspectEnabled = true)
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertTrue(device.actions.toString(), device.actions.any { it.startsWith("inspect:") })
        assertTrue(
            diagnosticsText(result),
            diagnosticsText(result).contains("透视选卡"),
        )
    }

    @Test
    fun `用户标签只在透视树时透视点标签不点综合页作品`() {
        // 1.6.3 实证：无障碍树无「用户」被跳过，综合页点中图文作品。
        val device = FakeDouyinDevice(
            inspectEnabled = true, userTabInspectOnly = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertTrue(
            diagnosticsText(result),
            diagnosticsText(result)
                .contains("透视点「用户」"),
        )
        assertFalse(device.actions.toString(), device.actions.contains("tap:work"))
    }

    @Test
    fun `停错页返回落信息流时重走搜索不空重选`() {
        val device = FakeDouyinDevice(
            wrongCardFirst = true, backToFeedOnce = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertTrue(
            diagnosticsText(result),
            diagnosticsText(result)
                .contains("返回未落搜索页"),
        )
    }

    @Test
    fun `联想改写搜索词时清空重输且不点相声候选`() {
        // 1.6.5 实证：搜人民日报老搜到「人民日报曲阜王声相声」。
        val device = FakeDouyinDevice(inspectEnabled = true, suggestionTrap = true)
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("搜索框与 query 不一致，清空重写原文"))
        assertTrue(diag, diag.contains("候选昵称"))
        assertTrue(diag, diag.contains("人民日报曲阜王声相声"))
        assertFalse(device.actions.toString(), device.actions.contains("tap:work"))
    }

    @Test
    fun `搜索框残留词真清空验证为空后才输入`() {
        // 1.6.5 实证：残留「曲阜王声相声」，粘贴追加、空文本清空未生效。
        val device = FakeDouyinDevice(
            inspectEnabled = true,
            residualText = "曲阜王声相声",
            setTextClearFails = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("输入前搜索框实际文本：「曲阜王声相声」"))
        assertTrue(diag, diag.contains("清空法[set_text_empty]"))
        assertTrue(diag, diag.contains("已验证为空"))
        assertTrue(diag, diag.contains("写入后搜索框实际文本：「人民日报」"))
        assertFalse(diag, diag.contains("人民日报人民日报曲阜王声相声"))
    }

    @Test
    fun `搜索框清不掉时不提交污染词`() {
        val device = FakeDouyinDevice(
            inspectEnabled = true,
            residualText = "曲阜王声相声",
            clearAlwaysFails = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertFalse(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("四法清空均未验证为空"))
        assertFalse(device.actions.toString(), device.actions.contains("key:ENTER"))
        assertFalse(device.actions.toString(), device.actions.contains("paste:"))
    }

    /**
     * 假抖音：首页（搜索）→搜索页→输入人民日报→结果（用户）→用户列表
     * （人民日报卡片）→主页（人民日报/关注/粉丝/获赞）。
     */
    @Test
    fun `点卡中心不跳转换头像点位且透视验证主页`() {
        val device = FakeDouyinDevice(
            inspectEnabled = true,
            cardCenterTapFails = true,
            profileInspectOnly = true,
        )
        val json = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertTrue(json.toString(), json.optBoolean("ok"))
        val diagnostics = diagnosticsText(json)
        assertTrue(diagnostics, diagnostics.contains("点卡点位 row_frame"))
        assertTrue(diagnostics, diagnostics.contains("点卡点位 avatar"))
        assertTrue(diagnostics, diagnostics.contains("透视验证"))
    }

    @Test
    fun `搜索框文本等于query时不被选为用户卡`() {
        // 1.6.8 实证：候选取到 et_search_kw 本身，祖先 bounds 与搜索框
        // 相同，点回搜索框不跳转。搜索框候选须丢弃并写明原因。
        val device = FakeDouyinDevice(inspectEnabled = true)
        val json = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertTrue(json.toString(), json.optBoolean("ok"))
        val diagnostics = diagnosticsText(json)
        assertTrue(diagnostics, diagnostics.contains("透视候选丢弃"))
        assertTrue(diagnostics, diagnostics.contains("搜索输入框本身"))
        // 搜索框中心 (470,120) 绝不能作为点卡坐标发出。
        assertFalse(device.actions.toString(), device.actions.contains("coord:470,120"))
    }

    @Test
    fun `有清除按钮时优先点清除按钮清空`() {
        // 1.6.8 实证：抖音 set_text_empty 无效、btn_clear 才真清，
        // 有清除按钮时不得先试 set_text_empty。
        val device = FakeDouyinDevice(
            inspectEnabled = true,
            residualText = "曲阜王声相声",
            setTextClearFails = true,
            clearButtonWorks = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject()
                    .put("goal", "打开抖音人民日报博主主页")
                    .put("app", "抖音")
                    .put("params", JSONObject().put("query", "人民日报")),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("清空法[clear_button]"))
        assertFalse(diag, diag.contains("清空法[set_text_empty]"))
    }

    @Test
    fun `只有名字时先试搜索深链落搜索页跳过输入`() {
        // 1.6.9：主页深链需 uid、只有名字解析不到，先试搜索深链。
        val device = FakeDouyinDevice(
            inspectEnabled = true,
            searchDeeplinkWorks = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertTrue(result.toString(), result.optString("method") == "deeplink_search")
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("uid 解析不到"))
        assertTrue(diag, diag.contains("深链发起 snssdk1128://search?keyword="))
        assertTrue(diag, diag.contains("已落搜索结果页"))
        assertFalse(device.actions.toString(), device.actions.contains("type:人民日报"))
    }

    @Test
    fun `判定同源纯文本关注粉丝获赞缺昵称不验证且不矛盾`() {
        val verify = listOf("关注", "粉丝", "获赞")
        // 纯文本 [关注,粉丝,获赞]：验证与错页判定同一函数，
        // 缺昵称精确节点一律未验证，label 写明缺什么，不再一处命中一处错页。
        val bare = AppKnowledgeTools.judgePage(
            emptyList(), listOf("关注", "粉丝", "获赞"), "人民日报", verify, true,
        )
        assertFalse(bare.toString(), bare.verified)
        assertTrue(bare.label, bare.label.contains("缺昵称精确节点"))
        val profile = AppKnowledgeTools.judgePage(
            emptyList(),
            listOf("人民日报", "关注", "粉丝 2.0亿", "获赞 196.5亿"),
            "人民日报", verify, true,
        )
        assertTrue(profile.toString(), profile.verified)
        assertEquals(AppKnowledgeTools.Companion.PageKind.PROFILE, profile.kind)
        // 粉丝指数页一票否决：特征全在也不算主页。
        val fanIndex = AppKnowledgeTools.judgePage(
            emptyList(),
            listOf("人民日报", "关注", "粉丝", "获赞", "粉丝指数 98"),
            "人民日报", verify, true,
        )
        assertFalse(fanIndex.toString(), fanIndex.verified)
        assertEquals(AppKnowledgeTools.Companion.PageKind.FAN_INDEX, fanIndex.kind)
        assertTrue(fanIndex.veto.orEmpty(), fanIndex.veto.orEmpty().contains("一票否决"))
        // 统计拼在单节点里不算独立统计行。
        val combined = AppKnowledgeTools.judgePage(
            emptyList(),
            listOf("人民日报", "关注", "粉丝2.0亿 获赞196.5亿"),
            "人民日报", verify, true,
        )
        assertFalse(combined.toString(), combined.verified)
        assertTrue(combined.missing.toString(), combined.missing.any { it.contains("独立节点") })
    }

    @Test
    fun `结构判定昵称抖音号view_id后缀与作品tab选中`() {
        fun node(
            index: Int, text: String, viewId: String = "",
            selected: Boolean = false,
        ) = AppKnowledgeTools.Companion.InspectNodeLocal(
            index = index, parent = -1, className = "android.widget.TextView",
            viewId = viewId, text = text, desc = "",
            left = 40, top = index * 100, right = 900, bottom = index * 100 + 60,
            selected = selected,
        )
        val nodes = listOf(
            node(1, "人民日报", "com.ss.android.ugc.aweme:id/tb_"),
            node(2, "抖音号：rmrb", "com.ss.android.ugc.aweme:id/5ji"),
            node(3, "粉丝"),
            node(4, "获赞"),
            node(5, "作品", selected = true),
        )
        val judgment = AppKnowledgeTools.judgePage(
            nodes, emptyList(), "人民日报", listOf("关注", "粉丝", "获赞"), true,
        )
        assertTrue(judgment.toString(), judgment.verified)
        assertTrue(judgment.evidence.toString(), judgment.evidence.any { it.contains("tb_") })
        assertTrue(judgment.evidence.toString(), judgment.evidence.any { it.contains("5ji") })
        assertTrue(judgment.evidence.toString(), judgment.evidence.any { it.contains("作品tab") })
        assertTrue(AppKnowledgeTools.isNicknameViewId("com.ss.android.ugc.aweme:id/tb_name"))
        assertTrue(AppKnowledgeTools.isDouyinIdViewId("com.ss.android.ugc.aweme:id/5ji"))
        assertTrue(AppKnowledgeTools.isAvatarViewId("com.ss.android.ugc.aweme:id/avatar"))
        assertFalse(AppKnowledgeTools.isNicknameViewId("com.ss.android.ugc.aweme:id/et_search_kw"))
    }

    @Test
    fun `iesdouyin解析只认昵称精确匹配`() {
        val parsed = AppKnowledgeTools.parseIesdouyinUid(
            """{"user_list":[{"user_info":{"nickname":"人民日报曲阜","uid":"111"}},
            {"user_info":{"nickname":"人民日报","uid":"222","sec_uid":"MS4wabc"}}]}""",
            "人民日报",
        )
        assertEquals("222", parsed?.uid)
        assertEquals("MS4wabc", parsed?.secUid)
        assertEquals(
            null,
            AppKnowledgeTools.parseIesdouyinUid(
                """{"user_list":[{"nickname":"别人","uid":"333"}]}""", "人民日报",
            ),
        )
    }

    @Test
    fun `选卡按view_id三件套取行FrameLayout为点击目标`() {
        val device = FakeDouyinDevice(inspectEnabled = true, trioInspect = true)
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("三件套 昵称=tb_ 抖音号=5ji 头像=avatar"))
        assertTrue(diag, diag.contains("行框 FrameLayout"))
        assertTrue(diag, diag.contains("点卡点位 row_frame (540,580)"))
        assertFalse(device.actions.toString(), device.actions.contains("coord:470,120"))
    }

    @Test
    fun `点卡落粉丝指数页一票否决不报成功`() {
        val device = FakeDouyinDevice(
            inspectEnabled = true, fanIndexOnCardTap = true,
        )
        val result = JSONObject(
            tools(device).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertFalse(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("粉丝指数页"))
        assertTrue(diag, diag.contains("一票否决"))
        assertTrue(
            result.optString("direct_error_reason"),
            result.optString("direct_error_reason").contains("粉丝指数"),
        )
    }

    @Test
    fun `uid联网解析成功走主页深链且诊断留痕`() {
        val device = FakeDouyinDevice(
            inspectEnabled = true, profileDeeplinkWorks = true,
        )
        val result = JSONObject(
            tools(device, uidResolver = { query, diagnostics ->
                diagnostics += "uid解析尝试 https://www.iesdouyin.com/web/api/v2/search/user/：" +
                    "HTTP 200，昵称精确匹配 uid=123456"
                AppKnowledgeTools.Companion.DouyinUidResolution(
                    uid = "123456", source = "iesdouyin接口昵称精确匹配",
                )
            }).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("deeplink", result.optString("method"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("uid解析结果：uid=123456"))
        assertTrue(diag, diag.contains("iesdouyin接口昵称精确匹配"))
        assertTrue(diag, diag.contains("深链发起 snssdk1128://user/profile/123456"))
        assertTrue(diag, diag.contains("深链落页"))
        assertTrue(diag, diag.contains("verified=true"))
    }

    @Test
    fun `深链全失败且打开应用失败时诊断与具体失败项不丢`() {
        val device = FakeDouyinDevice(
            inspectEnabled = true, launchReturnsFail = true,
        )
        val result = JSONObject(
            tools(device, uidResolver = { _, diagnostics ->
                diagnostics += "uid解析尝试 https://www.iesdouyin.com/web/api/v2/search/user/：" +
                    "HTTP 403，未解析到 uid"
                null
            }).direct(
                JSONObject().put("goal", "打开抖音人民日报博主主页"),
            ),
        )
        assertFalse(result.toString(), result.optBoolean("ok"))
        val diag = diagnosticsText(result)
        assertTrue(diag, diag.contains("HTTP 403"))
        assertTrue(diag, diag.contains("uid 解析不到") || diag.contains("uid解析结果：uid=(无)"))
        assertTrue(diag, diag.contains("深链发起 snssdk1128://search?keyword="))
        assertTrue(diag, diag.contains("回退 path_search"))
        val reason = result.optString("direct_error_reason")
        assertTrue(reason, reason.contains("uid/sec_uid 解析不到"))
        assertTrue(reason, reason.contains("虚拟屏打开应用失败"))
        assertFalse(reason, reason.contains("暂时不可用"))
    }

    private class FakeDouyinDevice(
        private val interruptOnObserve: Boolean = false,
        private val launchError: Throwable? = null,
        private val launchFailuresBeforeSuccess: Int = 0,
        private val openUriError: Throwable? = null,
        private val profileVerified: Boolean = true,
        private val emptySearchTree: Boolean = false,
        private val typeAlwaysFails: Boolean = false,
        private val pasteWorks: Boolean = true,
        private val startPage: String = "home",
        private val defaultCardOnSearch: Boolean = false,
        private val wrongCardFirst: Boolean = false,
        private val inspectEnabled: Boolean = false,
        private val userTabInspectOnly: Boolean = false,
        private val backToFeedOnce: Boolean = false,
        private val suggestionTrap: Boolean = false,
        private val residualText: String = "",
        private val setTextClearFails: Boolean = false,
        private val clearAlwaysFails: Boolean = false,
        private val cardCenterTapFails: Boolean = false,
        private val profileInspectOnly: Boolean = false,
        private val clearButtonWorks: Boolean = false,
        private val searchDeeplinkWorks: Boolean = false,
        private val trioInspect: Boolean = false,
        private val fanIndexOnCardTap: Boolean = false,
        private val profileDeeplinkWorks: Boolean = false,
        private val launchReturnsFail: Boolean = false,
    ) : AppDirectDevice {
        private var launchFailuresRemaining = launchFailuresBeforeSuccess
        val actions = mutableListOf<String>()
        private var page = startPage
        private var clipboardText = ""
        private var pasted = false
        private var observationSeq = 0

        private var searchFocused = false
        private var wrongUsed = false
        private var backUsed = false
        private var searchBoxText = residualText
        private var suggestionRewritten = false

        private fun nodes(): List<String> = when (page) {
            "home" -> listOf("推荐", "搜索", "朋友", "消息", "我")
            // 真机抖音搜索页节点树 empty（自绘）：搜索/结果页无节点，主页才有。
            "search" -> if (emptySearchTree) emptyList()
                else listOf("搜索", "取消", "历史记录")
            "results" -> if (emptySearchTree) emptyList()
                else if (userTabInspectOnly) listOf("综合", "视频", "人民日报图文作品")
                else listOf("综合", "视频", "用户", "人民日报")
            "users" -> if (userTabInspectOnly) {
                listOf("用户", "人民日报 粉丝 2.0亿", "关注")
            } else {
                listOf("用户", "人民日报", "关注")
            }
            "video" -> listOf("人民日报", "关注", "@人间百态")
            "fanindex" -> listOf("人民日报", "关注", "粉丝", "获赞", "粉丝指数 98")
            "profile" -> if (profileInspectOnly) emptyList()
                else if (profileVerified) {
                listOf("人民日报", "关注", "粉丝 1.2亿", "获赞 30亿", "作品")
            } else {
                listOf("人民日报", "关注")
            }
            else -> emptyList()
        }

        private fun snapshot(): JSONObject {
            observationSeq++
            return JSONObject()
                .put("ok", true)
                .put("observation_id", "obs-$observationSeq")
                .put(
                    "ui_nodes",
                    JSONArray().also { array ->
                        nodes().forEach { text ->
                            array.put(JSONObject().put("text", text))
                        }
                    },
                )
        }

        override fun launchApp(args: JSONObject): String {
            if (launchFailuresRemaining > 0) {
                launchFailuresRemaining--
                throw launchError ?: LinkageError("li0")
            }
            if (launchFailuresBeforeSuccess == 0) launchError?.let { throw it }
            if (launchReturnsFail) {
                return JSONObject().put("ok", false).put("code", "LAUNCH_FAILED")
                    .put("message", "虚拟屏启动失败").toString()
            }
            page = startPage
            return JSONObject()
                .put("ok", true)
                .put("canvas", "virtual")
                .put("launch_status", "window_observed")
                .toString()
        }

        override fun openUri(args: JSONObject): String {
            openUriError?.let { throw it }
            actions += "openuri:${args.optString("uri")}"
            if (profileDeeplinkWorks && args.optString("uri").contains("user/profile")) {
                page = "profile"
                return JSONObject().put("ok", true).put("canvas", "virtual")
                    .put("launch_status", "window_observed").toString()
            }
            if (searchDeeplinkWorks && args.optString("uri").contains("search")) {
                page = "results"
                searchBoxText = "人民日报"
                return JSONObject().put("ok", true).put("canvas", "virtual")
                    .put("launch_status", "window_observed").toString()
            }
            return JSONObject().put("ok", false).put("code", "NO_HANDLER").toString()
        }

        override fun observeScreen(
            args: JSONObject,
            generation: Long?,
        ): AgentModelClient.ToolResult {
            if (interruptOnObserve) throw InterruptedException("interrupted")
            return AgentModelClient.ToolResult(snapshot().toString())
        }

        override fun afterAction(raw: String): AgentModelClient.ToolResult {
            val json = JSONObject(raw)
            if (json.optBoolean("ok")) json.put("after", snapshot())
            return AgentModelClient.ToolResult(json.toString())
        }

        override fun tapElement(args: JSONObject): String {
            val text = args.optString("text")
            if (text !in nodes()) {
                return JSONObject()
                    .put("ok", false)
                    .put("code", "TEXT_NOT_FOUND")
                    .put("message", "未找到文本：$text")
                    .toString()
            }
            actions += "tap:$text"
            page = when {
                page == "home" && text == "搜索" -> "search"
                page == "results" && text == "用户" -> "users"
                page == "users" && text == "人民日报" ->
                    if (wrongCardFirst && !wrongUsed) {
                        wrongUsed = true; "video"
                    } else {
                        "profile"
                    }
                else -> page
            }
            return JSONObject().put("ok", true).toString()
        }

        override fun tap(args: JSONObject): String {
            actions += "coord:${args.optInt("x")},${args.optInt("y")}"
            if (clearButtonWorks && args.optInt("x") == 995 && args.optInt("y") == 120) {
                searchBoxText = ""
                return JSONObject().put("ok", true).toString()
            }
            when (page) {
                "search" -> {
                    // 搜索框点位聚焦；卡片点位（y>=200）且默认卡出现时进主页。
                    if (args.optInt("y") >= 200 && defaultCardOnSearch) {
                        page = "profile"
                    } else {
                        searchFocused = true
                    }
                }
                // 结果页：透视点「用户」标签坐标进用户列表；其余坐标
                // 在 inspect-only 场景算点中作品（测试断言不发生）。
                "results" -> page = when {
                    userTabInspectOnly && args.optInt("y") in 150..220 &&
                        args.optInt("x") in 360..460 -> "users"
                    userTabInspectOnly -> { actions += "tap:work"; "video" }
                    else -> "profile"
                }
                // 透视选卡 screen 坐标：粉丝卡 bounds 中心 y=550 进主页，其余进视频页。
                "users" -> page = when {
                    // 1.6.7：卡片中心/昵称区点不跳转，头像区（x<=300）才进主页。
                    cardCenterTapFails && args.optInt("x") > 300 -> "users"
                    args.optInt("y") in 500..600 ->
                        if (fanIndexOnCardTap) "fanindex" else "profile"
                    else -> "video"
                }
            }
            return JSONObject().put("ok", true).toString()
        }

        override fun longPress(args: JSONObject): String {
            actions += "longpress:${args.optInt("x")},${args.optInt("y")}"
            return JSONObject().put("ok", true).toString()
        }

        override fun setClipboard(args: JSONObject): String {
            clipboardText = args.optString("text")
            return JSONObject().put("ok", true).toString()
        }

        override fun pressKey(args: JSONObject): String {
            actions += "key:${args.optString("button")}"
            return when (args.optString("button")) {
                "DEL", "BACKSPACE" -> {
                    if (!clearAlwaysFails) searchBoxText = searchBoxText.dropLast(1)
                    JSONObject().put("ok", true).toString()
                }
                "PASTE" -> {
                    if (!pasteWorks || !searchFocused) {
                        JSONObject().put("ok", false).put("code", "PASTE_FAILED").toString()
                    } else {
                        pasted = true
                        searchBoxText += clipboardText
                        actions += "paste:$clipboardText"
                        JSONObject().put("ok", true).toString()
                    }
                }
                "ENTER" -> {
                    if (pasted || searchBoxText.isNotBlank()) page = "results"
                    JSONObject().put("ok", true).toString()
                }
                "BACK" -> {
                    if (page == "fanindex") page = "users"
                    else if (page == "video" && backToFeedOnce && !backUsed) {
                        backUsed = true; page = "home"
                    } else if (page == "video") page = "users"
                    JSONObject().put("ok", true).toString()
                }
                else -> JSONObject().put("ok", true).toString()
            }
        }

        override fun inspectViewTree(args: JSONObject): String {
            actions += "inspect:${args.optString("package_name")}"
            if (!inspectEnabled) {
                return JSONObject().put("ok", false)
                    .put("code", "APP_INSPECT_DISABLED").toString()
            }
            fun node(index: Int, text: String, top: Int, bottom: Int) = JSONObject()
                .put("index", index).put("text", text).put("visible", true)
                .put("bounds", JSONArray(listOf(40, top, 900, bottom)))
            if (userTabInspectOnly && page == "results") {
                return JSONObject().put("ok", true).put("total_nodes", 88)
                    .put(
                        "nodes",
                        JSONArray()
                            .put(node(1, "综合", 150, 220))
                            .put(
                                JSONObject().put("index", 2).put("text", "用户")
                                    .put("visible", true)
                                    .put("bounds", JSONArray(listOf(360, 150, 460, 220))),
                            )
                            .put(node(3, "人民日报图文作品", 300, 500)),
                    ).toString()
            }
            if (page == "fanindex") {
                return JSONObject().put("ok", true).put("total_nodes", 90)
                    .put(
                        "nodes",
                        JSONArray()
                            .put(node(1, "人民日报", 200, 280))
                            .put(node(2, "关注", 300, 360))
                            .put(node(3, "粉丝", 380, 440))
                            .put(node(4, "获赞", 460, 520))
                            .put(node(5, "粉丝指数 98", 540, 600)),
                    ).toString()
            }
            if (trioInspect && page == "users") {
                fun trioNode(
                    index: Int, parent: Int, className: String, viewId: String,
                    text: String, bounds: List<Int>,
                ) = JSONObject().put("index", index).put("parent", parent)
                    .put("class_name", className).put("view_id", viewId)
                    .put("text", text).put("visible", true)
                    .put("bounds", JSONArray(bounds))
                return JSONObject().put("ok", true).put("total_nodes", 120)
                    .put(
                        "nodes",
                        JSONArray()
                            .put(
                                JSONObject().put("index", 0).put("text", searchBoxText)
                                    .put("visible", true).put("editable", true)
                                    .put("view_id", "com.ss.android.ugc.aweme:id/et_search_kw")
                                    .put("bounds", JSONArray(listOf(40, 80, 900, 160))),
                            )
                            .put(node(5, "综合", 180, 240))
                            .put(node(6, "用户", 180, 240))
                            .put(
                                trioNode(
                                    10, -1,
                                    "androidx.recyclerview.widget.RecyclerView", "",
                                    "", listOf(0, 260, 1080, 2000),
                                ),
                            )
                            .put(
                                trioNode(
                                    11, 10, "android.widget.FrameLayout", "",
                                    "", listOf(0, 480, 1080, 680),
                                ),
                            )
                            .put(
                                trioNode(
                                    12, 11, "android.widget.ImageView",
                                    "com.ss.android.ugc.aweme:id/avatar", "",
                                    listOf(40, 500, 160, 620),
                                ),
                            )
                            .put(
                                trioNode(
                                    13, 11, "android.widget.TextView",
                                    "com.ss.android.ugc.aweme:id/tb_", "人民日报",
                                    listOf(200, 500, 600, 560),
                                ),
                            )
                            .put(
                                trioNode(
                                    14, 11, "android.widget.TextView",
                                    "com.ss.android.ugc.aweme:id/5ji", "抖音号：rmrb",
                                    listOf(200, 570, 600, 620),
                                ),
                            )
                            .put(
                                trioNode(
                                    15, 11, "android.widget.TextView", "",
                                    "粉丝 2.0亿", listOf(700, 500, 1000, 560),
                                ),
                            ),
                    ).toString()
            }
            if ((profileInspectOnly || profileDeeplinkWorks || trioInspect) &&
                page == "profile"
            ) {
                fun profileNode(
                    index: Int, text: String, viewId: String,
                    top: Int, selected: Boolean = false,
                ) = JSONObject().put("index", index).put("text", text)
                    .put("view_id", viewId).put("visible", true)
                    .put("selected", selected)
                    .put("bounds", JSONArray(listOf(40, top, 900, top + 60)))
                return JSONObject().put("ok", true).put("total_nodes", 137)
                    .put(
                        "nodes",
                        JSONArray()
                            .put(profileNode(1, "人民日报", "com.ss.android.ugc.aweme:id/tb_", 200))
                            .put(profileNode(2, "抖音号：rmrb", "com.ss.android.ugc.aweme:id/5ji", 270))
                            .put(profileNode(3, "关注", "", 340))
                            .put(profileNode(4, "粉丝 2.0亿", "", 410))
                            .put(profileNode(5, "获赞 196.5亿", "", 480))
                            .put(profileNode(6, "作品", "", 550, selected = true)),
                    ).toString()
            }
            if (profileInspectOnly && page == "profile") {
                return JSONObject().put("ok", true).put("total_nodes", 137)
                    .put(
                        "nodes",
                        JSONArray()
                            .put(node(1, "人民日报", 200, 280))
                            .put(node(2, "关注", 300, 360))
                            .put(node(3, "粉丝 2.0亿", 380, 440))
                            .put(node(4, "获赞 196.5亿", 460, 520)),
                    ).toString()
            }
            val nodes = JSONArray()
            run {
                nodes.put(
                    JSONObject().put("index", 0).put("text", searchBoxText)
                        .put("visible", true).put("editable", true)
                        .put("focused", true)
                        .put("bounds", JSONArray(listOf(40, 80, 900, 160))),
                )
            }
            if (clearButtonWorks && searchBoxText.isNotEmpty()) {
                nodes.put(
                    JSONObject().put("index", 9).put("desc", "清空")
                        .put("view_id", "com.ss.android.ugc.aweme:id/btn_clear")
                        .put("visible", true)
                        .put("bounds", JSONArray(listOf(955, 90, 1035, 150))),
                )
            }
            if (suggestionTrap) {
                nodes.put(node(3, "人民日报曲阜王声相声 粉丝 10万", 250, 340))
            }
            nodes.put(node(5, "综合", 180, 240)).put(node(6, "用户", 180, 240))
            nodes.put(node(1, "人民日报", 300, 400))
                .put(node(2, "人民日报 粉丝 2.0亿", 500, 600))
            return JSONObject().put("ok", true).put("total_nodes", 119)
                .put("nodes", nodes).toString()
        }

        override fun typeText(args: JSONObject): String {
            if (typeAlwaysFails) {
                return JSONObject()
                    .put("ok", false)
                    .put("code", "NO_FOCUSED_EDITABLE")
                    .put("message", "没有获得输入焦点的可编辑节点")
                    .toString()
            }
            if (emptySearchTree && page == "search" && !searchFocused) {
                return JSONObject()
                    .put("ok", false)
                    .put("code", "NO_FOCUS")
                    .put("message", "输入框未聚焦")
                    .toString()
            }
            val typed = args.optString("text")
            actions += "type:$typed"
            if (typed.isEmpty() && (setTextClearFails || clearAlwaysFails)) {
                return JSONObject().put("ok", true).toString()
            }
            searchBoxText = if (suggestionTrap && typed == "人民日报" &&
                !suggestionRewritten
            ) {
                suggestionRewritten = true
                "人民日报曲阜王声相声"
            } else {
                typed
            }
            if (args.optBoolean("submit")) page = "results"
            return JSONObject().put("ok", true).toString()
        }

        override fun waitForText(args: JSONObject): String =
            JSONObject().put("ok", args.optString("text") in nodes()).toString()
    }
}
