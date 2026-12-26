package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.cloudlink.CloudLinkToolCatalog
import io.github.mangi.eta.agent.quark.QuarkToolCatalog
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import java.util.Locale
import org.json.JSONObject

/**
 * 子分身在执行器入口的能力护栏。
 *
 * 所有判断统一派生自领域工具目录与 [AgentToolRequirements] 唯一事实源，不在 Schema 层动态裁剪工具列表，
 * 以保证父会话与多个并发子分身之间共享一致的请求前缀缓存。
 * Next 适配：作为 SubagentProfile 白名单之后的第二道闸；`create_deliverable` 不在拦截集（文件交付保留），
 * GUI/browser_use 已由 Profile 全禁，readonly 锁再兜底一层。
 */
internal object SubagentToolGuard {
    private val FILE_WRITE_TOOLS = setOf(
        "write_file",
        "edit_file",
    )

    private val DEVICE_STATE_WRITE_TOOLS: Set<String> =
        AgentPhoneToolCatalog.entries.filter { it.write }.mapTo(linkedSetOf()) { it.name } + setOf(
            "set_setting",
            "set_device_state",
            "app_state_control",
            "set_alarm",
            "set_timer",
            "set_volume",
            "media_control",
        )

    private val LEGACY_GUI_MUTATION_TOOLS = setOf(
        "release_gui",
        "input_text",
        "replace_text",
        "clear_text",
        "paste_text",
    )

    private val ROOT_EXCLUSIVE_TOOLS: Set<String> = buildSet {
        add("memory_write")
        addAll(CharacterMemoryTools.NAMES.filter { it.endsWith("_write") })
        add("skills_install_from_github")
        // 技能生成/删除、知识记录与虚拟屏直达同属主会话专权（与 Profile FORBIDDEN 双层一致）。
        add("skills_generate")
        add("skills_delete")
        add("app_knowledge_record")
        add("app_direct")
        add("terminal_daemon")
        addAll(ScheduledTaskToolCatalog.manageNames)
        addAll(ScheduledTaskToolCatalog.selfRunNames)
        addAll(ImageGenToolCatalog.names)
    }

    fun evaluate(
        toolName: String,
        argumentsJson: String,
        readonly: Boolean,
    ): ToolExecutionDecision {
        val normalized = toolName.trim()
        if (normalized.isEmpty()) {
            return ToolExecutionDecision.Reject(
                code = "UNKNOWN_TOOL",
                message = "工具名称不能为空",
            )
        }
        if (normalized == AgentSubagentToolCatalog.TOOL_NAME ||
            normalized == AgentSubagentToolCatalog.PROFILE_TOOL_NAME
        ) {
            return ToolExecutionDecision.Reject(
                code = "SUBAGENT_DEPTH_EXCEEDED",
                message = "当前已处于子智能体层级（depth=1/1），禁止嵌套派发 subagent；请直接使用基础工具完成当前子任务。",
            )
        }
        if (normalized in ROOT_EXCLUSIVE_TOOLS) {
            return ToolExecutionDecision.Reject(
                code = "MAIN_AGENT_ONLY",
                message = "工具 $normalized 属于主会话全局专权能力，子智能体不可调用；如需执行请在最终汇报中交由主 Agent 处理。",
            )
        }
        if (!readonly) {
            return ToolExecutionDecision.Allow
        }

        if (normalized in FILE_WRITE_TOOLS && normalized in AgentFileToolCatalog.names) {
            return readonlyReject(normalized, "只读取证模式下禁止写入或修改文件")
        }
        if (normalized in AgentTerminalToolCatalog.names || normalized == "run_command") {
            return readonlyReject(normalized, "只读取证模式下禁止执行终端命令，请改用文件检索或结构化读取工具")
        }
        if (AgentToolRequirements.requiresGuiControl(normalized) || normalized in LEGACY_GUI_MUTATION_TOOLS) {
            return readonlyReject(normalized, "只读取证模式下禁止启动应用或操作屏幕界面")
        }
        val resolvedName = AgentConsolidatedTools.resolveName(normalized, argumentsJson)
        if (resolvedName != null && resolvedName in DEVICE_STATE_WRITE_TOOLS) {
            val targetLabel = if (resolvedName != normalized) {
                val selector = runCatching {
                    val spec = AgentConsolidatedTools.find(normalized)
                    spec?.let { JSONObject(argumentsJson.ifBlank { "{}" }).optString(it.discriminator).trim() }
                }.getOrNull().orEmpty()
                if (selector.isNotEmpty()) "$normalized($selector)" else normalized
            } else {
                normalized
            }
            return readonlyReject(targetLabel, "只读取证模式下禁止修改设备状态、日程、闹钟或便签")
        }
        if (normalized == AgentConsolidatedTools.DEVICE_CONTROL.name) {
            return readonlyReject(normalized, "只读取证模式下禁止修改设备状态、日程、闹钟或便签")
        }
        if (normalized == "browser_use") {
            val action = runCatching { JSONObject(argumentsJson).optString("action").trim().lowercase() }
                .getOrDefault("")
            if (action in setOf("type", "fill", "select_option", "set_checked", "press_key", "handle_dialog")) {
                return readonlyReject(
                    "browser_use($action)",
                    "只读取证模式下禁止在网页中输入或提交表单，仅允许导航、快照、提取正文、查找元素与滚动查阅",
                )
            }
        }
        if (normalized == "app_functions") {
            val action = runCatching {
                JSONObject(argumentsJson.ifBlank { "{}" }).optString("action").trim().lowercase(Locale.ROOT)
            }.getOrDefault("")
            if (action != "list") {
                return readonlyReject(
                    if (action.isEmpty()) normalized else "$normalized($action)",
                    "只读取证模式下仅允许通过 app_functions(action=list) 发现 AppFunctions，禁止执行外部应用操作",
                )
            }
        }
        if (normalized == QuarkToolCatalog.TOOL_NAME) {
            val action = runCatching { JSONObject(argumentsJson).optString("action").trim().lowercase() }
                .getOrDefault("")
            if (action !in QuarkToolCatalog.READONLY_ACTIONS) {
                return readonlyReject(
                    "quark_drive($action)",
                    "只读取证模式下禁止夸克写操作（新建/重命名/移动/删除/转存/下载），仅允许查状态、列目录、搜索与查下载进度",
                )
            }
        }
        if (normalized == CloudLinkToolCatalog.TOOL_NAME) {
            val action = runCatching { JSONObject(argumentsJson).optString("action").trim().lowercase() }
                .getOrDefault("")
            if (action !in CloudLinkToolCatalog.READONLY_ACTIONS) {
                return readonlyReject(
                    "cloud_link($action)",
                    "只读取证模式下禁止分享链接下载，仅允许识别链接与查下载进度",
                )
            }
        }
        if (normalized.startsWith("mcp_")) {
            return readonlyReject(normalized, "只读取证模式下禁止调用可能产生外部副作用的 MCP 工具")
        }
        return ToolExecutionDecision.Allow
    }

    private fun readonlyReject(target: String, detail: String): ToolExecutionDecision.Reject =
        ToolExecutionDecision.Reject(
            code = "SUBAGENT_READONLY_LOCKED",
            message = "$detail（被拦截调用：$target）；如需执行修改操作请在最终回复中说明并交由主 Agent 处理。",
        )
}
