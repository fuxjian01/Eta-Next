package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.deliverable.DeliverableToolCatalog
import io.github.mangi.eta.agent.plugin.tool.AgentPluginToolCatalog
import io.github.mangi.eta.agent.terminal.linux.CustomLinuxTools
import io.github.mangi.eta.agent.question.AgentUserQuestionToolCatalog
import io.github.mangi.eta.agent.cloudlink.CloudLinkToolCatalog
import io.github.mangi.eta.agent.quark.QuarkToolCatalog
import io.github.mangi.eta.agent.tasklist.AgentTaskListToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray

/** 声明模型可见的工具及其 JSON Schema；不包含任何执行逻辑。 */
internal object AgentToolCatalog {
    fun build(
        terminalTools: Boolean,
        browserTools: Boolean,
        deviceDirectTools: Boolean = true,
        deviceSensitiveReadTools: Boolean = false,
        deviceSensitiveActionTools: Boolean = false,
        skillGitHubDiscovery: Boolean = false,
        skillGitHubInstall: Boolean = false,
        memoryTools: Boolean = false,
        memoryWritable: Boolean = true,
        capabilities: AgentToolCapabilities = AgentToolCapabilities(rootAvailable = true),
        localWebSearch: Boolean = true,
        disabledTools: Set<String> = emptySet(),
        appInspectTools: Boolean = false,
        appInspectAdvanced: Boolean = false,
    ): JSONArray =
        capabilities.project(JSONArray().also { tools ->
            AgentTaskListToolCatalog.appendTo(tools)
            DeliverableToolCatalog.appendTo(tools)
            QuarkToolCatalog.appendTo(tools)
            CloudLinkToolCatalog.appendTo(tools)
            AgentUserQuestionToolCatalog.appendTo(tools)
            AgentContextAppToolCatalog.appendTo(tools)
            AgentContextAppToolCatalog.appendAppFunctions(
                tools = tools,
                allowList = deviceDirectTools,
                allowExecute = deviceSensitiveActionTools,
            )
            AgentAppKnowledgeToolCatalog.appendTo(tools)
            if (appInspectTools) {
                AgentAppInspectToolCatalog.appendTo(tools, advanced = appInspectAdvanced)
                AgentAppInspectToolCatalog.appendRuntimeInspect(tools, advanced = appInspectAdvanced)
            }
            AgentGestureToolCatalog.appendTo(tools)
            AgentTextSystemToolCatalog.appendTo(tools)
            AgentDeviceToolCatalog.appendTo(
                tools,
                directTools = deviceDirectTools,
                sensitiveReadTools = deviceSensitiveReadTools,
                sensitiveActionTools = deviceSensitiveActionTools,
            )
            if (browserTools) {
                AgentWebToolCatalog.appendTo(tools, includeSearch = localWebSearch)
                AgentBrowserToolCatalog.appendTo(tools)
            }
            AgentSkillToolCatalog.appendTo(
                tools,
                githubDiscovery = skillGitHubDiscovery,
                githubInstall = skillGitHubInstall,
            )
            AgentPluginToolCatalog.appendTo(tools)
            if (memoryTools) AgentMemoryToolCatalog.appendTo(tools, writable = memoryWritable)
            if (terminalTools) {
                AgentFileVisionToolCatalog.appendTo(tools)
                AgentTerminalToolCatalog.appendTo(tools)
                AgentFileToolCatalog.appendTo(tools)
            }
        }).also { projected ->
            // 自定义 Linux 工具不在静态需求表里，投影之后追加；只在 terminal 本身可见时出现，执行同样走 terminal。
            val hasTerminalTool = (0 until projected.length()).any { index ->
                projected.optJSONObject(index)?.optJSONObject("function")?.optString("name") == "terminal"
            }
            if (terminalTools && hasTerminalTool && Prefs.isToolEnabledInSet("terminal", disabledTools)) {
                CustomLinuxTools.appendModelTools(
                    destination = projected,
                    isEnabled = { name -> Prefs.isToolEnabledInSet(name, disabledTools) },
                )
            }
        }.let { projected ->
            if (disabledTools.isEmpty()) {
                projected
            } else {
                JSONArray().also { filtered ->
                    for (index in 0 until projected.length()) {
                        val tool = projected.getJSONObject(index)
                        val name = tool.getJSONObject("function").getString("name")
                        if (!Prefs.isToolEnabledInSet(name, disabledTools)) continue
                        if (AgentConsolidatedTools.find(name) != null) {
                            AgentConsolidatedTools.filterTool(tool) { member ->
                                Prefs.isToolEnabledInSet(member.legacyName, disabledTools)
                            }?.let(filtered::put)
                        } else {
                            filtered.put(tool)
                        }
                    }
                }
            }
        }
}