package io.github.mangi.eta.config

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.data.model.ReasoningEffort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 模块配置中枢。
 *
 * - Hook 进程（system_server / SystemUI / Google / 识屏与系统记忆等）在模块加载时调用
 *   [attachRemote]，缓存框架提供的只读 [SharedPreferences]；之后所有拦截回调用 [isEnabled]
 *   读取当前进程持有的 remote preferences。
 * - Eta Runtime 自己消费的开关保存在 App 私有配置中，不依赖 Xposed Service。
 * - Hook 消费的开关通过 [remotePreferencesForUi] 写入 RemotePreferences；
 *   XposedService 未就绪时不提供本地假 fallback。
 *
 * 基于 libxposed API 102 的 [io.github.libxposed.api.XposedInterface.getRemotePreferences]
 * 与 service 102 的 [XposedService.getRemotePreferences]，两端共用同一 group。
 */
internal object Prefs {

    /** 远程配置组名，UI 写入与 Hook 读取必须一致。 */
    const val GROUP = "eta_prefs"

    private const val LOCAL_AGENT_GROUP = "eta_agent_preferences"

    /** 所有功能开关 key。默认值按功能风险独立定义。 */
    object Keys {
        // 已删除功能（数字助理应用 / 电源键长按 / 自动设置默认助手 /
        // 手势条长按一圈即搜 / 双指长按一圈即搜）的遗留 key：设置入口已移除，
        // 触发逻辑在 isEnabled / powerAssistantTarget 处统一断开（见 DEPRECATED_KEYS），
        // 底层 Hook 代码保留并标注废弃，待后续版本整体清理。key 本身保留以兼容旧数据。
        const val POWER_KEY_ASSISTANT_TARGET = "power_key_assistant_target"
        // 兼容旧版布尔协议；新 UI 不再写入，缺少三态配置时 true 仍表示 Gemini。
        const val POWER_KEY_TAKEOVER = "power_key_takeover"
        const val ASSISTANT_AUTO_CONFIG = "assistant_auto_config"
        const val GESTURE_BAR_CIRCLE_TO_SEARCH = "gesture_bar_circle_to_search"
        const val DOUBLE_FINGER_CIRCLE_TO_SEARCH = "double_finger_circle_to_search"
        const val AGENT_TERMINAL_TOOLS = "agent_terminal_tools"
        const val AGENT_BROWSER_TOOLS = "agent_browser_tools"
        const val AGENT_DEVICE_DIRECT_TOOLS = "agent_device_direct_tools"
        const val AGENT_DEVICE_SENSITIVE_READ_TOOLS = "agent_device_sensitive_read_tools"
        const val AGENT_DEVICE_SENSITIVE_ACTION_TOOLS = "agent_device_sensitive_action_tools"
        const val AGENT_THINKING_ENABLED = "agent_thinking_enabled"
        const val AGENT_DEFAULT_REASONING_EFFORT = "agent_default_reasoning_effort"
        const val AGENT_AUTO_COMPACTION_ENABLED = "agent_auto_compaction_enabled"
        const val AGENT_SUBAGENT_ENABLED = "agent_subagent_enabled"
        // 循环守卫（2.1.6 eta 移植）：防死循环烧 token，默认开。
        const val AGENT_LOOP_GUARD_ENABLED = "agent_loop_guard_enabled"
        // 工具档位（2.1.6 eta 移植）：all/focus_dev/pure_chat，非布尔键。
        const val AGENT_TOOL_PROFILE = "agent_tool_profile"
        // 双阶段编排按会话开关（2.1.7 eta 移植）：JSON map 会话 id -> bool，草稿用 __draft__。
        const val AGENT_CONVERSATION_ORCHESTRATOR_JSON = "agent_conversation_orchestrator_json"
        const val AGENT_VIRTUAL_DISPLAY_ENABLED = "agent_virtual_display_enabled"
        // 死命令开关：开启时 Agent 主动打开其他应用只能走虚拟屏，失败不回退主屏（默认开）。
        const val AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH = "agent_force_virtual_display_launch"
        // 浏览器窗口舞台：对话时 AI 打开网址的浏览器窗口显示开关（默认开）。
        const val AGENT_BROWSER_STAGE_ENABLED = "agent_browser_stage_enabled"
        // 会话结束后虚拟屏保留时长（分钟，整数，下拉选项）：0=会话结束立即关（默认，
        // 保持旧行为），-1=常驻不自动关闭，其余为超时分钟数（上限 480=8 小时）；
        // 保留期间新会话直接复用未关的虚拟屏。
        // 非布尔键，不进 BOOLEAN_DEFAULTS / LOCAL_AGENT_KEYS（那两处只对账布尔开关）。
        const val AGENT_VIRTUAL_DISPLAY_KEEP_MINUTES = "agent_virtual_display_keep_minutes"
        const val VIRTUAL_DISPLAY_RETENTION_DIAGNOSTIC = "virtual_display_retention_diagnostic"
        const val VIRTUAL_DISPLAY_KEEP_PERMANENT = -1
        const val VIRTUAL_DISPLAY_KEEP_MINUTES_DEFAULT = 0
        val VIRTUAL_DISPLAY_KEEP_MINUTES_OPTIONS: List<Int> =
            listOf(0, VIRTUAL_DISPLAY_KEEP_PERMANENT, 5, 15, 30, 60, 120, 240, 480)
        // 虚拟屏独立设置页（2.0.4）：默认值保持既有行为。
        const val VD_KEEP_APP_BACKGROUND_ON_CLOSE = "vd_keep_app_background_on_close"
        const val VD_KEEP_DISPLAY_ON_APP_CLEAR = "vd_keep_display_on_app_clear"
        const val VD_REUSE_LAST_DISPLAY = "vd_reuse_last_display"
        const val VD_LOCKSCREEN_CONTINUE = "vd_lockscreen_continue"
        const val VD_QUALITY = "vd_quality" // clear(默认)/smooth
        const val VD_TRASH_ACTION = "vd_trash_action" // close(默认)/collapse/stop
        const val VD_IDLE_COLLAPSE_MINUTES = "vd_idle_collapse_minutes" // 0=不收起(默认)
        const val VD_TASK_ISOLATION = "vd_task_isolation" // shared(默认)/isolated
        const val VD_REALTIME_OBSERVE = "vd_realtime_observe" // 默认关
        const val VD_REALTIME_WATCHED_PACKAGE = "vd_realtime_watched_package" // 空=全部
        const val VD_REALTIME_DEBOUNCE_MS = "vd_realtime_debounce_ms" // 默认 800
        const val VD_REALTIME_CONFIRM_BEFORE_REPLY = "vd_realtime_confirm_before_reply"
        const val VD_REALTIME_RANDOM_DELAY_MAX_SEC = "vd_realtime_random_delay_max_sec" // 0=不延迟
        const val AGENT_KEEP_SCREEN_ON_ENABLED = "agent_keep_screen_on_enabled"
        // 任务回放：虚拟屏/浏览器关键步骤压缩截图+文字时间线落盘，任务详情可回放（默认开）。
        const val AGENT_TASK_REPLAY_ENABLED = "agent_task_replay_enabled"
        // 任务保险：长任务检查点落盘，崩溃/被杀/停止后说「继续」断点续跑（默认开）。
        const val AGENT_TASK_INSURANCE_ENABLED = "agent_task_insurance_enabled"
        // 回答审查：任务类回答收尾对照工具记录核查，只标问题不拦截（默认开）。
        const val AGENT_ANSWER_REVIEW_ENABLED = "agent_answer_review_enabled"
        // 思考过程英文自动翻译成中文显示（默认开，可关省 token）。
        const val AGENT_THINKING_CHINESE_TRANSLATE = "agent_thinking_chinese_translate"
        // 文件检查点：改文件前自动快照，一键回滚（默认开）。
        const val AGENT_FILE_CHECKPOINT_ENABLED = "agent_file_checkpoint_enabled"
        const val AGENT_RUNTIME_CONFIG_JSON = "agent_runtime_config_json"
        // 换个样子 root 真换主图标（2.0.2）：桌面进程 Hook 读 remote prefs。
        const val LAUNCHER_ICON_ENABLED = "launcher_icon_enabled"
        const val LAUNCHER_ICON_NAME = "launcher_icon_name"
        const val LAUNCHER_ICON_PNG_B64 = "launcher_icon_png_b64"
        const val AGENT_DISABLED_TOOLS_JSON = "agent_disabled_tools_json"
        // 应用运行时透视 app_inspect：默认关；高级档/安全窗放行默认关，敏感过滤默认开。
        const val AGENT_APP_INSPECT_ENABLED = "agent_app_inspect_enabled"
        const val AGENT_APP_INSPECT_ADVANCED = "agent_app_inspect_advanced"
        const val AGENT_APP_INSPECT_ALLOW_SECURE = "agent_app_inspect_allow_secure_window"
        const val AGENT_APP_INSPECT_REDACT = "agent_app_inspect_redact_sensitive_fields"
        const val AGENT_APP_INSPECT_BLOCKED_PACKAGES = "agent_app_inspect_blocked_packages_json"
        const val AGENT_APP_INSPECT_ALLOWED_PACKAGES = "agent_app_inspect_allowed_packages_json"

