package io.github.mangi.eta.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 聊天输入草稿的纯逻辑：key 生成、长度上限、恢复/清除判定。
 * 与 Android 存储解耦，便于单元测试。
 */
internal object ChatDraftPolicy {
    /** 单条草稿长度上限，超出截断，避免异常长文本撑爆 DataStore。 */
    const val MAX_DRAFT_CHARS = 10_000

    /** 输入变化后防抖写入的等待时长。 */
    const val DEBOUNCE_MS = 500L

    private const val KEY_PREFIX = "chat_draft_v1"

    /**
     * 草稿存储 key。
     *
     * 已绑定会话按 conversationId 隔离；尚未落盘的新会话（selectedConversationId == null）
     * 按项目维度隔离：项目内新建对话的草稿不串到普通新对话，反之亦然。
     */
    fun keyFor(conversationId: String?, draftProjectId: String?): String = when {
        conversationId != null -> "$KEY_PREFIX:conv:$conversationId"
        draftProjectId != null -> "$KEY_PREFIX:new:project:$draftProjectId"
        else -> "$KEY_PREFIX:new"
    }

    /** 截断到上限；空文本归一为 null，表示应删除该 key 而不是存空串。 */
    fun normalize(text: String): String? =
        text.take(MAX_DRAFT_CHARS).takeIf { it.isNotEmpty() }

    /**
     * 是否把恢复出的草稿写入输入框。
     *
     * - [forceSync]（新建对话等输入框组件可能未重建的时机）总是写入，哪怕是清空，
     *   避免上一个草稿的文本残留在输入框里被误存到新 key。
     * - [restored] 为 null 表示磁盘上从未存过该 key 的草稿，不覆盖内存中已有的
     *   程序化输入（如分支会话带入的 draftText）。
     * - 当前输入非空且既不等于恢复值、也不是上次由恢复写入的值时，说明其间有
     *   程序化填充（如分享内容合并），不覆盖。
     */
    fun shouldApplyRestore(
        currentInput: String,
        lastAppliedInput: String?,
        restored: String?,
        forceSync: Boolean,
    ): Boolean {
        if (forceSync) return true
        if (restored == null) return false
        if (currentInput.isEmpty()) return true
        if (currentInput == restored) return true
        return currentInput == lastAppliedInput
    }

    /**
     * 发送后是否清除该会话草稿。
     *
     * 只有当发出的文本就是草稿本身（或草稿为空）时才清除；建议词点击等
     * 与输入框草稿无关的发送不清除用户未发出的草稿。编辑已发送消息后发出时，
     * 发出文本等于当前输入（编辑内容），同样清除编辑前的草稿。
     */
    fun shouldClearAfterSend(
        cachedDraft: String?,
        submittedText: String?,
        currentInput: String,
    ): Boolean {
        if (cachedDraft.isNullOrEmpty()) return true
        if (submittedText == null) return true
        val submitted = submittedText.trim()
        if (submitted == cachedDraft.trim()) return true
        return currentInput.isNotEmpty() && submitted == currentInput.trim()
    }
}

/** 草稿存储抽象；生产实现为 DataStore Preferences，测试可用内存实现。 */
internal interface ChatDraftStorage {
    suspend fun load(key: String): String?
    suspend fun save(key: String, text: String)
    suspend fun clear(key: String)
}

private val Context.chatDraftDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "eta_chat_drafts")

/**
 * 基于独立 DataStore Preferences 文件（eta_chat_drafts）的草稿存储。
 *
 * 不复用 SettingsDataStore：其 DataStore 实例为私有，且草稿是高频写入的用户内容，
 * 与设置分离可避免互相影响；也不走 Prefs——那是 Hook/远程配置通道，草稿不应进入。
 */
internal class DataStoreChatDraftStorage(context: Context) : ChatDraftStorage {
    private val appContext = context.applicationContext

    override suspend fun load(key: String): String? {
        val preferences = appContext.chatDraftDataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .first()
        return preferences[stringPreferencesKey(key)]?.let(ChatDraftPolicy::normalize)
    }

    override suspend fun save(key: String, text: String) {
        val normalized = ChatDraftPolicy.normalize(text)
        appContext.chatDraftDataStore.edit { preferences ->
            if (normalized == null) {
                preferences.remove(stringPreferencesKey(key))
            } else {
                preferences[stringPreferencesKey(key)] = normalized
            }
        }
    }

    override suspend fun clear(key: String) {
        appContext.chatDraftDataStore.edit { preferences ->
            preferences.remove(stringPreferencesKey(key))
        }
    }
}

/**
 * 草稿的内存缓存 + 防抖写入 + 恢复时序守卫。
 *
 * 输入框的实时文本只存在于 Compose 的 TextFieldState 中（避免每字符重组消息流），
 * 因此本类不持有 UI 状态，只负责：记录最新草稿（缓存，供切会话同步恢复）、
 * 防抖落盘、以及异步恢复时不覆盖用户其间的新输入。
 *
 * 所有方法应在主线程调用（与 AgentAppState 的状态变更一致）；落盘在 IO 线程串行执行，
 * 写入按入队顺序链式 join，避免“清除”被更早的防抖保存反超而复活草稿。
 */
