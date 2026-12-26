package io.github.mangi.eta.agent.mcp.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity

/**
 * 本地 MCP 服务的独立前台宿主：常驻展示监听地址与「停止服务」入口，
 * 与一次性 Agent 对话和终端任务（[io.github.mangi.eta.agent.runtime.AgentExecutionService]）解耦，
 * 避免显示为“1 项任务正在运行”或在用户停止对话任务时误关 MCP 服务。
 */
internal class McpServerForegroundService : Service() {
    private var foregroundActive = false
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        instance = this
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.mcp_host_title),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        ensureForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ensureForeground()
        // 进程重启后系统拉起服务：设置仍启用但监听不在时自动恢复
        if (!NextMcpServerHost.status.value.running) {
            runCatching { NextMcpServerHost.applySettings(applicationContext) }
        }
        refreshOrStop()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        foregroundActive = false
        NextMcpServerHost.onForegroundDestroyed(applicationContext)
        super.onDestroy()
    }

    private fun ensureForeground() {
        if (foregroundActive) return
        try {
            // FOREGROUND_SERVICE_TYPE_SPECIAL_USE 为 API 34 引入；Android 13 用两参形态。
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(this, NextMcpServerHost.status.value),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(this, NextMcpServerHost.status.value),
                )
            }
            foregroundActive = true
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("MCP foreground service start failed: type=${failure.safeLogType()}")
            NextMcpServerHost.onForegroundRejected(applicationContext)
            stopSelf()
        }
    }

    private fun refreshOrStop() {
        val status = NextMcpServerHost.status.value
        if (!status.running) {
            if (foregroundActive) {
                foregroundActive = false
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            // 启动在 IO 线程：退出前台后若已有新的 startForegroundService，无条件 stopSelf 会让系统判定未及时 startForeground 而崩溃；
            // 按 startId 停止时有新启动就保留服务，由随后的 onStartCommand 重新进入前台
            stopSelf(lastStartId)
        } else if (foregroundActive) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(this, status))
        }
    }

    companion object {
        internal const val CHANNEL_ID = "next_mcp_server_foreground"
        internal const val NOTIFICATION_ID = 21_989
        private const val BRAND_COLOR = 0xFF4285F4.toInt()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: McpServerForegroundService? = null

        fun start(context: Context): Boolean = try {
            context.applicationContext.startForegroundService(
                Intent(context, McpServerForegroundService::class.java),
            )
            true
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("MCP foreground service rejected: type=${failure.safeLogType()}")
            false
        }

        fun refresh() {
            mainHandler.post { instance?.refreshOrStop() }
        }

        internal fun buildNotification(context: Context, status: NextMcpServerHost.Status): Notification {
            val port = status.port ?: McpServerHostSettingsRepository.settings.value.port
            val endpointUrl = status.lanAddresses.firstOrNull()
                ?.let { "http://$it:$port/mcp" }
                ?: "http://127.0.0.1:$port/mcp"
            // 不新增 MainActivity 路由：点通知回到 Next 主界面，用户经 设置→MCP 进入服务页
            val openIntent = Intent(context, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            val openPending = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val stopPending = PendingIntent.getBroadcast(
                context,
                NOTIFICATION_ID,
                Intent(context, McpServerActionReceiver::class.java).setAction(NextMcpServerHost.ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(BRAND_COLOR)
                .setContentTitle(context.getString(R.string.mcp_host_fg_title))
                .setContentText(endpointUrl)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(
                    Notification.Action.Builder(
                        null,
                        context.getString(R.string.mcp_host_action_stop),
                        stopPending,
                    ).build(),
                )
                .build()
        }
    }
}
