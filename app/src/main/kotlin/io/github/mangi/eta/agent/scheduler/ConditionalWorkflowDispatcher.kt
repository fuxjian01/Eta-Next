package io.github.mangi.eta.agent.scheduler

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.ScheduledTaskTriggerKind
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 条件工作流事件分发：充电广播与通知监听的事件统一汇到这里，
 * 经 [ConditionalWorkflowEngine] 判定后走现有 [ScheduledTaskRunner.triggerEventRun] 执行。
 *
 * 防重复三层：同一通知指纹（key+postTime）只处理一次、每工作流冷却时间
 * （持久化到独立 prefs，进程重启不失效）、Runner 自身的单任务防重入。
 * 全部判定与触发在同一把锁内串行，避免并发事件双发。
 */
internal object ConditionalWorkflowDispatcher {
    private const val PREFS_NAME = "conditional_workflow_state"
    private const val KEY_LAST_FIRED_PREFIX = "last_fired_"
    private const val MAX_SEEN_NOTIFICATIONS = 256

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** 已处理通知指纹，插入序淘汰；只在 [mutex] 内访问。 */
    private val seenNotificationFingerprints = LinkedHashSet<String>()

    fun onChargingChanged(context: Context, connected: Boolean) {
        val event = if (connected) {
            ConditionalWorkflowEngine.Event.ChargingConnected
        } else {
            ConditionalWorkflowEngine.Event.ChargingDisconnected
        }
        dispatch(context.applicationContext, event, notificationFingerprint = null)
    }

    fun onDeviceEvent(
        context: Context,
        kind: ScheduledTaskTriggerKind,
        packageName: String? = null,
    ) {
        dispatch(
            context.applicationContext,
            ConditionalWorkflowEngine.Event.Device(kind, packageName),
            notificationFingerprint = null,
        )
    }

    fun onNotificationPosted(
        context: Context,
        packageName: String,
        title: String?,
        text: String?,
        subText: String?,
        notificationKey: String,
        postedAtMs: Long,
        isOngoing: Boolean,
        isGroupSummary: Boolean,
    ) {
        dispatch(
            context.applicationContext,
            ConditionalWorkflowEngine.Event.NotificationPosted(
                packageName = packageName,
                title = title,
                text = text,
                subText = subText,
                isOngoing = isOngoing,
                isGroupSummary = isGroupSummary,
            ),
            notificationFingerprint = "$notificationKey@$postedAtMs",
        )
    }

    private fun dispatch(
        appContext: Context,
        event: ConditionalWorkflowEngine.Event,
        notificationFingerprint: String?,
    ) {
        scope.launch {
            mutex.withLock {
                try {
                    if (notificationFingerprint != null) {
                        if (!seenNotificationFingerprints.add(notificationFingerprint)) return@withLock
                        while (seenNotificationFingerprints.size > MAX_SEEN_NOTIFICATIONS) {
                            seenNotificationFingerprints.remove(seenNotificationFingerprints.first())
                        }
                    }
                    val tasks = ScheduledTaskRepository.allTasks(appContext)
                        .filter { it.enabled && it.schedule.kind.isEventTrigger }
                    if (tasks.isEmpty()) return@withLock
                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val lastFired = tasks.associate { task ->
                        task.id to prefs.getLong(KEY_LAST_FIRED_PREFIX + task.id, 0L)
                    }.filterValues { it > 0L }
                    val nowMs = System.currentTimeMillis()
                    val firingIds = ConditionalWorkflowEngine.selectFiringTaskIds(
                        tasks = tasks,
                        event = event,
                        nowMs = nowMs,
                        lastFiredAtMsByTaskId = lastFired,
                        ownPackageName = appContext.packageName,
                    )
                    for (taskId in firingIds) {
                        // 先记冷却再启动：启动失败/已在运行也不排队重试，防事件风暴。
                        prefs.edit().putLong(KEY_LAST_FIRED_PREFIX + taskId, nowMs).apply()
                        ScheduledTaskRunner.triggerEventRun(appContext, taskId)
                    }
                } catch (failure: Throwable) {
                    AndroidAgentLogger.warn(
                        "Conditional workflow dispatch failed: type=${failure.safeLogType()}",
                    )
                }
            }
        }
    }
}
