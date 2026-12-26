package io.github.mangi.eta.hook.launcher

import android.content.pm.ApplicationInfo
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.content.res.Resources
import android.util.Base64
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.ModuleConfig
import io.github.mangi.eta.core.ModuleLogger
import io.github.mangi.eta.hook.support.HookInstallation
import io.github.mangi.eta.hook.support.HookRegistrar
import io.github.libxposed.api.XposedModule

/**
 * 换个样子 root 真换主图标（2.0.2）：在桌面进程里只拦截 Next 自己的
 * LauncherActivityInfo.getIcon/getLabel 与 ApplicationInfo.loadIcon/loadLabel，
 * 返回用户相册选图与任意名字；其他应用图标一律原样放行，不改桌面数据库，
 * 桌面更新/清数据不影响，关掉开关或恢复默认即回原图标原名。
 * 配置经 LSPosed remote preferences 下发（开关/名字/PNG base64），
 * 需用户在 LSPosed 里把系统桌面勾进 Next 模块作用域。
 */
internal object LauncherIconHooks {
    @Volatile private var cachedB64Hash: Int = 0
    @Volatile private var cachedDrawable: Drawable? = null

    private fun customDrawable(): Drawable? {
        if (!Prefs.launcherIconEnabled()) return null
        val b64 = Prefs.launcherIconPngBase64()
        if (b64.isBlank()) return null
        val hash = b64.hashCode()
        cachedDrawable?.takeIf { cachedB64Hash == hash }?.let { return it }
        val bitmap = runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull() ?: return null
        val drawable = BitmapDrawable(Resources.getSystem(), bitmap)
        cachedB64Hash = hash
        cachedDrawable = drawable
        return drawable
    }

    private fun customLabel(): String? =
        if (Prefs.launcherIconEnabled()) Prefs.launcherIconName().takeIf { it.isNotBlank() } else null

    fun install(module: XposedModule, logger: ModuleLogger): HookInstallation {
        val hooks = HookRegistrar(module, logger, "LauncherIcon")
        return hooks.install {
            runCatching {
                val getIcon = LauncherActivityInfo::class.java
                    .getMethod("getIcon", Int::class.javaPrimitiveType)
                intercept("launcher-icon.get-icon", getIcon, "LauncherActivityInfo.getIcon") { chain ->
                    val info = chain.getThisObject() as? LauncherActivityInfo
                    if (info?.componentName?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customDrawable()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.get-icon", "LauncherActivityInfo.getIcon", "未找到 getIcon") }
            runCatching {
                val getLabel = LauncherActivityInfo::class.java.getMethod("getLabel")
                intercept("launcher-icon.get-label", getLabel, "LauncherActivityInfo.getLabel") { chain ->
                    val info = chain.getThisObject() as? LauncherActivityInfo
                    if (info?.componentName?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customLabel()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.get-label", "LauncherActivityInfo.getLabel", "未找到 getLabel") }
            runCatching {
                val loadIcon = ApplicationInfo::class.java
                    .getMethod("loadIcon", android.content.pm.PackageManager::class.java)
                intercept("launcher-icon.load-icon", loadIcon, "ApplicationInfo.loadIcon") { chain ->
                    val info = chain.getThisObject() as? ApplicationInfo
                    if (info?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customDrawable()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.load-icon", "ApplicationInfo.loadIcon", "未找到 loadIcon") }
            runCatching {
                val loadLabel = ApplicationInfo::class.java
                    .getMethod("loadLabel", android.content.pm.PackageManager::class.java)
                intercept("launcher-icon.load-label", loadLabel, "ApplicationInfo.loadLabel") { chain ->
                    val info = chain.getThisObject() as? ApplicationInfo
                    if (info?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customLabel()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.load-label", "ApplicationInfo.loadLabel", "未找到 loadLabel") }

            // ColorOS 桌面实际取图标/名字还可能走 ResolveInfo/ActivityInfo/PackageManager，
            // 2.0.5 全覆盖（真机反馈只 hook LauncherActivityInfo 未生效）。
            runCatching {
                val m = ResolveInfo::class.java.getMethod("loadIcon", PackageManager::class.java)
                intercept("launcher-icon.resolve-icon", m, "ResolveInfo.loadIcon") { chain ->
                    val info = chain.getThisObject() as? ResolveInfo
                    if (info?.activityInfo?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE ||
                        info?.resolvePackageName == ModuleConfig.CURRENT_ETA_PACKAGE
                    ) customDrawable()?.let { return@intercept it }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.resolve-icon", "ResolveInfo.loadIcon", "未找到") }
            runCatching {
                val m = ResolveInfo::class.java.getMethod("loadLabel", PackageManager::class.java)
                intercept("launcher-icon.resolve-label", m, "ResolveInfo.loadLabel") { chain ->
                    val info = chain.getThisObject() as? ResolveInfo
                    if (info?.activityInfo?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE ||
                        info?.resolvePackageName == ModuleConfig.CURRENT_ETA_PACKAGE
                    ) customLabel()?.let { return@intercept it }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.resolve-label", "ResolveInfo.loadLabel", "未找到") }
            runCatching {
                val m = ActivityInfo::class.java.getMethod("loadIcon", PackageManager::class.java)
                intercept("launcher-icon.activity-icon", m, "ActivityInfo.loadIcon") { chain ->
                    val info = chain.getThisObject() as? ActivityInfo
                    if (info?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customDrawable()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.activity-icon", "ActivityInfo.loadIcon", "未找到") }
            runCatching {
                val m = ActivityInfo::class.java.getMethod("loadLabel", PackageManager::class.java)
                intercept("launcher-icon.activity-label", m, "ActivityInfo.loadLabel") { chain ->
                    val info = chain.getThisObject() as? ActivityInfo
                    if (info?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customLabel()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.activity-label", "ActivityInfo.loadLabel", "未找到") }
            // PackageManager 具体实现类（ApplicationPackageManager）方法
            runCatching {
                val pmClass = Class.forName("android.app.ApplicationPackageManager")
                val m = pmClass.getMethod("getApplicationIcon", String::class.java)
                intercept("launcher-icon.pm-app-icon", m, "PackageManager.getApplicationIcon") { chain ->
                    if (chain.getArg(0) == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customDrawable()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.pm-app-icon", "getApplicationIcon", "未找到") }
            runCatching {
                val pmClass = Class.forName("android.app.ApplicationPackageManager")
                val m = pmClass.getMethod("getActivityIcon", ComponentName::class.java)
                intercept("launcher-icon.pm-activity-icon", m, "PackageManager.getActivityIcon") { chain ->
                    val comp = chain.getArg(0) as? ComponentName
                    if (comp?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customDrawable()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.pm-activity-icon", "getActivityIcon", "未找到") }
            runCatching {
                val m = LauncherActivityInfo::class.java.getMethod(
                    "getBadgedIcon", Int::class.javaPrimitiveType,
                )
                intercept("launcher-icon.badged-icon", m, "LauncherActivityInfo.getBadgedIcon") { chain ->
                    val info = chain.getThisObject() as? LauncherActivityInfo
                    if (info?.componentName?.packageName == ModuleConfig.CURRENT_ETA_PACKAGE) {
                        customDrawable()?.let { return@intercept it }
                    }
                    chain.proceed()
                }
            }.onFailure { missing("launcher-icon.badged-icon", "getBadgedIcon", "未找到") }
        }
    }
}