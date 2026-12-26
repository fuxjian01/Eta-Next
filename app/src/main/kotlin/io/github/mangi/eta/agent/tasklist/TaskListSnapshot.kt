package io.github.mangi.eta.agent.tasklist

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Immutable
@Serializable
internal enum class TaskListItemStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    FAILED,

    /** 因用户插话改变方向等原因被主动放弃的步骤：已收尾，但不是失败。 */
    SKIPPED,
}

@Immutable
@Serializable
internal data class TaskListItemSnapshot(
    val id: String,
    val title: String,
    val status: TaskListItemStatus,
    val detail: String? = null,
)

/**
 * 实时任务清单快照：通过既有的 `ToolResult.command` / `ToolActivityMessageUi.command` 通道传递，
 * 零 IPC 改动、零数据库迁移，同时支持实时底部悬浮进度条与「工作过程」时间线归档。
 */
@Immutable
@Serializable
internal data class TaskListSnapshot(
    val version: Int = VERSION,
    val title: String? = null,
    val items: List<TaskListItemSnapshot> = emptyList(),
) {
    val totalCount: Int get() = items.size
    val completedCount: Int get() = items.count { it.status == TaskListItemStatus.COMPLETED }
    val failedCount: Int get() = items.count { it.status == TaskListItemStatus.FAILED }
    val skippedCount: Int get() = items.count { it.status == TaskListItemStatus.SKIPPED }
    val currentRunningItem: TaskListItemSnapshot?
        get() = items.firstOrNull { it.status == TaskListItemStatus.IN_PROGRESS }
    val allCompleted: Boolean
        get() = items.isNotEmpty() && items.all { it.status == TaskListItemStatus.COMPLETED }

    /** 全部步骤已收尾（完成或因改方向跳过），进度条可按完成态展示。 */
    val isSettled: Boolean
        get() = items.isNotEmpty() && items.all {
            it.status == TaskListItemStatus.COMPLETED || it.status == TaskListItemStatus.SKIPPED
        }

    fun encode(): String = json.encodeToString(this)

    companion object {
        const val VERSION = 1
        private const val MAX_ITEMS = 24

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun decode(raw: String?): TaskListSnapshot? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val decoded = runCatching { json.decodeFromString<TaskListSnapshot>(trimmed) }.getOrNull()
            if (decoded != null && decoded.items.isNotEmpty()) {
                return decoded
            }
            return fromArgumentsJson(trimmed)
        }

        fun fromArgumentsJson(rawArgs: String?): TaskListSnapshot? {
            val trimmed = rawArgs?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
            val title: String?
            val array: JsonArray
            when (root) {
                is JsonArray -> {
                    title = null
                    array = root
                }
                is JsonObject -> {
                    title = root.str("title", "name", "goal")
                    array = listOf("items", "steps", "tasks", "todos", "subtasks")
                        .firstNotNullOfOrNull { key -> root[key] as? JsonArray }
                        ?: (root.values.firstOrNull { it is JsonArray } as? JsonArray)
                        ?: return null
                }
                else -> return null
            }

            val parsedItems = array.mapIndexedNotNull { index, elem ->
                val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                val itemTitle = obj.str("title", "name", "label", "content", "step")
                    ?: return@mapIndexedNotNull null
                val itemId = obj.str("id") ?: "step_${index + 1}"
                val status = parseStatus(obj.str("status", "state"))
                val detail = obj.str("detail", "description", "note", "summary")
                TaskListItemSnapshot(
                    id = itemId,
                    title = itemTitle,
                    status = status,
                    detail = detail,
                )
            }.take(MAX_ITEMS)

            if (parsedItems.isEmpty()) return null
            return TaskListSnapshot(
                version = VERSION,
                title = title,
                items = parsedItems,
            )
        }

        private fun parseStatus(raw: String?): TaskListItemStatus = when (raw?.trim()?.lowercase()) {
            "in_progress", "running", "active", "working", "doing" -> TaskListItemStatus.IN_PROGRESS
            "completed", "done", "success", "succeeded", "finished" -> TaskListItemStatus.COMPLETED
            "failed", "error" -> TaskListItemStatus.FAILED
            "skipped", "skip", "cancelled", "canceled", "dropped", "obsolete" -> TaskListItemStatus.SKIPPED
            else -> TaskListItemStatus.PENDING
        }

        private fun JsonObject.str(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key ->
                (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }
    }
}

/**
 * 软件层实时对齐：清单快照之后已有工具成功完成、模型还没来得及
 * update_task_list 时，按工具名/参数/结果与步骤标题的关键词重合
 * 自动把对应步骤标完成并推进下一步，避免「软件已卸载、清单还显示
 * 没做完」的滞后。只剩一个未完成步骤时，任一成功工具即收尾它。
 * 无关键词重合且多步未完成时不乱猜，仍等模型更新。
 */
internal fun TaskListSnapshot.syncWithCompletedTools(
    completedToolTexts: List<String>,
): TaskListSnapshot {
    if (completedToolTexts.isEmpty() || items.isEmpty()) return this
    var current = items
    for (toolText in completedToolTexts) {
        val unfinished = current.filter {
            it.status == TaskListItemStatus.IN_PROGRESS ||
                it.status == TaskListItemStatus.PENDING
        }
        if (unfinished.isEmpty()) break
        val toolTokens = taskSyncTokens(toolText)
        val matched = unfinished.firstOrNull { item ->
            taskSyncTokens(item.title).any { it in toolTokens } ||
                toolText.contains(item.title)
        } ?: unfinished.singleOrNull()
            ?: continue
        current = current.map { item ->
            if (item.id == matched.id) {
                item.copy(status = TaskListItemStatus.COMPLETED)
            } else {
                item
            }
        }
        if (current.none { it.status == TaskListItemStatus.IN_PROGRESS }) {
            val nextPending = current.firstOrNull {
                it.status == TaskListItemStatus.PENDING
            }
            if (nextPending != null) {
                current = current.map { item ->
                    if (item.id == nextPending.id) {
                        item.copy(status = TaskListItemStatus.IN_PROGRESS)
                    } else {
                        item
                    }
                }
            }
        }
    }
    return if (current == items) this else copy(items = current)
}

/** 关键词：拉丁词（>=3）+ 中文二元组，供步骤标题与工具文本重合判定。 */
private fun taskSyncTokens(text: String): Set<String> {
    val tokens = mutableSetOf<String>()
    Regex("[A-Za-z][A-Za-z0-9_.-]{2,}").findAll(text).forEach {
        tokens += it.value.lowercase()
    }
    val chinese = text.filter { it.code > 127 }
    for (i in 0 until chinese.length - 1) {
        tokens += chinese.substring(i, i + 2)
    }
    // 常见动作同义词：卸载步骤常由 terminal pm uninstall 完成。
    if ("卸载" in tokens || "uninstall" in tokens) {
        tokens += "卸载"; tokens += "uninstall"
    }
    if ("安装" in tokens || "install" in tokens) {
        tokens += "安装"; tokens += "install"
    }
    if ("下载" in tokens || "download" in tokens) {
        tokens += "下载"; tokens += "download"
    }
    return tokens
}
