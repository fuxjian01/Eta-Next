package io.github.mangi.eta.agent.patrol

import io.github.mangi.eta.data.model.PatrolSettings
import io.github.mangi.eta.data.model.ScheduledTaskRunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PatrolLogicTest {

    private val now = 1_800_000_000_000L
    private val settings = PatrolSettings(
        enabled = true,
        intervalHours = 6,
        lowBalanceThresholdCny = 5.0,
    )

    private fun evaluate(
        balances: List<PatrolBalanceInput> = emptyList(),
        taskRuns: List<PatrolTaskRunInput> = emptyList(),
        failedRuns: List<PatrolFailedRunInput> = emptyList(),
        notified: Map<String, Long> = emptyMap(),
        bypassCooldown: Boolean = false,
    ) = PatrolLogic.evaluate(
        settings = settings,
        balances = balances,
        taskRuns = taskRuns,
        failedRuns = failedRuns,
        notifiedAtByKey = notified,
        nowMs = now,
        bypassCooldown = bypassCooldown,
    )

    @Test
    fun cleanStateIsSilent() {
        val report = evaluate(
            balances = listOf(PatrolBalanceInput("p1", "DeepSeek", amountCny = 88.0)),
        )
        assertFalse(report.hasIssues)
        assertFalse(report.shouldNotify)
        assertEquals("一切正常", report.summaryText())
    }

    @Test
    fun lowBalanceAlertsInCnyAndSkipsUnlimitedAndUnknown() {
        val report = evaluate(
            balances = listOf(
                PatrolBalanceInput("p1", "DeepSeek", amountCny = 3.2),
                PatrolBalanceInput("p2", "OpenRouter", amountCny = 0.0, isUnlimited = true),
                PatrolBalanceInput("p3", "官方直连", amountCny = null),
                PatrolBalanceInput("p4", "刚好在提醒线", amountCny = 5.0),
            ),
        )
        assertEquals(1, report.issues.size)
        assertEquals(PatrolIssueKind.LOW_BALANCE, report.issues.single().kind)
        assertTrue(report.issues.single().text.contains("¥3.20"))
        assertTrue(report.shouldNotify)
    }

    @Test
    fun cooldownSuppressesRepeatAndExpiresAfterInterval() {
        val balances = listOf(PatrolBalanceInput("p1", "DeepSeek", amountCny = 1.0))
        val key = "low_balance:p1"
        val withinCooldown = evaluate(
            balances = balances,
            notified = mapOf(key to now - 3_600_000L),
        )
        assertTrue(withinCooldown.hasIssues)
        assertFalse(withinCooldown.shouldNotify)

        val afterCooldown = evaluate(
            balances = balances,
            notified = mapOf(key to now - settings.intervalMs),
        )
        assertTrue(afterCooldown.shouldNotify)

        // 手动巡检绕过冷却，完整汇报。
        val manual = evaluate(
            balances = balances,
            notified = mapOf(key to now - 3_600_000L),
            bypassCooldown = true,
        )
        assertTrue(manual.shouldNotify)
    }

    @Test
    fun failedAndStuckAndAutoDisabledTasksAreReported() {
        val report = evaluate(
            taskRuns = listOf(
                PatrolTaskRunInput(
                    taskId = "t1", taskName = "早报", runId = "r1",
                    status = ScheduledTaskRunStatus.FAILED,
                    startedAtMs = now - 7_200_000L, finishedAtMs = now - 7_100_000L,
                    timeoutSeconds = 300,
                ),
                PatrolTaskRunInput(
                    taskId = "t2", taskName = "监控", runId = "r2",
                    status = ScheduledTaskRunStatus.RUNNING,
                    startedAtMs = now - 3_600_000L, finishedAtMs = null,
                    timeoutSeconds = 300,
                ),
                // 正常运行中（未超超时+宽限）不误报。
                PatrolTaskRunInput(
                    taskId = "t3", taskName = "晚报", runId = "r3",
                    status = ScheduledTaskRunStatus.RUNNING,
                    startedAtMs = now - 60_000L, finishedAtMs = null,
                    timeoutSeconds = 300,
                ),
                // 24 小时前的失败不报。
                PatrolTaskRunInput(
                    taskId = "t4", taskName = "旧任务", runId = "r4",
                    status = ScheduledTaskRunStatus.FAILED,
                    startedAtMs = now - PatrolLogic.LOOKBACK_MS - 7_200_000L,
                    finishedAtMs = now - PatrolLogic.LOOKBACK_MS - 7_100_000L,
                    timeoutSeconds = 300,
                ),
                PatrolTaskRunInput(
                    taskId = "t5", taskName = "熔断任务", runId = "r5",
                    status = ScheduledTaskRunStatus.NO_CHANGE,
                    startedAtMs = now - 86_400_000L, finishedAtMs = now - 86_300_000L,
                    timeoutSeconds = 300,
                    autoDisabledReason = "连续失败 5 次",
                    consecutiveFailures = 5,
                ),
            ),
        )
        assertEquals(
            setOf(
                PatrolIssueKind.TASK_FAILED,
                PatrolIssueKind.TASK_STUCK,
                PatrolIssueKind.TASK_AUTO_DISABLED,
            ),
            report.issues.map { it.kind }.toSet(),
        )
    }

    @Test
    fun failedRunsAggregateAnd402IsSeparate() {
        val report = evaluate(
            failedRuns = listOf(
                PatrolFailedRunInput("a", "HTTP_402 余额不足", now - 3_600_000L),
                PatrolFailedRunInput("b", "模型接口余额或额度不足（HTTP 402）", now - 7_200_000L),
                PatrolFailedRunInput("c", "TOOL_ERROR 工具执行失败", now - 3_600_000L),
                // 窗口外不计。
                PatrolFailedRunInput("d", "HTTP_402", now - PatrolLogic.LOOKBACK_MS - 1L),
            ),
        )
        assertEquals(2, report.issues.size)
        val exhausted = report.issues.single { it.kind == PatrolIssueKind.BALANCE_EXHAUSTED_402 }
        assertTrue(exhausted.text.contains("2 次"))
        assertEquals("run_402:a", exhausted.key)
        val other = report.issues.single { it.kind == PatrolIssueKind.RUN_FAILED }
        assertTrue(other.text.contains("1 次"))
    }

    @Test
    fun summaryCapsLinesAndPruneDropsExpiredFingerprints() {
        val issues = (1..8).map {
            PatrolIssue(key = "k$it", kind = PatrolIssueKind.RUN_FAILED, text = "问题$it")
        }
        val summary = PatrolLogic.summaryText(issues)
        assertEquals(PatrolLogic.MAX_SUMMARY_LINES + 1, summary.lines().size)
        assertTrue(summary.contains("另有 3 项"))

        val pruned = PatrolLogic.pruneNotified(
            notifiedAtByKey = mapOf(
                "fresh" to now - 3_600_000L,
                "expired" to now - PatrolLogic.NOTIFIED_RETENTION_MS - 1L,
            ),
            newlyNotified = listOf(issues.first()),
            nowMs = now,
        )
        assertEquals(setOf("fresh", "k1"), pruned.keys)
    }

    @Test
    fun settingsDefaultOffAndNormalized() {
        assertFalse(PatrolSettings().enabled)
        assertEquals(6, PatrolSettings().intervalHours)
        assertEquals(6, PatrolSettings(intervalHours = 5).normalized().intervalHours)
        assertEquals(
            PatrolSettings.DEFAULT_LOW_BALANCE_THRESHOLD_CNY,
            PatrolSettings(lowBalanceThresholdCny = Double.NaN).normalized().lowBalanceThresholdCny,
            0.0,
        )
    }
}
