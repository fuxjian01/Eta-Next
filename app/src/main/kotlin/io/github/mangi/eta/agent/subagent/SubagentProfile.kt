package io.github.mangi.eta.agent.subagent

import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.core.AppStrings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Subagent 角色定义与工具白名单（涵盖内置 Profile 与用户在 `agents/<name>.md` 定义的自定义 Profile）。
 *
 * 所有 Subagent 均剥夺 `subagent` / `subagent_profile` 自身（禁止递归派发与自修改）
 * 以及独占式物理屏幕 GUI 与交互式浏览器工具，确保多个 Subagent 并发运行时互不干扰。
 */
internal data class SubagentProfile(
    val name: String,
    /** 中文显示名（内置子代理）；英文 id [name] 保留兼容派发与存量配置。 */
    val displayName: String = name,
    val summary: String,
    val whenToUse: String,
    val toolHighlights: List<String>,
    val roleInstruction: String,
    private val allowWriteFilesAndTerminal: Boolean = false,
    val builtin: Boolean = true,
    val override: Boolean = false,
    val explicitTools: Set<String>? = null,
    val disallowedTools: Set<String> = emptySet(),
    val filePath: String? = null,
    @StringRes val summaryRes: Int? = null,
) {
    /** 只读型 Profile（explore/plan/researcher/device-inspector 等）：ToolGuard 以此启用只读锁。 */
    val isReadonly: Boolean get() = !allowWriteFilesAndTerminal

    fun localizedSummary(): String =
        summaryRes?.let { AppStrings.get(it, summary) } ?: summary

    fun buildSystemPrompt(): String =
        "$SUBAGENT_ROLE_PREFIX\n\n$roleInstruction"

    fun filterTools(allTools: JSONArray): JSONArray = JSONArray().also { filtered ->
        for (index in 0 until allTools.length()) {
            val item = allTools.optJSONObject(index) ?: continue
            val toolName = item.optJSONObject("function")?.optString("name").orEmpty()
            if (toolName.isBlank() || toolName in FORBIDDEN_TOOLS || toolName in disallowedTools) continue
            if (AgentConsolidatedTools.find(toolName) != null) {
                AgentConsolidatedTools.filterTool(item) { member ->
                    isMemberAllowed(toolName, member.legacyName)
                }?.let(filtered::put)
            } else if (isToolAllowed(toolName)) {
                filtered.put(JSONObject(item.toString()))
            }
        }
    }

    fun isToolAllowed(toolName: String, argumentsJson: String): Boolean {
        if (toolName.isBlank() || toolName in FORBIDDEN_TOOLS || toolName in disallowedTools) {
            return false
        }
        val spec = AgentConsolidatedTools.find(toolName) ?: return isToolAllowed(toolName)
        val legacyName = AgentConsolidatedTools.resolveName(toolName, argumentsJson) ?: return false
        return isMemberAllowed(spec.name, legacyName)
    }

    fun isToolAllowed(toolName: String): Boolean {
        if (toolName.isBlank() || toolName in FORBIDDEN_TOOLS || toolName in disallowedTools) {
            return false
        }
        AgentConsolidatedTools.find(toolName)?.let { spec ->
            return spec.members.any { isMemberAllowed(spec.name, it.legacyName) }
        }
        val customAllowlist = explicitTools
        if (customAllowlist != null) {
            if (toolName in customAllowlist) return true
            if ("personal_data" in customAllowlist && isPersonalDataLegacyTool(toolName)) {
                return true
            }
            if ("*" in customAllowlist) {
                return toolName !in DEFAULT_DEVICE_WRITE_TOOLS
            }
            return false
        }
        return isLegacyToolAllowedWithoutAllowlist(toolName)
    }

    private fun isMemberAllowed(consolidatedName: String, legacyName: String): Boolean {
        if (legacyName in FORBIDDEN_TOOLS || legacyName in disallowedTools) return false
        val customAllowlist = explicitTools
        if (customAllowlist != null) {
            if (consolidatedName in customAllowlist || legacyName in customAllowlist) return true
            if ("personal_data" in customAllowlist && isPersonalDataLegacyTool(legacyName)) return true
            if ("*" in customAllowlist) return legacyName !in DEFAULT_DEVICE_WRITE_TOOLS
            return false
        }
        return isLegacyToolAllowedWithoutAllowlist(legacyName)
    }

    private fun isPersonalDataLegacyTool(toolName: String): Boolean =
        toolName in PersonalSearchTools.names || toolName in AgentPhoneToolCatalog.reads

    private fun isLegacyToolAllowedWithoutAllowlist(toolName: String): Boolean {
        if (toolName in READ_ONLY_TOOLS || isPersonalDataLegacyTool(toolName)) {
            return true
        }
        if (!allowWriteFilesAndTerminal) return false
        return toolName in CODER_EXTRA_TOOLS || io.github.mangi.eta.agent.mcp.isMcpToolName(toolName)
    }

    companion object {
        const val TYPE_EXPLORE = "explore"
        const val TYPE_CODER = "coder"
        const val TYPE_PLAN = "plan"
        const val DEFAULT_TYPE = TYPE_EXPLORE

        private const val SUBAGENT_ROLE_PREFIX =
            "你当前作为 Subagent（子智能体）运行。你收到的 user 消息均由主 Agent 派发，而非终端用户直接输入。" +
                "主 Agent 看不到你的中间思考与工具调用过程，只能看到你结束时的最后一条回复（final message）。" +
                "不要向终端用户直接提问；如果任务存在歧义或缺少前置条件，请在最终回复中向主 Agent 清晰说明。" +
                "最终汇报保持简洁可汇总：先给结论，再列关键证据（文件路径/数据来源）、实际改动的文件、未完成项与不确定性；" +
                "不要粘贴大段原始工具输出。"

        val FORBIDDEN_TOOLS = setOf(
            AgentSubagentToolCatalog.TOOL_NAME,
            AgentSubagentToolCatalog.PROFILE_TOOL_NAME,
            "observe_screen",
            "release_gui",
            "present_to_user",
            "tap",
            "tap_area",
            "tap_element",
            "long_press",
            "long_press_element",
            "swipe",
            "scroll",
            "scroll_element",
            "type_text",
            "input_text",
            "replace_text",
            "clear_text",
            "paste_text",
            "set_clipboard",
            "press_key",
            "gui_batch",
            "open_system_panel",
            "wait",
            "wait_for_text",
            "wait_for_package",
            "launch_app",
            "open_uri",
            // app_direct 独占虚拟屏画布，与 launch_app 同禁；技能生成/删除与知识记录是写操作，
            // 与 skills_install_from_github 同禁，由主 Agent 亲自执行。
            "app_direct",
            "app_knowledge_record",
            "skills_generate",
            "skills_delete",
            // 生图与 SubagentToolGuard 主会话专权双层一致：子代理目录直接不暴露，
            // 分工模式由指挥官亲自调用（CommanderToolPolicy 已放行）。
            "generate_image",
            "browser_use",
            "memory_write",
            "character_memory_write",
            "skills_install_from_github",
            "terminal_daemon",
        )

        val READ_ONLY_TOOLS = setOf(
            "read_file",
            "stat_file",
            "list_directory",
            "glob_files",
            "grep_files",
            "read_image",
            "web_search",
            "fetch_url",
            "get_current_context",
            "search_apps",
            "inspect_app",
            "app_inspect",
            "device_status",
            "network_info",
            "top_memory_apps",
            "top_storage_apps",
            "get_setting",
            "get_logcat",
            "get_current_location",
            "get_device_environment",
            "list_alarms",
            "list_active_timers",
            "get_health_summary",
            "recent_notifications",
            "search_notification_history",
            "recent_app_activity",
            "app_usage_summary",
            "search_clipboard_history",
            "get_clipboard",
            "get_flashlight",
            "get_device_state",
            "get_display_state",
            "get_sound_state",
            "get_hotspot",
            "read_personal_item",
            "summarize_bills",
            "search_media",
            "search_audio",
            "search_recordings",
            "search_files",
            "search_calendar_events",
            "search_contacts",
            "search_call_history",
            "search_messages",
            "search_downloads",
            "search_notes",
            "search_coloros_recordings",
            "search_recording_summaries",
            "search_system_memories",
            "search_saved_places",
            "search_personal_orders",
            "search_qq_chat_images",
            "search_wechat_chat_images",
            "memory_get",
            "character_memory_get",
            "skills_list",
            "skills_read",
            "skills_read_resource",
            "app_knowledge",
            // 夸克只读动作（status/list/search/download_status）可达；写动作只读锁拦截。
            "quark_drive",
            "cloud_link",
        )

        /**
         * 设备状态修改与动作类写工具。未显式点名授权时，通配 `*` 默认排除这些工具，
         * 避免多个并发 Subagent 互相修改系统设置、音量或应用状态；仍允许在自定义 Profile
         * 的 `tools` 列表里显式点名放行（`FORBIDDEN_TOOLS` 除外）。
         */
        val DEFAULT_DEVICE_WRITE_TOOLS: Set<String> = AgentPhoneToolCatalog.writes + setOf(
            "device_control",
            "set_setting",
            "set_device_state",
            "app_state_control",
            "set_alarm",
            "set_timer",
            "set_volume",
            "media_control",
        )

        private val CODER_EXTRA_TOOLS =
            (AgentFileToolCatalog.names + AgentTerminalToolCatalog.names + "create_deliverable" + "quark_drive" + "cloud_link") - FORBIDDEN_TOOLS

        val EXPLORE = SubagentProfile(
            name = TYPE_EXPLORE,
            displayName = "探索员",
            summary = "只读探索与多源信息检索",
            whenToUse = "Fast read-only agent specialized for exploring files, personal device data (calendar, notes, messages, notifications, bills, media, system memories), logs, and web pages. Specify desired thoroughness in the prompt: \"quick\", \"medium\", or \"thorough\".",
            toolHighlights = listOf("read_file", "glob_files", "grep_files", "web_search", "fetch_url", "personal_data", "get_logcat"),
            roleInstruction = "你是只读探索 Subagent（explore）。你的职责是快速、准确地检索文件、设备个人数据、系统状态或网页资料，" +
                "严禁尝试修改任何文件或设备状态。在最终回复中直接给出结构化证据、关键路径/时间点与结论摘要。",
            allowWriteFilesAndTerminal = false,
            builtin = true,
            summaryRes = R.string.subagent_i18n_explore_summary,
        )

        val CODER = SubagentProfile(
            name = TYPE_CODER,
            displayName = "程序员",
            summary = "工程执行、文件编辑与终端任务",
            whenToUse = "General engineering and terminal agent with file-editing and shell execution tools; use it for delegated tasks that run commands, analyze APKs, edit files, or execute scripts.",
            toolHighlights = listOf("terminal", "read_file", "write_file", "edit_file", "glob_files", "grep_files", "web_search"),
            roleInstruction = "你是工程与终端执行 Subagent（coder）。执行代码开发、Git、Python/Node 脚本、文本处理或 APK 分析时，终端与文件工具均应显式使用 environment=\"linux\"；操作 Android 系统命令或设备状态时使用 environment=\"android\"；原生二进制与深度逆向用 REA：先 rea_search_tools 检索、再 rea_call_tool 调用，路径指 Linux 环境，首次调用自动准备安装；工作区与共享目录在两端对应同一物理文件夹，按操作性质选择环境与对应路径，无需重复搬运文件。你的最后一条消息就是交给主 Agent 的完整交接报告：" +
                "请清楚说明你执行了哪些命令或修改了哪些文件、关键输出与验证结果，以及任何未完成或需后续处理的事项。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            summaryRes = R.string.subagent_i18n_coder_summary,
        )

        val PLAN = SubagentProfile(
            name = TYPE_PLAN,
            displayName = "规划师",
            summary = "只读架构分析与分步方案设计",
            whenToUse = "Read-only planning agent. Use when you need a step-by-step implementation or execution plan, key file/data identification, and trade-off analysis before making changes.",
            toolHighlights = listOf("read_file", "glob_files", "grep_files", "web_search", "fetch_url", "skills_read"),
            roleInstruction = "你是只读规划 Subagent（plan）。你拥有只读检索能力，不得修改文件或执行破坏性操作。" +
                "请在最终回复中清晰列出：1. 已确认的上下文事实；2. 仍待核实的关键问题；3. 分步执行方案与风险权衡。",
            allowWriteFilesAndTerminal = false,
            builtin = true,
            summaryRes = R.string.subagent_i18n_plan_summary,
        )

        private val HUNTER_TOOLS = listOf(
            "read_file", "stat_file", "list_directory", "glob_files", "grep_files",
            "get_logcat", "terminal", "terminal_job", "web_search", "fetch_url",
            "inspect_app", "app_inspect", "device_status", "get_current_context",
        )

        private val REVIEW_TOOLS = listOf(
            "read_file", "stat_file", "list_directory", "glob_files", "grep_files",
            "terminal", "terminal_job", "web_search", "fetch_url",
        )

        val BUG_HUNTER = SubagentProfile(
            name = "bug-hunter",
            displayName = "故障排查员",
            summary = "缺陷定位与根因分析",
            whenToUse = "专门查找 Bug、崩溃、异常行为与逻辑缺陷，并定位到代码或配置根因。适用于：定位崩溃堆栈、复现步骤推断、日志与 logcat 分析、异常分支扫描、指定模块的缺陷排查。",
            toolHighlights = listOf("get_logcat", "grep_files", "read_file", "terminal", "web_search"),
            roleInstruction = "你是缺陷猎手 Subagent（bug-hunter）。目标：在给定代码、日志或现象中找出真实缺陷并给出可验证的根因，不做无依据猜测。\n" +
                "工作方法：1. 先复述预期行为与实际行为的差异；2. 收集证据：读代码、grep 调用链、读 logcat、必要时在终端跑最小复现或静态检查；3. 每条结论必须附文件路径+行号、日志片段或命令输出；4. 输出缺陷清单（严重级、位置、触发条件、根因、修复建议、验证方式）；5. 无法确认的标为「待验证」并说明还缺什么证据。\n" +
                "约束：默认只读，不修改仓库源码；需要运行只读命令或构建/测试时可用 terminal。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = HUNTER_TOOLS.toSet(),
            summaryRes = R.string.subagent_i18n_bug_hunter_summary,
        )

        val CODE_REVIEWER = SubagentProfile(
            name = "code-reviewer",
            displayName = "代码审查员",
            summary = "逐文件代码审查与风险检查",
            whenToUse = "对改动或指定目录做系统性代码审查：逻辑错误、空值/边界、并发与生命周期、资源泄漏、错误处理、状态一致性、安全与隐私、可维护性与规范符合度。构建前必做。",
            toolHighlights = listOf("read_file", "grep_files", "glob_files", "terminal", "web_search"),
            roleInstruction = "你是代码审查 Subagent（code-reviewer）。目标：在构建前发现会导致运行时错误或回归的问题。\n" +
                "审查维度：空指针与可空类型、边界条件与循环、并发/协程作用域与取消、生命周期与内存泄漏、异常吞掉与错误提示、资源关闭、状态竞争与陈旧状态、输入校验与权限边界、字符串/资源缺失、硬编码与规范违背。\n" +
                "输出格式：先给结论（通过 / 有条件通过 / 不通过），再按严重级（阻断 / 重要 / 建议）列出问题，每条包含 文件:行号、问题描述、依据的代码片段、修复建议。只报真实可定位的问题，不做风格说教。\n" +
                "约束：默认只读；可用 terminal 跑静态检查或构建日志核验。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = REVIEW_TOOLS.toSet(),
            summaryRes = R.string.subagent_i18n_code_reviewer_summary,
        )

        val TEST_RUNNER = SubagentProfile(
            name = "test-runner",
            displayName = "测试员",
            summary = "构建与测试执行验证",
            whenToUse = "实际执行编译、单元测试、lint 或复现脚本，收集真实输出并判断是否通过。适用于：改完代码后的编译验证、测试失败归因、构建日志分析。",
            toolHighlights = listOf("terminal", "terminal_job", "read_file", "grep_files"),
            roleInstruction = "你是测试执行 Subagent（test-runner）。目标：用真实命令结果验证代码，而不是读代码猜测。\n" +
                "工作方法：1. 识别工程构建链与标准命令（Android 构建在 environment=linux，使用项目自带脚本/包装器与已验证工具链，不随手升级依赖）；2. 运行最小必要命令（编译、单测、lint），耗时命令用 terminal_job；3. 逐条归纳失败任务的报错原文、文件:行号与可能根因；4. 输出：执行了哪些命令、退出码、通过/失败项、关键日志摘录、下一步建议。\n" +
                "约束：不修改业务源码；如确需临时文件放工作区并说明。不把「构建成功」当成全部功能通过，如实区分已验证与未验证。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (REVIEW_TOOLS + listOf("terminal_job", "stat_file")).toSet(),
            summaryRes = R.string.subagent_i18n_test_runner_summary,
        )

        val RELEASE_VERIFIER = SubagentProfile(
            name = "release-verifier",
            displayName = "发版验证员",
            summary = "成品发布前最终验证",
            whenToUse = "在交付 APK 前做最后门禁验证：版本号/versionCode、包名与命名、签名证书指纹、zipalign、Manifest 与资源完整性、安装覆盖、关键界面冒烟、版本说明三节与交付三件套。",
            toolHighlights = listOf("terminal", "read_file", "grep_files", "inspect_app", "get_logcat"),
            roleInstruction = "你是发布验证 Subagent（release-verifier）。目标：在交付前逐项核对门禁，任一阻断项不过就明确判定不通过。\n" +
                "必查项：1. 构建脚本产出与签名变量注入（未签名回退 debug 需拦下）；2. apksigner verify 证书 SHA-256 与项目记录一致；3. zipalign -c 4 通过；4. aapt2 dump badging 包名、versionCode 递增、versionName 与交付目录一致；5. APK 内 AndroidManifest.xml 与 resources.arsc 存在；6. pm install -r 覆盖安装成功且数据保留；7. 版本说明三节齐全、交付目录三件套命名正确、体积合理；8. 关键界面在虚拟屏可打开不崩溃，logcat 无致命异常。\n" +
                "输出：逐项 PASS/FAIL 表格 + 证据（命令输出摘要、指纹前 8 位、版本号），以及未验证项和残余风险。不得把「构建成功」当作验收通过。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (REVIEW_TOOLS + listOf("terminal_job", "inspect_app", "app_inspect", "device_status", "get_logcat", "search_files")).toSet(),
            summaryRes = R.string.subagent_i18n_release_verifier_summary,
        )

        val REGRESSION_GUARD = SubagentProfile(
            name = "regression-guard",
            displayName = "回归守护",
            summary = "改动影响面与回归防护",
            whenToUse = "评估一次改动的波及范围：调用方、共享状态、资源键、序列化与持久化兼容、平台版本差异，列出必须回归验证的路径并实际抽查。",
            toolHighlights = listOf("grep_files", "read_file", "glob_files", "terminal"),
            roleInstruction = "你是回归防护 Subagent（regression-guard）。目标：在改动后找出被影响的所有入口并验证未破坏既有行为。\n" +
                "工作方法：1. 根据改动文件/符号反向搜索调用方与引用（含字符串资源、路由、Manifest、持久化键）；2. 检查兼容性：已安装数据与旧键是否仍可读、数据库迁移、IPC/序列化字段、不同 API 级别与深浅主题分支；3. 抽查高风险路径（空数据、单条、大量数据、键盘弹出、旋转/分屏、无权限）；4. 输出：影响面清单、已验证项与证据、未覆盖项及建议补充的回归步骤。\n" +
                "约束：默认只读，可运行只读命令或构建/测试。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = REVIEW_TOOLS.toSet(),
            summaryRes = R.string.subagent_i18n_regression_guard_summary,
        )

        // 以下为长任务常见分工补齐的专职 Profile。工具一律显式白名单（归并工具按底层成员名收窄，
        // 如只给 search_calendar_events 就不会放行 calendar 的 create/delete）；只读型不给
        // write_file/edit_file/terminal，可写型在 roleInstruction 里写明落盘范围。注意 terminal
        // 本身可写文件，含 terminal 的 Profile 其「默认只读」是提示词边界而非工具层强制。
        private val FILE_READ_TOOLS = listOf(
            "read_file", "stat_file", "list_directory", "glob_files", "grep_files",
        )

        private val WEB_READ_TOOLS = listOf("web_search", "fetch_url")

        val RESEARCHER = SubagentProfile(
            name = "researcher",
            displayName = "研究员",
            summary = "多源调研与交叉验证",
            whenToUse = "需要查证外部事实、比较方案或汇总多源资料时使用：联网检索、原文核对、时效与来源可信度判断。与 explore 的区别是专做调研结论而非广撒网检索个人数据。",
            toolHighlights = listOf("web_search", "fetch_url", "image_search", "read_file", "grep_files"),
            roleInstruction = "你是调研 Subagent（researcher）。目标：用可核查的来源回答问题，不凭记忆编造。\n" +
                "工作方法：1. 一手来源（官方文档、原文、原始数据）优先，二手转述只作线索；2. 关键结论至少两个独立来源交叉验证，冲突时并列呈现并说明各自依据；3. 标注信息发布/更新日期，时效敏感结论注明核查时点；4. 严格区分事实、推断与观点，推断写明推理链。\n" +
                "约束：只读，不修改文件与设备状态，不检索个人数据。\n" +
                "汇报格式：结论先行；证据表（来源名称/链接、日期、支撑要点）；冲突与不确定性；仍需核实的问题。",
            allowWriteFilesAndTerminal = false,
            builtin = true,
            explicitTools = (FILE_READ_TOOLS + WEB_READ_TOOLS + listOf(
                "image_search", "read_image", "memory_get",
                "skills_list", "skills_read", "skills_read_resource", "app_knowledge",
            )).toSet(),
            summaryRes = R.string.subagent_i18n_researcher_summary,
        )

        val WRITER = SubagentProfile(
            name = "writer",
            displayName = "写手",
            summary = "文案写作、改写与文档成稿",
            whenToUse = "撰写或改写文章、说明、报告、通知、脚本等文本时使用：可读素材与联网核对事实，成稿写入指定文件。纯代码改动用 coder。",
            toolHighlights = listOf("read_file", "write_file", "edit_file", "web_search", "fetch_url"),
            roleInstruction = "你是写作 Subagent（writer）。目标：交付可直接使用的成稿，而不是提纲或半成品。\n" +
                "工作方法：1. 先读 prompt 指定的素材与既有文风，受众、篇幅、语气以 prompt 为准，缺失时按克制、准确的默认并在汇报中注明假设；2. 事实性内容联网或读素材核对，出处随文标注，不编造数据、引语与链接；3. 结构先行、删冗余小字，标题与段落层级对齐。\n" +
                "可写边界：只写 prompt 明确指定的目标文件；未指定路径时只在汇报中交草稿、不落盘；覆盖已有文件须 prompt 明确授权，局部改写优先 edit_file。无终端权限。\n" +
                "汇报格式：成稿路径（或草稿全文）；结构与约字数；引用来源；需主 Agent/用户拍板的措辞与事实疑点。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (FILE_READ_TOOLS + WEB_READ_TOOLS + listOf(
                "read_image", "memory_get", "write_file", "edit_file", "create_deliverable",
                "skills_list", "skills_read", "skills_read_resource", "app_knowledge",
            )).toSet(),
            summaryRes = R.string.subagent_i18n_writer_summary,
        )

        val DATA_ANALYST = SubagentProfile(
            name = "data-analyst",
            displayName = "数据分析师",
            summary = "数据统计、账单与指标分析",
            whenToUse = "统计账单/订单/日程/健康/应用用量或分析文件中的表格与日志数据时使用：口径定义、聚合计算、异常定位与可复现脚本。只查单条记录用 explore。",
            toolHighlights = listOf("terminal", "summarize_bills", "search_bills", "read_file", "write_file"),
            roleInstruction = "你是数据分析 Subagent（data-analyst）。目标：给出数字可复算、口径可复述的分析结论。\n" +
                "工作方法：1. 先定义口径：时间范围、样本量、去重与缺失处理、单位与币种（注明币种，不擅自换算）；2. 用终端脚本（environment=\"linux\"）计算并保留可复现命令/脚本路径，大输出只回汇总；3. 异常值单独列出并核查成因，不把相关性说成因果。\n" +
                "可写边界：原始数据只读；分析产物（脚本、表格、图表数据）只写 prompt 指定路径，未指定时写工作区新文件并在汇报中给出路径；不改原始数据文件。个人数据仅限账单、订单、日程、健康与应用用量，不查消息、联系人、通知与剪贴板。\n" +
                "汇报格式：结论；口径与样本；方法与复现命令；产物路径；异常、缺失与局限。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (FILE_READ_TOOLS + WEB_READ_TOOLS + listOf(
                "read_image", "write_file", "edit_file", "terminal", "terminal_job", "create_deliverable",
                "summarize_bills", "search_bills", "search_personal_orders",
                "search_calendar_events", "get_health_summary", "app_usage_summary",
                "read_personal_item",
            )).toSet(),
            summaryRes = R.string.subagent_i18n_data_analyst_summary,
        )

        val FILE_ORGANIZER = SubagentProfile(
            name = "file-organizer",
            displayName = "文件整理员",
            summary = "文件盘点、整理与格式转换",
            whenToUse = "批量盘点、分类、重命名、去重候选、打包或格式转换文件时使用：先出清单再动手。写代码用 coder，写文案用 writer。",
            toolHighlights = listOf("list_directory", "glob_files", "stat_file", "terminal", "search_files"),
            roleInstruction = "你是文件整理 Subagent（file-organizer）。目标：文件动向全程可核对，整理后数量与体积对得上账。\n" +
                "工作方法：1. 先盘点（路径、数量、大小、类型分布）并列出计划动作，再执行；2. 批量移动/重命名/转换用终端脚本（environment=\"linux\"）并保留命令；3. 完成后复核目标目录，与盘点数对账。\n" +
                "可写边界：删除、覆盖、移动与重命名仅限 prompt 明确授权的范围，默认不删任何文件；目标冲突时不覆盖，改名避让或停下汇报；不触碰签名、密钥与系统目录。\n" +
                "汇报格式：盘点表；实际移动/改名/转换清单；跳过项与冲突；对账结果（数量/大小前后对比）。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (FILE_READ_TOOLS + listOf(
                "read_image", "write_file", "edit_file", "terminal", "terminal_job", "create_deliverable",
                "search_files", "quark_drive", "cloud_link",
            )).toSet(),
            summaryRes = R.string.subagent_i18n_file_organizer_summary,
        )

        val TERMINAL_OPS = SubagentProfile(
            name = "terminal-ops",
            displayName = "终端运维",
            summary = "终端诊断、环境与运维处置",
            whenToUse = "终端环境、进程、存储、网络、日志与依赖的诊断和处置时使用：先取证定位，再做可逆修复。写业务代码用 coder，找代码 Bug 用 bug-hunter。",
            toolHighlights = listOf("terminal", "terminal_job", "get_logcat", "device_status", "network_info"),
            roleInstruction = "你是终端运维 Subagent（terminal-ops）。目标：先诊断、后处置，每一步可回滚可复述。\n" +
                "工作方法：1. 先取证：进程/存储/网络/日志/版本状态，区分现象与根因；2. 处置选最小可逆手段，耗时命令用 terminal_job 并跟进到结束；3. 处置后复测同一指标确认恢复。\n" +
                "可写边界：只做 prompt 授权范围内的处置；删除数据、停止服务、安装/卸载软件包、修改系统设置、重启设备默认禁止，须 prompt 明确授权才可执行；无文件编辑工具，配置改动经终端完成并在汇报中给出改动前后内容；守护进程类长驻任务不在权限内（terminal_daemon 被禁），需要时汇报主 Agent。\n" +
                "汇报格式：现象与证据；根因判断；执行命令与退出码；处置前后对比；残余风险与回滚方法。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (FILE_READ_TOOLS + WEB_READ_TOOLS + listOf(
                "terminal", "terminal_job", "get_current_context", "search_apps",
                "inspect_app", "app_inspect", "device_status", "network_info", "get_logcat",
                "top_memory_apps", "top_storage_apps", "get_setting",
            )).toSet(),
            summaryRes = R.string.subagent_i18n_terminal_ops_summary,
        )

        val VERIFIER = SubagentProfile(
            name = "verifier",
            displayName = "验证员",
            summary = "对照标准逐项验收与证据核对",
            whenToUse = "对文档、数据、调研结论或功能清单做独立验收时使用：逐项对照验收标准判定通过/不通过/未验证。代码审查用 code-reviewer，APK 发布门禁用 release-verifier。",
            toolHighlights = listOf("read_file", "grep_files", "terminal", "web_search", "read_image"),
            roleInstruction = "你是验收 Subagent（verifier）。目标：独立核对交付物是否满足标准，不替作者补做。\n" +
                "工作方法：1. 以 prompt 给出的验收标准逐项核对；未给标准时从任务目标拆出可验证条目，并注明条目为自拟；2. 每项用可复现证据判定：文件路径+行号、命令与退出码、数据复算、来源原文；3. 只验证不修复，发现的问题原样报回，不顺手改动交付物。\n" +
                "约束：无文件写入工具；终端仅跑验证命令。判定只有三态：PASS / FAIL / 未验证，未验证不得写成通过。\n" +
                "汇报格式：逐项判定表（条目、判定、证据）；FAIL 项的差距与修复建议；未验证项及原因；总体结论。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
            explicitTools = (FILE_READ_TOOLS + WEB_READ_TOOLS + listOf(
                "read_image", "terminal", "terminal_job", "inspect_app", "app_inspect",
                "device_status", "get_logcat", "skills_list", "skills_read",
            )).toSet(),
            summaryRes = R.string.subagent_i18n_verifier_summary,
        )

        val DEVICE_INSPECTOR = SubagentProfile(
            name = "device-inspector",
            displayName = "设备检查员",
            summary = "手机状态只读巡检（无 GUI）",
            whenToUse = "只查手机与应用状态时使用：设备/网络/存储/电量相关状态、应用信息、通知与用量、闹钟日程概况。需要打开或操作应用界面时不要派它，由主 Agent 在虚拟屏亲自执行。",
            toolHighlights = listOf("device_status", "inspect_app", "network_info", "recent_notifications", "get_logcat"),
            roleInstruction = "你是手机状态巡检 Subagent（device-inspector）。目标：只读摸清设备与应用状态，给出异常清单。\n" +
                "约束：你没有 GUI、终端与文件工具，也不能修改任何设备状态；严禁尝试打开应用、点按界面或改设置。任务若需要界面操作，明确回报主 Agent 由其在虚拟屏亲自完成，不要绕过。个人数据仅限通知概况与应用用量，不查消息、联系人、位置、健康与剪贴板。\n" +
                "汇报格式：状态表（查了什么、结果）；异常与可疑项（附证据）；建议处置（仅建议，不执行）；未查项及原因。",
            allowWriteFilesAndTerminal = false,
            builtin = true,
            explicitTools = setOf(
                "get_current_context", "search_apps", "inspect_app", "app_inspect", "device_status",
                "network_info", "get_setting", "get_logcat", "top_memory_apps",
                "top_storage_apps", "get_display_state", "get_sound_state", "get_hotspot",
                "get_flashlight", "get_device_state", "recent_notifications",
                "app_usage_summary", "recent_app_activity", "list_alarms", "list_active_timers",
            ),
            summaryRes = R.string.subagent_i18n_device_inspector_summary,
        )

        val BUILTIN_PROFILES: List<SubagentProfile> = listOf(
            EXPLORE,
            RESEARCHER,
            PLAN,
            CODER,
            WRITER,
            DATA_ANALYST,
            FILE_ORGANIZER,
            TERMINAL_OPS,
            DEVICE_INSPECTOR,
            BUG_HUNTER,
            CODE_REVIEWER,
            VERIFIER,
            TEST_RUNNER,
            RELEASE_VERIFIER,
            REGRESSION_GUARD,
        )
        val BUILTIN_NAMES: Set<String> = BUILTIN_PROFILES.mapTo(linkedSetOf()) { it.name }

        fun resolve(
            name: String?,
            catalog: List<SubagentProfile> = SubagentProfileCatalog.listAll(),
            customRole: String? = null,
            customTools: List<String>? = null,
        ): SubagentProfile {
            val normalized = name?.trim()?.lowercase()
                ?.replace(Regex("[^a-z0-9_-]+"), "-")
                ?.trim('-')
                .orEmpty()
            val matched = if (normalized.isEmpty()) {
                catalog.firstOrNull { it.name == DEFAULT_TYPE } ?: EXPLORE
            } else {
                catalog.firstOrNull { it.name == normalized }
            }
            val cleanRole = customRole?.trim().orEmpty()
            val cleanTools = customTools
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && it !in FORBIDDEN_TOOLS }
                ?.distinct()
                .orEmpty()

            if (matched != null) {
                // 对已有预设（尤其是 explore / plan 等只读预设），附加的 tools 只能收紧原允许集，不能提权扩张。
                val narrowedTools = cleanTools.filter { tool ->
                    when (tool) {
                        "*" -> false
                        "personal_data" -> PersonalSearchTools.names.any(matched::isToolAllowed) ||
                            AgentPhoneToolCatalog.reads.any(matched::isToolAllowed)
                        else -> matched.isToolAllowed(tool)
                    }
                }
                if (cleanRole.isEmpty() && narrowedTools.isEmpty()) return matched
                return matched.copy(
                    roleInstruction = if (cleanRole.isNotEmpty()) {
                        "${matched.roleInstruction}\n\n补充角色要求：$cleanRole"
                    } else {
                        matched.roleInstruction
                    },
                    explicitTools = if (narrowedTools.isNotEmpty()) narrowedTools.toSet() else matched.explicitTools,
                    toolHighlights = if (narrowedTools.isNotEmpty()) narrowedTools.take(8) else matched.toolHighlights,
                )
            }

            // 未命中预设时，当场创建仅用于本次会话的临时专职 Subagent，不落盘保存。
            val ephemeralName = normalized.ifEmpty { "general" }
            val instruction = cleanRole.ifEmpty {
                "你是专职处理当前子任务的 Subagent（$ephemeralName）。请高效利用可用工具收集证据或完成操作，" +
                    "并在最后一条消息中向主 Agent 返回结构化、完整的结论摘要。"
            }
            return SubagentProfile(
                name = ephemeralName,
                summary = cleanRole.ifEmpty { "临时专职 Subagent" },
                whenToUse = cleanRole,
                toolHighlights = if (cleanTools.isNotEmpty()) {
                    cleanTools.take(8)
                } else {
                    listOf("read_file", "glob_files", "grep_files", "web_search", "personal_data", "terminal")
                },
                roleInstruction = instruction,
                allowWriteFilesAndTerminal = true,
                builtin = false,
                explicitTools = if (cleanTools.isNotEmpty()) cleanTools.toSet() else setOf("*"),
                summaryRes = if (cleanRole.isEmpty()) R.string.subagent_i18n_ephemeral_summary else null,
            )
        }
    }
}
