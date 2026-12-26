package io.github.mangi.eta.agent.virtualdisplay

import android.view.Display
import io.github.mangi.eta.BuildConfig
import java.util.Locale

/**
 * 虚拟屏与物理主屏的空间路由契约。
 *
 * 核心原则：
 * 1. 死命令（[decideLaunchPlan] 的 forceVirtualDisplay=true，设置默认开）：Agent 主动打开其他应用
 *    一律虚拟屏启动；display=main、目标已在主屏前台、虚拟屏未启用/后端不可用/创建失败都不回退
 *    主屏，而是强制虚拟屏或直接阻断报错。唯一例外是用户明确要求/确认后的 present_to_user 移交，
 *    以及用户自己在主屏手动操作；Next 自身不是“其他应用”，仍走主屏。
 * 2. 开关关闭时恢复原智能分流：已在主屏前台原地延续、系统全局界面走主屏、跨应用默认虚拟屏、
 *    虚拟屏创建失败回退主屏。
 */
internal object CanvasRoutingPolicy {

    const val VIRTUAL_DISPLAY_NAME = "EtaAgentVirtualDisplay"

    // DisplayManager 公开与内部受信任虚拟屏标志位（AOSP DisplayManager.java）
    const val FLAG_PUBLIC = 1 shl 0
    const val FLAG_PRESENTATION = 1 shl 1
    const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
    const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
    const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    const val FLAG_TRUSTED = 1 shl 10
    const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
    const val FLAG_OWN_FOCUS = 1 shl 14
    const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16

    /** android.view.Display.getFlags() 返回的受信任标志位，用于检验虚拟屏是否真正取得系统级 TRUSTED 权限。 */
    const val DISPLAY_FLAG_TRUSTED = 1 shl 7
    const val DISPLAY_FLAG_OWN_FOCUS = 1 shl 11
    const val DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 12

    /** WindowManager IME 显示策略：禁止虚拟屏在主屏回退弹出或抢占软键盘。 */
    const val DISPLAY_IME_POLICY_LOCAL = 0
    const val DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1
    const val DISPLAY_IME_POLICY_HIDE = 2

    /**
     * 受信任后台交互画布所需的完整标志组合：
     * - OWN_FOCUS 是 STEAL_TOP_FOCUS_DISABLED 的前置条件；IME 另由 DISPLAY_IME_POLICY_HIDE 隔离；
     * - 不启用 FLAG_ROTATES_WITH_CONTENT，锁定与物理主屏一致的固定画幅，避免跨应用跳转旋转时重建 Surface；
     * - 启用 FLAG_DESTROY_CONTENT_ON_REMOVAL，避免未显式移交主屏的任务在虚拟屏释放时被系统
     *   自动 reparent 到物理主屏最顶层打断当前前台；显式移交（present_to_user / 全屏）会先迁走目标
     *   RootTask 再释放虚拟屏，不受影响。
     */
    const val TRUSTED_INTERACTIVE_FLAGS: Int =
        FLAG_PUBLIC or
            FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL or
            FLAG_TRUSTED or
            FLAG_OWN_DISPLAY_GROUP or
            FLAG_ALWAYS_UNLOCKED or
            FLAG_TOUCH_FEEDBACK_DISABLED or
            FLAG_OWN_FOCUS or
            FLAG_STEAL_TOP_FOCUS_DISABLED

    fun hasRequiredDisplayFlags(flags: Int): Boolean {
        val required = DISPLAY_FLAG_TRUSTED or DISPLAY_FLAG_OWN_FOCUS or DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED
        return flags and required == required
    }

    fun missingDisplayFlagsDescription(flags: Int): String {
        val missing = buildList {
            if ((flags and DISPLAY_FLAG_TRUSTED) == 0) add("TRUSTED")
            if ((flags and DISPLAY_FLAG_OWN_FOCUS) == 0) add("OWN_FOCUS")
            if ((flags and DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED) == 0) add("STEAL_TOP_FOCUS_DISABLED")
        }
        return missing.joinToString(",")
    }