        /** 全部布尔开关及其默认值。 */
        val BOOLEAN_DEFAULTS: Map<String, Boolean> = mapOf(
            POWER_KEY_TAKEOVER to false,
            ASSISTANT_AUTO_CONFIG to false,
            // 已删除功能：默认关，且 isEnabled 恒返回 false（旧持久化 true 也不再生效）。
            GESTURE_BAR_CIRCLE_TO_SEARCH to false,
            DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
            AGENT_TERMINAL_TOOLS to true,
            AGENT_BROWSER_TOOLS to true,
            AGENT_DEVICE_DIRECT_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
            AGENT_THINKING_ENABLED to true,
            AGENT_AUTO_COMPACTION_ENABLED to true,
            AGENT_SUBAGENT_ENABLED to true,
            AGENT_LOOP_GUARD_ENABLED to true,
            AGENT_VIRTUAL_DISPLAY_ENABLED to true,
            AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH to true,
            AGENT_BROWSER_STAGE_ENABLED to true,
            AGENT_KEEP_SCREEN_ON_ENABLED to true,
            VD_KEEP_APP_BACKGROUND_ON_CLOSE to true,
            VD_KEEP_DISPLAY_ON_APP_CLEAR to false,
            VD_REUSE_LAST_DISPLAY to true,
            VD_LOCKSCREEN_CONTINUE to false,
            VD_REALTIME_OBSERVE to false,
            VD_REALTIME_CONFIRM_BEFORE_REPLY to false,
            AGENT_TASK_REPLAY_ENABLED to true,
            AGENT_TASK_INSURANCE_ENABLED to true,
            AGENT_ANSWER_REVIEW_ENABLED to true,
            AGENT_THINKING_CHINESE_TRANSLATE to true,
            AGENT_FILE_CHECKPOINT_ENABLED to true,
            AGENT_APP_INSPECT_ENABLED to false,
            AGENT_APP_INSPECT_ADVANCED to false,
            AGENT_APP_INSPECT_ALLOW_SECURE to false,
            AGENT_APP_INSPECT_REDACT to true,
        )

