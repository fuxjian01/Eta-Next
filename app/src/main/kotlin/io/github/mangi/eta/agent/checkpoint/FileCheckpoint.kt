package io.github.mangi.eta.agent.checkpoint

import io.github.mangi.eta.config.Prefs
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 文件检查点回滚（1.3.2 P0，纯 java.io，可用临时目录单测）。
 *
 * Agent 用 write_file/edit_file 改文件前自动快照改前内容（接 FileToolDispatcher 钩子），
 * 用户一键回滚到改前；新建文件回滚即删除。快照按数量+总占用双上限自动清理，
 * 上限在设置详情可调（[FileCheckpointSettings]）。
 *
 * 布局：`<filesDir>/file_checkpoints/<id>/meta.json + blob.bin`。
 * 路径记录的是文件工具后端命名空间内的路径（environment/identity 一并记录），
 * 回滚时由调用方按原环境写回；本地 android 路径可直接 [FileCheckpointStore.restoreLocal]。
 */
@Serializable
internal data class FileCheckpoint(
    val version: Int = VERSION,
    val id: String,
    val createdAt: Long,
    /** 触发快照的工具：write_file / edit_file。 */
    val toolName: String,
    val environment: String = "android",
    val identity: String = "user",
    /** 后端命名空间内的绝对路径（回滚目标）。 */
    val path: String,
    /** 改前文件是否存在；false 表示新建文件，回滚即删除。 */
    val existed: Boolean,
    /** 改前大小（字节）；不存在为 0。 */
    val sizeBytes: Long = 0L,
    /** 改前内容 SHA-256（hex）；无内容/未存 blob 时为空。 */
    val sha256: String = "",
    /** 是否真正存了内容 blob；超上限跳过时为 false，此时不可回滚、只留记录。 */
    val hasBlob: Boolean = false,
    /** 跳过存 blob 的原因（如文件过大），可空。 */
    val note: String = "",
    val runId: String = "",
    val conversationId: String = "",
) {
    val restorable: Boolean get() = !existed || hasBlob
    val fileName: String get() = path.substringAfterLast('/').ifBlank { path }

    fun encode(): String = codec.encodeToString(this)

    companion object {
        const val VERSION = 1
        private val codec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun decode(raw: String?): FileCheckpoint? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching { codec.decodeFromString<FileCheckpoint>(trimmed) }.getOrNull()
                ?.takeIf { it.id.isNotBlank() && it.path.isNotBlank() }
        }
    }
}

/**
 * 检查点设置 API：开关走 Prefs（与任务回放/保险同路），保留上限存同一份本地配置。
 * 设置页母选项行绑 [isEnabled]/[setEnabled]，详情页绑上限读写与占用/清理。
 */
internal object FileCheckpointSettings {
    const val DEFAULT_MAX_COUNT = 50
    const val MIN_MAX_COUNT = 5
    const val MAX_MAX_COUNT = 500
    const val DEFAULT_MAX_TOTAL_MB = 100
    const val MIN_MAX_TOTAL_MB = 10
    const val MAX_MAX_TOTAL_MB = 2_048
    /** 单文件快照上限：超过只留记录不存内容，避免一份大文件吃光配额。 */
    const val MAX_SNAPSHOT_BYTES = 16L * 1024 * 1024

    private const val KEY_MAX_COUNT = "agent_file_checkpoint_max_count"
    private const val KEY_MAX_TOTAL_MB = "agent_file_checkpoint_max_total_mb"

    fun isEnabled(): Boolean = Prefs.isEnabled(Prefs.Keys.AGENT_FILE_CHECKPOINT_ENABLED)

    fun setEnabled(enabled: Boolean): Boolean {
        val prefs = Prefs.localAgentPreferences() ?: return false
        return runCatching {
            prefs.edit().putBoolean(Prefs.Keys.AGENT_FILE_CHECKPOINT_ENABLED, enabled).commit()
        }.getOrDefault(false)
    }

    fun maxCount(): Int = normalizeMaxCount(
        Prefs.localAgentPreferences()?.getInt(KEY_MAX_COUNT, DEFAULT_MAX_COUNT)
            ?: DEFAULT_MAX_COUNT,
    )

    fun setMaxCount(value: Int): Boolean {
        val prefs = Prefs.localAgentPreferences() ?: return false
        return runCatching {
            prefs.edit().putInt(KEY_MAX_COUNT, normalizeMaxCount(value)).commit()
        }.getOrDefault(false)
    }

    fun maxTotalMb(): Int = normalizeMaxTotalMb(
        Prefs.localAgentPreferences()?.getInt(KEY_MAX_TOTAL_MB, DEFAULT_MAX_TOTAL_MB)
            ?: DEFAULT_MAX_TOTAL_MB,
    )

