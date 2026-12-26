package io.github.mangi.eta.agent.quark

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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E-001/E-005 暴露审计：quark_drive 必须在普通/分工指挥官/子代理各模式
 * 实际可见，闲聊精简集不带、夸克关键词触发全量；只读子代理写动作被拦。
 */
class QuarkToolExposureTest {

    private fun names(tools: JSONArray): Set<String> =
        (0 until tools.length()).mapTo(mutableSetOf()) { index ->
            tools.getJSONObject(index).getJSONObject("function").getString("name")
        }

    private fun catalog(): JSONArray = AgentToolCatalog.build(
        terminalTools = true,
        browserTools = true,
        memoryTools = true,
        capabilities = AgentToolCapabilities(rootAvailable = true),
    )

    @Test
    fun normalCatalogContainsQuarkDrive() {
        assertTrue(QuarkToolCatalog.TOOL_NAME in names(catalog()))
    }

    @Test
    fun commanderFilterKeepsQuarkDrive() {
        assertTrue(CommanderToolPolicy.allows(QuarkToolCatalog.TOOL_NAME))
        assertTrue(QuarkToolCatalog.TOOL_NAME in names(CommanderToolPolicy.filter(catalog())))
    }

    @Test
    fun subagentProfilesAllowQuarkDrive() {
        assertTrue(SubagentProfile.EXPLORE.isToolAllowed(QuarkToolCatalog.TOOL_NAME))
        assertTrue(SubagentProfile.CODER.isToolAllowed(QuarkToolCatalog.TOOL_NAME))
        assertTrue(SubagentProfile.FILE_ORGANIZER.isToolAllowed(QuarkToolCatalog.TOOL_NAME))
        assertTrue(QuarkToolCatalog.TOOL_NAME in names(SubagentProfile.CODER.filterTools(catalog())))
        assertTrue(QuarkToolCatalog.TOOL_NAME in names(SubagentProfile.EXPLORE.filterTools(catalog())))
    }

    @Test
    fun readonlyGuardBlocksMutatingActionsOnly() {
        val list = SubagentToolGuard.evaluate(
            QuarkToolCatalog.TOOL_NAME, """{"action":"list"}""", readonly = true,
        )
        assertTrue(list is ToolExecutionDecision.Allow)
        val delete = SubagentToolGuard.evaluate(
            QuarkToolCatalog.TOOL_NAME, """{"action":"delete","fid":"x"}""", readonly = true,
        )
        assertTrue(delete is ToolExecutionDecision.Reject)
        val download = SubagentToolGuard.evaluate(
            QuarkToolCatalog.TOOL_NAME, """{"action":"download","fid":"x"}""", readonly = false,
        )
        assertTrue(download is ToolExecutionDecision.Allow)
    }

    @Test
    fun casualChatExcludesQuarkButKeywordLoadsFull() {
        assertFalse(QuarkToolCatalog.TOOL_NAME in ToolLoadPolicy.CORE_TOOLS)
        assertTrue(
            ToolLoadPolicy.isCasualChat(
                prompt = "你好，今天怎么样",
                hasImages = false,
                historyHasToolCalls = false,
                commanderActive = false,
                roleplayActive = false,
            ),
        )
        assertFalse(
            ToolLoadPolicy.isCasualChat(
                prompt = "把夸克里那个电影下载下来",
                hasImages = false,
                historyHasToolCalls = false,
                commanderActive = false,
                roleplayActive = false,
            ),
        )
    }

    @Test
    fun shareLinkParsing() {
        val plain = QuarkShareLinks.parse("https://pan.quark.cn/s/abc123XYZ")
        assertEquals("abc123XYZ", plain?.pwdId)
        assertEquals("", plain?.passcode)
        val withPwd = QuarkShareLinks.parse("链接 https://pan.quark.cn/s/abc123?pwd=9f8e 提取码 9f8e")
        assertEquals("abc123", withPwd?.pwdId)
        assertEquals("9f8e", withPwd?.passcode)
        val textPwd = QuarkShareLinks.parse("https://pan.quark.cn/s/xyz789 提取码：a1b2")
        assertEquals("a1b2", textPwd?.passcode)
        assertEquals(null, QuarkShareLinks.parse("https://example.com/s/abc"))
    }
}