        /** 由 Eta Runtime 最终裁决、不要求 Xposed 框架在线的开关。 */
        val LOCAL_AGENT_KEYS: Set<String> = setOf(
            AGENT_TERMINAL_TOOLS,
            AGENT_BROWSER_TOOLS,
            AGENT_DEVICE_DIRECT_TOOLS,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
            AGENT_THINKING_ENABLED,
            AGENT_AUTO_COMPACTION_ENABLED,
            AGENT_SUBAGENT_ENABLED,
            AGENT_LOOP_GUARD_ENABLED,
            AGENT_VIRTUAL_DISPLAY_ENABLED,
            AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH,
            AGENT_BROWSER_STAGE_ENABLED,
            AGENT_KEEP_SCREEN_ON_ENABLED,
            VD_KEEP_APP_BACKGROUND_ON_CLOSE,
            VD_KEEP_DISPLAY_ON_APP_CLEAR,
            VD_REUSE_LAST_DISPLAY,
            VD_LOCKSCREEN_CONTINUE,
            VD_REALTIME_OBSERVE,
            VD_REALTIME_CONFIRM_BEFORE_REPLY,
            AGENT_TASK_REPLAY_ENABLED,
            AGENT_TASK_INSURANCE_ENABLED,
            AGENT_ANSWER_REVIEW_ENABLED,
            AGENT_THINKING_CHINESE_TRANSLATE,
            AGENT_FILE_CHECKPOINT_ENABLED,
            AGENT_APP_INSPECT_ENABLED,
            AGENT_APP_INSPECT_ADVANCED,
            AGENT_APP_INSPECT_ALLOW_SECURE,
            AGENT_APP_INSPECT_REDACT,
        )
    }

