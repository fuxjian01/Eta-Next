package io.github.mangi.eta.agent.deliverable

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import io.github.mangi.eta.agent.imagegen.GeneratedImageStore
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 文件交付工具 Schema：本地生成文档/PDF/表格/网页，或把已生成图片复制进交付区。 */
internal object DeliverableToolCatalog {
    const val TOOL_NAME = "create_deliverable"
    val names: Set<String> = setOf(TOOL_NAME)

    fun appendTo(target: JSONArray) {
        val properties = JSONObject()
            .put(
                "format",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("md", "txt", "docx", "pdf", "csv", "xlsx", "html", "image")))
                    .put(
                        "description",
                        "交付格式：md/txt 文档、docx Word、pdf、csv/xlsx 表格、html 简单网页、" +
                            "image 把已生成图片复制进交付区（content 传图片 ID img_... 或其本地路径）。",
                    ),
            )
            .put("title", JSONObject().put("type", "string").put("description", "文件标题（同时作默认文件名与文档标题）。"))
            .put(
                "filename",
                JSONObject().put("type", "string")
                    .put("description", "可选文件名（不含目录）；省略时用标题。扩展名会按 format 校正。"),
            )
            .put(
                "content",
                JSONObject().put("type", "string").put(
                    "description",
                    "正文。文档/PDF 传 Markdown（# 标题、- 列表、| 表格 |、**粗体**）；" +
                        "html 可传完整 HTML 页面或 Markdown（自动套简单网页模板）；" +
                        "表格在未传 rows 时可传 Markdown 表格；image 传已生成图片 ID 或路径。",
                ),
            )
            .put(
                "rows",
                JSONObject()
                    .put("type", "array")
                    .put(
                        "items",
                        JSONObject().put("type", "array")
                            .put("items", JSONObject().put("type", "string")),
                    )
                    .put(
                        "description",
                        "表格数据（csv/xlsx 用）：二维数组，第一行是表头；数字写纯数字字符串，" +
                            "公式以 = 开头（如 =SUM(B2:B9)，xlsx 打开时计算）。",
                    ),
            )
        target.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = "把成果生成为可打开、可分享的文件交付给用户，落到 Download/Next 并在对话中显示文件卡片。" +
                    "用户要文件/文档/报告/表格/PDF/网页，或内容长到适合存档转发时使用；" +
                    "短答复、闲聊、只需在对话里看的内容不要生成文件。生成后简要说明文件名，不要把全文再贴一遍。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", JSONArray(listOf("format", "title", "content"))),
            ),
        )
    }
}

/** 把生成字节发布到用户可达的交付区：优先系统 Download/Next（免权限），失败回退应用外部目录。 */
internal object DeliverableStore {
    const val RELATIVE_DIR = "Download/Next"

    data class Published(val uri: Uri, val fileName: String, val displayPath: String)

    fun publish(context: Context, fileName: String, mimeType: String, bytes: ByteArray): Published {
        runCatching { publishToDownloads(context, fileName, mimeType, bytes) }
            .onFailure { AndroidAgentLogger.warn("deliverable downloads publish failed: type=${it.safeLogType()}") }
            .getOrNull()?.let { return it }
        return publishToAppDir(context, fileName, bytes)
    }

    private fun publishToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Published {
        val resolver = context.applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_DIR)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("无法写入 Download/Next")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: error("无法打开交付文件输出流")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) > 0) { "交付文件发布失败" }
        } catch (throwable: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw throwable
        }
        val actualName = resolver.query(
            uri,
            arrayOf(MediaStore.Downloads.DISPLAY_NAME),
            null, null, null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?.takeIf { it.isNotBlank() } ?: fileName
        return Published(uri, actualName, "$RELATIVE_DIR/$actualName")
    }

    private fun publishToAppDir(context: Context, fileName: String, bytes: ByteArray): Published {
        val appContext = context.applicationContext
        val dir = File(
            appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir,
            "Next",
        ).apply { mkdirs() }
        var target = File(dir, fileName)
        var suffix = 1
        while (target.exists()) {
            target = File(dir, "${fileName.substringBeforeLast('.')} ($suffix).${fileName.substringAfterLast('.')}")
            suffix++
        }
        target.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", target)
        return Published(uri, target.name, target.absolutePath)
    }
}

internal object DeliverableToolExecutor {
    private const val MAX_IMAGE_BYTES = 30L * 1024 * 1024

