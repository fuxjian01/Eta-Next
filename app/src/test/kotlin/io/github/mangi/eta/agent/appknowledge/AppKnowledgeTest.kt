package io.github.mangi.eta.agent.appknowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File
import java.nio.file.Files
import org.junit.Test

/** 应用知识纯逻辑单测：解析/匹配/深链渲染/用户覆盖/成功记录/提示词注入。 */
class AppKnowledgeTest {
    private val douyinText = """
        # 注释行
        id: douyin
        name: 抖音
        package: com.ss.android.ugc.aweme
        aliases: 抖音短视频, douyin
        keywords: 刷视频, 博主
        notes: 博主主页需 uid
        route: profile
        title: 博主主页
        keywords: 博主, 主页
        deeplink: snssdk1128://user/profile/{uid}
        path: 搜索 > 输入:{query} > 用户 > {query}
        verify: 关注, 粉丝
        route: search
        title: 搜索
        keywords: 搜索, 搜
        deeplink: snssdk1128://search?keyword={query}
        path: 搜索 > 输入:{query}
    """.trimIndent()

    @Test
    fun parsePlainTextKnowledge() {
        val entry = AppKnowledgeParser.parse(douyinText)!!
        assertEquals("douyin", entry.id)
        assertEquals("抖音", entry.name)
        assertEquals("com.ss.android.ugc.aweme", entry.packageName)
        assertEquals(listOf("抖音短视频", "douyin"), entry.aliases)
        assertEquals(2, entry.routes.size)
        val profile = entry.routes.first()
        assertEquals("snssdk1128://user/profile/{uid}", profile.deeplinkTemplate)
        assertEquals(listOf("搜索", "输入:{query}", "用户", "{query}"), profile.pathSteps)
        assertEquals(listOf("关注", "粉丝"), profile.verifyTexts)
        assertEquals(AppKnowledgeEntry.SOURCE_BUILTIN, entry.source)
    }

    @Test
    fun parseRejectsMissingIdOrPackage() {
        assertNull(AppKnowledgeParser.parse("name: 无包名\n"))
        assertNull(AppKnowledgeParser.parse(""))
    }

