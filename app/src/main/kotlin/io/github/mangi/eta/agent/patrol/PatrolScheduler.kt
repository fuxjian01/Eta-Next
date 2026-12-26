package io.github.mangi.eta.agent.patrol

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.datastore.SettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 主动巡检闹钟：与定时任务同一套 AlarmManager 做法（精确闹钟可用则精确、
 * 不可用降级非精确），独立 requestCode/action，不抢定时任务的主闹钟，
 * 不新增权限（SCHEDULE_EXACT_ALARM 已声明，巡检不主动索要）。
 *
 * [sync] 是唯一接线点：开关/间隔变更、每轮巡检结束、开机/覆盖安装后各调一次。
 * 开关关闭时取消闹钟；开启后下一次 = 最近巡检时间 + 间隔，
 * 从未巡检则从现在起算一个间隔（想立刻看结果用详情页「立即巡检一次」），
 * 已逾期（关机错过）则尽快补巡检一次。
 */
internal object PatrolScheduler {
    const val ACTION_PATROL_ALARM = "io.github.mangi.eta.action.PATROL_ALARM"
    private const val REQUEST_CODE = 20402
    private const val MIN_FUTURITY_MS = 5_000L
    private const val CATCH_UP_DELAY_MS = 60_000L

    suspend fun sync(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val settings = runCatching { SettingsDataStore.patrolSettings() }.getOrNull() ?: return
        val pendingIntent = buildPendingIntent(appContext)
        if (!settings.enabled) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        val baseMs = if (settings.lastPatrolAtMs > 0L) settings.lastPatrolAtMs else nowMs
        val dueMs = baseMs + settings.intervalMs
        val triggerAt = when {
            dueMs > nowMs + MIN_FUTURITY_MS -> dueMs
            settings.lastPatrolAtMs > 0L -> nowMs + CATCH_UP_DELAY_MS
            else -> nowMs + settings.intervalMs
        }
        val canExact = runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)
        try {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
            AndroidAgentLogger.debug {
                "Patrol alarm synced: exact=$canExact delta_ms=${triggerAt - nowMs}"
            }
        } catch (security: SecurityException) {
            AndroidAgentLogger.warn("Patrol exact alarm denied, falling back: type=${security.safeLogType()}")
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("Patrol alarm sync failed: type=${failure.safeLogType()}")
        }
    }

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, PatrolAlarmReceiver::class.java).apply {
            action = ACTION_PATROL_ALARM
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * 巡检闹钟与系统生命周期接收器（exported=false，与定时任务接收器同形态）。
 * 开机/覆盖安装/改时间后只重排闹钟，不在广播里直接巡检；
 * 闹钟到点才跑一轮巡检（Runner 内部会再排下一次）。
 */
internal class PatrolAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        val pending = goAsync()
        receiverScope.launch {
            try {
                when (action) {
                    PatrolScheduler.ACTION_PATROL_ALARM ->
                        PatrolRunner.runPatrol(appContext, manual = false)
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    -> PatrolScheduler.sync(appContext)
                }
            } catch (failure: Throwable) {
                AndroidAgentLogger.warn("Patrol receiver failed: type=${failure.safeLogType()}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
