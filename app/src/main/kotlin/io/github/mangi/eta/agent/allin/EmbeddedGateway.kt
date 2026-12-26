package io.github.mangi.eta.agent.allin

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import com.gaeul.allin.GatewayService
import com.gaeul.allin.MainActivity as AllInMainActivity
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.repository.ProviderRepository
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * All-in 网关内嵌接线（1.5.2，用户批准处理上游源码）。
 * 上游 All-in（MIT，见 assets/licenses/allin-MIT.txt）源码并入同进程，
 * 已打三补丁：包名通用化、删自更新、删保活体系。
 * 网关默认打开、随 Next 自启（用户拍板）；开关与上游面板共用
 * magpie_prefs/gateway_enabled，默认 true。
 */
object EmbeddedGateway {
    private const val PREFS = "magpie_prefs"
    private const val KEY_ENABLED = "gateway_enabled"
    private const val KEY_NOTIFICATION = "gateway_notification_enabled"
    const val DEFAULT_PORT = 3425

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) start(context) else stop(context)
    }

    fun isNotificationEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIFICATION, true)

    /**
     * 运行通知开关：关后网关照常运行，仅隐藏常驻通知。
     * 1.5.6 改原地生效——只发启动意图让服务 applyNotificationVisibility，
     * 不再 stop+start 重启（重启竞态会把网关杀掉且状态不联动）。
     */
    fun setNotificationEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NOTIFICATION, value).apply()
        if (isEnabled(context)) start(context)
    }

    fun isRunning(): Boolean = GatewayService.isRunning()

    fun port(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt("gateway_port", DEFAULT_PORT)

    /**
     * 修改监听端口并真生效（1.7.7 用户反馈固定 3426 改不了）：
     * Next 设置页此前只有只读显示、无改端口入口。现校验范围与占用，
     * 写 magpie_prefs/gateway_port（与面板共用同一键），重启网关换绑，
     * 并同步已导入的 All-in 供应商地址端口。返回人话结果，null=成功。
     */
    fun setPort(context: Context, newPort: Int): String? {
        if (newPort !in 1024..65535) return "端口必须在 1024–65535 之间"
        val old = port(context)
        if (newPort == old && isRunning()) return null
        if (newPort != old) {
            val occupied = try {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", newPort), 220); true }
            } catch (_: Throwable) { false }
            if (occupied) return "端口 $newPort 已被其他程序占用，请换一个"
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt("gateway_port", newPort).commit()
        // 同步已导入供应商地址端口，避免改完 Next 还连旧端口
        try {
            runBlocking(Dispatchers.IO) {
                ProviderRepository.init(context.applicationContext)
                (ProviderRepository.providerById("allin-gateway") as? OpenAiCompatibleProviderSetting)?.let { p ->
                    val updated = p.baseUrl.replace(Regex(":(\\d+)(/|$)"), ":$newPort$2")
                    if (updated != p.baseUrl) ProviderRepository.updateProvider(p.copy(baseUrl = updated))
                }
            }
        } catch (_: Throwable) { }
        if (isEnabled(context)) {
            stop(context)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ start(context) }, 900)
        }
        return null
    }

    /**
     * 随 Next 自启/手动开启，失败不崩宿主。
     * 1.5.7：通知关或服务已存活时改普通 startService——此前 MainActivity.onStart
     * 每次都 startForegroundService 拉起已摘通知的服务，onStartCommand 不再入前台，
     * 系统超时抛 ForegroundServiceDidNotStartInTimeException 崩溃。
     * 仅通知开且服务未存活时用 startForegroundService 并带标记，
     * 服务端 onStartCommand 无条件入前台（通知关随即摘掉）满足义务。
     */
    fun start(context: Context): Boolean {
        if (!isEnabled(context)) return false
        val plain = !isNotificationEnabled(context) || GatewayService.isAlive()
        return try {
            if (plain) {
                context.startService(
                    Intent(context, GatewayService::class.java)
                        .putExtra(GatewayService.EXTRA_MANUAL_START, true),
                )
            } else {
                context.startForegroundService(
                    Intent(context, GatewayService::class.java)
                        .putExtra(GatewayService.EXTRA_MANUAL_START, true)
                        .putExtra(GatewayService.EXTRA_FOREGROUND_START, true),
                )
            }
            true
        } catch (t: Throwable) {
            try {
                if (plain) {
                    // 后台普通启动被拦时退 FGS，服务端入前台后按通知开关摘通知，不崩。
                    context.startForegroundService(
                        Intent(context, GatewayService::class.java)
                            .putExtra(GatewayService.EXTRA_MANUAL_START, true)
                            .putExtra(GatewayService.EXTRA_FOREGROUND_START, true),
                    )
                } else {
                    context.startService(
                        Intent(context, GatewayService::class.java)
                            .putExtra(GatewayService.EXTRA_MANUAL_START, true),
                    )
                }
                true
            } catch (ignored: Throwable) {
                false
            }
        }
    }

    fun stop(context: Context) {
        try {
            if (GatewayService.isAlive()) {
                // 发普通停止意图排队送达，不用 stopService 抢在待送达的
                // startForegroundService 前销毁服务（同类超时崩溃）。
                context.startService(
                    Intent(context, GatewayService::class.java)
                        .putExtra(GatewayService.EXTRA_STOP_REQUEST, true),
                )
            } else {
                context.stopService(Intent(context, GatewayService::class.java))
            }
        } catch (ignored: Throwable) {
            try {
                context.stopService(Intent(context, GatewayService::class.java))
            } catch (ignored2: Throwable) {
            }
        }
    }

    /** 打开 All-in 面板（额度总览一键查积分、每日签到一键做任务领积分、添加各供应商账号都在面板内）。 */
    /**
     * 一键导入 Next（1.5.3）：面板「快速连接 Next」把 Base URL/API Key/推荐模型
     * 直接写入 Next 供应商（固定 id，重复导入更新不新增）。在桥线程同步执行。
     * 返回给面板的人话结果。
     */
    fun importToNext(context: Context, baseUrl: String, apiKey: String, modelId: String): String {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return "服务地址暂不可用，请先启动网关"
        return try {
            runBlocking(Dispatchers.IO) {
                ProviderRepository.init(context.applicationContext)
                val id = "allin-gateway"
                val existing = ProviderRepository.providerById(id)
                val models = if (modelId.isNotBlank() && modelId != "(暂无可用模型)") {
                    listOf(
                        Model(
                            id = existing?.models?.firstOrNull { it.modelId == modelId }?.id
                                ?: UUID.randomUUID().toString(),
                            modelId = modelId,
                            displayName = modelId,
                            isEnabled = true,
                            toolCall = true,
                        ),
                    )
                } else {
                    existing?.models ?: emptyList()
                }
                val provider = OpenAiCompatibleProviderSetting(
                    id = id,
                    name = "All-in 网关",
                    baseUrl = base,
                    apiKey = apiKey.trim(),
                    isEnabled = true,
                    sortOrder = existing?.sortOrder ?: 0,
                    models = models,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                )
                if (existing == null) {
                    ProviderRepository.addProvider(provider)
                } else {
                    ProviderRepository.updateProvider(provider)
                    ProviderRepository.replaceModels(id, models)
                }
            }
            if (modelId.isNotBlank() && modelId != "(暂无可用模型)") {
                "已导入 Next 供应商「All-in 网关」，模型 $modelId 已启用"
            } else {
                "已导入 Next 供应商「All-in 网关」，请在模型供应商页刷新模型列表"
            }
        } catch (t: Throwable) {
            "导入失败：${t.message ?: "未知错误"}，可复制后手动添加"
        }
    }

    fun openPanel(context: Context) {
        // 1.5.3：面板从右侧平滑滑入（380ms 减速），避免默认转场闪一下/掉帧
        val intent = Intent(context, AllInMainActivity::class.java)
        val options = ActivityOptions.makeCustomAnimation(
            context,
            io.github.mangi.eta.R.anim.next_slide_in_right,
            io.github.mangi.eta.R.anim.next_slide_out_left,
        )
        if (context is Activity) {
            context.startActivity(intent, options.toBundle())
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent, options.toBundle())
        }
    }
}
