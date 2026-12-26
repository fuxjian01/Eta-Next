package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.runtime.AgentRuntimeRunExecutor
import io.github.mangi.eta.agent.subagent.SubagentProfile
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全工具暴露审计（E-005 防第四次）：每个注册工具在分工模式下必须有人能用——
 * 指挥官白名单、GUI 画布保留、或子代理未禁用，三者至少其一。
 * 新工具只接实现层、忘了白名单时本测试直接失败。
 */
class ToolExposureAuditTest {

    private fun names(tools: JSONArray): Set<String> =
        (0 until tools.length()).mapTo(mutableSetOf()) { index ->
            tools.getJSONObject(index).getJSONObject("function").getString("name")
        }

    private fun catalog(): JSONArray = AgentToolCatalog.build(
        terminalTools = true,
        browserTools = true,
        deviceSensitiveReadTools = true,
        deviceSensitiveActionTools = true,
        skillGitHubDiscovery = true,
        skillGitHubInstall = true,
        memoryTools = true,
        capabilities = AgentToolCapabilities(rootAvailable = true),
    )

    @Test
    fun everyCatalogToolReachableInCommanderMode() {
        val orphans = names(catalog()).filter { name ->
            !CommanderToolPolicy.allows(name) &&
                !AgentToolRequirements.isGuiCanvasTool(name) &&
                name in SubagentProfile.FORBIDDEN_TOOLS
        }
        assertTrue("分工模式无人能用的工具: $orphans", orphans.isEmpty())
    }

    /**
     * 动态注入工具（生图/生视频不在静态目录）同样纳入审计：1.3.4 真机面板缺
     * generate_image，正是静态审计查不到、注入又被设置启用开关挡住（E-005 复发）。
     * 普通模式靠 buildRunTools 注入（未配置也注入，执行时报缺失项），
     * 分工模式指挥官亲自调用，子代理明确禁用（三层口径一致）。
     */
    @Test
    fun generateImageAndVideoExposedInNormalAndCommanderModes() {
        val runTools = AgentRuntimeRunExecutor.buildRunTools(
            mcpTools = JSONArray(),
            subagentAllowed = true,
            includeHistoryTool = false,
            includeCharacterMemoryTools = false,
            isToolEnabled = { true },
            includeImageGenTool = true,
            includeVideoGenTool = true,
        )
        val visible = names(runTools)
        listOf("generate_image", "generate_video").forEach { name ->
            assertTrue("$name 应在普通模式动态工具中注入", name in visible)
            assertTrue("$name 应指挥官可见", CommanderToolPolicy.allows(name))
        }
        assertTrue(
            "generate_image 子代理应明确禁用（主会话专权）",
            "generate_image" in SubagentProfile.FORBIDDEN_TOOLS,
        )
        val orphans = visible.filter { name ->
            !CommanderToolPolicy.allows(name) &&
                !AgentToolRequirements.isGuiCanvasTool(name) &&
                name in SubagentProfile.FORBIDDEN_TOOLS
        }
        assertTrue("分工模式无人能用的动态工具: $orphans", orphans.isEmpty())
    }

    @Test
    fun skillGenerateAndAppKnowledgeVisibleToCommander() {
        val visible = names(catalog())
        listOf(
            "skills_generate", "skills_delete",
            "app_knowledge", "app_direct", "app_knowledge_record",
        ).forEach { name ->
            assertTrue("$name 应在普通目录", name in visible)
            assertTrue(
                "$name 应指挥官可见",
                CommanderToolPolicy.allows(name) || AgentToolRequirements.isGuiCanvasTool(name),
            )
        }
    }
}
