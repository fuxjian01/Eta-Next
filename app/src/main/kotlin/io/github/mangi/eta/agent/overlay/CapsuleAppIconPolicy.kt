package io.github.mangi.eta.agent.overlay

/**
 * 胶囊/小球应用图标的包名选择策略（纯逻辑，可单测）。
 *
 * 原小球功能：打开虚拟屏时显示虚拟屏内应用图标；软件在主屏调用其他应用时
 * 显示主屏前台应用图标。虚拟屏激活时以虚拟屏包名为准（哪怕暂时未知也不回退
 * 主屏前台，避免把 Next 自身或主屏应用误标成虚拟屏正在运行的应用）。
 */
internal object CapsuleAppIconPolicy {

    /** 系统壳层包名：窗口事件常来自它们，但不是"正在被操作的应用"。 */
    private val SHELL_PACKAGES = setOf("android", "com.android.systemui")

    fun isExcludedPackage(
        packageName: String?,
        ownPackage: String? = null,
        homePackage: String? = null,
    ): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return true
        if (pkg in SHELL_PACKAGES) return true
        if (!ownPackage.isNullOrBlank() && pkg == ownPackage.trim()) return true
        if (!homePackage.isNullOrBlank() && pkg == homePackage.trim()) return true
        return false
    }

    /**
     * @param foregroundPackage 主屏前台包名（宿主已按 [isExcludedPackage] 过滤自包名/桌面，
     * 这里再兜底过滤系统壳层）。
     * @return 应显示图标的包名；null 表示回退阶段指示点。
     */
    fun resolveIconPackage(
        virtualDisplayActive: Boolean,
        virtualDisplayPackage: String,
        foregroundPackage: String?,
    ): String? {
        if (virtualDisplayActive) {
            return virtualDisplayPackage.trim().takeUnless { isExcludedPackage(it) }
        }
        return foregroundPackage?.trim()?.takeUnless { isExcludedPackage(it) }
    }
}