internal class ChatDraftController(
    private val scope: CoroutineScope,
    private val storage: ChatDraftStorage,
    private val debounceMs: Long = ChatDraftPolicy.DEBOUNCE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    /** key -> 最新草稿；空串表示已知无草稿，缺失表示尚未从磁盘加载。 */
    private val cache = mutableMapOf<String, String>()

    /** key -> 上次由恢复/程序化填充写入输入框的文本，用于识别程序化输入。 */
    private val lastApplied = mutableMapOf<String, String>()

    /** 待落盘写入；value 为 null 表示删除。同一 key 只保留最新一次（防抖合并）。 */
    private val pendingWrites = mutableMapOf<String, String?>()

    private var debounceJob: Job? = null
    private var writeJob: Job? = null

    /** 每次用户输入/程序化填充/新恢复请求都递增，作废在途的异步恢复。 */
    private var restoreVersion = 0L

    fun cachedDraft(key: String): String? = cache[key]

    /** 用户在输入框打字。只更新缓存并防抖落盘，不回写 UI 状态。 */
    fun noteUserEdit(key: String, text: String) {
        restoreVersion += 1
        val normalized = ChatDraftPolicy.normalize(text)
        cache[key] = normalized.orEmpty()
        pendingWrites[key] = normalized
        scheduleFlush()
    }

    /** 程序化把文本填入输入框（预填、撤回排队消息、分支带入等），视为该会话草稿。 */
    fun noteProgrammaticInput(key: String, text: String) {
        restoreVersion += 1
        val normalized = ChatDraftPolicy.normalize(text)
        cache[key] = normalized.orEmpty()
        lastApplied[key] = normalized.orEmpty()
        pendingWrites[key] = normalized
        scheduleFlush()
    }

    /**
     * 恢复 [key] 的草稿并通过 [apply] 写入输入框。
     *
     * 缓存命中时同步 apply；否则异步读盘，读回时若其间发生用户输入、更新的恢复请求，
     * 或 [isStillCurrent] 为 false（已切走/进入消息编辑），则放弃写入，用户新输入优先。
     * 是否真正覆盖当前输入由 [ChatDraftPolicy.shouldApplyRestore] 判定。
     */
    fun restore(
        key: String,
        forceSync: Boolean = false,
        isStillCurrent: () -> Boolean,
        currentInput: () -> String,
        apply: (String) -> Unit,
    ) {
        val version = ++restoreVersion
        val cached = cache[key]
        if (cached != null) {
            applyIfAllowed(key, cached, forceSync, currentInput(), apply)
            return
        }
        scope.launch(ioDispatcher) {
            // 先等在途写入落盘，保证读到的是最新草稿而不是被防抖延迟的旧值。
            writeJob?.join()
            val loaded = try {
                storage.load(key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.warn(
                    "Chat draft load failed: type=${failure.safeLogType()}",
                )
                null
            }
            withContext(mainDispatcher) {
                if (version != restoreVersion || !isStillCurrent()) return@withContext
                // 其间可能已由输入/填充写入缓存，此时以缓存为准，不用读盘结果覆盖。
                val latest = cache[key]
                if (latest != null) {
                    applyIfAllowed(key, latest, forceSync, currentInput(), apply)
                } else {
                    cache[key] = loaded.orEmpty()
                    applyIfAllowed(key, loaded, forceSync, currentInput(), apply)
                }
            }
        }
    }

    /** 发送成功后按 [ChatDraftPolicy.shouldClearAfterSend] 判定是否清除草稿。 */
    fun clearAfterSend(key: String, submittedText: String?, currentInput: String) {
        if (ChatDraftPolicy.shouldClearAfterSend(cache[key], submittedText, currentInput)) {
            clear(key)
        }
    }

    /** 立即清除草稿（发送/删除会话），不等防抖，并作废在途恢复以免草稿复活。 */
    fun clear(key: String) {
        restoreVersion += 1
        cache[key] = ""
        lastApplied[key] = ""
        pendingWrites[key] = null
        flushPending()
    }

    fun clearAll(keys: Collection<String>) {
        keys.forEach(::clear)
    }

    /** 备份导入等整体重载后丢弃缓存，下次恢复重新读盘。 */
    fun invalidateCache() {
        restoreVersion += 1
        cache.clear()
        lastApplied.clear()
    }

    /** 立即落盘全部待写草稿（切会话等时机调用，避免防抖窗口内被杀丢草稿）。 */
    fun flushPending() {
        debounceJob?.cancel()
        debounceJob = null
        if (pendingWrites.isEmpty()) return
        val writes = pendingWrites.toMap()
        pendingWrites.clear()
        enqueueWrites(writes)
    }

    private fun applyIfAllowed(
        key: String,
        restored: String?,
        forceSync: Boolean,
        currentInput: String,
        apply: (String) -> Unit,
    ) {
        if (!ChatDraftPolicy.shouldApplyRestore(
                currentInput = currentInput,
                lastAppliedInput = lastApplied[key],
                restored = restored,
                forceSync = forceSync,
            )
        ) {
            return
        }
        val text = restored.orEmpty()
        lastApplied[key] = text
        apply(text)
    }

    private fun scheduleFlush() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceMs)
            flushPending()
        }
    }

    private fun enqueueWrites(writes: Map<String, String?>) {
        val previous = writeJob
        writeJob = scope.launch(ioDispatcher) {
            previous?.join()
            for ((key, text) in writes) {
                try {
                    if (text == null) storage.clear(key) else storage.save(key, text)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    // 草稿是尽力而为的体验优化，落盘失败不打断聊天主流程。
                    AndroidAgentLogger.warn(
                        "Chat draft save failed: type=${failure.safeLogType()}",
                    )
                }
            }
        }
    }
}
