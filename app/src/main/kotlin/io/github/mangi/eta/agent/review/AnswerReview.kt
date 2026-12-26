package io.github.mangi.eta.agent.review

import io.github.mangi.eta.config.Prefs
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 回答审查（1.3.2 P0，纯 JVM 可单测）。
 *
 * 任务类回答收尾时对照「用户要求 / 工具调用记录 / 交付文件」做软件层核查，
 * 只在回答下方标出问题，绝不拦截发送、不改写回答正文；纯聊天不审。
 * 判定刻意保守：只在「声称完成却无证据 / 工具失败未被提及 / 声称的交付文件不存在 /
 * 枚举要求未覆盖」时才标，避免误报打扰正常对话。回答已如实说明失败/未完成时不重复标。
 */

/** 一次工具调用的审查证据。只保留工具名、成败、错误码与文件路径，不存参数与原文。 */
@Serializable
internal data class AnswerReviewToolEvidence(
    val name: String,
    /** true=成功，false=明确失败（ok=false），null=结果非结构化、成败未知。 */
    val ok: Boolean? = null,
    val code: String = "",
    /** 工具实际写出/交付的文件路径（结果或参数中的 path/display_path），无则空。 */
    val path: String = "",
    /** 本轮成功删除/清理掉的路径（删除工具或终端 rm 命中），审查时不按缺失误报。 */
    val deletedPaths: List<String> = emptyList(),
)

@Serializable
internal enum class AnswerReviewIssueKind {
    /** 声称已完成，但本轮没有任何成功的工具证据。 */
    CLAIM_WITHOUT_EVIDENCE,
    /** 有工具失败且之后未成功，回答却声称完成或未提及失败。 */
    TOOL_FAILURE_UNRESOLVED,
    /** 要求/声称交付文件，但没有成功的写文件/交付工具记录。 */
    DELIVERABLE_MISSING,
    /** 回答里给出的交付路径在设备上不存在。 */
    CLAIMED_PATH_NOT_FOUND,
    /** 用户枚举的要求项在回答与工具记录中均未见覆盖。 */
    REQUIREMENT_NOT_COVERED,
    /** 声称完成某类动作（安装/删除/生图等），但无对应成功工具。 */
    ACTION_WITHOUT_EVIDENCE,
}

@Serializable
internal data class AnswerReviewIssue(
    val kind: AnswerReviewIssueKind,
    /** 给用户看的一句话说明，已包含缺哪项。 */
    val message: String,
    /** 支撑判定的简短证据（如工具名+错误码、路径），可空。 */
    val evidence: String = "",
)

@Serializable
internal data class AnswerReviewReport(
    val version: Int = VERSION,
    val runId: String = "",
    val conversationId: String = "",
    /** false=纯聊天/未审查，此时 issues 恒空、不展示。 */
    val reviewed: Boolean = false,
    val issues: List<AnswerReviewIssue> = emptyList(),
    val toolCount: Int = 0,
    val toolSuccessCount: Int = 0,
    val toolFailureCount: Int = 0,
    val checkedAt: Long = 0L,
) {
    val passed: Boolean get() = reviewed && issues.isEmpty()

    fun encode(): String = codec.encodeToString(this)

    /**
     * 回答下方展示用的 Markdown 尾注；通过/未审查返回空串（不加噪音）。
     * 运行时把它拼到最终回答末尾，历史里可见、零数据库迁移；
     * 设置详情/原生 UI 可改用 AnswerReviewSection 渲染同一份报告。
     */
    fun toMarkdownFooter(): String {
        if (!reviewed || issues.isEmpty()) return ""
        return buildString {
            appendLine()
            appendLine()
            appendLine("> **回答审查**：软件自动对照工具记录核查，发现以下问题（未拦截发送，请留意）：")
            issues.forEach { issue ->
                append("> - ").append(issue.message)
                if (issue.evidence.isNotBlank()) append("（").append(issue.evidence).append("）")
                appendLine()
            }
            append("> 如需补做，直接回复「继续」或指出缺项即可。")
        }
    }

    companion object {
        const val VERSION = 1
        private val codec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun decode(raw: String?): AnswerReviewReport? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching { codec.decodeFromString<AnswerReviewReport>(trimmed) }.getOrNull()
        }
    }
}

