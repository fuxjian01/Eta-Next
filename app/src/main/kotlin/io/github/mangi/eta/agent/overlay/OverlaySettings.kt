package io.github.mangi.eta.agent.overlay

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class OverlayDockSide(val wire: String) {
    LEFT("left"), CENTER("center"), RIGHT("right");

    companion object {
        fun fromWire(value: String?): OverlayDockSide =
            entries.firstOrNull { it.wire == value } ?: CENTER
    }
}

/** 悬浮球/悬浮条设置，移植自 NextAI 的手机悬浮条配置。 */
internal data class OverlaySettings(
    val idleOpacity: Float = 0.7f,
    val edgeGlow: Boolean = true,
    /** 闲置多少秒后胶囊缩成小球；0 = 从不收缩，范围见 [CapsuleTimingPolicy]。 */
    val autoCollapseSeconds: Int = CapsuleTimingPolicy.AUTO_COLLAPSE_DEFAULT_SECONDS,
    /**
     * 是否改用系统流体云（Live Update / 超级岛）展示后台任务进度。
     * 默认 false = 胶囊优先：任务运行时只显示自有胶囊，流体云不提升；
     * 只有用户在设置页显式打开才改用流体云。存量迁移见
     * [AgentOverlayVisibilityPolicy.resolveUseLiveUpdate]。
     */
    val useLiveUpdate: Boolean = false,
    /** 任务成功结束后打开对应对话并发完成通知；运行时见 AgentOverlayVisibilityPolicy。 */
    val returnWhenDone: Boolean = true,
    /** 任务完成后悬浮球停留秒数（0–10，0 = 立即消失）；运行时完成小球计时读取。 */
    val completionBallDwellSeconds: Int =
        CapsuleTimingPolicy.COMPLETION_BALL_DWELL_DEFAULT_SECONDS,
    /**
     * 虚拟屏输入法（1.6.9 用户拍板尝试）：开=虚拟屏 IME 策略 LOCAL，
     * 用户自己的输入法在虚拟屏显示、点输入框可打字；关=隐藏隔离
     * （人工接管时仍临时切 LOCAL）。系统只有一个 IME，不能给虚拟屏
     * 单独配另一个输入法。默认关，不改安全默认。
     */
    val virtualDisplayIme: Boolean = false,
    /** 停靠位置（1.5.8 设置已删，恒 CENTER 顶部居中；字段保留兼容运行时落位逻辑）。 */
    val dock: OverlayDockSide = OverlayDockSide.CENTER,
    /**
     * 胶囊停靠高度的位置恢复值（安全区内 Y 分数）：无按方向保存的位置时
     * 按它恢复高度，胶囊落位时同步回写。无设置页 UI。
     * 旧字段 ballOnLeft 已删除（被 dock 与拖动贴边位置取代）；旧键 ball_left
     * 不再读写、原样留在偏好文件里，降级到旧版本仍可读。
     */
    val dockY: Float = 0f,
)

