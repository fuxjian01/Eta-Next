package io.github.mangi.eta.agent.patrol

import io.github.mangi.eta.data.balance.formatCny
import io.github.mangi.eta.data.model.PatrolSettings
import io.github.mangi.eta.data.model.ScheduledTaskRunStatus

/**
 * 主动巡检判定纯逻辑（无 IO，可单测）。
 *
 * 输入是 Runner 收集好的三类快照：供应商余额、定时任务运行、最近失败的
 * 普通运行记录（402/工具失败）。输出问题清单；无问题即静默（不发通知）。
 * 同一问题靠指纹 + 冷却防重复提醒：带 runId 的问题只提醒一次，
 * 低余额这类持续状态问题冷却到期后可再提醒一次。
 */

/** 一家供应商的余额快照（人民币口径）。[amountCny] 为 null 表示查不到/不支持，不告警。 */
internal data class PatrolBalanceInput(
    val providerId: String,
    val providerName: String,
    val amountCny: Double?,
    val isUnlimited: Boolean = false,
)

/** 一条定时任务运行快照。 */
internal data class PatrolTaskRunInput(
    val taskId: String,
    val taskName: String,
    val runId: String,
    val status: ScheduledTaskRunStatus,
    val startedAtMs: Long,
    val finishedAtMs: Long?,
    /** 该任务配置的超时秒数，用于判定 RUNNING 是否已卡住。 */
    val timeoutSeconds: Int,
    /** 任务已被连续失败熔断自动停用时的原因；空表示未熔断。 */
    val autoDisabledReason: String = "",
    val consecutiveFailures: Int = 0,
)

/** 一条普通运行失败记录（runtime_archive_runs 中 ok=false 的行）。 */
internal data class PatrolFailedRunInput(
    val runId: String,
    val error: String,
    val createdAtMs: Long,
)

/** 一条界面崩溃记录（崩溃日志文件）。 */
internal data class PatrolCrashInput(
    val fileName: String,
    val headline: String,
    val createdAtMs: Long,
)

/** 一条工具红字失败记录。 */
internal data class PatrolToolFailureInput(
    val toolName: String,
    val code: String,
    val atMs: Long,
)

internal enum class PatrolIssueKind {
    UI_CRASH,
    TOOL_FAILURE,
    LOW_BALANCE,
    TASK_FAILED,
    TASK_STUCK,
    TASK_AUTO_DISABLED,
    BALANCE_EXHAUSTED_402,
    RUN_FAILED,
}

/** 一条巡检问题。[key] 是防重复提醒指纹。 */
internal data class PatrolIssue(
    val key: String,
    val kind: PatrolIssueKind,
    val text: String,
)

internal data class PatrolReport(
    val checkedAtMs: Long,
    /** 冷却过滤前发现的全部问题。 */
    val issues: List<PatrolIssue>,
    /** 冷却过滤后本次要汇报的问题；为空即静默。 */
    val toNotify: List<PatrolIssue>,
) {
    val hasIssues: Boolean get() = issues.isNotEmpty()
    val shouldNotify: Boolean get() = toNotify.isNotEmpty()

    /** 详情页/通知共用的克制汇总：最多 [MAX_SUMMARY_LINES] 行，超出折叠计数。 */
    fun summaryText(issuesToShow: List<PatrolIssue> = issues): String =
        PatrolLogic.summaryText(issuesToShow)
}

internal object PatrolLogic {
    /** 失败记录回望窗口：至少覆盖一个巡检间隔，固定 24 小时起步。 */
    const val LOOKBACK_MS = 24L * 3_600_000L
    /** RUNNING 超过任务超时再加这段宽限才算卡住，避免误报刚收尾的运行。 */
    const val STUCK_GRACE_MS = 5L * 60_000L
    const val MAX_SUMMARY_LINES = 5
    /** 已提醒指纹保留期，过期清理防无限增长。 */
    const val NOTIFIED_RETENTION_MS = 7L * 24 * 3_600_000L