/** 回答审查设置 API：设置页开关写同一份 Prefs（与任务回放/保险同路），不做第二套存储。 */
internal object AnswerReviewSettings {
    fun isEnabled(): Boolean = Prefs.isEnabled(Prefs.Keys.AGENT_ANSWER_REVIEW_ENABLED)

    /** 设置页调用；本地配置未初始化（Hook 进程等）时返回 false。 */
    fun setEnabled(enabled: Boolean): Boolean {
        val prefs = Prefs.localAgentPreferences() ?: return false
        return runCatching {
            prefs.edit().putBoolean(Prefs.Keys.AGENT_ANSWER_REVIEW_ENABLED, enabled).commit()
        }.getOrDefault(false)
    }
}

internal object AnswerReviewer {
    /**
     * 审查一轮任务回答。[fileExists] 只用于核查回答声称的本地路径，
     * 运行时传真实文件系统判断，单测注入假实现；返回 null 表示无法判断（不标）。
     */
    fun review(
        prompt: String,
        answer: String,
        tools: List<AnswerReviewToolEvidence> = emptyList(),
        runId: String = "",
        conversationId: String = "",
        checkedAt: Long = System.currentTimeMillis(),
        fileExists: (String) -> Boolean? = { null },
    ): AnswerReviewReport {
        val base = AnswerReviewReport(
            runId = runId,
            conversationId = conversationId,
            toolCount = tools.size,
            toolSuccessCount = tools.count { it.ok == true },
            toolFailureCount = tools.count { it.ok == false },
            checkedAt = checkedAt,
        )
        if (!isTaskAnswer(prompt, tools) || answer.isBlank()) return base

        val claimsDone = CLAIM_DONE.containsMatchIn(answer)
        val admitsUnfinished = ADMITS_UNFINISHED.containsMatchIn(answer)
        val mentionsFailure = MENTIONS_FAILURE.containsMatchIn(answer)
        val successful = tools.filter { it.ok == true }
        val issues = mutableListOf<AnswerReviewIssue>()

        // 1) 声称完成却零成功证据（纯靠嘴说）。如实说明未完成时不标。
        if (claimsDone && !admitsUnfinished && successful.isEmpty()) {
            issues += AnswerReviewIssue(
                kind = AnswerReviewIssueKind.CLAIM_WITHOUT_EVIDENCE,
                message = "回答声称已完成，但本轮没有成功的工具调用记录作为证据，可能并未真正执行",
                evidence = if (tools.isEmpty()) "本轮未调用任何工具" else "工具 ${tools.size} 次均未成功",
            )
        }

        // 2) 工具失败后同工具未再成功，且回答未提及失败（或仍声称完成）。
        val unresolved = unresolvedFailures(tools)
        if (unresolved.isNotEmpty() && !mentionsFailure && (claimsDone || successful.isNotEmpty())) {
            val names = unresolved.joinToString("、") { evidence ->
                if (evidence.code.isBlank()) evidence.name else "${evidence.name}（${evidence.code}）"
            }
            issues += AnswerReviewIssue(
                kind = AnswerReviewIssueKind.TOOL_FAILURE_UNRESOLVED,
                message = "有工具执行失败且之后未成功，回答未提及：$names",
                evidence = "失败 ${unresolved.size} 项",
            )
        }

        // 3) 交付文件：要求或声称有文件，但无成功写文件/交付记录。
        val wantsDeliverable = WANTS_DELIVERABLE.containsMatchIn(prompt)
        val claimsDeliverable = CLAIMS_DELIVERABLE.containsMatchIn(answer)
        val deliverableEvidence = successful.filter { it.name in DELIVERABLE_TOOLS || it.path.isNotBlank() }
        if ((wantsDeliverable || claimsDeliverable) && claimsDone && !admitsUnfinished &&
            deliverableEvidence.isEmpty() && successful.none { it.name in TERMINAL_TOOLS }
        ) {
            issues += AnswerReviewIssue(
                kind = AnswerReviewIssueKind.DELIVERABLE_MISSING,
                message = "要求/声称交付文件，但没有成功的写文件或交付记录，文件可能并未生成",
            )
        }

        // 4) 回答给出的本地路径不存在（只查可判定的用户存储路径，避免权限误判）。
        // 1.6.2：已清理/已删除的路径本来就不该存在——工具记录有成功删除证据，
        // 或回答在该路径处明确写了已删除/清理时，不按缺失误报（1.6.1 自检实证）。
        val deletedPaths = tools.filter { it.ok == true }
            .flatMap { it.deletedPaths }.toSet()
        claimedLocalPaths(answer)
            .filter { path -> tools.none { it.path == path } }
            .filter { path -> path !in deletedPaths }
            .filter { path -> !isNonClaimMention(answer, path) }
            .filter { path -> fileExists(path) == false }
            .take(MAX_PATH_ISSUES)
            .forEach { path ->
                issues += AnswerReviewIssue(
                    kind = AnswerReviewIssueKind.CLAIMED_PATH_NOT_FOUND,
                    message = "回答提到的文件路径在设备上不存在：$path",
                )
            }

        // 5) 特定动作声称完成却无对应成功工具（终端可完成多数动作，算证据防误报）。
        if (claimsDone && !admitsUnfinished && successful.isNotEmpty()) {
            ACTION_CHECKS.forEach { check ->
                // 对应工具明确失败且回答已提及失败（如汇报生图失败）不是虚报，
                // 不再标「声称已生成图片」（1.6.2 自检实证）；失败未提及由第 2 项标。
                val matchingFailed = unresolved.any { tool -> check.toolMatches(tool.name) }
                if (check.promptPattern.containsMatchIn(prompt) &&
                    successful.none { tool -> check.toolMatches(tool.name) } &&
                    !(matchingFailed && mentionsFailure)
                ) {
                    issues += AnswerReviewIssue(
                        kind = AnswerReviewIssueKind.ACTION_WITHOUT_EVIDENCE,
                        message = "声称已${check.label}，但没有对应的成功工具记录",
                    )
                }
            }
        }

        // 6) 用户枚举的要求项未覆盖（回答与工具路径中均未出现关键词）。
        // 只在「部分覆盖」（提到一部分、漏掉另一部分）或零成功证据时标：
        // 全部未提但工具已成功多半是简短汇报，宁可漏报不误报。
        uncoveredRequirements(prompt, answer, tools)
            .takeIf { missing ->
                missing.isNotEmpty() &&
                    (successful.isEmpty() || missing.size < enumeratedItemCount(prompt))
            }
            ?.let { missing ->
                issues += AnswerReviewIssue(
                    kind = AnswerReviewIssueKind.REQUIREMENT_NOT_COVERED,
                    message = "以下要求在回答中未见处理：${missing.joinToString("；")}",
                )
            }

        return base.copy(reviewed = true, issues = issues)
    }

