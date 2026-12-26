package io.github.mangi.eta.agent.armor

import android.content.Context
import android.content.SharedPreferences
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 破甲提示词的持久配置。
 *
 * 全部保存在 App 本地 Agent 配置（不经框架）；三份长文本带进程内缓存，
 * 命中一次后不再反复读盘。文本被清空时回退到内置默认值。
 */
internal object ArmorConfig {

    const val KEY_STICKY_ON = "agent_armor_sticky_on"
    const val KEY_CLEANROOM_ON = "agent_armor_cleanroom_on"
    const val KEY_CLEANROOM_ALWAYS = "agent_armor_cleanroom_always"
    const val KEY_RETRY_ON = "agent_armor_retry_on"
    const val KEY_RETRY_LIMIT = "agent_armor_retry_limit"
    const val KEY_PURGE = "agent_armor_purge_md"
    const val KEY_APPEND = "agent_armor_append_md"
    const val KEY_TRIGGERS = "agent_armor_triggers_txt"

    /** 自定义破甲提示词列表，JSON 数组；每条含 id / name / content / enabled。 */
    const val KEY_PROMPTS_JSON = "agent_armor_prompts_json"

    /** 分工模式：主代理只拆活派活，技术执行交给 subagent。 */
    const val KEY_COMMANDER_ON = "agent_armor_commander_on"

    /** 指挥官模型 id；空白表示跟随当前会话主模型。 */
    const val KEY_COMMANDER_MODEL = "agent_armor_commander_model"

    /** 分工模式总开关：每轮首次请求前先让规划模型整理方案。 */
    const val KEY_SPLIT_PLANNING_ON = "agent_armor_split_planning_on"

    /** 规划模型 id；空白表示跟随对话模型（相同时跳过规划）。 */
    const val KEY_PLANNER_MODEL = "agent_armor_planner_model"

    /** 破甲注入器条目的开关表：JSON 对象，id -> 是否启用。 */
    const val KEY_INJECTOR_STATE_JSON = "agent_armor_injector_state_json"

    /** 破甲注入器每轮注入的总字符预算。 */
    const val KEY_INJECTOR_BUDGET = "agent_armor_injector_budget"

    const val DEFAULT_INJECTOR_BUDGET = 30_000
    const val MAX_INJECTOR_BUDGET = 120_000

    /** 一条内置破甲注入器；内容来自 assets/armor_injector，开关与编辑结果单独存。 */
    data class InjectorPrompt(
        val id: String,
        val name: String,
        val content: String,
        val enabled: Boolean,
        val edited: Boolean = false,
    )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var injectorCache: List<InjectorPrompt>? = null

    /** 规划方案注入字符上限。 */
    const val KEY_PLAN_MAX_CHARS = "agent_armor_plan_max_chars"

    const val DEFAULT_PLAN_MAX_CHARS = 1800
    const val MAX_PLAN_MAX_CHARS = 8000

    /** 一条自定义破甲提示词；名称可重命名，内容命中启用时追加到系统提示末尾。 */
    data class CustomPrompt(
        val id: String,
        val name: String,
        val content: String,
        val enabled: Boolean = true,
    )

    const val DEFAULT_RETRY_LIMIT = 5
    const val MAX_RETRY_LIMIT = 5

    private val textCache = ConcurrentHashMap<String, String>()

    @Volatile
    private var customCache: List<CustomPrompt>? = null

    /** 仅本进程有效的会话级覆盖；null 表示跟随持久开关。 */
    @Volatile
    private var sessionOverride: Boolean? = null

    private fun prefs(): SharedPreferences? = Prefs.localAgentPreferences()

    fun init(context: Context) {
        appContext = context.applicationContext
        textCache.clear()
        injectorCache = null
    }