    fun evaluate(
        settings: PatrolSettings,
        balances: List<PatrolBalanceInput>,
        taskRuns: List<PatrolTaskRunInput>,
        failedRuns: List<PatrolFailedRunInput>,
        notifiedAtByKey: Map<String, Long>,
        crashes: List<PatrolCrashInput> = emptyList(),
        toolFailures: List<PatrolToolFailureInput> = emptyList(),
        nowMs: Long,
        /** 手动「立即巡检」时绕过冷却，完整汇报当前问题。 */
        bypassCooldown: Boolean = false,
    ): PatrolReport {
        val issues = mutableListOf<PatrolIssue>()
        issues += lowBalanceIssues(settings, balances)
        issues += taskIssues(taskRuns, nowMs)
        issues += failedRunIssues(failedRuns, nowMs)
        issues += crashIssues(crashes, nowMs)
        issues += toolFailureIssues(toolFailures, nowMs)
        val toNotify = if (bypassCooldown) {
            issues
        } else {
            filterByCooldown(issues, notifiedAtByKey, cooldownMs = settings.intervalMs, nowMs = nowMs)
        }
        return PatrolReport(checkedAtMs = nowMs, issues = issues, toNotify = toNotify)
    }

    private fun lowBalanceIssues(
        settings: PatrolSettings,
        balances: List<PatrolBalanceInput>,
    ): List<PatrolIssue> = balances.mapNotNull { balance ->
        val amount = balance.amountCny ?: return@mapNotNull null
        if (balance.isUnlimited || !amount.isFinite()) return@mapNotNull null
        if (amount >= settings.lowBalanceThresholdCny) return@mapNotNull null
        val name = balance.providerName.ifBlank { "供应商" }
        PatrolIssue(
            key = "low_balance:${balance.providerId}",
            kind = PatrolIssueKind.LOW_BALANCE,
            text = "$name 余额 ${formatCny(amount)}，低于提醒线 ${formatCny(settings.lowBalanceThresholdCny)}",
        )
    }

    private fun taskIssues(
        taskRuns: List<PatrolTaskRunInput>,
        nowMs: Long,
    ): List<PatrolIssue> {
        val issues = mutableListOf<PatrolIssue>()
        val lookbackStart = nowMs - LOOKBACK_MS
        // 熔断按任务去重（同一任务多条运行只报一次）。
        taskRuns
            .filter { it.autoDisabledReason.isNotBlank() }
            .distinctBy { it.taskId }
            .forEach { run ->
                issues += PatrolIssue(
                    key = "task_auto_disabled:${run.taskId}:${run.consecutiveFailures}",
                    kind = PatrolIssueKind.TASK_AUTO_DISABLED,
                    text = "定时任务「${run.taskName}」连续失败已被自动停用",
                )
            }
        taskRuns.forEach { run ->
            when {
                run.status == ScheduledTaskRunStatus.RUNNING &&
                    nowMs - run.startedAtMs > run.timeoutSeconds * 1000L + STUCK_GRACE_MS ->
                    issues += PatrolIssue(
                        key = "task_stuck:${run.runId}",
                        kind = PatrolIssueKind.TASK_STUCK,
                        text = "定时任务「${run.taskName}」运行超时未完成，可能已卡住",
                    )
                run.status.countsAsFailure &&
                    (run.finishedAtMs ?: run.startedAtMs) >= lookbackStart ->
                    issues += PatrolIssue(
                        key = "task_failed:${run.runId}",
                        kind = PatrolIssueKind.TASK_FAILED,
                        text = if (run.status == ScheduledTaskRunStatus.TIMEOUT) {
                            "定时任务「${run.taskName}」最近一次运行超时"
                        } else {
                            "定时任务「${run.taskName}」最近一次运行失败"
                        },
                    )
                else -> Unit
            }
        }
        return issues
    }