    data class ImePolicyCheckResult(
        val ok: Boolean,
        val reason: String,
        val actualPolicy: Int? = null,
        val errorType: String? = null,
    )

    fun applyDisplayImePolicyHide(
        wms: Any?,
        displayId: Int,
        retryDelaysMs: LongArray = longArrayOf(),
        sleep: (Long) -> Unit = Thread::sleep,
    ): ImePolicyCheckResult =
        applyDisplayImePolicy(wms, displayId, DISPLAY_IME_POLICY_HIDE, retryDelaysMs, sleep)

    /** 1.6.9：接管时切 LOCAL 让用户自己的输入法在虚拟屏显示，交还恢复 HIDE。 */
    fun applyDisplayImePolicy(
        wms: Any?,
        displayId: Int,
        policy: Int,
        retryDelaysMs: LongArray = longArrayOf(),
        sleep: (Long) -> Unit = Thread::sleep,
    ): ImePolicyCheckResult {
        if (!isVirtualDisplay(displayId)) {
            return ImePolicyCheckResult(ok = false, reason = "INVALID_DISPLAY_ID")
        }
        if (wms == null) {
            return ImePolicyCheckResult(ok = false, reason = "WMS_UNAVAILABLE")
        }
        val methods = wms.javaClass.methods
        val setPolicy = methods.firstOrNull {
            it.name == "setDisplayImePolicy" && it.parameterCount == 2
        } ?: return ImePolicyCheckResult(ok = false, reason = "SET_POLICY_METHOD_MISSING")
        val getPolicy = methods.firstOrNull {
            it.name == "getDisplayImePolicy" && it.parameterCount == 1
        } ?: return ImePolicyCheckResult(ok = false, reason = "GET_POLICY_METHOD_MISSING")

        var lastActual: Int? = null
        for (attempt in 0..retryDelaysMs.size) {
            if (attempt > 0) {
                val delayMs = retryDelaysMs[attempt - 1]
                if (delayMs > 0L) {
                    try {
                        sleep(delayMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return ImePolicyCheckResult(
                            ok = false,
                            reason = "IME_POLICY_INTERRUPTED",
                            actualPolicy = lastActual,
                        )
                    }
                }
            }
            try {
                setPolicy.invoke(wms, displayId, policy)
                val actual = getPolicy.invoke(wms, displayId) as? Int
                if (actual == policy) {
                    return ImePolicyCheckResult(ok = true, reason = "OK", actualPolicy = actual)
                }
                lastActual = actual
            } catch (exception: Exception) {
                val cause = (exception as? java.lang.reflect.InvocationTargetException)?.cause ?: exception
                return ImePolicyCheckResult(
                    ok = false,
                    reason = "IME_POLICY_EXCEPTION",
                    actualPolicy = lastActual,
                    errorType = cause.javaClass.simpleName,
                )
            }
        }
        return ImePolicyCheckResult(
            ok = false,
            reason = "IME_POLICY_MISMATCH",
            actualPolicy = lastActual,
        )
    }

    private val MAIN_DISPLAY_ONLY_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.launcher",
        "com.android.launcher3",
        "com.miui.home",
        "com.oppo.launcher",
        "com.bbk.launcher2",
        "com.huawei.android.launcher",
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
    )

    enum class CanvasTarget(val wireName: String) {
        MAIN_DISPLAY("main"),
        VIRTUAL_DISPLAY("virtual"),
    }

    enum class RequestedDisplay {
        AUTO,
        VIRTUAL,
        MAIN;

        companion object {
            fun parse(raw: String?): RequestedDisplay? = when (raw?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
                "", "auto" -> AUTO
                "virtual", "background" -> VIRTUAL
                "main", "foreground", "physical" -> MAIN
                else -> null
            }
        }
    }

