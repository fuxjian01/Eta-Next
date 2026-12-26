package io.github.mangi.eta.agent.checkpoint

import io.github.mangi.eta.agent.terminal.files.FileToolBackend
import io.github.mangi.eta.agent.terminal.files.FileToolException
import io.github.mangi.eta.agent.terminal.files.FileToolKind
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 写文件前快照钩子：接 FileToolDispatcher 的 checkpointHook 参数。
 *
 * 经同一文件工具后端读改前内容（android/linux、user/root 命名空间一致），
 * 落到 [FileCheckpointStore]；返回 checkpoint id 供工具结果回显。
 * 任何失败都返回 null 放行原写入——快照是保险，不能反过来阻断任务。
 * 设置关闭时不快照。超单文件上限只留记录（note 说明、不可回滚）。
 */
internal object FileCheckpointHook {

    fun create(
        root: File,
        runId: String = "",
        conversationId: String = "",
        enabled: () -> Boolean = { FileCheckpointSettings.isEnabled() },
        maxCount: () -> Int = { FileCheckpointSettings.maxCount() },
        maxTotalBytes: () -> Long = { FileCheckpointSettings.maxTotalBytes() },
    ): (toolName: String, backend: FileToolBackend, path: String) -> String? =
        { toolName, backend, path ->
            runCatching {
                if (!enabled()) return@runCatching null
                snapshotBeforeWrite(
                    root = root,
                    toolName = toolName,
                    backend = backend,
                    path = path,
                    runId = runId,
                    conversationId = conversationId,
                    maxCount = maxCount(),
                    maxTotalBytes = maxTotalBytes(),
                )?.id
            }.getOrNull()
        }

    internal fun snapshotBeforeWrite(
        root: File,
        toolName: String,
        backend: FileToolBackend,
        path: String,
        runId: String = "",
        conversationId: String = "",
        maxCount: Int = FileCheckpointSettings.DEFAULT_MAX_COUNT,
        maxTotalBytes: Long = FileCheckpointSettings.DEFAULT_MAX_TOTAL_MB.toLong() * 1024 * 1024,
    ): FileCheckpoint? {
        val resolved = runCatching { backend.resolve(path) }.getOrNull() ?: return null
        val stat = try {
            backend.stat(resolved)
        } catch (failure: Exception) {
            // shell 后端抛 FILE_NOT_FOUND，本地后端抛 NoSuchFileException。
            val notFound = (failure is FileToolException && failure.code == "FILE_NOT_FOUND") ||
                failure is java.nio.file.NoSuchFileException
            if (notFound) {
                // 新建文件：记 existed=false，回滚即删除。
                return FileCheckpointStore.snapshot(
                    root = root,
                    toolName = toolName,
                    environment = backend.environment,
                    identity = backend.identity,
                    path = resolved,
                    existed = false,
                    content = null,
                    runId = runId,
                    conversationId = conversationId,
                    maxCount = maxCount,
                    maxTotalBytes = maxTotalBytes,
                )
            }
            return null
        }
        if (stat.kind != FileToolKind.FILE) return null
        if (stat.sizeBytes > FileCheckpointSettings.MAX_SNAPSHOT_BYTES) {
            return FileCheckpointStore.snapshot(
                root = root,
                toolName = toolName,
                environment = backend.environment,
                identity = backend.identity,
                path = stat.path,
                existed = true,
                content = null,
                note = "文件过大（${stat.sizeBytes} 字节），未存快照内容，不可回滚",
                runId = runId,
                conversationId = conversationId,
                maxCount = maxCount,
                maxTotalBytes = maxTotalBytes,
            )
        }
        val content = readAll(backend, stat.path, stat.sizeBytes) ?: return null
        return FileCheckpointStore.snapshot(
            root = root,
            toolName = toolName,
            environment = backend.environment,
            identity = backend.identity,
            path = stat.path,
            existed = true,
            content = content,
            runId = runId,
            conversationId = conversationId,
            maxCount = maxCount,
            maxTotalBytes = maxTotalBytes,
        )
    }

    private fun readAll(backend: FileToolBackend, path: String, sizeBytes: Long): ByteArray? {
        if (sizeBytes == 0L) return ByteArray(0)
        val buffer = ByteArrayOutputStream(sizeBytes.toInt().coerceAtMost(1 shl 20))
        var offset = 0L
        while (offset < sizeBytes) {
            val limit = minOf(CHUNK_BYTES.toLong(), sizeBytes - offset).toInt()
            val chunk = runCatching { backend.readBytes(path, offset, limit) }.getOrNull()
                ?: return null
            if (chunk.isEmpty()) return null
            buffer.write(chunk)
            offset += chunk.size
        }
        return buffer.toByteArray()
    }

    /** 后端单次读上限最小为本地后端的 128 KiB，取 64 KiB 分块最稳。 */
    private const val CHUNK_BYTES = 64 * 1024
}