    /** Hook 进程缓存的只读 remote preferences，由 ModuleMain 在 onModuleLoaded 注入。 */
    @Volatile
    private var remote: SharedPreferences? = null

    @Volatile
    private var localAgent: SharedPreferences? = null

    /** App 进程调用：初始化不依赖 Xposed Service 的 Agent 配置。 */
    fun initLocal(context: Context) {
        if (localAgent == null) {
            synchronized(this) {
                if (localAgent == null) {
                    localAgent = context.applicationContext.getSharedPreferences(
                        LOCAL_AGENT_GROUP,
                        Context.MODE_PRIVATE,
                    ).also {
                        migrateLegacyGroupSwitchesIfNeeded(it)
                        ensureToolProfileDefault(it)
                    }
                }
            }
        }
    }

    /** Hook 进程调用：缓存框架提供的只读 SharedPreferences。 */
    fun attachRemote(prefs: SharedPreferences?) {
        remote = prefs
    }

    /** Hook 进程监听框架下发的配置变化；listener 必须由调用方在进程生命周期内强引用。 */
    fun registerRemoteListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Boolean {
        val preferences = remote ?: return false
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return true
    }

    /**
     * 读取布尔开关。remote 不可用（框架未注入或调用失败）时回退各功能自己的默认值；
     * 默认值与设置页展示保持一致。
     */
    /** 已删除功能的遗留 key：无论旧持久化值如何，触发逻辑一律视为关闭。 */
    private val DEPRECATED_KEYS: Set<String> = setOf(
        Keys.POWER_KEY_TAKEOVER,
        Keys.ASSISTANT_AUTO_CONFIG,
        Keys.GESTURE_BAR_CIRCLE_TO_SEARCH,
        Keys.DOUBLE_FINGER_CIRCLE_TO_SEARCH,
    )

    fun isEnabled(key: String): Boolean {
        if (key in DEPRECATED_KEYS) return false
        val default = Keys.BOOLEAN_DEFAULTS[key] ?: true
        val preferences = if (key in Keys.LOCAL_AGENT_KEYS) localAgent ?: remote else remote
        return preferences?.getBoolean(key, default) ?: default
    }

    fun getString(key: String): String {
        return remote?.getString(key, "") ?: ""
    }

    fun launcherIconEnabled(): Boolean =
        runCatching { remote?.getBoolean(Keys.LAUNCHER_ICON_ENABLED, false) }.getOrNull() ?: false

    fun launcherIconName(): String =
        runCatching { remote?.getString(Keys.LAUNCHER_ICON_NAME, "") }.getOrNull().orEmpty()

    fun launcherIconPngBase64(): String =
        runCatching { remote?.getString(Keys.LAUNCHER_ICON_PNG_B64, "") }.getOrNull().orEmpty()

    /**
     * 会话结束后虚拟屏保留时长（分钟，-1=常驻）：运行时在会话结束时现读，
     * 设置改动下一会话即生效；旧数据缺失/类型异常回退默认 0（立即关闭），
     * 不在下拉选项内的旧值吸附到最近的选项，保证设置页显示与运行时一致。
     */
    fun virtualDisplayKeepMinutes(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): Int {
        val raw = runCatching {
            preferences?.getInt(
                Keys.AGENT_VIRTUAL_DISPLAY_KEEP_MINUTES,
                Keys.VIRTUAL_DISPLAY_KEEP_MINUTES_DEFAULT,
            )
        }.getOrNull() ?: Keys.VIRTUAL_DISPLAY_KEEP_MINUTES_DEFAULT
        if (raw == Keys.VIRTUAL_DISPLAY_KEEP_PERMANENT) return raw
        if (raw <= 0) return 0
        return Keys.VIRTUAL_DISPLAY_KEEP_MINUTES_OPTIONS
            .filter { it > 0 }
            .minByOrNull { kotlin.math.abs(it - raw) }
            ?: Keys.VIRTUAL_DISPLAY_KEEP_MINUTES_DEFAULT
    }