    /** 任务类判定：调用过工具，或用户话里有明确任务动词；纯聊天（闲聊/观点/解释）不审。 */
    fun isTaskAnswer(prompt: String, tools: List<AnswerReviewToolEvidence>): Boolean {
        if (tools.isNotEmpty()) return true
        val text = prompt.trim()
        if (text.isEmpty()) return false
        return TASK_VERBS.containsMatchIn(text)
    }

    private fun unresolvedFailures(
        tools: List<AnswerReviewToolEvidence>,
    ): List<AnswerReviewToolEvidence> {
        val lastOutcomeByName = linkedMapOf<String, AnswerReviewToolEvidence>()
        tools.forEach { tool ->
            if (tool.ok != null) lastOutcomeByName[tool.name] = tool
        }
        return lastOutcomeByName.values.filter { it.ok == false }
    }

    /**
     * 路径出现处是否为非声称语境：已删除/清理、引用旧记录/历史误报、或明说不存在。
     * 1.6.2 自检实证：汇报旧审查记录里的路径被再次标不存在——引用不是声称交付。
     * 窗口放宽到前后一段，宁可漏报不误报；真声称交付且无此语境仍标。
     */
    private fun isNonClaimMention(answer: String, path: String): Boolean {
        var index = answer.indexOf(path)
        while (index >= 0) {
            val window = answer.substring(
                maxOf(0, index - 240),
                minOf(answer.length, index + path.length + 160),
            )
            if (DELETION_CONTEXT.containsMatchIn(window) ||
                HISTORY_REFERENCE_CONTEXT.containsMatchIn(window)
            ) {
                return true
            }
            index = answer.indexOf(path, index + path.length)
        }
        return false
    }

