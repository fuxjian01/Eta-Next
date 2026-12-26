package io.github.mangi.eta.agent.patrol

import android.content.Context
import io.github.mangi.eta.agent.deliverable.DeliverableStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 巡检日志：每次巡检结果追加写入 md 日志，可一键复制/分享/下载成 md 发给 Muse 排查。
 * 只写问题汇总文本（余额/任务/崩溃标题/工具名），不写密钥与报错原文。超 256KB 截断保留后半。
 */
internal object PatrolLogStore {
    private const val MAX_BYTES = 256 * 1024

    private fun logFile(context: Context): File =
        File(context.applicationContext.filesDir, "patrol/patrol-log.md").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun append(context: Context, report: PatrolReport, manual: Boolean) {
        runCatching {
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                .format(Date(report.checkedAtMs))
            val entry = buildString {
                append("## ").append(time)
                append(if (manual) "（手动巡检）" else "（自动巡检）").append('\n')
                if (report.issues.isEmpty()) {
                    append("- 一切正常\n")
                } else {
                    report.issues.forEach { append("- ").append(it.text).append('\n') }
                }
                append('\n')
            }
            val file = logFile(context)
            if (!file.exists()) file.writeText("# Next 主动巡检日志\n\n")
            file.appendText(entry)
            if (file.length() > MAX_BYTES) {
                val text = file.readText()
                file.writeText("# Next 主动巡检日志（已截断保留最近）\n\n" + text.takeLast(MAX_BYTES / 2))
            }
        }
    }

    fun read(context: Context): String = runCatching {
        logFile(context).takeIf { it.isFile }?.readText().orEmpty()
    }.getOrDefault("")

    /** 下载成 md 到 Download/Next，返回展示路径。 */
    fun exportMarkdown(context: Context): String? {
        val text = read(context)
        if (text.isBlank()) return null
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())
        return runCatching {
            DeliverableStore.publish(
                context,
                "Next巡检日志_$stamp.md",
                "text/markdown",
                text.toByteArray(Charsets.UTF_8),
            ).displayPath
        }.getOrNull()
    }
}