    fun setMaxTotalMb(value: Int): Boolean {
        val prefs = Prefs.localAgentPreferences() ?: return false
        return runCatching {
            prefs.edit().putInt(KEY_MAX_TOTAL_MB, normalizeMaxTotalMb(value)).commit()
        }.getOrDefault(false)
    }

    fun maxTotalBytes(): Long = maxTotalMb().toLong() * 1024 * 1024

    fun normalizeMaxCount(value: Int): Int = value.coerceIn(MIN_MAX_COUNT, MAX_MAX_COUNT)

    fun normalizeMaxTotalMb(value: Int): Int = value.coerceIn(MIN_MAX_TOTAL_MB, MAX_MAX_TOTAL_MB)
}

internal object FileCheckpointStore {
    const val DIR_NAME = "file_checkpoints"
    private const val META_NAME = "meta.json"
    private const val BLOB_NAME = "blob.bin"

    private val lock = Any()

    fun rootDir(filesDir: File): File = File(filesDir, DIR_NAME)

    /**
     * 落一份快照。[content] 为改前完整内容；文件改前不存在时传 existed=false、content=null。
     * 同一路径内容与最近一份快照相同则不重复存，返回已有那份（防编辑循环刷爆配额）。
     * 落盘后按上限自动清理最旧快照（不删刚存的这份）。失败返回 null，绝不抛异常拖垮写文件。
     */
    fun snapshot(
        root: File,
        toolName: String,
        environment: String,
        identity: String,
        path: String,
        existed: Boolean,
        content: ByteArray?,
        note: String = "",
        runId: String = "",
        conversationId: String = "",
        createdAt: Long = System.currentTimeMillis(),
        maxCount: Int = FileCheckpointSettings.DEFAULT_MAX_COUNT,
        maxTotalBytes: Long = FileCheckpointSettings.DEFAULT_MAX_TOTAL_MB.toLong() * 1024 * 1024,
    ): FileCheckpoint? {
        if (path.isBlank()) return null
        return synchronized(lock) {
            runCatching {
                val sha = content?.let { sha256Hex(it) }.orEmpty()
                val latestForPath = listLocked(root).firstOrNull { existing ->
                    existing.path == path &&
                        existing.environment == environment &&
                        existing.identity == identity
                }
                val duplicate = latestForPath?.takeIf { existing ->
                    existing.existed == existed &&
                        existing.sha256 == sha &&
                        existing.hasBlob == (content != null)
                }
                if (duplicate != null) return@runCatching duplicate

                val id = "${createdAt}-${UUID.randomUUID().toString().take(8)}"
                val dir = File(root, id).apply { mkdirs() }
                if (content != null) {
                    val tmp = File(dir, "$BLOB_NAME.tmp")
                    tmp.writeBytes(content)
                    val target = File(dir, BLOB_NAME)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
                val checkpoint = FileCheckpoint(
                    id = id,
                    createdAt = createdAt,
                    toolName = toolName,
                    environment = environment,
                    identity = identity,
                    path = path,
                    existed = existed,
                    sizeBytes = content?.size?.toLong() ?: 0L,
                    sha256 = sha,
                    hasBlob = content != null,
                    note = note,
                    runId = runId,
                    conversationId = conversationId,
                )
                writeMeta(dir, checkpoint)
                pruneLocked(root, maxCount, maxTotalBytes, keepId = id)
                checkpoint
            }.getOrNull()
        }
    }

    /** 全部快照，按时间倒序（最新在前）。 */
    fun list(root: File): List<FileCheckpoint> = synchronized(lock) { listLocked(root) }

    fun load(root: File, id: String): FileCheckpoint? {
        if (!isSafeId(id)) return null
        return readMeta(File(root, id))?.takeIf { it.id == id }
    }

    /** 快照内容；改前不存在或未存 blob 时返回 null（用 [FileCheckpoint.existed] 区分）。 */
    fun readContent(root: File, id: String): ByteArray? {
        if (!isSafeId(id)) return null
        val blob = File(File(root, id), BLOB_NAME)
        if (!blob.isFile) return null
        return runCatching { blob.readBytes() }.getOrNull()
    }

    /** 当前总占用（字节，含 meta）。 */
    fun totalBytes(root: File): Long {
        if (!root.isDirectory) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun delete(root: File, id: String): Boolean {
        if (!isSafeId(id)) return false
        return synchronized(lock) {
            runCatching { File(root, id).deleteRecursively() }.getOrDefault(false)
        }
    }

    fun clear(root: File): Int = synchronized(lock) {
        if (!root.isDirectory) return@synchronized 0
        var removed = 0
        root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) removed++
        }
        removed
    }

    /** 按数量+总占用上限清理最旧快照，返回删除的 id 列表。 */
    fun prune(
        root: File,
        maxCount: Int = FileCheckpointSettings.DEFAULT_MAX_COUNT,
        maxTotalBytes: Long = FileCheckpointSettings.DEFAULT_MAX_TOTAL_MB.toLong() * 1024 * 1024,
        keepId: String? = null,
    ): List<String> = synchronized(lock) { pruneLocked(root, maxCount, maxTotalBytes, keepId) }