    private fun claimedLocalPaths(answer: String): List<String> =
        LOCAL_PATH.findAll(answer)
            .map { it.value.trimEnd('。', '，', ',', '；', ';', '）', ')', '」', '"', '\'') }
            .distinct()
            .toList()

    /**
     * 枚举要求覆盖：只认「1. … 2. …」或分行列举（≥2 项），每项取关键词，
     * 关键词在回答或工具路径中出现即算覆盖；全部关键词都不出现才算未覆盖。
     */
    private fun uncoveredRequirements(
        prompt: String,
        answer: String,
        tools: List<AnswerReviewToolEvidence>,
    ): List<String> {
        val items = ENUMERATED_ITEM.findAll(prompt)
            .map { it.groupValues[1].trim().trim('。', '；', ';', '，', ',') }
            .filter { it.length in 2..60 }
            .toList()
        if (items.size < 2) return emptyList()
        val haystack = answer + "\n" + tools.joinToString("\n") { "${it.name} ${it.path}" }
        return items.filter { item ->
            val keywords = requirementKeywords(item)
            keywords.isNotEmpty() && keywords.none { keyword -> keyword in haystack }
        }.map { it.take(40) }
    }

    private fun enumeratedItemCount(prompt: String): Int =
        ENUMERATED_ITEM.findAll(prompt).count { it.groupValues[1].trim().length in 2..60 }

    private fun requirementKeywords(item: String): List<String> {
        val cleaned = item.replace(Regex("^(请|帮我|帮忙|需要|要|把|将|给我)+"), "")
        val words = Regex("[A-Za-z][A-Za-z0-9_.-]{2,}").findAll(cleaned).map { it.value }.toList()
        val cjk = Regex("[\\u4e00-\\u9fff]{2,}").findAll(cleaned)
            .flatMap { match ->
                // 长中文串拆成二字词组，任一命中即算覆盖，宁可漏报不误报。
                match.value.windowed(2, 1).asSequence()
            }
            .filter { it !in STOP_WORDS }
            .toList()
        return (words + cjk).distinct()
    }

    private data class ActionCheck(
        val label: String,
        val promptPattern: Regex,
        val toolMatches: (String) -> Boolean,
    )

    private val ACTION_CHECKS = listOf(
        ActionCheck("安装", Regex("安装|装上|install", RegexOption.IGNORE_CASE)) { name ->
            "install" in name || name in TERMINAL_TOOLS
        },
        ActionCheck("删除文件", Regex("删除.{0,8}文件|删掉.{0,8}文件|清理.{0,8}文件")) { name ->
            "delete" in name || "remove" in name || name in TERMINAL_TOOLS
        },
        ActionCheck("生成图片", Regex("生成.{0,6}(图片|图像|图)|画一?[张幅个].{0,4}图|生图")) { name ->
            "image" in name
        },
        ActionCheck("写入/修改文件", Regex("(写入|修改|编辑|创建|新建).{0,8}文件|改.{0,4}代码")) { name ->
            name in DELIVERABLE_TOOLS || name in TERMINAL_TOOLS
        },
    )

