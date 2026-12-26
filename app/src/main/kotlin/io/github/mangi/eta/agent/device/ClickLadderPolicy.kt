package io.github.mangi.eta.agent.device

/**
 * 点击组合五级降级的纯逻辑策略（无 Android 依赖，可单测）。
 *
 * 固定顺序，用户拍板五级全开、root 只补读保活不当主力：
 * 1. 深链直达（Intent/深链打开目标页面，少点步）；
 * 2. 无障碍节点动作（ACTION_CLICK 等，系统保证点到）；
 * 3. 坐标注入（节点 bounds 可见中心，无障碍手势优先、未派发才 root input）；
 * 4. root 补读窗口层级（节点读不到时）与虚拟屏前台应用保活（防误杀/速冻）；
 * 5. 截图兜底（游戏/自绘/WebView 内部才用视觉坐标）。
 *
 * 每级失败只在「动作确认未执行」时自动降级下一级；结果未知
 * （ACTION_OUTCOME_UNKNOWN 等）绝不重放，避免双击/重复提交。
 * 打开/测试其他软件只能走虚拟屏的死命令不在本策略放宽范围内：
 * VIRTUAL_DISPLAY_REQUIRED 等阻断码永不降级、永不改走主屏。
 */
internal object ClickLadderPolicy {

    enum class Level(val rank: Int, val wireName: String) {
        DEEP_LINK(1, "deep_link"),
        NODE_ACTION(2, "node_action"),
        COORDINATE_INJECTION(3, "coordinate_injection"),
        ROOT_SUPPLEMENT(4, "root_supplement"),
        SCREENSHOT_FALLBACK(5, "screenshot_fallback"),
    }

    /** 当前一步能用哪些通道；由调用方按真实状态填写，不在这里猜。 */
    data class Capabilities(
        /** 有确定有效的深链/Intent 可直达目标页面。 */
        val hasDeepLink: Boolean = false,
        /** 节点树里有目标节点。 */
        val hasNodeTarget: Boolean = false,
        /** 目标（含可点击祖先）支持 ACTION_CLICK/LONG_CLICK。 */
        val nodeActionable: Boolean = false,
        /** 目标节点有非空可见 bounds，可按中心注入。 */
        val hasNodeBounds: Boolean = false,
        val rootAvailable: Boolean = false,
        /** 节点树可读且非空；不可读/为空时才需要 root 补读窗口层级。 */
        val nodeTreeReadable: Boolean = false,
        val screenshotAvailable: Boolean = true,
    )

    /** 按五级固定顺序过滤出当前可用的级；顺序永不因能力组合而改变。 */
    fun plan(capabilities: Capabilities): List<Level> = buildList {
        if (capabilities.hasDeepLink) add(Level.DEEP_LINK)
        if (capabilities.hasNodeTarget && capabilities.nodeActionable) {
            add(Level.NODE_ACTION)
        }
        if (capabilities.hasNodeTarget && capabilities.hasNodeBounds) {
            add(Level.COORDINATE_INJECTION)
        }
        if (capabilities.rootAvailable && !capabilities.nodeTreeReadable) {
            add(Level.ROOT_SUPPLEMENT)
        }
        if (capabilities.screenshotAvailable) add(Level.SCREENSHOT_FALLBACK)
    }

    /** [current] 失败后下一可用级；没有则返回 null（已到截图兜底或无通道）。 */
    fun nextLevel(current: Level, capabilities: Capabilities): Level? =
        plan(capabilities).firstOrNull { it.rank > current.rank }

    /**
     * 失败码是否允许自动降级：仅限动作确认未执行的码。
     * - STALE_*：窗口已变化、动作未派发，可重观察重匹配；
     * - GESTURE_NOT_DISPATCHED / SERVICE_RECONNECTED / SERVICE_TIMEOUT：
     *   手势/节点动作未提交给系统，可换通道重试；
     * - TEXT_NOT_FOUND / INVALID_NODE_BOUNDS：目标未点到，可扩大观察后重选，
     *   仍无目标才落到截图兜底。
     * 结果未知、歧义、参数错误、虚拟屏死命令阻断一律不自动降级。
     */
    fun mayAutoDegrade(code: String): Boolean = code in AUTO_DEGRADE_CODES

    /** 是否可用旧节点 bounds 直接换坐标通道重试（不需先重观察）。 */
    fun mayRetryWithOldBounds(code: String): Boolean = code in OLD_BOUNDS_RETRY_CODES

    private val AUTO_DEGRADE_CODES = setOf(
        "STALE_CONTENT",
        "STALE_NODE",
        "STALE_ACTION_TARGET",
        "IDENTITY_CHANGED",
        "GESTURE_NOT_DISPATCHED",
        "SERVICE_RECONNECTED",
        "SERVICE_TIMEOUT",
        "TEXT_NOT_FOUND",
        "INVALID_NODE_BOUNDS",
    )

    // 旧 bounds 仍可信的只有「未派发」类；STALE 类界面已变，必须先重观察重匹配。
    private val OLD_BOUNDS_RETRY_CODES = setOf(
        "GESTURE_NOT_DISPATCHED",
        "SERVICE_RECONNECTED",
        "SERVICE_TIMEOUT",
    )

    /**
     * 虚拟屏前台应用保活判定：只在虚拟屏任务、root 可用、目标是真实第三方/
     * 系统应用时做；不保活 Next 自身、android 与 SystemUI，不切主屏。
     */
    fun shouldKeepAlive(
        virtualDisplay: Boolean,
        rootAvailable: Boolean,
        packageName: String,
        ownPackage: String,
    ): Boolean {
        val pkg = packageName.trim()
        return virtualDisplay && rootAvailable && validPackageName(pkg) &&
            pkg != ownPackage && pkg != "android" && pkg != "com.android.systemui"
    }

    /**
     * 保活命令（root 只补读保活，不当点击主力）：
     * Doze 白名单 + 后台运行 appops 放行 + standby bucket 拉回 active，
     * 降低虚拟屏前台应用被系统误杀/ColorOS 速冻的概率。
     * 包名不合法或 userId 非法时返回空，绝不拼模型给的任意字符串。
     * 注：deviceidle 白名单是持久设置，不在任务结束时移除（避免误删用户
     * 原有白名单）；ColorOS 速冻为 OEM 行为，本组命令效果需真机验证。
     */
    fun keepAliveCommands(packageName: String, userId: Int): List<String> {
        val pkg = packageName.trim()
        if (!validPackageName(pkg) || userId < 0) return emptyList()
        val quoted = quote(pkg)
        return listOf(
            "cmd deviceidle whitelist +$quoted",
            "cmd appops set --user $userId $quoted RUN_IN_BACKGROUND allow",
            "cmd appops set --user $userId $quoted RUN_ANY_IN_BACKGROUND allow",
            "am set-standby-bucket --user $userId $quoted active",
        )
    }

    // 与 DeviceToolContract 相同的包名校验/引用规则；此处自带一份以保持纯逻辑可单测。
    private fun validPackageName(value: String): Boolean =
        value.length <= 255 && (value == "android" || PACKAGE_NAME.matches(value))

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private val PACKAGE_NAME = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
}
