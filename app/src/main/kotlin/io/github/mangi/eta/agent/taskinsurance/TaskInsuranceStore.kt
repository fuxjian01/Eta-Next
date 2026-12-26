package io.github.mangi.eta.agent.taskinsurance

import java.io.File
import java.security.MessageDigest

/**
 * 任务保险落盘存储（纯 java.io，可用临时目录单测）。
 *
 * 布局：`<filesDir>/task_insurance/<conversationHash>.json`，每会话一份最新检查点。
 * 原子写（临时文件 + 改名）；任务成功完成即删除，停止/失败保留待续，
 * 进程被杀则停留在 RUNNING，重启后由入口横幅与「继续」意图识别接管。
 */
internal object TaskInsuranceStore {
    const val DIR_NAME = "task_insurance"
    const val MAX_CHECKPOINTS = 50
    const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L

    private val lock = Any()

    fun rootDir(filesDir: File): File = File(filesDir, DIR_NAME)

    fun save(root: File, checkpoint: TaskInsuranceCheckpoint): Boolean {
        if (checkpoint.conversationId.isBlank()) return false
        return synchronized(lock) {
            runCatching {
                root.mkdirs()
                val target = fileFor(root, checkpoint.conversationId)
                val tmp = File(root, target.name + ".tmp")
                tmp.writeText(checkpoint.encode())
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                pruneLocked(root, checkpoint.updatedAt)
                true
            }.getOrDefault(false)
        }
    }

    fun load(root: File, conversationId: String): TaskInsuranceCheckpoint? {
        if (conversationId.isBlank()) return null
        val file = fileFor(root, conversationId)
        if (!file.isFile) return null
        return runCatching { TaskInsuranceCheckpoint.decode(file.readText()) }
            .getOrNull()
            ?.takeIf { it.conversationId == conversationId }
    }

    fun clear(root: File, conversationId: String) {
        if (conversationId.isBlank()) return
        synchronized(lock) {
            runCatching { fileFor(root, conversationId).delete() }
        }
    }

    /** 清理过期与超量检查点（最旧优先），返回删除数量。 */
    fun prune(root: File, now: Long = System.currentTimeMillis()): Int =
        synchronized(lock) { pruneLocked(root, now) }

    private fun pruneLocked(root: File, now: Long): Int {
        if (!root.isDirectory) return 0
        val files = root.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            .orEmpty()
        var deleted = 0
        val alive = files.filter { file ->
            val checkpoint = runCatching {
                TaskInsuranceCheckpoint.decode(file.readText())
            }.getOrNull()
            val updatedAt = checkpoint?.updatedAt ?: file.lastModified()
            if (now - updatedAt > MAX_AGE_MS) {
                if (runCatching { file.delete() }.getOrDefault(false)) deleted += 1
                false
            } else {
                true
            }
        }
        if (alive.size > MAX_CHECKPOINTS) {
            alive.sortedBy { it.lastModified() }
                .take(alive.size - MAX_CHECKPOINTS)
                .forEach { file ->
                    if (runCatching { file.delete() }.getOrDefault(false)) deleted += 1
                }
        }
        return deleted
    }

    private fun fileFor(root: File, conversationId: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(conversationId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(root, "$hash.json")
    }
}
