package io.github.mangi.eta.agent.videogen

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.repository.VideoGenSettingsRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * `generate_video` 工具（Next 1.3.2 P2）。
 *
 * 接线方式（协调者，仿生图）：AgentRuntimeRunExecutor 注入工具并分发到 [VideoGenToolExecutor]。
 * 建议即使未配置也注入：模型被要求生视频时能拿到 VIDEO_GEN_NOT_CONFIGURED 的明确缺失项，
 * 而不是假装能做或含糊拒绝；设置页入口同时显示「未配置」与配置路径。
 */
internal object VideoGenToolCatalog {
    const val TOOL_NAME = "generate_video"

    val names: Set<String> = setOf(TOOL_NAME)

    fun appendTo(target: JSONArray) {
        val properties = JSONObject()
            .put(
                "prompt",
                JSONObject()
                    .put("type", "string")
                    .put("description", "视频生成提示词，描述主体、动作、镜头、场景与氛围。"),
            )
            .put(
                "duration_seconds",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 1)
                    .put("maximum", 30)
                    .put("description", "视频时长（秒，可选）；省略时遵循用户默认设置。"),
            )
            .put(
                "aspect_ratio",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("16:9", "9:16", "1:1", "4:3", "3:4")))
                    .put("description", "画面比例（可选）；省略时遵循用户默认设置。"),
            )
        target.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = "使用用户已配置的生视频模型按提示词生成视频并保存到本地。" +
                    "需要用户事先在设置中配置视频供应商 Key；未配置时会返回明确的缺失项，不要假装已生成。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", JSONArray(listOf("prompt"))),
            ),
        )
    }
}

internal class VideoGenToolExecutor(
    context: Context,
    private val runController: AgentRunController,
    private val client: VideoGenClient = VideoGenClient(),
) {
    private val appContext = context.applicationContext

    fun execute(call: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        runController.throwIfCancelled()
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrElse {
            return failure("INVALID_ARGUMENTS", "生视频工具参数不是合法的 JSON")
        }
        val prompt = args.optString("prompt").trim()
        if (prompt.isEmpty()) return failure("EMPTY_PROMPT", "缺少 prompt 提示词参数")

        val config = runBlocking { VideoGenSettingsRepository.resolveRuntimeConfig(appContext) }
        if (!config.enabled) {
            return failure(
                "VIDEO_GEN_DISABLED",
                "生视频功能尚未启用，请前往「设置 → 模型与供应商 → 多模态 → 生视频」开启并配置视频供应商 Key",
            )
        }
        if (!config.isConfigured) {
            return failure("VIDEO_GEN_NOT_CONFIGURED", config.notConfiguredMessage())
        }

        val duration = if (args.has("duration_seconds")) {
            args.optInt("duration_seconds", config.defaultDurationSeconds)
        } else {
            config.defaultDurationSeconds
        }.coerceIn(1, 30)
        val aspectRatio = args.optString("aspect_ratio").trim()
            .takeIf { it.isNotEmpty() } ?: config.defaultAspectRatio
        val outputFile = File(
            File(appContext.filesDir, "generated_videos"),
            "video_${System.currentTimeMillis()}.mp4",
        )
        return try {
            val generated = client.generate(
                config = config,
                request = VideoGenRequest(
                    prompt = prompt,
                    durationSeconds = duration,
                    aspectRatio = aspectRatio,
                ),
                outputFile = outputFile,
                isCancelled = { runController.isCancelled },
            )
            // 1.5.9：生成视频同时保存到本地 Download/Next，用户在文件管理/相册可达；
            // 会话页用 video_card_markdown 内嵌播放，也可外部调用手机播放器打开。
            val savedDisplayPath = saveVideoToDownloads(appContext, generated.file)
            AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", true)
                    .put("file_path", generated.file.absolutePath)
                    .put("saved_path", savedDisplayPath ?: generated.file.absolutePath)
                    .put("task_id", generated.taskId)
                    .put("model", generated.model)
                    .put("backend", generated.backend.wireValue)
                    .put("duration_seconds", duration)
                    .put("aspect_ratio", aspectRatio)
                    .put(
                        "video_card_markdown",
                        "```eta-video\n{\"url\":\"" + generated.file.absolutePath +
                            "\",\"durationSeconds\":" + duration + "}\n```",
                    )
                    .put("message", "视频已生成并保存到本地 Download/Next。请把 video_card_markdown 原样放进回复正文，对话内即可直接播放，不要只写文件路径")
                    .toString(),
            )
        } catch (failure: VideoGenException) {
            failure(failure.code, failure.message.orEmpty())
        } catch (failure: Exception) {
            failure(
                "VIDEO_GEN_FAILED",
                "生视频失败：${failure.message?.take(300) ?: failure.javaClass.simpleName}",
            )
        }
    }


    /** 流式复制到系统 Download/Next（免权限），失败返回 null 不影响生成结果。 */
    private fun saveVideoToDownloads(context: Context, source: File): String? = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Next")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return@runCatching null
        try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
            } ?: error("无法打开保存输出流")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) > 0)
        } catch (failure: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
        "Download/Next/${source.name}"
    }.getOrNull()

    private fun failure(code: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
        )
}