    data class CanvasLaunchPlan(
        val target: CanvasTarget,
        val reason: String,
        /** 死命令开启：虚拟屏不可用/创建失败时必须阻断，绝不回退主屏。 */
        val forceVirtualDisplay: Boolean = false,
        /** 本次启动被工具层直接阻断（不启动任何画布），[reason] 为阻断原因码。 */
        val blocked: Boolean = false,
    )

    /** 启动计划与虚拟屏实际创建结果合并后的最终路由，供工具层执行与单元测试共用。 */
    sealed interface LaunchOutcome {
        data class Virtual(val displayId: Int) : LaunchOutcome
        data object Main : LaunchOutcome
        data class Blocked(val reason: String) : LaunchOutcome
    }

    /**
     * [virtualDisplayId] 为虚拟屏启动尝试的返回（null/非虚拟 id 表示未创建或启动失败）。
     * 死命令下虚拟目标失败即 [LaunchOutcome.Blocked]；开关关闭时保持原回退主屏行为。
     */
    fun resolveLaunchOutcome(plan: CanvasLaunchPlan, virtualDisplayId: Int?): LaunchOutcome = when {
        plan.blocked -> LaunchOutcome.Blocked(plan.reason)
        plan.target == CanvasTarget.VIRTUAL_DISPLAY ->
            if (virtualDisplayId != null && isVirtualDisplay(virtualDisplayId)) {
                LaunchOutcome.Virtual(virtualDisplayId)
            } else if (plan.forceVirtualDisplay) {
                LaunchOutcome.Blocked("virtual_create_failed")
            } else {
                LaunchOutcome.Main
            }
        else -> LaunchOutcome.Main
    }

    /**
     * present_to_user 移交决策：死命令开启时必须有用户明确要求或在提示后确认
     * （confirmedByUser），Agent 不得自行/静默切主屏；开关关闭时保持原行为。
     */
    fun canPresentToMain(forceVirtualDisplay: Boolean, confirmedByUser: Boolean): Boolean =
        !forceVirtualDisplay || confirmedByUser

    /** Next 自身包名（含历史/共存变体）：自身不是“其他应用”，启动与设置页操作走主屏。 */
    fun isOwnPackage(packageName: String?, ownPackage: String = BuildConfig.APPLICATION_ID): Boolean {
        val normalized = packageName?.trim().orEmpty()
        return normalized.isNotEmpty() && (
            normalized == ownPackage ||
                normalized == BuildConfig.APPLICATION_ID ||
                normalized == "io.github.mangi.eta" ||
                normalized == "io.github.mangi.eta"
            )
    }

    /**
     * GUI 变更动作（点击/滑动/输入/按键/系统面板）决策：死命令开启时主屏只读，
     * 防止点桌面图标、通知或应用内链接把其他应用打开到主屏；观察主屏不受影响。
     * 唯一例外：主屏前台正是 Next 自身时允许操作自身界面（自检/设置类任务的合法路径，
     * 自身单实例投不进虚拟屏）；前台是任何其他应用仍拦截，不放开主屏。
     */
    fun canMutateDisplay(
        forceVirtualDisplay: Boolean,
        displayId: Int,
        foregroundPackageOnMainDisplay: String? = null,
        ownPackage: String = BuildConfig.APPLICATION_ID,
    ): Boolean =
        !forceVirtualDisplay ||
            isVirtualDisplay(displayId) ||
            isOwnPackage(foregroundPackageOnMainDisplay, ownPackage)

    fun decideLaunchTarget(
        virtualDisplayEnabled: Boolean,
        backendAvailable: Boolean,
        requested: RequestedDisplay = RequestedDisplay.AUTO,
        targetPackage: String? = null,
        foregroundPackageOnMainDisplay: String? = null,
        ownPackage: String = BuildConfig.APPLICATION_ID,
        forceVirtualDisplay: Boolean = false,
    ): CanvasTarget = decideLaunchPlan(
        virtualDisplayEnabled = virtualDisplayEnabled,
        backendAvailable = backendAvailable,
        requested = requested,
        targetPackage = targetPackage,
        foregroundPackageOnMainDisplay = foregroundPackageOnMainDisplay,
        ownPackage = ownPackage,
        forceVirtualDisplay = forceVirtualDisplay,
    ).target

