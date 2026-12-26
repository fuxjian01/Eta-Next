package io.github.mangi.eta

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import io.github.mangi.eta.agent.armor.ArmorConfig
import io.github.mangi.eta.agent.armor.ArmorDiagnostics
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.ui.theme.BubbleStyleStore
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.BuildWorkCleanup
import io.github.mangi.eta.core.CrashReportStore
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 模块 UI 进程的 Application。
 *
 * 在进程启动时注册 [XposedServiceHelper] 监听器，框架会通过 XposedProvider 推送 binder，
 * 随后 UI 即可拿到 [XposedService] 写入 RemotePreferences，跨进程同步到各 hook 进程。
 */
class EtaApp : Application(), XposedServiceHelper.OnServiceListener {

    /** 仅主进程创建；`:voice` / `:recognition` 等辅助进程保持为 null。 */
    internal var container: AppContainer? = null
        private set

    interface ServiceStateListener {
        fun onServiceStateChanged(service: XposedService?)
    }

    override fun onCreate() {
        super.onCreate()
        AppStrings.init(this)
        CrashReportStore.install(this)
        Prefs.initLocal(this)
        OverlaySettingsStore.init(this)
        BubbleStyleStore.init(this)
        ArmorConfig.init(this)
        ArmorDiagnostics.init(File(filesDir, "armor"))
        if (!AppProcessPolicy.shouldInitializeFullRuntime(Application.getProcessName(), packageName)) {
            return
        }
        CrashReportStore.checkSystemExitCrash(this)
        // 启动清上次构建残留（buildwork 等），后台删不阻塞启动。
        BuildWorkCleanup.cleanupAsync()
        ensureDefaultLauncherAlias()
        runCatching { com.yunx.app.YunxInit.init(this) }
        container = AppContainer(this).also(AppContainer::initialize)
        XposedServiceHelper.registerListener(this)
    }

    /**
     * 2.0.2 删预设图标 alias 后，保证默认入口始终启用：
     * 旧版选过预设图标的用户默认 alias 可能被禁用，更新后桌面会找不到 Next。
     */
    private fun ensureDefaultLauncherAlias() {
        runCatching {
            val component = android.content.ComponentName(
                this, "io.github.mangi.eta.ui.LauncherIconDefault",
            )
            if (packageManager.getComponentEnabledSetting(component) !=
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            ) {
                packageManager.setComponentEnabledSetting(
                    component,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP,
                )
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            BrowserSessionRegistry.releaseIdlePages()
            io.github.mangi.eta.agent.model.provider.AgentHttpClient.evictIdleConnections()
        }
    }

    override fun onServiceBind(service: XposedService) {
        serviceInstance = service
        Prefs.reconcileAgentPreferences(service)
        dispatch(service)
    }

    override fun onServiceDied(service: XposedService) {
        // 只有当前持有的 service 死亡时才清空并派发 null；
        // 多 framework 场景下死掉的可能是已被替换的旧实例，无需影响 UI。
        if (serviceInstance === service) {
            serviceInstance = null
            dispatch(null)
        }
    }

    companion object {
        @Volatile
        var serviceInstance: XposedService? = null
            private set

        private val listeners = CopyOnWriteArraySet<ServiceStateListener>()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun addServiceStateListener(listener: ServiceStateListener, notifyImmediately: Boolean) {
            listeners.add(listener)
            if (notifyImmediately) {
                dispatchTo(listener, serviceInstance)
            }
        }

        fun removeServiceStateListener(listener: ServiceStateListener) {
            listeners.remove(listener)
        }

        private fun dispatch(service: XposedService?) {
            listeners.forEach { dispatchTo(it, service) }
        }

        private fun dispatchTo(listener: ServiceStateListener, service: XposedService?) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                listener.onServiceStateChanged(service)
            } else {
                mainHandler.post {
                    if (listeners.contains(listener)) {
                        listener.onServiceStateChanged(service)
                    }
                }
            }
        }
    }
}
