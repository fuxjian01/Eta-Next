package io.github.mangi.eta.agent.armor

import org.json.JSONArray

/**
 * 分工模式下主代理的工具白名单。
 *
 * 指挥官只保留派活、读记忆与技能、读上下文这几类工具；终端、文件、浏览器等执行类工具
 * 一律从主代理目录里移除，技术活只能通过 subagent 交给工人。
 *
 * 边界双层生效：工具目录过滤（AgentModelClient）+ 执行层拦截
 * （AgentRuntimeRunExecutor 对目录外调用直接返回 COMMANDER_TOOL_NOT_ALLOWED）。
 * 工人一侧的工具面由各自 profile 的白名单再收窄，且工人不能再派工人
 * （subagentTools 强制关闭），指挥链不会套娃。
 *
 * memory_write / subagent_profile 在白名单内是为「用户明确要求记住/保存模板」
 * 留的通道，指挥官指令已限定不得顺手使用。
 */
internal object CommanderToolPolicy {

    val ALLOWED_TOOLS: Set<String> = setOf(
        "subagent",
        "subagent_profile",
        "conversation_history",
        "memory_get",
        "memory_write",
        "skills_list",
        "skills_read",
        "skills_read_resource",
        // 技能生成/删除是面向用户的主会话动作（示范提炼、列表可见），子代理被禁写技能；
        // 1.3.1 漏加导致分工模式会话无 skills_generate/skills_delete（白名单漏加第三次）。
        "skills_generate",
        "skills_delete",
        // 应用知识查询/记录与 GUI 画布直达配套，指挥官亲自走通路径后记录；
        // app_direct 本身由 GUI 画布保留规则覆盖。
        "app_knowledge",
        "app_knowledge_record",
        "get_current_context",
        "ask_user_question",
        "update_task_list",
        // 文件交付是面向用户的最终交付动作（文件卡片在主对话出现），由指挥官亲自完成；
        // 1.2.3 漏加导致分工模式下 create_deliverable 不在工具面板、工人也无此工具。
        "create_deliverable",
        // 浏览器会话与登录状态、聊天内轨迹舞台都绑定主会话，子代理被全禁 browser_use；
        // 指挥官再拿不到则分工模式无人能浏览（1.2.8 真机自检 snapshot/ref 链路未通过）。
        // web_search/fetch_url 是只读网页入口，与 browser_use 同属网页链路由指挥官亲自完成；
        // terminal/read_file 等执行类仍归工人。
        "browser_use",
        "web_search",
        "fetch_url",
        "image_search",
        // 以下工具子代理被禁或无 schema，指挥官再拿不到则分工模式是死工具
        // （1.3.3 全工具暴露审计）：技能安装链、插件管理、定时任务、生图生视频、终端守护。
        "skills_list_curated",
        "skills_inspect_github",
        "skills_install_from_github",
        "plugin_list",
        "plugin_validate",
        "plugin_stage_install",
        "scheduled_tasks",
        "scheduled_task_update_memo",
        "scheduled_task_report",
        "generate_image",
        "generate_video",
        "terminal_daemon",
        // 运行时透视只读且默认关/黑名单/脱敏闸在执行层；指挥官与子代理都可达，
        // 避免分工模式下无人能透视（E-005 全模式暴露审计）。
        "app_inspect", "runtime_inspect",
        // 夸克网盘绑定主会话登录态与下载任务，子代理只读动作另有白名单；
        // 指挥官再拿不到则分工模式无人能转存/下载（E-005 全模式暴露审计）。
        "quark_drive",
        // 分享链接直下同理：指挥官可达，子代理只读动作另有白名单。
        "cloud_link",
    )

    fun allows(name: String): Boolean = name in ALLOWED_TOOLS

    /** 过滤工具目录，保持原顺序；无法解析名称的条目直接丢弃。 */
    fun filter(tools: JSONArray): JSONArray {
        val filtered = JSONArray()
        for (index in 0 until tools.length()) {
            val item = tools.optJSONObject(index) ?: continue
            val name = item.optJSONObject("function")?.optString("name").orEmpty()
            if (allows(name)) filtered.put(item)
        }
        return filtered
    }
}
