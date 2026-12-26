package io.github.mangi.eta.agent.scheduler

import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskSchedule
import io.github.mangi.eta.data.model.ScheduledTaskTriggerKind
import java.time.ZoneId

/**
 * 条件工作流触发判定（纯逻辑，无 Android 依赖，可单测）。
 *
 * 到点型工作流不经这里——它就是普通 DAILY 定时任务，走现有闹钟链路。
 * 这里只判定事件型：开始/断开充电、指定通知（包名/关键词匹配），
 * 并统一处理开关、安静时段、冷却防重复与自家通知防回环。
 */
internal object ConditionalWorkflowEngine {

    sealed interface Event {
        data object ChargingConnected : Event
        data object ChargingDisconnected : Event

        /** 通用设备事件：kind 与任务触发类型同名匹配；APP_OPENED 带前台包名。 */
        data class Device(
            val kind: ScheduledTaskTriggerKind,
            val packageName: String? = null,
        ) : Event

        data class NotificationPosted(
            val packageName: String,
            val title: String?,
            val text: String?,
            val subText: String?,
            /** 常驻通知（音乐/下载进度等）不触发。 */
            val isOngoing: Boolean = false,
            /** 通知组摘要不触发，避免与组内单条重复。 */
            val isGroupSummary: Boolean = false,
        ) : Event
    }

    enum class SkipReason {
        DISABLED,
        NOT_EVENT_TASK,
        KIND_MISMATCH,
        PACKAGE_MISMATCH,
        KEYWORD_MISMATCH,
        EMPTY_NOTIFICATION_TARGET,
        SELF_NOTIFICATION,
        ONGOING_OR_SUMMARY,
        QUIET_HOURS,
        COOLDOWN,
    }

    sealed interface Decision {
        data object Fire : Decision
        data class Skip(val reason: SkipReason) : Decision
    }

    /**
     * @param lastFiredAtMs 该工作流上次事件触发时间（分发器持久化），null 表示从未触发。
     * @param ownPackageName 本应用包名，其通知永不触发，防止结果通知回环自激。
     */
    fun evaluate(
        task: ScheduledTask,
        event: Event,
        nowMs: Long,
        lastFiredAtMs: Long?,
        ownPackageName: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Decision {
        if (!task.enabled) return Decision.Skip(SkipReason.DISABLED)
        val kind = task.schedule.kind
        if (!kind.isEventTrigger) return Decision.Skip(SkipReason.NOT_EVENT_TASK)

        val kindMatches = when (event) {
            Event.ChargingConnected -> kind == ScheduledTaskTriggerKind.CHARGING_CONNECTED
            Event.ChargingDisconnected -> kind == ScheduledTaskTriggerKind.CHARGING_DISCONNECTED
            is Event.NotificationPosted -> kind == ScheduledTaskTriggerKind.NOTIFICATION
            is Event.Device -> kind == event.kind
        }
        if (!kindMatches) return Decision.Skip(SkipReason.KIND_MISMATCH)

        if (event is Event.Device && event.kind == ScheduledTaskTriggerKind.APP_OPENED) {
            val target = task.schedule.notificationPackage.trim()
            if (target.isEmpty()) return Decision.Skip(SkipReason.EMPTY_NOTIFICATION_TARGET)
            if (event.packageName == ownPackageName) return Decision.Skip(SkipReason.SELF_NOTIFICATION)
            if (event.packageName != target) return Decision.Skip(SkipReason.PACKAGE_MISMATCH)
        }

        if (event is Event.NotificationPosted) {
            matchNotification(task.schedule, event, ownPackageName)?.let { return Decision.Skip(it) }
        }

        if (ScheduledTaskScheduleCalculator.isInQuietHours(nowMs, task.quietHours, zone)) {
            return Decision.Skip(SkipReason.QUIET_HOURS)
        }

        val cooldownMs = task.schedule.cooldownMinutes
            .coerceIn(ScheduledTaskSchedule.MIN_COOLDOWN_MINUTES, ScheduledTaskSchedule.MAX_COOLDOWN_MINUTES) *
            60_000L
        if (lastFiredAtMs != null && nowMs - lastFiredAtMs < cooldownMs) {
            return Decision.Skip(SkipReason.COOLDOWN)
        }
        return Decision.Fire
    }

    /** 从全部任务中挑出本次事件应触发的工作流 ID（保持传入顺序）。 */
    fun selectFiringTaskIds(
        tasks: List<ScheduledTask>,
        event: Event,
        nowMs: Long,
        lastFiredAtMsByTaskId: Map<String, Long>,
        ownPackageName: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<String> = tasks.filter { task ->
        evaluate(task, event, nowMs, lastFiredAtMsByTaskId[task.id], ownPackageName, zone) == Decision.Fire
    }.map { it.id }

    private fun matchNotification(
        schedule: ScheduledTaskSchedule,
        event: Event.NotificationPosted,
        ownPackageName: String,
    ): SkipReason? {
        if (event.packageName == ownPackageName) return SkipReason.SELF_NOTIFICATION
        if (event.isOngoing || event.isGroupSummary) return SkipReason.ONGOING_OR_SUMMARY
        val targetPackage = schedule.notificationPackage.trim()
        val keyword = schedule.notificationKeyword.trim()
        if (targetPackage.isEmpty() && keyword.isEmpty()) return SkipReason.EMPTY_NOTIFICATION_TARGET
        if (targetPackage.isNotEmpty() && event.packageName != targetPackage) {
            return SkipReason.PACKAGE_MISMATCH
        }
        if (keyword.isNotEmpty()) {
            val haystack = listOfNotNull(event.title, event.text, event.subText).joinToString("\n")
            if (!haystack.contains(keyword, ignoreCase = true)) return SkipReason.KEYWORD_MISMATCH
        }
        return null
    }
}