    fun decideLaunchPlan(
        virtualDisplayEnabled: Boolean,
        backendAvailable: Boolean,
        requested: RequestedDisplay = RequestedDisplay.AUTO,
        targetPackage: String? = null,
        foregroundPackageOnMainDisplay: String? = null,
        ownPackage: String = BuildConfig.APPLICATION_ID,
        forceVirtualDisplay: Boolean = false,
    ): CanvasLaunchPlan {
        val normalizedTarget = targetPackage?.trim().orEmpty()
        if (forceVirtualDisplay) {
            // Next 自身不是“其他应用”：打开自己不切换到其他软件，仍走主屏。
            if (isOwnPackage(normalizedTarget, ownPackage)) {
                return CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "own_package_main", forceVirtualDisplay = true)
            }
            // 桌面/SystemUI 等主屏专属界面不能在虚拟屏打开，也绝不为它切主屏：直接阻断。
            if (normalizedTarget in MAIN_DISPLAY_ONLY_PACKAGES) {
                return CanvasLaunchPlan(
                    CanvasTarget.VIRTUAL_DISPLAY, "forced_main_only_package",
                    forceVirtualDisplay = true, blocked = true,
                )
            }
            if (!virtualDisplayEnabled) {
                return CanvasLaunchPlan(
                    CanvasTarget.VIRTUAL_DISPLAY, "forced_virtual_disabled",
                    forceVirtualDisplay = true, blocked = true,
                )
            }
            if (!backendAvailable) {
                return CanvasLaunchPlan(
                    CanvasTarget.VIRTUAL_DISPLAY, "forced_backend_unavailable",
                    forceVirtualDisplay = true, blocked = true,
                )
            }
            // display=main 与“已在主屏前台”在死命令下都不构成主屏例外，一律改走虚拟屏。
            return CanvasLaunchPlan(
                CanvasTarget.VIRTUAL_DISPLAY,
                when {
                    requested == RequestedDisplay.MAIN -> "forced_virtual_overrides_main"
                    normalizedTarget.isNotEmpty() &&
                        normalizedTarget == foregroundPackageOnMainDisplay?.trim().orEmpty() ->
                        "forced_virtual_already_on_main"
                    requested == RequestedDisplay.VIRTUAL -> "requested_virtual"
                    else -> "forced_virtual"
                },
                forceVirtualDisplay = true,
            )
        }
        if (!virtualDisplayEnabled) return CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "virtual_disabled")
        if (!backendAvailable) return CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "backend_unavailable")
        if (requested == RequestedDisplay.MAIN) return CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "requested_main")
        if (normalizedTarget.isNotEmpty()) {
            if (isOwnPackage(normalizedTarget, ownPackage) ||
                normalizedTarget in MAIN_DISPLAY_ONLY_PACKAGES
            ) {
                return CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "main_only_package")
            }
            // 同包名应用正处于物理主屏前台：若在虚拟屏启动，Android 会将该 Task 从主屏抽走，直接破坏用户当前视线。
            val normalizedForeground = foregroundPackageOnMainDisplay?.trim().orEmpty()
            if (normalizedForeground.isNotEmpty() && normalizedTarget == normalizedForeground) {
                return CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "already_on_main")
            }
        }
        return when (requested) {
            RequestedDisplay.VIRTUAL -> CanvasLaunchPlan(CanvasTarget.VIRTUAL_DISPLAY, "requested_virtual")
            RequestedDisplay.AUTO -> CanvasLaunchPlan(CanvasTarget.VIRTUAL_DISPLAY, "auto_virtual")
            RequestedDisplay.MAIN -> CanvasLaunchPlan(CanvasTarget.MAIN_DISPLAY, "requested_main")
        }
    }

    fun isVirtualDisplay(displayId: Int): Boolean =
        displayId != Display.DEFAULT_DISPLAY && displayId > 0
}
