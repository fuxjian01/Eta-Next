package io.github.mangi.eta.agent.runtime

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.AgentOverlayVisibilityPolicy
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity
import java.util.concurrent.atomic.AtomicLong

/** 只在用户任务存活期间持有前台执行生命周期；进程被系统停止后不重放任务。 */
internal class AgentExecutionService : Service() {
    private val stopQueue = ExecutionStopQueue { failure ->
        AndroidAgentLogger.warn("Execution task stop failed: type=${failure.safeLogType()}")
    }
    private val owner = ownerSequence.incrementAndGet()
    private var foregroundActive = false
    /** 上一条已发布通知是否申请了 promoted 提升；降级时需先摘除再重发，见 refreshNotification。 */
    private var lastNotificationPromoted = false
    private var lastKnownUseLiveUpdate: Boolean? = null
    private var overlaySettingsListenerCleanup: (() -> Unit)? = null
    private var lastStartId: Int = -1
    @Volatile private var startRejected = false

    /**
     * 系统「锁屏显示敏感内容」默认允许，VISIBILITY_PRIVATE 只在用户主动关闭时才生效；
     * 任务原文可能很私密，因此息屏或锁定期间主动改发脱敏内容。
     * 息屏时键盘锁可能延迟上锁，故 SCREEN_OFF 即视为锁定，直到 USER_PRESENT 或亮屏且未上锁。
     */
    private var lockScreenRedacted = false
    private val lockStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> updateLockScreenRedaction(true)
                Intent.ACTION_USER_PRESENT -> updateLockScreenRedaction(false)
                Intent.ACTION_SCREEN_ON -> updateLockScreenRedaction(isKeyguardLocked())
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        leases.attachOwner(owner)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.execution_channel), NotificationManager.IMPORTANCE_LOW),
        )
        lockScreenRedacted = !getSystemService(PowerManager::class.java).isInteractive || isKeyguardLocked()
        ContextCompat.registerReceiver(
            this,
            lockStateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // 胶囊 ↔ 流体云切换立即作用到正在跑的任务：不依赖运行时 publish，
        // 切回胶囊当场撤销已发布的实时通知，切到流体云当场提升。
        lastKnownUseLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate
        overlaySettingsListenerCleanup = OverlaySettingsStore.addListener {
            mainHandler.post {
                val useLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate
                if (useLiveUpdate != lastKnownUseLiveUpdate) {
                    lastKnownUseLiveUpdate = useLiveUpdate
                    if (foregroundActive) refreshNotification()
                }
            }
        }
        ensureForeground()
    }

    private fun isKeyguardLocked(): Boolean = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun updateLockScreenRedaction(redacted: Boolean) {
        if (lockScreenRedacted == redacted) return
        lockScreenRedacted = redacted
        if (foregroundActive) refreshNotification()
    }

    /** FOREGROUND_SERVICE_TYPE_SPECIAL_USE 为 API 34 引入；Android 13 用两参形态。 */
    private fun startForegroundCompat(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureForeground(force: Boolean = false) {
        if (startRejected) return
        if (!force && foregroundActive) return
        leases.attachOwner(owner)
        try {
            startForegroundCompat(notification())
            foregroundActive = true
        } catch (failure: RuntimeException) {
            startRejected = true
            AndroidAgentLogger.warn("Execution service foreground failed: type=${failure.safeLogType()}")
            stopTasks(startFailed = true)
            if (lastStartId != -1) {
                stopSelfResult(lastStartId)
            } else {
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ensureForeground(force = true)
        if (intent?.action == ACTION_STOP) {
            stopTasks()
        } else {
            refreshNotification()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        overlaySettingsListenerCleanup?.invoke()
        overlaySettingsListenerCleanup = null
        // 任务结束/服务销毁时明确摘除前台通知，已提升的流体云一并取消。
        if (foregroundActive) {
            foregroundActive = false
            lastNotificationPromoted = false
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        unregisterReceiver(lockStateReceiver)
        // 销毁时同样收回本服务拥有的任务。回收在独立有界工作线程上完成，不阻塞 Main。
        stopQueue.close(leases.drainOwner(owner))
        super.onDestroy()
    }

    private fun stopTasks(startFailed: Boolean = false) {
        val callbacks = leases.drain(startFailed)
        stopQueue.submit(callbacks) {
            mainHandler.post { if (instance === this) refreshNotification() }
        }
    }

    private fun refreshNotification() {
        if (leases.closeOwnerIfIdle(owner)) {
            val stopped = if (lastStartId != -1) {
                stopSelfResult(lastStartId)
            } else {
                stopSelf()
                true
            }
            if (stopped) {
                foregroundActive = false
                lastNotificationPromoted = false
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else if (foregroundActive) {
                // 服务没停成（有更新的 startId）也不能留着旧的实时通知：
                // 按当前状态重发，任务已结束时新通知不再 promoted/带计时。
                postNotification()
            }
        } else if (foregroundActive) {
            postNotification()
        }
    }

    private fun postNotification() {
        val wasPromoted = lastNotificationPromoted
        val next = notification()
        if (wasPromoted && !lastNotificationPromoted) {
            // 从流体云降级（切回胶囊/GUI 接管/任务结束）：先摘除旧前台通知
            // 再以普通通知重新进入前台，逼系统撤下已显示的流体云；仅同 ID
            // 覆盖更新在 ColorOS 上可能残留顶部黑胶囊。
            stopForeground(STOP_FOREGROUND_REMOVE)
            try {
                startForegroundCompat(next)
            } catch (failure: RuntimeException) {
                AndroidAgentLogger.warn("Execution service re-foreground failed: type=${failure.safeLogType()}")
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, next)
            }
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, next)
        }
    }

    private fun notification(): Notification {
        val status = runStatus
        val conversationIdSnapshot = currentConversationId
        val archivedSourceSnapshot = currentArchivedSource
        val archivedKeySnapshot = currentArchivedKey
        val startedAtSnapshot = currentStartedAtEpochMs

        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply {
                when {
                    conversationIdSnapshot.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_CONVERSATION_ID
                        putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationIdSnapshot)
                    }
                    archivedSourceSnapshot.isNotBlank() && archivedKeySnapshot.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
                        putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, archivedSourceSnapshot)
                        putExtra(MainActivity.EXTRA_CONVERSATION_KEY, archivedKeySnapshot)
                    }
                }
            }
        val open = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AgentExecutionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val taskCount = if (activeRunCount > 0) activeRunCount else leases.count()
        val content = ExecutionNotificationContent.of(resources, status, taskCount, currentTaskTitle, backgroundCommandLabels)
        val tap = if (content.kind == ExecutionNotificationContent.Kind.BACKGROUND_COMMANDS) {
            PendingIntent.getActivity(
                this, 2,
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_OPEN_TERMINAL)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            open
        }
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(if (lockScreenRedacted) content.publicTitle else content.title)
            .setContentText(if (lockScreenRedacted) content.publicText else content.text)
            .setContentIntent(tap)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

        val publicBuilder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(content.publicTitle)
            .setContentText(content.publicText)
            .setOngoing(true)

        // 样式只由策略决定：胶囊模式（默认）绝不 promoted、绝不带计时器。
        // ongoing + chronometer 会被 ColorOS 启发式提升为流体云实时活动，
        // 与是否申请 promoted、系统特殊权限开关无关，故计时器与提升绑定。
        val style = AgentOverlayVisibilityPolicy.executionNotificationStyle(
            useLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate,
            suppressLiveUpdate = suppressLiveUpdate,
            hasLiveChipText = content.chipText != null,
            supportsPromotedOngoing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA,
        )
        lastNotificationPromoted = style.requestPromotedOngoing

        when (content.kind) {
            ExecutionNotificationContent.Kind.AGENT_RUN -> {
                builder
                    .addAction(0, getString(R.string.execution_action_open), open)
                    .addAction(0, getString(R.string.execution_action_stop), stop)
                if (style.showChronometer && startedAtSnapshot > 0L) {
                    builder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
                    publicBuilder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
                } else {
                    builder.setShowWhen(false).setUsesChronometer(false)
                    publicBuilder.setShowWhen(false).setUsesChronometer(false)
                }
            }
            ExecutionNotificationContent.Kind.BACKGROUND_COMMANDS -> builder
                .addAction(0, getString(R.string.execution_action_open), tap)
                .addAction(0, getString(R.string.execution_action_stop), stop)
            ExecutionNotificationContent.Kind.TASKS -> builder.addAction(0, getString(R.string.execution_stop), stop)
        }

        // 只有策略判定可提升时才申请 Live Update 并带胶囊短文本；其余情况
        // 显式写 promoted=false，不依赖调用方传 suppress（防竞态/漏传），
        // 只保留普通前台通知，进度走自有胶囊。
        // 不设置 Style：标准模板满足提升条件，标题、正文、胶囊与计时器由各 ROM 按字段自行取用。
        val chipText = content.chipText
        if (style.requestPromotedOngoing && chipText != null) {
            builder.setShortCriticalText(chipText).setRequestPromotedOngoing(true)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.setRequestPromotedOngoing(false)
        }
        return builder.setPublicVersion(publicBuilder.build()).build()
    }

    companion object {
        private const val CHANNEL = "eta_execution"
        private const val NOTIFICATION_ID = 1107
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_USER_EXECUTION"
        private const val BRAND_COLOR = 0xFF4285F4.toInt()
        private val leases = ExecutionLeaseRegistry()
        private val ownerSequence = AtomicLong()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: AgentExecutionService? = null
        private var runStatus: AgentOverlayStatus? = null
        private var activeRunCount = 0
        private var currentConversationId: String = ""
        private var currentArchivedSource: String = ""
        private var currentArchivedKey: String = ""
        private var currentStartedAtEpochMs: Long = 0L
        private var currentTaskTitle: String = ""
        private var backgroundCommandLabels: List<String> = emptyList()
        private var suppressLiveUpdate: Boolean = false
        private var publishedSignature: String? = null

        /**
         * Agent run 的当前状态，供通知与状态栏胶囊展示；null 表示没有 Agent run 在跑。
         * 只在离散展示字段变化时刷新通知，避免流式事件把通知更新频率推到系统限流。
         */
        fun updateRunStatus(
            context: Context,
            status: AgentOverlayStatus?,
            activeRunCount: Int,
            conversationId: String = "",
            archivedSource: String = "",
            archivedKey: String = "",
            startedAtEpochMs: Long = 0L,
            taskTitle: String = "",
            suppressLiveUpdate: Boolean = false,
        ) {
            mainHandler.post {
                runStatus = status
                this.activeRunCount = activeRunCount
                currentConversationId = conversationId
                currentArchivedSource = archivedSource
                currentArchivedKey = archivedKey
                currentStartedAtEpochMs = startedAtEpochMs
                currentTaskTitle = taskTitle
                this.suppressLiveUpdate = suppressLiveUpdate
                val count = if (activeRunCount > 0) activeRunCount else leases.count()
                val content = ExecutionNotificationContent.of(context.resources, status, count, taskTitle, backgroundCommandLabels)
                // 设置切换（胶囊 ↔ 流体云）也必须刷新通知，不能被签名去重吞掉。
                val useLiveUpdate = OverlaySettingsStore.current(context).useLiveUpdate
                val signature = listOf(
                    content, conversationId, archivedSource, archivedKey, startedAtEpochMs,
                    suppressLiveUpdate, useLiveUpdate,
                ).joinToString("|")
                if (signature == publishedSignature) return@post
                publishedSignature = signature
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
        }

        /** 后台命令的说明（无说明时为命令本身），按启动时间倒序；仅在没有 Agent run 时展示。 */
        fun updateBackgroundCommands(labels: List<String>) {
            mainHandler.post {
                if (labels == backgroundCommandLabels) return@post
                backgroundCommandLabels = labels
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
        }

        /** 必须从有效的用户入口取得引用，再创建会话或子进程；失败时调用方不启动任务。 */
        fun acquire(
            context: Context,
            id: String,
            allowBoundFallback: Boolean = false,
            onStop: () -> Unit,
        ): Boolean {
            if (instance?.startRejected == true) return false
            if (!leases.acquire(id, allowBoundFallback, onStop)) return true
            return try {
                context.applicationContext.startForegroundService(Intent(context, AgentExecutionService::class.java))
                true
            } catch (failure: RuntimeException) {
                leases.release(id)
                AndroidAgentLogger.warn("Execution service start rejected: type=${failure.safeLogType()}")
                false
            }
        }

        fun release(id: String) {
            leases.release(id)
            mainHandler.post { instance?.refreshNotification() }
        }
    }
}