    /**
     * 工具档位默认值首次落盘：运行时本来就以 all 兜底，但键不存在时
     * 自检/外部读 prefs 文件会误判功能未接入；只补缺失键，不覆盖用户选择。
     */
    internal fun ensureToolProfileDefault(preferences: SharedPreferences) {
        if (!preferences.contains(Keys.AGENT_TOOL_PROFILE)) {
            preferences.edit().putString(Keys.AGENT_TOOL_PROFILE, "all").apply()
        }
    }

    fun toolProfileWire(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): String = runCatching {
        preferences?.getString(Keys.AGENT_TOOL_PROFILE, "all")
    }.getOrNull()?.takeIf { it in setOf("all", "focus_dev", "pure_chat") } ?: "all"

    /** 对话界面 + 菜单切换工具档位：与设置页下拉写同一键，下一条消息生效。 */
    // 2.2.0：工具档位响应式状态，输入框三斜线颜色随切换即时变色
    // （此前组合期直读 SharedPreferences、无重组触发，颜色不跟随）。
    private val toolProfileStateFlow = MutableStateFlow("all")
    val toolProfileState: StateFlow<String> = toolProfileStateFlow

    fun setToolProfileWire(wire: String) {
        if (wire !in setOf("all", "focus_dev", "pure_chat")) return
        localAgent?.edit()?.putString(Keys.AGENT_TOOL_PROFILE, wire)?.commit()
        toolProfileStateFlow.value = wire
    }

    /** 首次组合时用落盘值校准响应式状态。 */
    fun syncToolProfileState() {
        toolProfileStateFlow.value = toolProfileWire()
    }

    /** 双阶段编排草稿会话暂存键：首条消息建会话后迁移到真实会话 id 并清除。 */
    const val ORCHESTRATOR_DRAFT_KEY = "__draft__"