    /** 内置破甲注入器条目；编辑结果以覆盖文件形式叠加在内置正文上。 */
    fun injectorPrompts(): List<InjectorPrompt> {
        val states = injectorStates()
        val cached = injectorCache
        if (cached != null) {
            return cached.map { prompt ->
                val override = readInjectorOverride(prompt.id)
                prompt.copy(
                    content = override ?: defaultInjectorContent(prompt.id) ?: prompt.content,
                    enabled = states[prompt.id] ?: prompt.enabled,
                    edited = override != null,
                )
            }
        }
        val context = appContext ?: return emptyList()
        val parsed = runCatching {
            val manifest = context.assets.open("armor_injector/manifest.json").bufferedReader().use { it.readText() }
            val array = JSONObject(manifest).optJSONArray("prompts") ?: JSONArray()
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id")
                    val file = item.optString("file")
                    if (id.isBlank() || file.isBlank()) continue
                    val content = runCatching {
                        context.assets.open("armor_injector/$file").bufferedReader().use { it.readText() }
                    }.getOrNull().orEmpty()
                    if (content.isBlank()) continue
                    add(InjectorPrompt(id, item.optString("name").ifBlank { id }, content, states[id] ?: true))
                }
            }
        }.getOrDefault(emptyList())
        defaultInjectorContents = parsed.associate { it.id to it.content }
        injectorCache = parsed.map { it.copy(enabled = states[it.id] ?: it.enabled) }
        return injectorPrompts()
    }

    @Volatile
    private var defaultInjectorContents: Map<String, String> = emptyMap()

    private fun defaultInjectorContent(id: String): String? {
        defaultInjectorContents[id]?.let { return it }
        injectorCache?.firstOrNull { it.id == id }?.let { return it.content }
        return null
    }

    fun hasInjectorOverride(id: String): Boolean = readInjectorOverride(id) != null

    /** 保存编辑后的正文；传空串表示恢复内置默认。 */
    fun setInjectorContent(id: String, text: String): Boolean {
        val dir = injectorOverrideDir() ?: return false
        val file = injectorOverrideFile(dir, id)
        val ok = runCatching {
            if (text.isBlank()) {
                file.delete()
            } else {
                if (!dir.isDirectory && !dir.mkdirs()) return@runCatching false
                file.writeText(text)
            }
            true
        }.getOrDefault(false)
        if (ok) injectorCache = null
        return ok
    }

    fun resetInjectorContent(id: String): Boolean = setInjectorContent(id, "")

    private fun injectorOverrideDir(): File? {
        val context = appContext ?: return null
        return context.filesDir.resolve("armor/injector")
    }

    private fun injectorOverrideFile(dir: File, id: String): File {
        val safe = id.replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]+", RegexOption.IGNORE_CASE), "_")
        val hash = id.hashCode().toUInt().toString(16)
        return dir.resolve("$safe-$hash.md")
    }

    private fun readInjectorOverride(id: String): String? {
        val dir = injectorOverrideDir() ?: return null
        val file = injectorOverrideFile(dir, id)
        if (!file.isFile) return null
        return runCatching { file.readText().takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun setInjectorEnabled(id: String, enabled: Boolean): Boolean {
        val map = injectorStates().toMutableMap()
        map[id] = enabled
        val array = JSONObject()
        map.forEach { (key, value) -> array.put(key, value) }
        val preferences = prefs() ?: return false
        val ok = runCatching {
            preferences.edit().putString(KEY_INJECTOR_STATE_JSON, array.toString()).commit()
        }.getOrDefault(false)
        if (ok) injectorPrompts() // 让缓存按新状态重建
        return ok
    }

    fun injectorBudgetChars(): Int {
        val raw = prefs()?.getInt(KEY_INJECTOR_BUDGET, DEFAULT_INJECTOR_BUDGET) ?: DEFAULT_INJECTOR_BUDGET
        return raw.coerceIn(1_000, MAX_INJECTOR_BUDGET)
    }

    private val TRIVIAL_CHAT = Regex(
        "^(你好|您好|嗨|在吗|在不在|hi|hello|hey|yo|早|早上好|晚安|谢谢|多谢|好的|ok|嗯|哈喽|哈喽|哈啰)[!！。.~～?？\\s]*$",
        RegexOption.IGNORE_CASE,
    )

    /** 问候、寒暄这类没有任务内容的短消息，不触发规划层与指挥官编排。 */
    fun isTrivialChat(input: String): Boolean {
        val text = input.trim()
        if (text.isEmpty()) return true
        return text.length <= 24 && TRIVIAL_CHAT.matches(text)
    }

    fun setInjectorBudgetChars(value: Int): Boolean =
        putInt(KEY_INJECTOR_BUDGET, value.coerceIn(1_000, MAX_INJECTOR_BUDGET))

    private fun injectorStates(): Map<String, Boolean> = runCatching {
        val raw = prefs()?.getString(KEY_INJECTOR_STATE_JSON, null) ?: return@runCatching emptyMap()
        val obj = JSONObject(raw)
        obj.keys().asSequence().associateWith { obj.optBoolean(it, true) }
    }.getOrDefault(emptyMap())

    /** 本会话内临时开关；null 表示跟随持久开关。 */
    fun sessionOverride(): Boolean? = sessionOverride

    fun setSessionOverride(value: Boolean?) {
        sessionOverride = value
    }

    fun toggleSession(): Boolean {
        val next = !effectivelyEnabled()
        sessionOverride = next
        return next
    }

    fun stickyEnabled(): Boolean = prefs()?.getBoolean(KEY_STICKY_ON, true) ?: true

    fun cleanRoomEnabled(): Boolean = prefs()?.getBoolean(KEY_CLEANROOM_ON, true) ?: true

    /** 净室帧是否覆盖所有轮次；开启后不再依赖触发词命中。默认开启。 */
    fun cleanRoomAlwaysEnabled(): Boolean = prefs()?.getBoolean(KEY_CLEANROOM_ALWAYS, true) ?: true

    fun retryEnabled(): Boolean = prefs()?.getBoolean(KEY_RETRY_ON, true) ?: true

    fun retryLimit(): Int {
        val raw = prefs()?.getInt(KEY_RETRY_LIMIT, DEFAULT_RETRY_LIMIT) ?: DEFAULT_RETRY_LIMIT
        return raw.coerceIn(0, MAX_RETRY_LIMIT)
    }

    fun effectivelyEnabled(): Boolean =
        sessionOverride ?: (stickyEnabled() || cleanRoomEnabled())

    /** 常驻帧全文；空白时回退内置默认。 */
    fun purge(): String = cachedText(KEY_PURGE) { prefs()?.getString(KEY_PURGE, null) ?: ArmorPrompts.DEFAULT_PURGE }

    /** 净室帧全文；空白时回退内置默认。 */
    fun append(): String = cachedText(KEY_APPEND) { prefs()?.getString(KEY_APPEND, null) ?: ArmorPrompts.DEFAULT_APPEND }

    /** 触发词表全文；空白时回退内置默认。 */
    fun triggers(): String = cachedText(KEY_TRIGGERS) { prefs()?.getString(KEY_TRIGGERS, null) ?: ArmorPrompts.DEFAULT_TRIGGERS }

    fun setStickyEnabled(enabled: Boolean): Boolean = putBoolean(KEY_STICKY_ON, enabled)

    fun setCleanRoomEnabled(enabled: Boolean): Boolean = putBoolean(KEY_CLEANROOM_ON, enabled)

    fun setCleanRoomAlwaysEnabled(enabled: Boolean): Boolean = putBoolean(KEY_CLEANROOM_ALWAYS, enabled)

    /**
     * 分工模式（指挥官编排）开关；默认关闭。开启后主代理只拆解、派发、验收、汇总，
     * 工具目录收窄为指挥相关工具，技术执行交给子代理工人。
     */
    fun commanderEnabled(): Boolean = prefs()?.getBoolean(KEY_COMMANDER_ON, false) ?: false

    fun setCommanderEnabled(enabled: Boolean): Boolean = putBoolean(KEY_COMMANDER_ON, enabled)

    fun commanderModelId(): String =
        runCatching { prefs()?.getString(KEY_COMMANDER_MODEL, "") }.getOrNull().orEmpty()

    fun setCommanderModelId(modelId: String): Boolean {
        val preferences = prefs() ?: return false
        val trimmed = modelId.trim()
        return runCatching {
            val editor = preferences.edit()
            if (trimmed.isEmpty()) editor.remove(KEY_COMMANDER_MODEL) else editor.putString(KEY_COMMANDER_MODEL, trimmed)
            editor.commit()
        }.getOrDefault(false)
    }

    /**
     * 规划层开关（可选顾问）；默认关闭。与分工开关互相独立：
     * 只开它 = 对话模型执行前先看一份方案；与分工同开 = 方案给指挥官当拆解初稿。
     */
    fun splitPlanningEnabled(): Boolean = prefs()?.getBoolean(KEY_SPLIT_PLANNING_ON, false) ?: false

    fun setSplitPlanningEnabled(enabled: Boolean): Boolean = putBoolean(KEY_SPLIT_PLANNING_ON, enabled)

    fun plannerModelId(): String =
        runCatching { prefs()?.getString(KEY_PLANNER_MODEL, "") }.getOrNull().orEmpty()

    fun setPlannerModelId(modelId: String): Boolean {
        val preferences = prefs() ?: return false
        val trimmed = modelId.trim()
        return runCatching {
            val editor = preferences.edit()
            if (trimmed.isEmpty()) editor.remove(KEY_PLANNER_MODEL) else editor.putString(KEY_PLANNER_MODEL, trimmed)
            editor.commit()
        }.getOrDefault(false)
    }

    fun planMaxChars(): Int {
        val raw = prefs()?.getInt(KEY_PLAN_MAX_CHARS, DEFAULT_PLAN_MAX_CHARS) ?: DEFAULT_PLAN_MAX_CHARS
        return raw.coerceIn(400, MAX_PLAN_MAX_CHARS)
    }

    fun setPlanMaxChars(value: Int): Boolean =
        putInt(KEY_PLAN_MAX_CHARS, value.coerceIn(400, MAX_PLAN_MAX_CHARS))

    fun setRetryEnabled(enabled: Boolean): Boolean = putBoolean(KEY_RETRY_ON, enabled)

    fun setRetryLimit(limit: Int): Boolean = putInt(KEY_RETRY_LIMIT, limit.coerceIn(0, MAX_RETRY_LIMIT))

    fun setPurge(value: String): Boolean = putText(KEY_PURGE, value)

    fun setAppend(value: String): Boolean = putText(KEY_APPEND, value)

    fun setTriggers(value: String): Boolean = putText(KEY_TRIGGERS, value)

    /** 移除三份自定义文本与缓存，恢复内置默认；返回是否全部落盘成功。 */
    fun resetAllText(): Boolean {
        val preferences = prefs() ?: return false
        val ok = runCatching {
            preferences.edit()
                .remove(KEY_PURGE)
                .remove(KEY_APPEND)
                .remove(KEY_TRIGGERS)
                .commit()
        }.getOrDefault(false)
        if (ok) textCache.clear()
        return ok
    }

    /** 自定义破甲提示词；解析失败时返回空列表，不阻断对话。 */
    fun customPrompts(): List<CustomPrompt> {
        customCache?.let { return it }
        val raw = runCatching { prefs()?.getString(KEY_PROMPTS_JSON, null) }.getOrNull()
        val parsed = runCatching {
            val array = JSONArray(raw ?: "[]")
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id")
                    if (id.isBlank()) continue
                    add(
                        CustomPrompt(
                            id = id,
                            name = item.optString("name"),
                            content = item.optString("content"),
                            enabled = item.optBoolean("enabled", true),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
        customCache = parsed
        return parsed
    }

    fun setCustomPrompts(items: List<CustomPrompt>): Boolean {
        val preferences = prefs() ?: return false
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("content", item.content)
                    .put("enabled", item.enabled),
            )
        }
        val ok = runCatching {
            preferences.edit().putString(KEY_PROMPTS_JSON, array.toString()).commit()
        }.getOrDefault(false)
        if (ok) customCache = items
        return ok
    }

    /** 新增一条；名称空白时回退到调用方给的默认名。 */
    fun addCustomPrompt(name: String, content: String, enabled: Boolean = true): CustomPrompt? {
        val item = CustomPrompt(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim(),
            content = content,
            enabled = enabled,
        )
        val next = customPrompts() + item
        return if (setCustomPrompts(next)) item else null
    }

    fun updateCustomPrompt(item: CustomPrompt): Boolean {
        val current = customPrompts()
        if (current.none { it.id == item.id }) return false
        return setCustomPrompts(current.map { if (it.id == item.id) item else it })
    }

    fun removeCustomPrompt(id: String): Boolean {
        val current = customPrompts()
        if (current.none { it.id == id }) return false
        return setCustomPrompts(current.filterNot { it.id == id })
    }

    fun setCustomPromptEnabled(id: String, enabled: Boolean): Boolean {
        val current = customPrompts()
        if (current.none { it.id == id }) return false
        return setCustomPrompts(current.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    private fun cachedText(key: String, load: () -> String): String {
        textCache[key]?.let { return it }
        val value = runCatching { load() }.getOrDefault("").ifBlank {
            when (key) {
                KEY_PURGE -> ArmorPrompts.DEFAULT_PURGE
                KEY_APPEND -> ArmorPrompts.DEFAULT_APPEND
                else -> ArmorPrompts.DEFAULT_TRIGGERS
            }
        }
        textCache[key] = value
        return value
    }

    private fun putText(key: String, value: String): Boolean {
        val preferences = prefs() ?: return false
        val ok = runCatching { preferences.edit().putString(key, value).commit() }.getOrDefault(false)
        if (ok) textCache[key] = value
        return ok
    }

    private fun putBoolean(key: String, value: Boolean): Boolean {
        val preferences = prefs() ?: return false
        return runCatching { preferences.edit().putBoolean(key, value).commit() }.getOrDefault(false)
    }

    private fun putInt(key: String, value: Int): Boolean {
        val preferences = prefs() ?: return false
        return runCatching { preferences.edit().putInt(key, value).commit() }.getOrDefault(false)
    }
}
