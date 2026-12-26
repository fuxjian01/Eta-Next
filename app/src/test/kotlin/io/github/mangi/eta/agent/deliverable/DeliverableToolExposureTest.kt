package io.github.mangi.eta.agent.deliverable

import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.2.4 回归：create_deliverable 必须在普通对话、分工指挥官与可写子代理的
 * 工具清单里可见。1.2.3 真机自检发现分工白名单与子代理白名单均漏加，
 * 导致工具面板里根本没有该工具。
 */
class DeliverableToolExposureTest {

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
    fun normalCatalogContainsDeliverableAndFileTools() {
        val visible = names(catalog())
        assertTrue("create_deliverable" in visible)
        assertTrue("write_file" in visible)
        assertTrue("read_file" in visible)
        assertTrue("terminal" in visible)
    }

    @Test
    fun commanderFilterKeepsDeliverable() {
        assertTrue(CommanderToolPolicy.allows("create_deliverable"))
        val visible = names(CommanderToolPolicy.filter(catalog()))
        assertTrue("create_deliverable" in visible)
    }

    @Test
    fun writableSubagentProfilesAllowDeliverable() {
        assertTrue(SubagentProfile.CODER.isToolAllowed("create_deliverable"))
        assertTrue(SubagentProfile.WRITER.isToolAllowed("create_deliverable"))
        assertTrue(SubagentProfile.DATA_ANALYST.isToolAllowed("create_deliverable"))
        assertTrue(SubagentProfile.FILE_ORGANIZER.isToolAllowed("create_deliverable"))
        assertTrue("create_deliverable" in names(SubagentProfile.CODER.filterTools(catalog())))
    }

    @Test
    fun mdHtmlXlsxGenerateNonEmpty() {
        val cases = listOf(
            DeliverableFormat.Markdown to "# 标题\n\n正文",
            DeliverableFormat.Html to "# 标题\n\n正文",
        )
        for ((format, content) in cases) {
            val bytes = DeliverableGenerator.generate(
                DeliverableGenerator.Request(format, "自检", content, emptyList()),
            )
            assertTrue("$format 应生成非空文件", bytes.isNotEmpty())
        }
        val xlsx = DeliverableGenerator.generate(
            DeliverableGenerator.Request(
                DeliverableFormat.Excel,
                "自检表",
                "",
                listOf(listOf("项目", "金额"), listOf("甲", "1"), listOf("合计", "=SUM(B2:B2)")),
            ),
        )
        assertTrue(xlsx.isNotEmpty())
        assertTrue(xlsx[0] == 'P'.code.toByte() && xlsx[1] == 'K'.code.toByte())
    }
}