    private fun conversationOrchestratorModes(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): LinkedHashMap<String, Boolean> {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_CONVERSATION_ORCHESTRATOR_JSON, null)
        }.getOrNull().orEmpty()
        val result = LinkedHashMap<String, Boolean>()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return result
        obj.keys().forEach { key -> result[key] = obj.optBoolean(key, false) }
        return result
    }

    fun orchestratorEnabled(conversationId: String?): Boolean =
        conversationOrchestratorModes()[conversationId ?: ORCHESTRATOR_DRAFT_KEY] ?: false

    fun setOrchestratorEnabled(conversationId: String?, enabled: Boolean) {
        val local = localAgent ?: return
        val modes = conversationOrchestratorModes(local)
        val key = conversationId ?: ORCHESTRATOR_DRAFT_KEY
        modes.remove(key)
        modes[key] = enabled
        // 上限淘汰最旧条目，防 map 无限膨胀。
        while (modes.size > 200) modes.remove(modes.keys.first())
        val obj = JSONObject()
        modes.forEach { (k, v) -> obj.put(k, v) }
        local.edit().putString(Keys.AGENT_CONVERSATION_ORCHESTRATOR_JSON, obj.toString()).apply()
    }

    /** 草稿编排开关迁移到新建会话；无草稿记录时不动。 */
    fun migrateDraftOrchestrator(newConversationId: String) {
        val modes = conversationOrchestratorModes()
        val draft = modes[ORCHESTRATOR_DRAFT_KEY] ?: return
        setOrchestratorEnabled(newConversationId, draft)
        val local = localAgent ?: return
        val updated = conversationOrchestratorModes(local)
        updated.remove(ORCHESTRATOR_DRAFT_KEY)
        val obj = JSONObject()
        updated.forEach { (k, v) -> obj.put(k, v) }
        local.edit().putString(Keys.AGENT_CONVERSATION_ORCHESTRATOR_JSON, obj.toString()).apply()
    }

    fun clearDraftOrchestrator() {
        val local = localAgent ?: return
        val modes = conversationOrchestratorModes(local)
        if (modes.remove(ORCHESTRATOR_DRAFT_KEY) == null) return
        val obj = JSONObject()
        modes.forEach { (k, v) -> obj.put(k, v) }
        local.edit().putString(Keys.AGENT_CONVERSATION_ORCHESTRATOR_JSON, obj.toString()).apply()
    }

    fun vdQualitySmooth(): Boolean =
        (localAgent ?: remote)?.getString(Keys.VD_QUALITY, "clear") == "smooth"

    fun vdTrashAction(): String =
        (localAgent ?: remote)?.getString(Keys.VD_TRASH_ACTION, "close")
            ?.takeIf { it in setOf("close", "collapse", "stop") } ?: "close"

    fun vdIdleCollapseMinutes(): Int =
        runCatching { (localAgent ?: remote)?.getInt(Keys.VD_IDLE_COLLAPSE_MINUTES, 0) }
            .getOrNull()?.coerceIn(0, 120) ?: 0

    fun vdRealtimeWatchedPackage(): String =
        (localAgent ?: remote)?.getString(Keys.VD_REALTIME_WATCHED_PACKAGE, "").orEmpty()

    fun vdRealtimeDebounceMs(): Long =
        (runCatching { (localAgent ?: remote)?.getInt(Keys.VD_REALTIME_DEBOUNCE_MS, 800) }
            .getOrNull() ?: 800).coerceIn(0, 10_000).toLong()

    fun vdRealtimeRandomDelayMaxSec(): Int =
        (runCatching { (localAgent ?: remote)?.getInt(Keys.VD_REALTIME_RANDOM_DELAY_MAX_SEC, 0) }
            .getOrNull() ?: 0).coerceIn(0, 120)

    fun vdTaskIsolated(): Boolean =
        (localAgent ?: remote)?.getString(Keys.VD_TASK_ISOLATION, "shared") == "isolated"

    fun defaultReasoningEffort(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): ReasoningEffort {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_DEFAULT_REASONING_EFFORT, null)
        }.getOrNull()
        val parsed = ReasoningEffort.fromWireValue(raw)
        return if (parsed != null && parsed != ReasoningEffort.OFF) parsed else ReasoningEffort.DEFAULT
    }

    fun powerAssistantTarget(): PowerAssistantTarget = powerAssistantTarget(remote)

    @Suppress("UNUSED_PARAMETER")
    fun powerAssistantTarget(preferences: SharedPreferences?): PowerAssistantTarget {
        // 电源键长按接管已删除：恒回系统默认（OEM），旧持久化的 Gemini/Eta 选择不再触发，
        // AssistantManager 据此恢复系统默认助手。PowerAssistantTarget.resolve 保留供废弃代码与测试引用。
        return PowerAssistantTarget.OEM
    }

    @Volatile
    private var cachedRemoteService: XposedService? = null

    @Volatile
    private var cachedRemotePrefs: SharedPreferences? = null

    /**
     * 仅从进程内缓存读取已绑定服务的 RemotePreferences，避免 UI 首帧在主线程触发同步 Binder。
     */
    fun cachedRemotePreferencesForUi(service: XposedService?): SharedPreferences? {
        if (service == null) return null
        return cachedRemotePrefs?.takeIf { cachedRemoteService === service }
    }

    /**
     * UI 进程获取可写的 RemotePreferences。
     *
     * [XposedService.getRemotePreferences] 的 commit 会同步等待 binder 提交到 LSPosed
     * 数据库，失败返回 false；service 未就绪时返回 null，让 UI 保持不可写。
     */
    fun remotePreferencesForUi(service: XposedService?): SharedPreferences? {
        if (service == null) {
            cachedRemoteService = null
            cachedRemotePrefs = null
            return null
        }
        cachedRemotePrefs?.takeIf { cachedRemoteService === service }?.let { return it }
        return runCatching { service.getRemotePreferences(GROUP) }
            .getOrNull()
            ?.also { resolved ->
                cachedRemoteService = service
                cachedRemotePrefs = resolved
            }
    }

    /** Eta 设置页与 Runtime 使用的本地 Agent 配置，不依赖 LSPosed。 */
    fun localAgentPreferences(): SharedPreferences? = localAgent

    /**
     * 首次升级优先把已有 RemotePreferences 值迁入本地；之后本地值是事实源，并在框架
     * 可用时回写远端，让仍在目标进程中组装请求的 Hook 入口拿到一致的初始配置。
     */
    fun reconcileAgentPreferences(service: XposedService?) {
        val local = localAgent ?: return
        val remotePreferences = remotePreferencesForUi(service) ?: return
        val localEditor = local.edit()
        val remoteEditor = remotePreferences.edit()
        var updateLocal = false
        var updateRemote = false

        Keys.LOCAL_AGENT_KEYS.forEach { key ->
            val default = Keys.BOOLEAN_DEFAULTS.getValue(key)
            when {
                local.contains(key) -> {
                    remoteEditor.putBoolean(key, local.getBoolean(key, default))
                    updateRemote = true
                }
                remotePreferences.contains(key) -> {
                    localEditor.putBoolean(key, remotePreferences.getBoolean(key, default))
                    updateLocal = true
                }
            }
        }
        when {
            local.contains(Keys.AGENT_DISABLED_TOOLS_JSON) -> {
                remoteEditor.putString(
                    Keys.AGENT_DISABLED_TOOLS_JSON,
                    local.getString(Keys.AGENT_DISABLED_TOOLS_JSON, "[]"),
                )
                updateRemote = true
            }
            remotePreferences.contains(Keys.AGENT_DISABLED_TOOLS_JSON) -> {
                localEditor.putString(
                    Keys.AGENT_DISABLED_TOOLS_JSON,
                    remotePreferences.getString(Keys.AGENT_DISABLED_TOOLS_JSON, "[]"),
                )
                updateLocal = true
            }
        }
        if (updateLocal) localEditor.commit()
        if (updateRemote) runCatching { remoteEditor.commit() }
    }

    /** 将运行时工具名映射为工具列表中的主开关标识，确保同一能力的不同动作变体受同一开关约束。 */
    fun canonicalToolSwitchId(toolName: String): String = when (toolName) {
        "tap" -> "tap_area"
        "long_press_element" -> "long_press"
        "scroll_element" -> "scroll"
        "input_text", "replace_text", "clear_text", "paste_text" -> "type_text"
        "wait", "wait_for_package" -> "wait_for_text"
        "browser_read", "browser_interact", "browser_screenshot" -> "browser_use"
        "search_coloros_notes" -> AgentConsolidatedTools.parentOf("search_notes")?.name ?: "search_notes"
        "search_coloros_memories" -> AgentConsolidatedTools.parentOf("search_system_memories")?.name ?: "search_system_memories"
        else -> {
            val canonical = PersonalSearchTools.canonical(toolName)
            AgentConsolidatedTools.parentOf(canonical)?.name ?: canonical
        }
    }

    fun disabledTools(preferences: SharedPreferences? = localAgent ?: remote): Set<String> {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_DISABLED_TOOLS_JSON, null)
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            buildSet(array.length()) {
                for (index in 0 until array.length()) {
                    val item = array.optString(index).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptySet())
    }

    fun isToolEnabledInSet(toolName: String, disabled: Set<String>): Boolean {
        if (disabled.isEmpty()) return true
        val canonical = canonicalToolSwitchId(toolName)
        if (toolName in disabled || canonical in disabled) return false
        val legacyChildren = AgentConsolidatedTools.legacyToolNamesFor(canonical)
        if (legacyChildren.isNotEmpty() && legacyChildren.all { it in disabled }) return false
        return true
    }

    fun isToolEnabled(
        toolName: String,
        preferences: SharedPreferences? = localAgent ?: remote,
    ): Boolean = isToolEnabledInSet(toolName, disabledTools(preferences))

    fun applyToolToggle(
        current: Set<String>,
        toolNames: Collection<String>,
        enabled: Boolean,
    ): Set<String> = current.toMutableSet().apply {
        toolNames.forEach { rawName ->
            val canonical = canonicalToolSwitchId(rawName)
            if (enabled) {
                remove(rawName)
                remove(canonical)
                removeAll(AgentConsolidatedTools.legacyToolNamesFor(canonical))
            } else {
                add(canonical)
            }
        }
    }

    fun setToolEnabled(
        toolName: String,
        enabled: Boolean,
        service: XposedService? = null,
    ): Boolean = setToolsEnabled(listOf(toolName), enabled, service)

    fun setToolsEnabled(
        toolNames: Collection<String>,
        enabled: Boolean,
        service: XposedService? = null,
    ): Boolean {
        val local = localAgent ?: return false
        val updated = applyToolToggle(disabledTools(local), toolNames, enabled)
        val encoded = JSONArray(updated.sorted()).toString()
        val editor = local.edit().putString(Keys.AGENT_DISABLED_TOOLS_JSON, encoded)
        LEGACY_TOOL_GROUP_KEYS.forEach { key ->
            if (local.contains(key) && !local.getBoolean(key, true)) {
                editor.putBoolean(key, true)
            }
        }
        val committed = runCatching { editor.commit() }.getOrDefault(false)
        if (committed && service != null) {
            reconcileAgentPreferences(service)
        }
        return committed
    }

    private fun migrateLegacyGroupSwitchesIfNeeded(local: SharedPreferences) {
        if (local.contains(Keys.AGENT_DISABLED_TOOLS_JSON)) return
        val disabledLegacyGroups = LEGACY_TOOL_GROUP_KEYS.filter { key ->
            local.contains(key) && !local.getBoolean(key, true)
        }
        if (disabledLegacyGroups.isEmpty()) return
        val migratedDisabled = linkedSetOf<String>()
        if (Keys.AGENT_BROWSER_TOOLS in disabledLegacyGroups) {
            migratedDisabled += listOf("web_search", "fetch_url", "browser_use")
        }
        if (Keys.AGENT_TERMINAL_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentTerminalToolCatalog.names
            migratedDisabled += AgentFileToolCatalog.names
            migratedDisabled += "read_image"
        }
        if (Keys.AGENT_DEVICE_DIRECT_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentPhoneToolCatalog.direct
            migratedDisabled += listOf(
                "set_alarm", "set_timer", "device_status", "inspect_app",
                "network_info", "top_memory_apps", "top_storage_apps",
                "media_control", "set_volume",
            )
        }
        if (Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS in disabledLegacyGroups) {
            migratedDisabled += PersonalSearchTools.names
            migratedDisabled += AgentPhoneToolCatalog.reads
            migratedDisabled += listOf(
                "read_personal_item", "summarize_bills", "get_setting", "wifi_credentials",
                "recent_notifications", "search_notification_history", "recent_app_activity",
                "app_usage_summary", "get_current_location", "get_device_environment",
                "list_alarms", "list_active_timers", "search_clipboard_history",
                "get_health_summary", "read_sms_code", "get_logcat", "search_media",
                "search_audio", "search_recordings", "search_files", "search_calendar_events",
                "search_contacts", "search_call_history", "search_messages", "search_downloads",
                "search_notes", "search_coloros_recordings", "search_recording_summaries",
                "search_system_memories", "search_saved_places", "search_personal_orders",
                "search_qq_chat_images", "search_wechat_chat_images",
            )
        }
        if (Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentPhoneToolCatalog.writes
            migratedDisabled += listOf("set_setting", "set_device_state", "app_state_control")
        }
        val editor = local.edit()
            .putString(Keys.AGENT_DISABLED_TOOLS_JSON, JSONArray(migratedDisabled.sorted()).toString())
        disabledLegacyGroups.forEach { key -> editor.putBoolean(key, true) }
        runCatching { editor.commit() }
    }

    private val LEGACY_TOOL_GROUP_KEYS = listOf(
        Keys.AGENT_TERMINAL_TOOLS,
        Keys.AGENT_BROWSER_TOOLS,
        Keys.AGENT_DEVICE_DIRECT_TOOLS,
        Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
        Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
    )
}
