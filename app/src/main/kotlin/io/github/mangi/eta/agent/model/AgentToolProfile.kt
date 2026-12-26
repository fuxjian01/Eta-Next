// 移植自 eta-flat v4.7.0 AgentToolProfile（GPL-3.0），保留原版权与许可声明；Next 同为 GPL-3.0。
package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentAppInspectToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.orchestrator.AgentOrchestratorToolCatalog
import io.github.mangi.eta.agent.question.AgentUserQuestionToolCatalog
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.tasklist.AgentTaskListToolCatalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话级工具场景档位（2.1.6，eta 全搬第一批）。
 *
 * 全能：全部已开启工具；开发：仅文件/终端/子代理/任务清单/提问/记忆/透视/编排，
 * 技能/插件/MCP 等附加工具不入开发面（真机实测 plugin_list/skills_list 曾绕过）；
 * 纯聊：不暴露任何工具，极速纯问答省 token。与 ToolLoadPolicy 闲聊精简衔接：
 * 纯聊档优先（零工具），开发档过滤后再走闲聊核心集判定。
 */
internal enum class AgentToolProfile(val wireValue: String, val label: String) {
    ALL("all", "全能"),
    FOCUS_DEV("focus_dev", "开发"),
    PURE_CHAT("pure_chat", "纯聊"),
    ;

    fun isToolAllowed(name: String): Boolean = when (this) {
        ALL -> true
        PURE_CHAT -> false
        FOCUS_DEV -> name in FOCUS_DEV_ALLOWED_TOOLS
    }

    fun filterTools(tools: JSONArray): JSONArray = when (this) {
        ALL -> tools
        PURE_CHAT -> JSONArray()
        FOCUS_DEV -> JSONArray().also { filtered ->
            for (index in 0 until tools.length()) {
                val item = tools.optJSONObject(index) ?: continue
                val name = item.optJSONObject("function")?.optString("name").orEmpty()
                if (name.isNotBlank() && isToolAllowed(name)) filtered.put(item)
            }
        }
    }

    /**
     * 派发层硬校验拒绝结果：目录过滤之外，执行入口按当前档位复核，
     * 白名单外（含纯聊档任何工具、插件/技能/MCP 附加工具）明确拒绝并提示切档，
     * 不靠提示词或 UI 隐藏。允许时返回 null。
     */
    fun rejectionJson(toolName: String): String? {
        if (isToolAllowed(toolName)) return null
        val hint = when (this) {
            PURE_CHAT -> "当前是纯聊档，不执行任何工具；如需用工具，请在设置把工具档位切到全能或开发后重试。"
            FOCUS_DEV -> "当前是开发档，只允许文件/终端等开发面工具；如需调用 $toolName，请在设置把工具档位切到全能后重试。"
            ALL -> "当前档位不允许调用 $toolName。"
        }
        return JSONObject()
            .put("ok", false)
            .put("code", "TOOL_PROFILE_NOT_ALLOWED")
            .put("tool", toolName)
            .put("tool_profile", wireValue)
            .put("message", hint)
            .put("self_heal_alternative", hint)
            .put("do_not_retry_same_path", true)
            .toString()
    }

    companion object {
        val FOCUS_DEV_ALLOWED_TOOLS: Set<String> = buildSet {
            addAll(AgentFileToolCatalog.names)
            addAll(AgentTerminalToolCatalog.names)
            add("read_image")
            add(AgentSubagentToolCatalog.TOOL_NAME)
            add(AgentTaskListToolCatalog.TOOL_NAME)
            add(AgentUserQuestionToolCatalog.TOOL_NAME)
            add("memory_get")
            add("memory_write")
            add(AgentConversationToolCatalog.READ_HISTORY)
            add(AgentAppInspectToolCatalog.TOOL_NAME)
            add(ToolLoadPolicy.LOAD_TOOLS)
            add(AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME)
            add(AgentOrchestratorToolCatalog.REPORT_TOOL_NAME)
        }

        /**
         * 双阶段编排规划态只读工具集（2.1.7 eta 移植，按 Next 工具面校准）：
         * 只收无副作用的读/查/搜；browser_use、quark_drive/cloud_link 写动作、GUI/虚拟屏、
         * MCP/插件（副作用未知）、剪贴板/定位/健康等敏感读一律不入，执行层再拦一遍。
         */
        val READ_ONLY_PLAN_TOOLS: Set<String> = setOf(
            "read_file",
            "stat_file",
            "list_directory",
            "glob_files",
            "grep_files",
            "read_image",
            "memory_get",
            "skills_list",
            "skills_read",
            "skills_read_resource",
            "skills_list_curated",
            "skills_inspect_github",
            AgentConversationToolCatalog.READ_HISTORY,
            "get_current_context",
            "device_info",
            "get_device_state",
            "get_display_state",
            "get_sound_state",
            "get_flashlight",
            "get_hotspot",
            "personal_search",
            "personal_activity",
            "app_knowledge",
            "search_apps",
            "list_calendars",
            "read_calendar_event",
            "read_note",
            AgentAppInspectToolCatalog.TOOL_NAME,
            "runtime_inspect",
            "web_search",
            "fetch_url",
            "image_search",
            AgentSubagentToolCatalog.TOOL_NAME,
            AgentUserQuestionToolCatalog.TOOL_NAME,
        )

        fun fromWireValue(raw: String?): AgentToolProfile =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: ALL

    }
}
