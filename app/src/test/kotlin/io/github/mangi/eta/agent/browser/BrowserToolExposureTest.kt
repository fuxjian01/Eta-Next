package io.github.mangi.eta.agent.browser

import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import org.json.JSONArray
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.2.9 回归：browser_use 必须在普通对话与分工指挥官工具清单里可见。
 * 1.2.8 真机自检发现会话函数清单没有 browser_use（也没有 web_search/fetch_url）：
 * 普通目录本就包含，但分工模式指挥官白名单漏加、子代理又全禁 browser_use，
 * 导致分工模式无人能浏览，snapshot/ref 链路未通过。
 */
class BrowserToolExposureTest {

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
    fun normalCatalogContainsBrowserChain() {
        val visible = names(catalog())
        assertTrue("browser_use" in visible)
        assertTrue("web_search" in visible)
        assertTrue("fetch_url" in visible)
    }

    @Test
    fun commanderFilterKeepsBrowserChain() {
        assertTrue(CommanderToolPolicy.allows("browser_use"))
        assertTrue(CommanderToolPolicy.allows("web_search"))
        assertTrue(CommanderToolPolicy.allows("fetch_url"))
        val visible = names(CommanderToolPolicy.filter(catalog()))
        assertTrue("browser_use" in visible)
        assertTrue("web_search" in visible)
        assertTrue("fetch_url" in visible)
        // 执行类仍归工人，不因浏览器链路放开。
        assertFalse("terminal" in visible)
        assertFalse("read_file" in visible)
    }

    @Test
    fun browserUseSchemaHasSnapshotRefActions() {
        val tools = catalog()
        val browser = (0 until tools.length())
            .map { tools.getJSONObject(it) }
            .first { it.getJSONObject("function").getString("name") == "browser_use" }
        val params = browser.getJSONObject("function").getJSONObject("parameters")
        val actions = params.getJSONObject("properties")
            .getJSONObject("action").getJSONArray("enum")
        val actionNames = (0 until actions.length()).mapTo(mutableSetOf()) { actions.getString(it) }
        assertTrue("navigate" in actionNames)
        assertTrue("snapshot" in actionNames)
        assertTrue("click" in actionNames)
        assertTrue(params.getJSONObject("properties").has("ref"))
        assertTrue(params.getJSONObject("properties").has("snapshot_id"))
    }
}