    fun execute(context: Context, args: JSONObject): AgentModelClient.ToolResult {
        val format = DeliverableFormat.from(args.optString("format"))
            ?: return failure("", args.optString("title"), "不支持的 format，请用 md/txt/docx/pdf/csv/xlsx/html/image")
        val title = args.optString("title").trim()
        val content = args.optString("content")
        return runCatching {
            val (bytes, mimeType, extension) = when (format) {
                DeliverableFormat.Image -> imageBytes(context, content.trim())
                else -> Triple(
                    DeliverableGenerator.generate(
                        DeliverableGenerator.Request(
                            format = format,
                            title = title,
                            content = content,
                            rows = parseRows(args.optJSONArray("rows")),
                        ),
                    ),
                    format.mimeType,
                    format.extension,
                )
            }
            val fileName = resolveFileName(args.optString("filename"), title, extension)
            val published = DeliverableStore.publish(context, fileName, mimeType, bytes)
            val payload = DeliverablePayload(
                format = format.id,
                title = title,
                fileName = published.fileName,
                displayPath = published.displayPath,
                uri = published.uri.toString(),
                mimeType = mimeType,
                bytes = bytes.size.toLong(),
            )
            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", true)
                    .put("format", format.id)
                    .put("file_name", published.fileName)
                    .put("path", published.displayPath)
                    .put("uri", published.uri.toString())
                    .put("mime_type", mimeType)
                    .put("bytes", bytes.size)
                    .put("note", "文件已交付并在对话中显示卡片，用户可点开或分享；简要告知文件名即可，不要复述全文或编造链接。")
                    .toString(),
                command = payload.encode(),
            )
        }.getOrElse { throwable ->
            failure(format.id, title, throwable.message ?: "文件生成失败")
        }
    }

    private fun failure(format: String, title: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", "DELIVERABLE_FAILED")
                .put("message", message)
                .toString(),
            command = DeliverablePayload(
                format = format.ifBlank { "md" },
                title = title.trim().take(120),
                errorMessage = message,
            ).encode(),
        )

    /** 图片交付只复制本应用已生成的图片，不把任意路径文件搬进交付区。 */
    private fun imageBytes(context: Context, source: String): Triple<ByteArray, String, String> {
        require(source.isNotEmpty()) { "image 格式的 content 需传已生成图片 ID（img_...）或其本地路径" }
        val record = GeneratedImageStore.findById(context, source)
        val file = when {
            record != null -> File(record.filePath)
            else -> File(source.removePrefix("file://")).takeIf {
                GeneratedImageStore.isManagedGeneratedFile(context, it)
            } ?: error("只支持交付本应用已生成的图片，请先用 generate_image 生成再交付")
        }
        require(file.length() in 1..MAX_IMAGE_BYTES) { "图片大小异常，无法交付" }
        val mime = record?.mimeType ?: when (file.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
        }
        val extension = when (mime) {
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            else -> "png"
        }
        return Triple(file.readBytes(), mime, extension)
    }

    private fun parseRows(array: JSONArray?): List<List<String>> {
        if (array == null) return emptyList()
        return (0 until array.length()).map { rowIndex ->
            val row = array.optJSONArray(rowIndex)
                ?: throw IllegalArgumentException("rows 需是二维数组")
            (0 until row.length()).map { colIndex ->
                when (val cell = row.opt(colIndex)) {
                    null, JSONObject.NULL -> ""
                    is Number -> cell.toString().removeSuffix(".0")
                    else -> cell.toString()
                }
            }
        }
    }

    internal fun resolveFileName(requested: String, title: String, extension: String): String {
        val knownExtensions = setOf("md", "txt", "docx", "pdf", "csv", "xlsx", "html", "htm", "png", "jpg", "jpeg", "webp")
        val base = listOf(requested, title, "交付文件")
            .firstOrNull { sanitize(it).isNotEmpty() }
            ?.let { candidate ->
                val clean = sanitize(candidate)
                if (clean.substringAfterLast('.', "").lowercase() in knownExtensions) {
                    clean.substringBeforeLast('.')
                } else {
                    clean
                }
            }
            ?.trim()
            ?.take(80)
            ?.ifBlank { "交付文件" }
            ?: "交付文件"
        return "$base.$extension"
    }

    private fun sanitize(raw: String): String = raw.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.')
}
