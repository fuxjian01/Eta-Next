package io.github.mangi.eta.agent.review

import java.io.File
import java.security.MessageDigest

/**
 * 回答审查报告落盘（纯 java.io，可用临时目录单测）。
 *
 * 布局：`<filesDir>/answer_review/<runId 清洗名>.json`，只存报告本身
 * （问题说明+工具计数），不存回答原文与工具参数。保留最近 [MAX_REPORTS] 份自动清理，
 * 供设置详情/历史消息按 runId 或会话取最近一份展示。写入失败静默，绝不拖垮任务收尾。
 */
internal object AnswerReviewStore {
    const val DIR_NAME = "answer_review"
    const val MAX_REPORTS = 100

    private val lock = Any()

    fun rootDir(filesDir: File): File = File(filesDir, DIR_NAME)

    fun save(root: File, report: AnswerReviewReport): Boolean {
        if (!report.reviewed || report.runId.isBlank()) return false
        return synchronized(lock) {
            runCatching {
                root.mkdirs()
                val target = File(root, fileName(report.runId))
                val tmp = File(root, target.name + ".tmp")
                tmp.writeText(report.encode())
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                pruneLocked(root, keepFileName = target.name)
                true
            }.getOrDefault(false)
        }
    }

    fun load(root: File, runId: String): AnswerReviewReport? {
        if (runId.isBlank()) return null
        val file = File(root, fileName(runId))
        if (!file.isFile) return null
        return AnswerReviewReport.decode(runCatching { file.readText() }.getOrNull())
            ?.takeIf { it.runId == runId }
    }

    /** 会话最近一份审查报告（设置详情/消息下方展示用）。 */
    fun loadLatestForConversation(root: File, conversationId: String): AnswerReviewReport? {
        if (conversationId.isBlank() || !root.isDirectory) return null
        return list(root).firstOrNull { it.conversationId == conversationId }
    }

    /** 全部报告，按审查时间倒序。 */
    fun list(root: File): List<AnswerReviewReport> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.mapNotNull { file ->
                AnswerReviewReport.decode(runCatching { file.readText() }.getOrNull())
            }
            ?.sortedByDescending { it.checkedAt }
            .orEmpty()
    }

    fun clear(root: File): Int = synchronized(lock) {
        if (!root.isDirectory) return@synchronized 0
        var removed = 0
        root.listFiles()?.forEach { file ->
            if (file.isFile && runCatching { file.delete() }.getOrDefault(false)) removed++
        }
        removed
    }

    private fun pruneLocked(root: File, keepFileName: String) {
        val files = root.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.drop(MAX_REPORTS).forEach { file ->
            if (file.name != keepFileName) runCatching { file.delete() }
        }
    }

    private fun fileName(runId: String): String {
        val cleaned = runId.map { ch ->
            if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_'
        }.joinToString("").take(48).ifBlank { "run" }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(runId.toByteArray(Charsets.UTF_8))
            .take(4)
            .joinToString("") { "%02x".format(it) }
        return "$cleaned-$hash.json"
    }
}
