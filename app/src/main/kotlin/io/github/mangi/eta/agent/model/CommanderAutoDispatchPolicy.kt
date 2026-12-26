package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentProfile
import org.json.JSONObject

/**
 * 分工模式指挥官误调执行类工具的自愈转派。
 *
 * 背景：指挥官白名单故意不含 terminal/read_file/write_file 等执行类工具
 * （归 coder 工人），但通用提示词与历史习惯仍可能让指挥官模型直接发出
 * terminal 调用。旧路径在 AgentLoop 以 TOOL_NOT_AVAILABLE 拒绝，UI 标红、
 * 任务开局就报错，且执行层的 COMMANDER_TOOL_NOT_ALLOWED 指引根本到不了。
 *
 * 修法不把执行类工具全开给指挥官（破坏分工设计），而是软件层把这类
 * 目录外调用原样改写成一次 coder 子代理派发并回结果：指挥官仍不亲自
 * 执行，工人按原参数执行，用户看到的是正常的子代理行而非红色报错。
 * 参数过大不宜塞进派发提示词时，改为结构化自愈回执指引指挥官立即
 * 自行派 coder（UI 按 skipped 处理、不标红，见 AgentTraceFormatter）。
 */
internal object CommanderAutoDispatchPolicy {

    /** 指挥官不可亲自调用、coder 工人可执行的工具面。terminal_daemon 已在指挥官白名单内，不在此列。 */
    val EXECUTION_TOOLS: Set<String> =
        AgentFileToolCatalog.names + setOf("terminal", "terminal_job", "read_image")

    /** 自动转派回执码：非失败，UI 按 skipped 呈现。 */
    const val REDIRECT_CODE = "COMMANDER_TOOL_REDIRECT"

    /**
     * 原参数进派发提示词的上限。write_file 等大参数原样转派会把整份内容
     * 复制进子代理上下文且可能被截断，超过上限改走回执指引指挥官用
     * 任务描述派 coder（内容由工人自己生成/读取）。
     */
    const val MAX_AUTO_DISPATCH_ARGUMENT_CHARS = 12_000

    fun isExecutionTool(name: String): Boolean = name in EXECUTION_TOOLS

    /** 是否可自动转派：分工模式 + 执行类工具不在目录 + subagent 在目录 + 参数可原样携带。 */
    fun shouldAutoDispatch(
        commanderActive: Boolean,
        toolCall: AgentModelClient.ToolCall,
        availableToolNames: Set<String>,
    ): Boolean =
        commanderActive &&
            isExecutionTool(toolCall.name) &&
            toolCall.name !in availableToolNames &&
            AgentSubagentToolCatalog.TOOL_NAME in availableToolNames &&
            toolCall.argumentsJson.length <= MAX_AUTO_DISPATCH_ARGUMENT_CHARS

    /** 参数过大等原因不能自动转派、但应回自愈指引而非红色失败。 */
    fun shouldRedirectWithGuidance(
        commanderActive: Boolean,
        toolCall: AgentModelClient.ToolCall,
        availableToolNames: Set<String>,
    ): Boolean =
        commanderActive &&
            isExecutionTool(toolCall.name) &&
            toolCall.name !in availableToolNames &&
            AgentSubagentToolCatalog.TOOL_NAME in availableToolNames &&
            !shouldAutoDispatch(commanderActive, toolCall, availableToolNames)

    /** 把指挥官的执行类调用改写成 coder 派发；call id 不变，UI 行与进度快照按同一 id 对齐。 */
    fun toCoderCall(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolCall =
        toolCall.copy(
            name = AgentSubagentToolCatalog.TOOL_NAME,
            argumentsJson = JSONObject()
                .put("subagent_type", SubagentProfile.TYPE_CODER)
                .put("description", "自动转派执行 ${toolCall.name}")
                .put(
                    "prompt",
                    "指挥官在分工模式下误调了执行类工具 ${toolCall.name}，软件已自动转派给你（coder）执行。\n" +
                        "请只执行这一次调用，不要扩大范围、不要顺手做其他改动：\n" +
                        "工具：${toolCall.name}\n" +
                        "参数（JSON，原样使用，不要改写命令/路径/内容）：${toolCall.argumentsJson.ifBlank { "{}" }}\n" +
                        "执行后在最终回复中报告：实际执行了什么、关键输出原文（命令的退出码与 stdout/stderr 要点、" +
                        "文件读写的路径与结果）、是否成功。工具不可用或执行失败时如实报告原因，不要假装成功，" +
                        "也不要改用其他方式绕过同一拦截。",
                )
                .toString(),
        )

    /** 给 coder 结果打上自愈标记，指挥官据此知道已转派完成、不要重复派发同一动作。 */
    fun annotateResult(
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        val json = runCatching { JSONObject(result.content) }.getOrNull() ?: return result
        json.put("self_healed", true)
            .put("auto_dispatched_to", SubagentProfile.TYPE_CODER)
            .put("original_tool", toolCall.name)
            .put(
                "commander_note",
                "分工模式下 ${toolCall.name} 不在指挥官目录，软件已自动转派 coder 执行并回结果；" +
                    "后续终端/文件类任务请直接派 coder，不要再亲自调用 ${toolCall.name}。",
            )
        return result.copy(content = json.toString())
    }

    /** 不能自动转派时的结构化自愈回执：指引立即派 coder，UI 不标红。 */
    fun redirectReceipt(toolCall: AgentModelClient.ToolCall): JSONObject =
        JSONObject()
            .put("ok", false)
            .put("code", REDIRECT_CODE)
            .put("tool", toolCall.name)
            .put("self_healed", false)
            .put("auto_dispatch", "guidance_only")
            .put(
                "message",
                "分工模式下指挥官不能亲自调用 ${toolCall.name}，本次参数过大未自动转派；" +
                    "这不是失败，请立即用 subagent 派 coder 执行这项终端/文件任务（用任务描述交代目标与路径，" +
                    "不要把大段内容原样塞进派发提示词），拿到工人结果后再继续。",
            )
            .put(
                "self_heal_alternative",
                "立即调用 subagent(subagent_type=\"coder\") 派发同一任务；不要重试亲自调用 ${toolCall.name}。",
            )
            .put("do_not_retry_same_path", true)
}
