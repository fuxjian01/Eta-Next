package io.github.mangi.eta.agent.cloudlink

import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import io.github.mangi.eta.agent.model.ToolLoadPolicy
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.agent.subagent.SubagentToolGuard
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLinkTest {

    @Test
    fun parsesAllProviders() {
        val cases = listOf(
            "https://pan.quark.cn/s/abc123?pwd=9f8e" to CloudProvider.QUARK,
            "https://drive.uc.cn/s/uc1234 提取码：a1b2" to CloudProvider.UC,
            "https://www.123pan.com/s/xyz-123" to CloudProvider.PAN123,
            "https://wwa.lanzoux.com/iAbCdEf" to CloudProvider.LANZOU,
            "https://115.com/s/swxyz?password=qwer" to CloudProvider.PAN115,
            "https://pan.xunlei.com/s/VOabc_def?pwd=1234" to CloudProvider.XUNLEI,
            "https://pan.baidu.com/s/1abcDEF?pwd=5678" to CloudProvider.BAIDU,
        )
        for ((text, provider) in cases) {
            assertEquals(text, provider, CloudLinkParser.parse(text)?.provider)
        }
        assertEquals("9f8e", CloudLinkParser.parse(cases[0].first)?.passcode)
        assertEquals("a1b2", CloudLinkParser.parse(cases[1].first)?.passcode)
        assertNull(CloudLinkParser.parse("https://example.com/file.zip"))
    }

    @Test
    fun loginEntriesCoverAllProviders() {
        assertEquals(
            CloudProvider.entries.toSet(),
            CLOUD_PROVIDER_ENTRIES.map { it.provider }.toSet(),
        )
        // 1.7.6：全部网盘点击直进登录页（含 123/蓝奏），无免登录菜单项。
        val free = CLOUD_PROVIDER_ENTRIES.filter { !it.needsLogin }
            .map { it.provider }.toSet()
        assertEquals(emptySet<CloudProvider>(), free)
        assertTrue(
            CLOUD_PROVIDER_ENTRIES.filter { it.needsLogin }
                .all { !it.loginUrl.isNullOrBlank() && it.cookieHosts.isNotEmpty() },
        )
    }

    @Test
    fun lanzouPureParsing() {
        val html = """
            <title>movie.mkv - 蓝奏云</title>
            <script>var sign = 'abcSIGN'; url = '/ajaxm.php?file=12345';</script>
        """.trimIndent()
        assertEquals("abcSIGN", CloudLinkResolver.lanzouSign(html))
        assertEquals("12345", CloudLinkResolver.lanzouAjaxFile(html))
        assertEquals("movie.mkv", CloudLinkResolver.lanzouName(html))
        assertEquals(
            "https://cdn.example.com/file/xyz",
            CloudLinkResolver.parseLanzouAjax(
                """{"zt":1,"dom":"https://cdn.example.com","url":"xyz"}""",
            ),
        )
        assertNull(CloudLinkResolver.parseLanzouAjax("""{"zt":0}"""))
    }

    @Test
    fun pan123PureParsing() {
        val list = CloudLinkResolver.parse123List(
            """{"data":{"InfoList":[{"FileId":42,"FileName":"a.zip","Size":100,"Type":0,"Etag":"e1","S3KeyFlag":"s1"}]}}""",
        )
        assertEquals(1, list.size)
        assertEquals("a.zip", list[0].name)
        assertFalse(list[0].isDir)
        assertEquals(
            "https://dl.example.com/a.zip",
            CloudLinkResolver.parse123Download(
                """{"data":{"DownloadUrl":"https://dl.example.com/a.zip"}}""",
            ),
        )
        assertNull(CloudLinkResolver.parse123Download("""{"data":{}}"""))
    }

    @Test
    fun exposureAcrossModes() {
        val catalog = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            memoryTools = true,
            capabilities = AgentToolCapabilities(rootAvailable = true),
        )
        fun names(tools: JSONArray): Set<String> =
            (0 until tools.length()).mapTo(mutableSetOf()) { index ->
                tools.getJSONObject(index).getJSONObject("function").getString("name")
            }
        assertTrue(CloudLinkToolCatalog.TOOL_NAME in names(catalog))
        assertTrue(CommanderToolPolicy.allows(CloudLinkToolCatalog.TOOL_NAME))
        assertTrue(CloudLinkToolCatalog.TOOL_NAME in names(CommanderToolPolicy.filter(catalog)))
        assertTrue(SubagentProfile.EXPLORE.isToolAllowed(CloudLinkToolCatalog.TOOL_NAME))
        assertTrue(SubagentProfile.CODER.isToolAllowed(CloudLinkToolCatalog.TOOL_NAME))
        assertTrue(
            SubagentToolGuard.evaluate(
                CloudLinkToolCatalog.TOOL_NAME, """{"action":"parse"}""", readonly = true,
            ) is ToolExecutionDecision.Allow,
        )
        assertTrue(
            SubagentToolGuard.evaluate(
                CloudLinkToolCatalog.TOOL_NAME, """{"action":"download"}""", readonly = true,
            ) is ToolExecutionDecision.Reject,
        )
        assertFalse(
            ToolLoadPolicy.isCasualChat(
                prompt = "https://wwa.lanzoux.com/iAbCd 提取码 ab12 帮我下载",
                hasImages = false,
                historyHasToolCalls = false,
                commanderActive = false,
                roleplayActive = false,
            ),
        )
    }
}