    /**
     * 一键回滚（本地文件）：把快照内容写回原路径；改前不存在则删除该文件。
     * 只适用于 App 进程可直接访问的 android 路径；linux/root 路径请用 [restoreWith]。
     * 回滚前不另存快照（回滚本身即恢复动作）；成功返回 true。
     */
    fun restoreLocal(root: File, id: String): Boolean {
        val checkpoint = load(root, id) ?: return false
        if (!checkpoint.restorable) return false
        return restoreWith(root, id) { path, content ->
            runCatching {
                val target = File(path)
                if (content == null) {
                    !target.exists() || target.delete()
                } else {
                    target.parentFile?.mkdirs()
                    val tmp = File(target.parentFile ?: File("."), ".eta-rollback-${target.name}.tmp")
                    tmp.writeBytes(content)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    true
                }
            }.getOrDefault(false)
        }
    }

    /**
     * 一键回滚（通用）：[writer] 收到原路径与改前内容（null=改前不存在，应删除），
     * 由调用方按原 environment/identity 写回（如经文件工具后端）。返回 writer 结果。
     */
    fun restoreWith(
        root: File,
        id: String,
        writer: (path: String, content: ByteArray?) -> Boolean,
    ): Boolean {
        val checkpoint = load(root, id) ?: return false
        if (!checkpoint.restorable) return false
        val content = if (checkpoint.existed) readContent(root, id) ?: return false else null
        if (content != null && checkpoint.sha256.isNotBlank() && sha256Hex(content) != checkpoint.sha256) {
            return false
        }
        return runCatching { writer(checkpoint.path, content) }.getOrDefault(false)
    }

    /**
     * 按任务整批回滚：同一 runId 的快照按时间倒序逐个恢复（后改的先恢复），
     * 返回成功恢复的 id 列表。供「回滚本次任务全部文件改动」入口调用。
     */
    fun restoreRun(
        root: File,
        runId: String,
        writer: (checkpoint: FileCheckpoint, content: ByteArray?) -> Boolean,
    ): List<String> {
        if (runId.isBlank()) return emptyList()
        val targets = list(root)
            .filter { it.runId == runId && it.restorable }
            .sortedByDescending { it.createdAt }
        // 同一文件多次改动只恢复到最早一份（改前原样），其余跳过。
        val seenPaths = mutableSetOf<String>()
        val earliestByPath = targets
            .groupBy { "${it.environment}|${it.identity}|${it.path}" }
            .values
            .mapNotNull { group -> group.minByOrNull { it.createdAt } }
            .sortedByDescending { it.createdAt }
        val restored = mutableListOf<String>()
        earliestByPath.forEach { checkpoint ->
            val key = "${checkpoint.environment}|${checkpoint.identity}|${checkpoint.path}"
            if (!seenPaths.add(key)) return@forEach
            val content = if (checkpoint.existed) readContent(root, checkpoint.id) else null
            if (checkpoint.existed && content == null) return@forEach
            if (runCatching { writer(checkpoint, content) }.getOrDefault(false)) {
                restored += checkpoint.id
            }
        }
        return restored
    }

    private fun listLocked(root: File): List<FileCheckpoint> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir -> readMeta(dir) }
            ?.sortedByDescending { it.createdAt }
            .orEmpty()
    }

    private fun pruneLocked(
        root: File,
        maxCount: Int,
        maxTotalBytes: Long,
        keepId: String?,
    ): List<String> {
        if (!root.isDirectory) return emptyList()
        val checkpoints = listLocked(root) // 新→旧
        var total = totalBytes(root)
        val removed = mutableListOf<String>()
        // 从最旧开始删，直到数量与占用都回到上限内；keepId 永不删。
        val oldestFirst = checkpoints.asReversed()
        var remaining = checkpoints.size
        for (checkpoint in oldestFirst) {
            if (remaining <= maxCount.coerceAtLeast(1) && total <= maxTotalBytes) break
            if (checkpoint.id == keepId) continue
            val dir = File(root, checkpoint.id)
            val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) {
                removed += checkpoint.id
                remaining--
                total -= bytes
            }
        }
        return removed
    }

    private fun readMeta(dir: File): FileCheckpoint? {
        val meta = File(dir, META_NAME)
        if (!meta.isFile) return null
        return FileCheckpoint.decode(runCatching { meta.readText() }.getOrNull())
    }

    private fun writeMeta(dir: File, checkpoint: FileCheckpoint) {
        val tmp = File(dir, "$META_NAME.tmp")
        tmp.writeText(checkpoint.encode())
        val target = File(dir, META_NAME)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun isSafeId(id: String): Boolean =
        id.isNotBlank() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    internal fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
