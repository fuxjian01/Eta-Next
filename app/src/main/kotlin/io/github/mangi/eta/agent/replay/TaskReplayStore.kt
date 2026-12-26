package io.github.mangi.eta.agent.replay

import java.io.File
import java.security.MessageDigest

/**
 * 任务回放落盘存储（纯 java.io，可用临时目录单测）。
 *
 * 布局：`<filesDir>/task_replay/<runDir>/timeline.json + frame-*.jpg`。
 * 写入后按 [TaskReplayPolicy] 上限自动清理最旧回放；清单原子写（临时文件 + 改名），
 * 进程被杀最多丢最后一帧，不会留下半截 JSON 拖垮整条时间线。
 */
internal object TaskReplayStore {
    const val DIR_NAME = "task_replay"
    private const val MANIFEST_NAME = "timeline.json"

    private val lock = Any()

    data class Loaded(
        val timeline: TaskReplayTimeline,
        val dir: File,
    ) {
        fun imageFile(frame: TaskReplayFrame): File? =
            frame.imageFile
                ?.takeIf { it.isNotBlank() && '/' !in it && '\\' !in it }
                ?.let { File(dir, it) }
                ?.takeIf { it.isFile }
    }

    fun rootDir(filesDir: File): File = File(filesDir, DIR_NAME)

    /**
     * 追加一帧。[imageBytes] 应为已压缩的缩略图字节（JPEG），本层不做图片编解码。
     * 返回写入后的时间线；参数非法返回 null，绝不抛异常拖垮工具执行。
     */
    fun appendFrame(
        root: File,
        runId: String,
        conversationId: String,
        frame: TaskReplayFrame,
        imageBytes: ByteArray? = null,
    ): TaskReplayTimeline? {
        if (runId.isBlank() || frame.id.isBlank()) return null
        return synchronized(lock) {
            runCatching {
                val dir = runDir(root, runId).apply { mkdirs() }
                val existing = readTimeline(dir)
                val now = frame.timestampMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                var storedFrame = frame.copy(
                    label = frame.label.take(TaskReplayPolicy.MAX_LABEL_CHARS),
                    detail = frame.detail.take(TaskReplayPolicy.MAX_DETAIL_CHARS),
                    imageFile = null,
                )
                if (imageBytes != null && imageBytes.isNotEmpty() && !frame.sensitiveSkipped) {
                    val imageName = "frame-${sanitize(frame.id)}.jpg"
                    val tmp = File(dir, "$imageName.tmp")
                    tmp.writeBytes(imageBytes)
                    val target = File(dir, imageName)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    storedFrame = storedFrame.copy(imageFile = imageName)
                }
                val merged = (existing?.frames.orEmpty() + storedFrame)
                    .sortedBy { it.timestampMs }
                val (kept, dropped) = TaskReplayPolicy.trimFrames(merged)
                dropped.forEach { old ->
                    old.imageFile?.let { name -> runCatching { File(dir, name).delete() } }
                }
                val timeline = TaskReplayTimeline(
                    runId = runId,
                    conversationId = conversationId.ifBlank { existing?.conversationId.orEmpty() },
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                    frames = kept,
                )
                writeTimeline(dir, timeline)
                pruneLocked(root, keepRunId = runId)
                timeline
            }.getOrNull()
        }
    }

    fun loadRun(root: File, runId: String): Loaded? {
        if (runId.isBlank()) return null
        val dir = runDir(root, runId)
        val timeline = readTimeline(dir)?.takeIf { it.runId == runId } ?: return null
        return Loaded(timeline, dir)
    }

    /**
     * 任务详情入口：聊天流只知道工具消息 id，扫描上限内的回放清单定位所属任务。
     * 精确匹配 toolMessageId；浏览器子步骤只有 toolCallId 时按消息 id 后缀匹配。
     */
    fun loadForToolMessage(root: File, toolMessageId: String): Loaded? {
        if (toolMessageId.isBlank() || !root.isDirectory) return null
        val candidates = root.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir -> readTimeline(dir)?.let { Loaded(it, dir) } }
            ?.sortedByDescending { it.timeline.updatedAt }
            .orEmpty()
        return candidates.firstOrNull { loaded ->
            loaded.timeline.frames.any { frame ->
                frame.toolMessageId == toolMessageId ||
                    (frame.toolCallId.isNotBlank() && toolMessageId.endsWith("-" + frame.toolCallId))
            }
        }
    }

    /** 按数量与总字节上限清理旧回放，返回删除的 runId 列表。 */
    fun prune(
        root: File,
        maxRuns: Int = TaskReplayPolicy.MAX_RUNS,
        maxTotalBytes: Long = TaskReplayPolicy.MAX_TOTAL_BYTES,
        keepRunId: String? = null,
    ): List<String> = synchronized(lock) { pruneLocked(root, maxRuns, maxTotalBytes, keepRunId) }

    private fun pruneLocked(
        root: File,
        maxRuns: Int = TaskReplayPolicy.MAX_RUNS,
        maxTotalBytes: Long = TaskReplayPolicy.MAX_TOTAL_BYTES,
        keepRunId: String? = null,
    ): List<String> {
        if (!root.isDirectory) return emptyList()
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        val metas = dirs.map { dir ->
            val timeline = readTimeline(dir)
            TaskReplayPolicy.RunMeta(
                runId = timeline?.runId ?: dir.name,
                updatedAt = timeline?.updatedAt ?: dir.lastModified(),
                bytes = dirSize(dir),
            )
        }
        val deleteIds = TaskReplayPolicy.prunePlan(metas, maxRuns, maxTotalBytes, keepRunId)
        if (deleteIds.isEmpty()) return emptyList()
        val deleteSet = deleteIds.toSet()
        dirs.forEach { dir ->
            val runId = readTimeline(dir)?.runId ?: dir.name
            if (runId in deleteSet) runCatching { dir.deleteRecursively() }
        }
        return deleteIds
    }

    private fun readTimeline(dir: File): TaskReplayTimeline? {
        val manifest = File(dir, MANIFEST_NAME)
        if (!manifest.isFile) return null
        return runCatching { TaskReplayTimeline.decode(manifest.readText()) }.getOrNull()
    }

    private fun writeTimeline(dir: File, timeline: TaskReplayTimeline) {
        val tmp = File(dir, "$MANIFEST_NAME.tmp")
        tmp.writeText(timeline.encode())
        val target = File(dir, MANIFEST_NAME)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun dirSize(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun runDir(root: File, runId: String): File = File(root, sanitize(runId))

    /** 目录名只留安全字符并附哈希后缀，避免不同 runId 清洗后撞名。 */
    internal fun sanitize(raw: String): String {
        val cleaned = raw.map { ch ->
            if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.') ch else '_'
        }.joinToString("").take(48).ifBlank { "run" }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .take(4)
            .joinToString("") { "%02x".format(it) }
        return "$cleaned-$hash"
    }
}