internal object OverlaySettingsStore {
    private const val FILE = "next_overlay_settings"
    @Volatile private var preferences: SharedPreferences? = null
    private val state = MutableStateFlow(OverlaySettings())
    val settings: StateFlow<OverlaySettings> = state.asStateFlow()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** 设置变更即时通知运行时（胶囊闲置计时需按新值重新排程）。返回注销函数。 */
    fun addListener(listener: () -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    fun init(context: Context) {
        if (preferences != null) return
        synchronized(this) {
            if (preferences != null) return
            val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            state.value = OverlaySettings(
                idleOpacity = prefs.getFloat("idle_opacity", 0.7f).coerceIn(0.3f, 1f),
                edgeGlow = prefs.getBoolean("edge_glow", true),
                autoCollapseSeconds = CapsuleTimingPolicy.resolveAutoCollapseSeconds(
                    hasStoredSeconds = prefs.contains("auto_collapse_seconds"),
                    storedSeconds = prefs.getInt(
                        "auto_collapse_seconds",
                        CapsuleTimingPolicy.AUTO_COLLAPSE_DEFAULT_SECONDS,
                    ),
                    hasLegacySwitch = prefs.contains("auto_collapse"),
                    legacySwitchEnabled = prefs.getBoolean("auto_collapse", false),
                ),
                // 只认新 opt-in 键：旧 live_update 从未被运行时读取，存量 true
                // 多半是改其他设置时整表写入的旧默认值，不能当作用户选过流体云。
                useLiveUpdate = AgentOverlayVisibilityPolicy.resolveUseLiveUpdate(
                    hasStoredOptIn = prefs.contains("live_update_opt_in"),
                    storedOptIn = prefs.getBoolean("live_update_opt_in", false),
                ),
                returnWhenDone = prefs.getBoolean("return_when_done", true),
                virtualDisplayIme = prefs.getBoolean("virtual_display_ime", false),
                completionBallDwellSeconds = CapsuleTimingPolicy
                    .coerceCompletionBallDwellSeconds(
                        prefs.getInt(
                            "completion_ball_dwell_seconds",
                            CapsuleTimingPolicy.COMPLETION_BALL_DWELL_DEFAULT_SECONDS,
                        ),
                    ),
                // 1.5.8：停靠位置设置已删，恒顶部居中，存量左/右不再生效。
                dock = OverlayDockSide.CENTER,
                dockY = prefs.getFloat("dock_y", 0f).coerceIn(0f, 0.9f),
            )
            preferences = prefs
        }
    }

    fun current(context: Context): OverlaySettings {
        init(context)
        return state.value
    }

    /** 备份恢复直接改写偏好文件后调用：重读并通知运行时。 */
    fun reload(context: Context) {
        synchronized(this) {
            val prefs = context.applicationContext
                .getSharedPreferences(FILE, Context.MODE_PRIVATE)
            preferences = prefs
            state.value = OverlaySettings(
                idleOpacity = prefs.getFloat("idle_opacity", 0.7f).coerceIn(0.3f, 1f),
                edgeGlow = prefs.getBoolean("edge_glow", true),
                autoCollapseSeconds = CapsuleTimingPolicy.resolveAutoCollapseSeconds(
                    hasStoredSeconds = prefs.contains("auto_collapse_seconds"),
                    storedSeconds = prefs.getInt(
                        "auto_collapse_seconds",
                        CapsuleTimingPolicy.AUTO_COLLAPSE_DEFAULT_SECONDS,
                    ),
                    hasLegacySwitch = prefs.contains("auto_collapse"),
                    legacySwitchEnabled = prefs.getBoolean("auto_collapse", false),
                ),
                useLiveUpdate = AgentOverlayVisibilityPolicy.resolveUseLiveUpdate(
                    hasStoredOptIn = prefs.contains("live_update_opt_in"),
                    storedOptIn = prefs.getBoolean("live_update_opt_in", false),
                ),
                returnWhenDone = prefs.getBoolean("return_when_done", true),
                virtualDisplayIme = prefs.getBoolean("virtual_display_ime", false),
                completionBallDwellSeconds = CapsuleTimingPolicy
                    .coerceCompletionBallDwellSeconds(
                        prefs.getInt(
                            "completion_ball_dwell_seconds",
                            CapsuleTimingPolicy.COMPLETION_BALL_DWELL_DEFAULT_SECONDS,
                        ),
                    ),
                // 1.5.8：停靠位置设置已删，恒顶部居中，存量左/右不再生效。
                dock = OverlayDockSide.CENTER,
                dockY = prefs.getFloat("dock_y", 0f).coerceIn(0f, 0.9f),
            )
        }
        listeners.forEach { listener -> runCatching { listener() } }
    }

    fun update(context: Context, transform: (OverlaySettings) -> OverlaySettings) {
        init(context)
        val prefs = preferences ?: return
        synchronized(this) {
            val next = transform(state.value).let {
                it.copy(
                    idleOpacity = it.idleOpacity.coerceIn(0.3f, 1f),
                    autoCollapseSeconds = CapsuleTimingPolicy.coerceAutoCollapseSeconds(it.autoCollapseSeconds),
                    completionBallDwellSeconds = CapsuleTimingPolicy
                        .coerceCompletionBallDwellSeconds(it.completionBallDwellSeconds),
                    dockY = it.dockY.coerceIn(0f, 0.9f),
                )
            }
            prefs.edit()
                .putFloat("idle_opacity", next.idleOpacity)
                .putBoolean("edge_glow", next.edgeGlow)
                .putInt("auto_collapse_seconds", next.autoCollapseSeconds)
                // 旧布尔键同步写入，降级/旧版本读取时语义不反转。
                .putBoolean(
                    "auto_collapse",
                    next.autoCollapseSeconds != CapsuleTimingPolicy.AUTO_COLLAPSE_NEVER_SECONDS,
                )
                .putBoolean("live_update_opt_in", next.useLiveUpdate)
                // 旧键同步镜像，降级到旧版本时语义不反转（旧版其实从未读取它）。
                .putBoolean("live_update", next.useLiveUpdate)
                .putBoolean("return_when_done", next.returnWhenDone)
                .putBoolean("virtual_display_ime", next.virtualDisplayIme)
                .putInt("completion_ball_dwell_seconds", next.completionBallDwellSeconds)
                .putString("dock", next.dock.wire)
                .putFloat("dock_y", next.dockY)
                .apply()
            state.value = next
        }
        listeners.forEach { listener -> runCatching { listener() } }
    }
}