    private val DELIVERABLE_TOOLS = setOf("write_file", "edit_file", "create_deliverable")
    private val TERMINAL_TOOLS = setOf("terminal", "terminal_job", "terminal_daemon")

    private const val MAX_PATH_ISSUES = 3

    private val CLAIM_DONE = Regex(
        "已(经)?(全部)?(完成|搞定|交付|安装|修复|生成|创建|写入|修改|删除|发送|导出|下载|打开|设置|更新|处理|解决|就绪)" +
            "|全部完成|任务完成|做完了|搞定了|弄好了|处理完毕|已就绪" +
            "|(?i)\\b(done|completed|finished|fixed|installed|delivered)\\b",
    )
    private val ADMITS_UNFINISHED = Regex(
        "未完成|还没|尚未|没有完成|没做完|未做完|部分完成|只完成了|无法完成|做不到|卡住|待确认|需要你|请你确认|下一步再",
    )
    private val MENTIONS_FAILURE = Regex(
        "失败|报错|出错|没成功|未成功|不成功|无法|不能|error|failed",
        RegexOption.IGNORE_CASE,
    )
    private val WANTS_DELIVERABLE = Regex(
        "(生成|导出|交付|做成|整理成|保存为|写成).{0,10}(文件|报告|文档|表格|APK|zip|压缩包|PDF|Word|Excel|Markdown)" +
            "|交付文件|发我文件|给我文件",
        RegexOption.IGNORE_CASE,
    )
    private val CLAIMS_DELIVERABLE = Regex(
        "(已|已经)(生成|导出|交付|保存|创建).{0,10}(文件|报告|文档|表格|APK|zip|压缩包|PDF)" +
            "|文件(已|已经)(生成|保存|交付)|交付文件如下",
        RegexOption.IGNORE_CASE,
    )
    private val DELETION_CONTEXT = Regex(
        "已删除|删除了|已清理|清理了|已删掉|删掉了|清理状态|CLEAN_OK|deleted|removed|cleaned",
        RegexOption.IGNORE_CASE,
    )
    private val HISTORY_REFERENCE_CONTEXT = Regex(
        "旧记录|历史记录|上次|此前|之前|引用|原文|误报|不存在|CLAIMED_PATH_NOT_FOUND|answer_review",
        RegexOption.IGNORE_CASE,
    )
    private val LOCAL_PATH = Regex(
        "(/storage/emulated/0/[^\\s`\"'，。；）)]+|/sdcard/[^\\s`\"'，。；）)]+)",
    )
    private val ENUMERATED_ITEM = Regex(
        "(?:^|\\n)\\s*(?:\\d{1,2}[.、)]|[-*•])\\s*([^\\n]{2,80})",
    )
    private val TASK_VERBS = Regex(
        "帮我|帮忙|请(帮|把|将|给|做|写|改|查|找|打开|发送|生成|创建|删除|安装|下载|导出|整理|运行|测试|修复|设置)" +
            "|(做|写|改|修|查|找|打开|发送|生成|创建|删除|安装|下载|导出|整理|运行|测试|构建|打包|交付|实现|添加|去掉|换成).{0,12}(文件|代码|功能|应用|软件|报告|文档|图片|设置|页面|按钮|版本|任务|消息|邮件)" +
            "|继续(做|任务|刚才)|接着做",
    )
    private val STOP_WORDS = setOf(
        "帮我", "请帮", "需要", "然后", "同时", "还有", "以及", "这个", "那个", "一下", "一个", "进行", "处理",
    )
}
