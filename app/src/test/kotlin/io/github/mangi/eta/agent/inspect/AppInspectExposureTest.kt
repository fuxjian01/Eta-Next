package io.github.mangi.eta.agent.inspect

import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import io.github.mangi.eta.agent.model.AgentSensitiveToolPolicy
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.RootRequirement
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E-005 全模式暴露审计：app_inspect 必须同时出现在注册表、普通目录
 * （启用+Root 时）、指挥官白名单与子代理白名单，且默认关闭时不进目录。
 */
class AppInspectExposureTest {

    private fun toolNames(tools: JSONArray): Set<String> =
        (0 until tools.length()).mapTo(HashSet()) { index ->
            tools.getJSONObject(index).getJSONObject("function").getString("name")
        }

    private fun catalog(enabled: Boolean, advanced: Boolean, root: Boolean): JSONArray =
        AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            capabilities = AgentToolCapabilities(rootAvailable = root),
            appInspectTools = enabled,
            appInspectAdvanced = advanced,
        )

    @Test
    fun registeredAsRootRequiredAndSensitive() {
        assertTrue("app_inspect" in AgentToolRequirements.toolNames)
        assertEquals(
            RootRequirement.REQUIRED,
            AgentToolRequirements.rootRequirement("app_inspect"),
        )
        assertTrue(AgentSensitiveToolPolicy.isSensitive("app_inspect"))
    }

    @Test
    fun catalogGatesOnEnabledAndRoot() {
        assertFalse("app_inspect" in toolNames(catalog(enabled = false, advanced = false, root = true)))
        assertFalse("app_inspect" in toolNames(catalog(enabled = true, advanced = false, root = false)))
        assertTrue("app_inspect" in toolNames(catalog(enabled = true, advanced = false, root = true)))
    }

    @Test
    fun advancedActionsOnlyInAdvancedTier() {
        fun actions(advanced: Boolean): List<String> {
            val tools = catalog(enabled = true, advanced = advanced, root = true)
            for (index in 0 until tools.length()) {
                val function = tools.getJSONObject(index).getJSONObject("function")
                if (function.getString("name") == "app_inspect") {
                    val enum = function.getJSONObject("parameters")
                        .getJSONObject("properties")
                        .getJSONObject("action")
                        .getJSONArray("enum")
                    return (0 until enum.length()).map { enum.getString(it) }
                }
            }
            return emptyList()
        }
        assertEquals(listOf("view_tree", "extract_list"), actions(advanced = false))
        assertEquals(
            listOf("view_tree", "extract_list", "inspect_object", "find_instances"),
            actions(advanced = true),
        )
    }

    @Test
    fun commanderAndSubagentWhitelistsIncludeAppInspect() {
        assertTrue(CommanderToolPolicy.allows("app_inspect"))
        assertTrue("app_inspect" in SubagentProfile.READ_ONLY_TOOLS)
        assertTrue(SubagentProfile.EXPLORE.isToolAllowed("app_inspect"))
        assertTrue(SubagentProfile.CODER.isToolAllowed("app_inspect"))
        assertTrue(SubagentProfile.BUG_HUNTER.isToolAllowed("app_inspect"))
        assertTrue(SubagentProfile.DEVICE_INSPECTOR.isToolAllowed("app_inspect"))
        assertTrue(SubagentProfile.TERMINAL_OPS.isToolAllowed("app_inspect"))
        assertTrue(SubagentProfile.VERIFIER.isToolAllowed("app_inspect"))
        assertTrue(SubagentProfile.RELEASE_VERIFIER.isToolAllowed("app_inspect"))
        assertFalse("app_inspect" in SubagentProfile.FORBIDDEN_TOOLS)
    }
}