    private fun failedRunIssues(
        failedRuns: List<PatrolFailedRunInput>,
        nowMs: Long,
    ): List<PatrolIssue> {
        val recent = failedRuns.filter { it.createdAtMs >= nowMs - LOOKBACK_MS }
        if (recent.isEmpty()) return emptyList()
        val (exhausted, other) = recent.partition { isBalanceExhausted(it.error) }
        val issues = mutableListOf<PatrolIssue>()
        if (exhausted.isNotEmpty()) {
            // 指纹带最新一条 runId：同一批只报一次，出现新 402 才再报。
            val latest = exhausted.maxBy { it.createdAtMs }
            issues += PatrolIssue(
                key = "run_402:${latest.runId}",
                kind = PatrolIssueKind.BALANCE_EXHAUSTED_402,
                text = "最近 24 小时有 ${exhausted.size} 次运行因余额/额度不足（402）失败",
            )
        }
        if (other.isNotEmpty()) {
            val latest = other.maxBy { it.createdAtMs }
            issues += PatrolIssue(
                key = "run_failed:${latest.runId}",
                kind = PatrolIssueKind.RUN_FAILED,
                text = "最近 24 小时有 ${other.size} 次运行失败",
            )
        }
        return issues
    }

    private fun crashIssues(crashes: List<PatrolCrashInput>, nowMs: Long): List<PatrolIssue> {
        val recent = crashes.filter { it.createdAtMs >= nowMs - LOOKBACK_MS }
        if (recent.isEmpty()) return emptyList()
        val latest = recent.maxBy { it.createdAtMs }
        val headline = latest.headline.removePrefix("Exception:").removePrefix("ExitReason:")
            .trim().take(80)
        return listOf(
            PatrolIssue(
                key = "ui_crash:${latest.fileName}",
                kind = PatrolIssueKind.UI_CRASH,
                text = "最近 24 小时界面崩溃 ${recent.size} 次" +
                    if (headline.isNotBlank()) "，最新：$headline" else "",
            ),
        )
    }

    private fun toolFailureIssues(
        failures: List<PatrolToolFailureInput>,
        nowMs: Long,
    ): List<PatrolIssue> {
        val recent = failures.filter { it.atMs >= nowMs - LOOKBACK_MS }
        if (recent.isEmpty()) return emptyList()
        val latest = recent.maxBy { it.atMs }
        val topTools = recent.groupingBy { it.toolName }.eachCount()
            .entries.sortedByDescending { it.value }.take(3)
            .joinToString("、") { "${it.key}×${it.value}" }
        return listOf(
            PatrolIssue(
                key = "tool_failure:${latest.toolName}:${latest.atMs}",
                kind = PatrolIssueKind.TOOL_FAILURE,
                text = "最近 24 小时工具失败 ${recent.size} 次（$topTools）",
            ),
        )
    }

    /** 402/余额不足判定：与 AgentModelFailure 的 HTTP_402 口径对齐，只看错误文本标记。 */
    fun isBalanceExhausted(error: String): Boolean =
        error.contains("HTTP_402") || error.contains("402") && (
            error.contains("余额") || error.contains("额度") || error.contains("insufficient", ignoreCase = true)
            )

    /**
     * 冷却过滤：指纹在冷却期内提醒过则本次不重复汇报。
     * 带 runId 的指纹天然只出现一次；低余额等持续问题冷却（=巡检间隔）到期后可再报。
     */
    fun filterByCooldown(
        issues: List<PatrolIssue>,
        notifiedAtByKey: Map<String, Long>,
        cooldownMs: Long,
        nowMs: Long,
    ): List<PatrolIssue> = issues.filter { issue ->
        val lastNotifiedAt = notifiedAtByKey[issue.key] ?: return@filter true
        nowMs - lastNotifiedAt >= cooldownMs
    }

    /** 清理过期指纹并记录本次已提醒的问题。 */
    fun pruneNotified(
        notifiedAtByKey: Map<String, Long>,
        newlyNotified: List<PatrolIssue>,
        nowMs: Long,
    ): Map<String, Long> {
        val kept = notifiedAtByKey.filterValues { nowMs - it < NOTIFIED_RETENTION_MS }
        return kept + newlyNotified.associate { it.key to nowMs }
    }

    fun summaryText(issues: List<PatrolIssue>): String {
        if (issues.isEmpty()) return "一切正常"
        val lines = issues.take(MAX_SUMMARY_LINES).map { it.text }
        val rest = issues.size - lines.size
        return (lines + if (rest > 0) listOf("另有 $rest 项，打开主动巡检查看") else emptyList())
            .joinToString("\n")
    }
}