    @Test
    fun matchByAppNameAndRouteKeyword() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        val taobao = AppKnowledgeParser.parse(
            "id: taobao\nname: 淘宝\npackage: com.taobao.taobao\nroute: orders\ntitle: 我的订单\nkeywords: 订单\npath: 我的淘宝 > 我的订单\n",
        )!!
        val matches = AppKnowledgeMatcher.match(listOf(douyin, taobao), "打开抖音某博主主页")
        assertEquals(1, matches.size)
        assertEquals("douyin", matches.single().entry.id)
        assertEquals("profile", matches.single().route?.id)
        assertTrue(AppKnowledgeMatcher.match(listOf(douyin), "今天天气怎么样").isEmpty())
        // 别名与包名也能命中
        assertEquals("douyin", AppKnowledgeMatcher.match(listOf(douyin), "用 douyin 搜视频").single().entry.id)
    }

    @Test
    fun selectRouteExplicitIdWins() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        assertEquals("search", AppKnowledgeMatcher.selectRoute(douyin, "博主主页", "search")?.id)
        assertEquals("profile", AppKnowledgeMatcher.selectRoute(douyin, "看博主主页")?.id)
    }

    @Test
    fun renderDeeplinkRequiresAllParamsAndEncodes() {
        assertEquals(
            "snssdk1128://user/profile/12345",
            AppKnowledgeDirect.renderDeeplink(
                "snssdk1128://user/profile/{uid}", mapOf("uid" to "12345"),
            ),
        )
        assertNull(
            AppKnowledgeDirect.renderDeeplink("snssdk1128://user/profile/{uid}", emptyMap()),
        )
        assertEquals(
            "snssdk1128://search?keyword=%E5%8D%9A%E4%B8%BB%20A",
            AppKnowledgeDirect.renderDeeplink(
                "snssdk1128://search?keyword={query}", mapOf("query" to "博主 A"),
            ),
        )
    }

    @Test
    fun userEntryOverridesBuiltinAndRecordSuccessAccumulates() {
        val builtin = AppKnowledgeParser.parse(douyinText)!!
        val recorded = AppKnowledgeDirect.recordSuccess(
            entry = builtin,
            routeId = "profile",
            title = "博主主页",
            deeplinkTemplate = null,
            pathSteps = listOf("搜索", "输入:{query}", "用户"),
            note = "路径复跑成功",
        )
        assertEquals(AppKnowledgeEntry.SOURCE_USER, recorded.source)
        val profile = recorded.routes.first { it.id == "profile" }
        assertEquals(1, profile.successCount)
        assertEquals(listOf("搜索", "输入:{query}", "用户"), profile.pathSteps)
        // 未传深链时保留内置模板
        assertEquals("snssdk1128://user/profile/{uid}", profile.deeplinkTemplate)

        val merged = AppKnowledgeMatcher.merge(listOf(builtin), listOf(recorded))
        assertEquals(1, merged.size)
        assertEquals(AppKnowledgeEntry.SOURCE_USER, merged.single().source)

        // 序列化往返：用户文件再解析后成功次数与路径不丢
        val reparsed = AppKnowledgeParser.parse(
            AppKnowledgeParser.serialize(recorded),
            AppKnowledgeEntry.SOURCE_USER,
        )!!
        assertEquals(1, reparsed.routes.first { it.id == "profile" }.successCount)
        assertEquals("路径复跑成功", reparsed.routes.first { it.id == "profile" }.lastSuccessNote)
    }

    @Test
    fun recordSuccessAppendsNewRouteForUnknownApp() {
        val entry = AppKnowledgeEntry(id = "custom", name = "自定义", packageName = "com.example.app")
        val recorded = AppKnowledgeDirect.recordSuccess(
            entry, "home", "首页", null, listOf("首页"), "手动记录",
        )
        assertEquals(1, recorded.routes.size)
        assertEquals(1, recorded.routes.single().successCount)
    }

    @Test
    fun promptContextOnlyForMatches() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        val context = AppKnowledgeDirect.promptContext(
            AppKnowledgeMatcher.match(listOf(douyin), "打开抖音博主主页"),
        )
        assertTrue(context.contains("com.ss.android.ugc.aweme"))
        assertTrue(context.contains("app_direct"))
        assertFalse(context.contains("淘宝"))
        assertEquals("", AppKnowledgeDirect.promptContext(emptyList()))
    }

    @Test
    fun renderStepKeepsUnfilledPlaceholderVisible() {
        assertEquals("输入:张三", AppKnowledgeDirect.renderStep("输入:{query}", mapOf("query" to "张三")))
        assertTrue(AppKnowledgeDirect.stepHasUnfilledPlaceholder("输入:{query}"))
        assertFalse(AppKnowledgeDirect.stepHasUnfilledPlaceholder("搜索"))
    }

    @Test
    fun planChoosesDeeplinkOnlyWithUidAndSearchPathWithNameOnly() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        val profile = douyin.routes.first { it.id == "profile" }

        val withUid = AppKnowledgeDirect.plan(profile, mapOf("uid" to "12345"))
        assertEquals(AppKnowledgeDirect.PlanKind.DEEPLINK, withUid.kind)
        assertEquals("snssdk1128://user/profile/12345", withUid.deeplink)

        // 只有名字：深链需 uid，必须走搜索路径复跑，不拼假深链。
        val nameOnly = AppKnowledgeDirect.plan(profile, mapOf("query" to "人民日报"))
        assertEquals(AppKnowledgeDirect.PlanKind.PATH_SEARCH, nameOnly.kind)
        assertNull(nameOnly.deeplink)
        assertTrue(nameOnly.reason.contains("uid"))

        val neither = AppKnowledgeDirect.plan(profile, emptyMap())
        assertEquals(AppKnowledgeDirect.PlanKind.MISSING_PARAMS, neither.kind)
        assertEquals(listOf("query"), neither.missingParams)
    }

    @Test
    fun normalizeParamsMovesNameFromUidToQuery() {
        val normalized = AppKnowledgeDirect.normalizeParams(mapOf("uid" to "人民日报"))
        assertEquals("人民日报", normalized["query"])
        assertNull(normalized["uid"])
        val kept = AppKnowledgeDirect.normalizeParams(
            mapOf("user_id" to "12345", "name" to "人民日报"),
        )
        assertEquals("12345", kept["uid"])
        assertEquals("人民日报", kept["query"])
    }

    @Test
    fun extractQueryFromGoal() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        val profile = douyin.routes.first { it.id == "profile" }
        assertEquals(
            "人民日报",
            AppKnowledgeDirect.extractQuery(douyin, profile, "打开抖音人民日报博主主页"),
        )
        assertEquals(
            "人民日报",
            AppKnowledgeDirect.extractQuery(douyin, profile, "打开抖音「人民日报」的博主主页"),
        )
        assertNull(AppKnowledgeDirect.extractQuery(douyin, profile, "打开抖音博主主页"))
    }

    @Test
    fun verifyRequiresProfileFeaturesAndName() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        val profile = douyin.routes.first { it.id == "profile" }
        val params = mapOf("query" to "人民日报")
        assertTrue(
            AppKnowledgeDirect.isVerified(
                profile, params, listOf("人民日报", "关注", "粉丝 1.2亿"),
            ),
        )
        // 还停在推荐流：无名字、无主页特征，不算到达。
        assertFalse(
            AppKnowledgeDirect.isVerified(profile, params, listOf("推荐", "关注", "朋友")),
        )
        // 搜索结果页只有名字和关注按钮，未进主页不算验证通过。
        assertFalse(
            AppKnowledgeDirect.isVerified(profile, params, listOf("人民日报", "关注")),
        )
    }

    @Test
    fun pickCandidatePrefersExactLabelAndTopCard() {
        val candidates = listOf(
            AppKnowledgeDirect.Candidate(1, "人民日报视频", 100, 200),
            AppKnowledgeDirect.Candidate(2, "人民日报", 100, 800),
            AppKnowledgeDirect.Candidate(3, "人民日报", 100, 300),
        )
        assertEquals(3, AppKnowledgeDirect.pickCandidate("人民日报", candidates)?.index)
        val searchCandidates = listOf(
            AppKnowledgeDirect.Candidate(1, "搜索", 100, 100),
            AppKnowledgeDirect.Candidate(2, "搜索", 900, 100),
        )
        assertEquals(2, AppKnowledgeDirect.pickCandidate("搜索", searchCandidates)?.index)
        assertNull(AppKnowledgeDirect.pickCandidate("搜索", emptyList()))
    }

    @Test
    fun fileWriterCreatesDirWritesAndOverwrites() {
        val root = Files.createTempDirectory("app-knowledge-test").toFile()
        try {
            val dir = File(root, "nested/app_knowledge")
            val entry = AppKnowledgeParser.parse(douyinText)!!
            val content = AppKnowledgeParser.serialize(entry)
            val first = AppKnowledgeFileWriter.write(dir, "douyin.txt", content, "douyin")
            assertTrue(first.reason, first.file != null)
            assertEquals(content, first.file!!.readText())
            // 覆盖已有文件（记录成功次数更新的场景）。
            val recorded = AppKnowledgeDirect.recordSuccess(
                entry, "profile", "博主主页", null,
                listOf("搜索", "输入:{query}", "用户", "{query}"), "路径复跑成功",
            )
            val second = AppKnowledgeFileWriter.write(
                dir, "douyin.txt", AppKnowledgeParser.serialize(recorded), "douyin",
            )
            assertTrue(second.reason, second.file != null)
            val reparsed = AppKnowledgeParser.parse(second.file!!.readText())!!
            assertEquals(1, reparsed.routes.first { it.id == "profile" }.successCount)
            // 临时文件不残留。
            assertTrue(dir.listFiles().orEmpty().none { it.name.contains(".tmp") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fileWriterReportsHumanReasonWhenDirBlocked() {
        val root = Files.createTempDirectory("app-knowledge-blocked").toFile()
        try {
            val blocked = File(root, "app_knowledge").apply { writeText("占位文件") }
            val outcome = AppKnowledgeFileWriter.write(blocked, "douyin.txt", "id: douyin", "douyin")
            assertNull(outcome.file)
            assertTrue(outcome.reason.contains("同名文件"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun serializeSanitizesNewlinesAndSeparators() {
        val entry = AppKnowledgeEntry(
            id = "douyin",
            name = "抖音",
            packageName = "com.ss.android.ugc.aweme",
            notes = "第一行\n第二行",
            routes = listOf(
                AppRoute(
                    id = "profile",
                    title = "博主主页",
                    pathSteps = listOf("搜索", "输入:{query}", "用户 > 卡片"),
                    lastSuccessNote = "成功\n备注",
                ),
            ),
        )
        val reparsed = AppKnowledgeParser.parse(AppKnowledgeParser.serialize(entry))!!
        assertEquals("第一行 第二行", reparsed.notes)
        assertEquals(3, reparsed.routes.single().pathSteps.size)
        assertEquals("成功 备注", reparsed.routes.single().lastSuccessNote)
    }

    @Test
    fun humanReasonNeverExposesOpaqueCode() {
        assertFalse(AppKnowledgeDirect.humanReason(RuntimeException("ph0")).contains("ph0"))
        assertTrue(
            AppKnowledgeDirect.humanReason(SecurityException()).contains("权限"),
        )
        val linkage = AppKnowledgeDirect.humanReason(LinkageError("li0"))
        assertTrue(linkage, linkage.contains("直达通道暂时不可用"))
        assertFalse(linkage, linkage.contains("li0"))
        assertFalse(linkage, linkage.contains("组件版本不兼容"))
    }

    @Test
    fun verifyWeakFollowAloneOnVideoPageIsNotProfile() {
        val douyin = AppKnowledgeParser.parse(douyinText)!!
        val profile = douyin.routes.first { it.id == "profile" }
        val params = mapOf("query" to "人民日报")
        // 1.6.1 自检：停在视频页只命中「关注」+作者名，不能算到博主主页。
        assertFalse(
            AppKnowledgeDirect.isVerified(
                profile, params, listOf("人民日报", "关注", "评论", "分享"),
            ),
        )
        assertTrue(
            AppKnowledgeDirect.isVerified(
                profile, params, listOf("人民日报", "关注", "粉丝", "获赞"),
            ),
        )
        // 点卡片优先带粉丝的用户卡，不点综合页同名视频行。
        val candidates = listOf(
            AppKnowledgeDirect.Candidate(1, "人民日报", 100, 200),
            AppKnowledgeDirect.Candidate(2, "人民日报 粉丝 2.0亿", 100, 500),
        )
        assertEquals(2, AppKnowledgeDirect.pickCandidate("人民日报", candidates)?.index)
    }

}
