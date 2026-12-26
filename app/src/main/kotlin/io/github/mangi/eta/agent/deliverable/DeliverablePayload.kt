package io.github.mangi.eta.agent.deliverable

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.util.Locale

/** 支持的交付格式。`image` 表示把已生成的图片复制进交付区，不重新生图。 */
internal enum class DeliverableFormat(val id: String, val extension: String, val mimeType: String, val label: String) {
    Markdown("md", "md", "text/markdown", "Markdown 文档"),
    Text("txt", "txt", "text/plain", "文本文档"),
    Word("docx", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Word 文档"),
    Pdf("pdf", "pdf", "application/pdf", "PDF 文档"),
    Csv("csv", "csv", "text/csv", "CSV 表格"),
    Excel("xlsx", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "Excel 表格"),
    Html("html", "html", "text/html", "网页"),
    Image("image", "png", "image/png", "图片"),
    ;

    companion object {
        fun from(raw: String?): DeliverableFormat? = when (raw?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")) {
            "md", "markdown" -> Markdown
            "txt", "text", "plain" -> Text
            "docx", "word", "doc" -> Word
            "pdf" -> Pdf
            "csv" -> Csv
            "xlsx", "excel", "xls", "sheet", "spreadsheet" -> Excel
            "html", "htm", "webpage", "web" -> Html
            "image", "png", "jpg", "jpeg", "webp" -> Image
            else -> null
        }
    }
}

/**
 * 通过既有 `ToolResult.command` / `ToolActivityMessageUi.command` 通道传输的交付文件展示负载，
 * 零协议破坏、零数据库迁移，支持实时流、历史恢复与归档回放（与生图/任务清单同路）。
 */
@Immutable
@Serializable
internal data class DeliverablePayload(
    val version: Int = VERSION,
    val format: String = "",
    val title: String = "",
    val fileName: String = "",
    /** 用户可达位置，如 `Download/Next/报告.docx`；回退目录时为绝对路径。 */
    val displayPath: String = "",
    /** 打开/分享用的 content URI（MediaStore 或 FileProvider）。 */
    val uri: String = "",
    val mimeType: String = "",
    val bytes: Long = 0L,
    val errorMessage: String? = null,
) {
    fun encode(): String = json.encodeToString(this)

    val formatLabel: String
        get() = DeliverableFormat.from(format)?.label ?: format.uppercase(Locale.ROOT)

    companion object {
        const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun decode(raw: String?): DeliverablePayload? {
            val trimmed = raw?.trim()?.takeIf { it.startsWith("{") } ?: return null
            return runCatching { json.decodeFromString<DeliverablePayload>(trimmed) }.getOrNull()
                ?.takeIf { it.format.isNotBlank() }
        }

        fun initialFromArguments(argumentsJson: String): DeliverablePayload? = runCatching {
            val args = JSONObject(argumentsJson)
            val format = DeliverableFormat.from(args.optString("format")) ?: return null
            DeliverablePayload(
                format = format.id,
                title = args.optString("title").trim().take(120),
                fileName = args.optString("filename").trim().take(120),
                mimeType = format.mimeType,
            )
        }.getOrNull()

        fun formatByteSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
