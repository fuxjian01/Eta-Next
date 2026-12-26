package io.github.mangi.eta.agent.patrol

import android.content.Context
import io.github.mangi.eta.agent.scheduler.ScheduledTaskNotificationManager
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.CrashReportStore
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.balance.BalanceFetchResult
import io.github.mangi.eta.data.balance.ProviderBalanceClient
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.BalanceCapsuleSettings
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 主动巡检执行：收集余额/定时任务/失败记录快照 -> [PatrolLogic] 判定 ->
 * 有事发一条汇总通知、无事静默 -> 落盘最近结果与防重复指纹 -> 排下一次闹钟。
 *
 * 默认关闭：定时触发时开关关着直接返回；手动「立即巡检」不受开关限制，
 * 绕过冷却完整汇报，但不发通知（结果直接显示在详情页）。
 * 任一数据源失败只降级为「查不到」，不拖垮整轮巡检，也不误报。
 */
internal object PatrolRunner {

    suspend fun runPatrol(context: Context, manual: Boolean): PatrolReport? {
        val appContext = context.applicationContext
        val settings = runCatching { SettingsDataStore.patrolSettings() }.getOrNull()
            ?: return null
        if (!settings.enabled && !manual) return null
        val nowMs = System.currentTimeMillis()
        val report = try {
            val balances = loadBalances()
            val taskRuns = loadTaskRuns(appContext)
            val failedRuns = loadFailedRuns(appContext, nowMs)
            PatrolLogic.evaluate(
                settings = settings,
                balances = balances,
                taskRuns = taskRuns,
                failedRuns = failedRuns,
                notifiedAtByKey = settings.notifiedAtByKey,
                crashes = loadCrashes(appContext, nowMs),
                toolFailures = ToolFailureLedger.recent(
                    appContext, nowMs - PatrolLogic.LOOKBACK_MS,
                ).map { PatrolToolFailureInput(it.toolName, it.code, it.atMs) },
                nowMs = nowMs,
                bypassCooldown = manual,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            AndroidAgentLogger.warn("Patrol failed: type=${failure.safeLogType()}")
            return null
        }

        // 自动整理已按用户要求删除（1.7.7）：曾移动下载文件致旧对话图片加载失败。
        // 一次性恢复：把被归档进 CloudLink 分类子目录的文件移回原目录（不覆盖同名）。
        runCatching {
            val root = java.io.File(appContext.getExternalFilesDir(null), "CloudLink")
            listOf("应用","视频","音频","图片","压缩包","文档","其他").forEach { name ->
                val dir = java.io.File(root, name)
                dir.listFiles()?.filter { it.isFile }?.forEach { f ->
                    val target = java.io.File(root, f.name)
                    if (!target.exists()) f.renameTo(target)
                }
            }
        }
        PatrolLogStore.append(appContext, report, manual)
        val notified = if (!manual && report.shouldNotify) {
            ScheduledTaskNotificationManager.notifyPatrol(
                appContext,
                report.summaryText(report.toNotify),
            )
        } else {
            false
        }
        runCatching {
            SettingsDataStore.updatePatrolSettings { current ->
                current.copy(
                    lastPatrolAtMs = nowMs,
                    lastSummary = report.summaryText(),
                    lastIssueCount = report.issues.size,
                    notifiedAtByKey = PatrolLogic.pruneNotified(
                        current.notifiedAtByKey,
                        // 手动巡检看到的问题也记指纹，避免随后定时巡检重复提醒同一件事；
                        // 通知没发出去（无通知权限）则不记，下轮再试。
                        newlyNotified = when {
                            manual -> report.toNotify
                            notified -> report.toNotify
                            else -> emptyList()
                        },
                        nowMs = nowMs,
                    ),
                )
            }
        }.onFailure { failure ->
            AndroidAgentLogger.warn("Patrol state save failed: type=${failure.safeLogType()}")
        }
        if (settings.enabled) {
            PatrolScheduler.sync(appContext)
        }
        return report
    }

    /** 各已启用供应商余额（人民币）；查不到/不支持/无 Key 一律 amountCny=null 不告警。 */
    private suspend fun loadBalances(): List<PatrolBalanceInput> {
        val providers = runCatching { ProviderRepository.allProviders() }
            .getOrDefault(emptyList())
            .filter { it.isEnabled }
        if (providers.isEmpty()) return emptyList()
        val capsule = runCatching { SettingsDataStore.balanceCapsuleSettings() }.getOrNull()
        val rate = capsule?.usdToCnyRate ?: BalanceCapsuleSettings.DEFAULT_USD_TO_CNY_RATE
        return providers.map { provider ->
            val result = runCatching {
                ProviderBalanceClient.fetch(provider, capsule?.customEndpointFor(provider.id))
            }.getOrNull()
            val balance = when (result) {
                is BalanceFetchResult.Success -> result.balance
                // 失败时只用新鲜缓存判定，过期缓存不拿来告警（避免拿旧余额吓人）。
                is BalanceFetchResult.Failed -> result.cached?.takeIf {
                    System.currentTimeMillis() - it.fetchedAtMs < PatrolLogic.LOOKBACK_MS
                }
                else -> null
            }
            PatrolBalanceInput(
                providerId = provider.id,
                providerName = provider.name,
                amountCny = balance?.takeUnless { it.isPoints }?.amountInCny(rate),
                isUnlimited = balance?.isUnlimited == true,
            )
        }
    }

    private suspend fun loadTaskRuns(context: Context): List<PatrolTaskRunInput> =
        withContext(Dispatchers.IO) {
            val tasks = runCatching { ScheduledTaskRepository.allTasks(context) }
                .getOrDefault(emptyList())
            tasks.flatMap { task ->
                val runs = runCatching {
                    ScheduledTaskRepository.listRuns(task.id, limit = 5, context = context)
                }.getOrDefault(emptyList())
                // 熔断任务即使最近运行不在列表里也要报：用一条合成输入承载任务级状态。
                val autoDisabled = task.autoDisabledReason?.takeIf { it.isNotBlank() }
                val inputs = runs.map { run ->
                    PatrolTaskRunInput(
                        taskId = task.id,
                        taskName = task.name,
                        runId = run.id,
                        status = run.status,
                        startedAtMs = run.startedAt,
                        finishedAtMs = run.finishedAt,
                        timeoutSeconds = task.timeoutSeconds,
                        autoDisabledReason = autoDisabled.orEmpty(),
                        consecutiveFailures = task.consecutiveFailures,
                    )
                }
                if (inputs.isEmpty() && autoDisabled != null) {
                    inputs + PatrolTaskRunInput(
                        taskId = task.id,
                        taskName = task.name,
                        runId = "",
                        // 合成输入只承载熔断状态，状态取无变化避免误报一条运行失败。
                        status = io.github.mangi.eta.data.model.ScheduledTaskRunStatus.NO_CHANGE,
                        startedAtMs = task.lastRunAt ?: 0L,
                        finishedAtMs = task.lastRunAt,
                        timeoutSeconds = task.timeoutSeconds,
                        autoDisabledReason = autoDisabled,
                        consecutiveFailures = task.consecutiveFailures,
                    )
                } else {
                    inputs
                }
            }
        }

    /** 界面崩溃：崩溃日志目录近 24 小时文件 + 未读崩溃标题。 */
    private fun loadCrashes(context: Context, nowMs: Long): List<PatrolCrashInput> =
        runCatching {
            val unread = CrashReportStore.peekUnreadCrash(context)
            CrashReportStore.listReports(context)
                .filter { it.lastModified() >= nowMs - PatrolLogic.LOOKBACK_MS }
                .map { file ->
                    PatrolCrashInput(
                        fileName = file.name,
                        headline = if (unread?.fileName == file.name) unread?.headline ?: "" else "",
                        createdAtMs = file.lastModified(),
                    )
                }
        }.getOrDefault(emptyList())

    private suspend fun loadFailedRuns(
        context: Context,
        nowMs: Long,
    ): List<PatrolFailedRunInput> = withContext(Dispatchers.IO) {
        runCatching {
            EtaDatabase.get(context).runtimeRunDao()
                .recentFailedArchiveRuns(sinceMs = nowMs - PatrolLogic.LOOKBACK_MS, limit = 50)
        }.getOrDefault(emptyList()).map { row ->
            PatrolFailedRunInput(
                runId = row.runId,
                error = row.error.orEmpty(),
                createdAtMs = row.createdAt,
            )
        }
    }
}
