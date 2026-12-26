package io.github.mangi.eta.agent.videogen

import java.util.Base64
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.data.model.VideoGenBackend
import io.github.mangi.eta.data.model.VideoGenRuntimeConfig
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import java.io.File
import java.io.IOException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class VideoGenException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal data class VideoGenRequest(
    val prompt: String,
    val durationSeconds: Int,
    val aspectRatio: String,
)

internal data class GeneratedVideo(
    val file: File,
    val taskId: String,
    val model: String,
    val backend: VideoGenBackend,
)

/**
 * 生视频异步任务客户端：建任务 → 轮询 → 下载到本地文件。
 * 协议按各家官方文档适配（2.0.2 扩至 12 家）：
 * OpenAI Sora / 火山方舟 Seedance / 可灵 Kling（AK:SK 签 JWT）/ 海螺 MiniMax
 * （file_id 二段换下载地址）/ 阿里云百炼通义万相 Wan（DashScope 异步头）/
 * Vidu（Token 鉴权）/ 智谱 CogVideoX / 腾讯混元 TokenHub（hy-video-1.5）/
 * Runway（版本头）/ Luma / Pika（X-API-Key）/ Google Veo（x-goog-api-key）。
 * 不做假生成，未配置/失败/超时都抛带 code 的 [VideoGenException] 如实回报。
 */
internal class VideoGenClient(
    private val httpClient: OkHttpClient = AgentHttpClient.client,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val maxWaitMs: Long = DEFAULT_MAX_WAIT_MS,
) {
    fun generate(
        config: VideoGenRuntimeConfig,
        request: VideoGenRequest,
        outputFile: File,
        isCancelled: () -> Boolean = { false },
    ): GeneratedVideo {
        if (!config.isConfigured) {
            throw VideoGenException("VIDEO_GEN_NOT_CONFIGURED", config.notConfiguredMessage())
        }
        ImageGenSettingsRepository.validateEndpointUrl(config.baseUrl)?.let { problem ->
            throw VideoGenException("VIDEO_GEN_INVALID_ENDPOINT", problem)
        }
        if (config.backend == VideoGenBackend.HUNYUAN && request.prompt.trim().length > 200) {
            throw VideoGenException(
                "VIDEO_GEN_PROMPT_TOO_LONG",
                "腾讯混元视频提示词最多 200 字，请缩短后再生成",
            )
        }
        if (config.backend == VideoGenBackend.KLING && !config.apiKey.contains(':')) {
            throw VideoGenException(
                "VIDEO_GEN_INVALID_KEY",
                "可灵需要 AccessKey 与 SecretKey 两个密钥：请在生视频 API Key 里按「AccessKey:SecretKey」格式填写（中间英文冒号）",
            )
        }
        val taskId = createTask(config, request)
        val videoUrl = pollUntilDone(config, taskId, isCancelled)
        download(config, taskId, videoUrl, outputFile, isCancelled)
        return GeneratedVideo(
            file = outputFile,
            taskId = taskId,
            model = config.model,
            backend = config.backend,
        )
    }

    private fun createTask(config: VideoGenRuntimeConfig, request: VideoGenRequest): String {
        val body = buildCreateBody(config, request)
        val builder = Request.Builder()
            .url(createUrl(config))
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
        applyAuth(builder, config, forCreate = true)
        val responseJson = executeJson(builder.build(), "创建生视频任务")
        return parseTaskId(config.backend, responseJson)
            ?: throw VideoGenException(
                "VIDEO_GEN_INVALID_RESPONSE",
                "生视频服务未返回任务 ID，无法继续轮询",
            )
    }

    /** 返回可下载的视频 URL；无 URL 时返回空串表示走 content 端点下载。 */
    private fun pollUntilDone(
        config: VideoGenRuntimeConfig,
        taskId: String,
        isCancelled: () -> Boolean,
    ): String {
        var waitedMs = 0L
        while (true) {
            if (isCancelled()) {
                throw VideoGenException("VIDEO_GEN_CANCELLED", "生视频已取消（任务 $taskId 可能仍在服务端运行）")
            }
            val builder = Request.Builder().url(pollUrl(config, taskId))
            if (config.backend == VideoGenBackend.HUNYUAN) {
                // 混元 TokenHub 查询是 POST {model, id}，不是 GET。
                builder.header("Content-Type", "application/json")
                    .post(
                        JSONObject().put("model", config.model).put("id", taskId)
                            .toString().toRequestBody(JSON_MEDIA_TYPE),
                    )
            } else {
                builder.get()
            }
            applyAuth(builder, config, forCreate = false)
            val responseJson = executeJson(builder.build(), "查询生视频任务")
            when (val state = parseTaskState(config.backend, responseJson)) {
                is TaskState.Done -> {
                    // 海螺成功只给 file_id，再调 files/retrieve 换下载地址。
                    if (config.backend == VideoGenBackend.MINIMAX &&
                        state.videoUrl.startsWith(MINIMAX_FILE_PREFIX)
                    ) {
                        return resolveMiniMaxFileUrl(
                            config,
                            state.videoUrl.removePrefix(MINIMAX_FILE_PREFIX),
                        )
                    }
                    return state.videoUrl
                }
                is TaskState.Failed -> throw VideoGenException(
                    "VIDEO_GEN_TASK_FAILED",
                    "生视频任务失败：${state.message}",
                )
                TaskState.Running -> Unit
            }
            if (waitedMs >= maxWaitMs) {
                throw VideoGenException(
                    "VIDEO_GEN_TIMEOUT",
                    "生视频等待超时（任务 $taskId 仍未完成），可稍后在供应商控制台查看该任务",
                )
            }
            sleeper(pollIntervalMs)
            waitedMs += pollIntervalMs
        }
    }

    private fun resolveMiniMaxFileUrl(config: VideoGenRuntimeConfig, fileId: String): String {
        val builder = Request.Builder()
            .url("${config.baseUrl}/files/retrieve?file_id=$fileId")
            .get()
        applyAuth(builder, config, forCreate = false)
        val json = executeJson(builder.build(), "获取海螺视频下载地址")
        val url = json.optJSONObject("file")?.optString("download_url")?.trim().orEmpty()
        if (url.isBlank()) {
            throw VideoGenException("VIDEO_GEN_INVALID_RESPONSE", "海螺未返回视频下载地址")
        }
        return url
    }

    private fun download(
        config: VideoGenRuntimeConfig,
        taskId: String,
        videoUrl: String,
        outputFile: File,
        isCancelled: () -> Boolean,
    ) {
        val url = videoUrl.ifBlank { contentUrl(config, taskId) }
        val builder = Request.Builder().url(url).get()
        // 签名下载地址不带凭据；只有回源接口域名（content 端点 / Veo 文件端点）才带 Key。
        when {
            videoUrl.isBlank() -> applyAuth(builder, config, forCreate = false)
            config.backend == VideoGenBackend.GEMINI_VEO ->
                builder.header("x-goog-api-key", config.apiKey)
        }
        httpClient.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw VideoGenException(
                    "VIDEO_GEN_DOWNLOAD_FAILED",
                    "下载生成视频失败（HTTP ${response.code}）",
                )
            }
            val body = response.body
                ?: throw VideoGenException("VIDEO_GEN_DOWNLOAD_FAILED", "下载生成视频失败：响应为空")
            outputFile.parentFile?.mkdirs()
            val tempFile = File(outputFile.parentFile, outputFile.name + ".part")
            try {
                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            if (isCancelled()) {
                                throw VideoGenException("VIDEO_GEN_CANCELLED", "生视频下载已取消")
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_VIDEO_BYTES) {
                                throw VideoGenException(
                                    "VIDEO_GEN_TOO_LARGE",
                                    "生成视频超过 ${MAX_VIDEO_BYTES / 1024 / 1024}MB 上限，未保存",
                                )
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (tempFile.length() == 0L) {
                    throw VideoGenException("VIDEO_GEN_DOWNLOAD_FAILED", "下载到的视频文件为空")
                }
                if (!tempFile.renameTo(outputFile)) {
                    tempFile.copyTo(outputFile, overwrite = true)
                    tempFile.delete()
                }
            } catch (failure: Exception) {
                tempFile.delete()
                throw failure
            }
        }
    }

    private fun executeJson(request: Request, action: String): JSONObject {
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                if (response.code in setOf(404, 405, 501)) {
                    throw VideoGenException(
                        "VIDEO_GEN_UNSUPPORTED_ENDPOINT",
                        "$action 失败：当前供应商不支持生视频接口（HTTP ${response.code}）。" +
                            "请到「设置 → 模型与供应商 → 多模态 → 生视频」选对应供应商预设，" +
                            "并确认关联的是支持视频生成的供应商${extractErrorMessage(text)}",
                    )
                }
                throw VideoGenException(
                    "VIDEO_GEN_HTTP_${response.code}",
                    "$action 失败（HTTP ${response.code}）${extractErrorMessage(text)}",
                )
            }
            return runCatching { JSONObject(text) }.getOrElse {
                throw VideoGenException("VIDEO_GEN_INVALID_RESPONSE", "$action 返回了无法解析的响应")
            }
        }
    }

    internal sealed interface TaskState {
        data object Running : TaskState
        data class Done(val videoUrl: String) : TaskState
        data class Failed(val message: String) : TaskState
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val DEFAULT_POLL_INTERVAL_MS = 5_000L
        private const val DEFAULT_MAX_WAIT_MS = 10 * 60_000L
        private const val MAX_VIDEO_BYTES = 200L * 1024L * 1024L
        private const val MINIMAX_FILE_PREFIX = "minimax-file:"

        internal fun createUrl(config: VideoGenRuntimeConfig): String = when (config.backend) {
            VideoGenBackend.OPENAI_COMPATIBLE -> "${config.baseUrl}/videos"
            VideoGenBackend.DOUBAO_ARK -> "${config.baseUrl}/contents/generations/tasks"
            VideoGenBackend.KLING -> "${config.baseUrl}/videos/text2video"
            VideoGenBackend.MINIMAX -> "${config.baseUrl}/video_generation"
            VideoGenBackend.ALIYUN_BAILIAN_WAN ->
                "${config.baseUrl}/api/v1/services/aigc/video-generation/video-synthesis"
            VideoGenBackend.VIDU -> "${config.baseUrl}/ent/v2/text2video"
            VideoGenBackend.ZHIPU_COGVIDEOX -> "${config.baseUrl}/videos/generations"
            VideoGenBackend.HUNYUAN -> "${config.baseUrl}/v1/api/video/submit"
            VideoGenBackend.RUNWAY -> "${config.baseUrl}/text_to_video"
            VideoGenBackend.LUMA -> "${config.baseUrl}/generations"
            VideoGenBackend.PIKA -> "${config.baseUrl}/v1/media/pika/${config.model}/text-to-video"
            VideoGenBackend.GEMINI_VEO ->
                "${config.baseUrl}/models/${config.model}:predictLongRunning"
        }

        internal fun pollUrl(config: VideoGenRuntimeConfig, taskId: String): String =
            when (config.backend) {
                VideoGenBackend.MINIMAX ->
                    "${config.baseUrl}/query/video_generation?task_id=$taskId"
                VideoGenBackend.ALIYUN_BAILIAN_WAN -> "${config.baseUrl}/api/v1/tasks/$taskId"
                VideoGenBackend.VIDU -> "${config.baseUrl}/ent/v2/tasks/$taskId/creations"
                VideoGenBackend.ZHIPU_COGVIDEOX -> "${config.baseUrl}/async-result/$taskId"
                VideoGenBackend.HUNYUAN -> "${config.baseUrl}/v1/api/video/query"
                VideoGenBackend.RUNWAY -> "${config.baseUrl}/tasks/$taskId"
                VideoGenBackend.LUMA -> "${config.baseUrl}/generations/$taskId"
                VideoGenBackend.PIKA -> "${config.baseUrl}/v1/media/jobs/$taskId"
                // Veo 任务 ID 是 operation name（可能含路径），直接拼在 base 后。
                VideoGenBackend.GEMINI_VEO -> "${config.baseUrl}/$taskId"
                else -> "${createUrl(config)}/$taskId"
            }

        internal fun contentUrl(config: VideoGenRuntimeConfig, taskId: String): String =
            when (config.backend) {
                VideoGenBackend.PIKA -> "${config.baseUrl}/v1/media/jobs/$taskId/content"
                else -> "${config.baseUrl}/videos/$taskId/content"
            }

        /** 各家鉴权头：可灵 JWT、Vidu Token、Pika X-API-Key、Veo x-goog-api-key、其余 Bearer。 */
        internal fun applyAuth(
            builder: Request.Builder,
            config: VideoGenRuntimeConfig,
            forCreate: Boolean,
        ) {
            when (config.backend) {
                VideoGenBackend.KLING ->
                    builder.header("Authorization", "Bearer ${klingJwt(config.apiKey)}")
                VideoGenBackend.VIDU ->
                    builder.header("Authorization", "Token ${config.apiKey}")
                VideoGenBackend.PIKA ->
                    builder.header("X-API-Key", config.apiKey)
                VideoGenBackend.GEMINI_VEO ->
                    builder.header("x-goog-api-key", config.apiKey)
                VideoGenBackend.ALIYUN_BAILIAN_WAN -> {
                    builder.header("Authorization", "Bearer ${config.apiKey}")
                    if (forCreate) builder.header("X-DashScope-Async", "enable")
                }
                VideoGenBackend.RUNWAY -> {
                    builder.header("Authorization", "Bearer ${config.apiKey}")
                    builder.header("X-Runway-Version", "2024-11-06")
                }
                else -> builder.header("Authorization", "Bearer ${config.apiKey}")
            }
        }

        /** 可灵官方鉴权：AccessKey 作 iss、SecretKey 以 HS256 签 JWT（有效期 30 分钟）。 */
        internal fun klingJwt(combinedKey: String, nowSeconds: Long = System.currentTimeMillis() / 1000): String {
            val parts = combinedKey.split(":", limit = 2)
            require(parts.size == 2 && parts.all { it.isNotBlank() }) {
                "可灵 Key 格式应为 AccessKey:SecretKey"
            }
            fun b64(bytes: ByteArray): String =
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            val header = b64("""{"alg":"HS256","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
            val payload = b64(
                JSONObject()
                    .put("iss", parts[0].trim())
                    .put("exp", nowSeconds + 1800)
                    .put("nbf", nowSeconds - 5)
                    .toString().toByteArray(Charsets.UTF_8),
            )
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(parts[1].trim().toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val signature = b64(mac.doFinal("$header.$payload".toByteArray(Charsets.UTF_8)))
            return "$header.$payload.$signature"
        }

        /** 各家只支持固定时长档位时就近吸附到支持值（服务端不支持任意秒数）。 */
        internal fun snapDuration(durationSeconds: Int, supported: List<Int>): Int =
            supported.minByOrNull { kotlin.math.abs(it - durationSeconds) } ?: durationSeconds

        internal fun buildCreateBody(
            config: VideoGenRuntimeConfig,
            request: VideoGenRequest,
        ): JSONObject = when (config.backend) {
            VideoGenBackend.OPENAI_COMPATIBLE -> JSONObject()
                .put("model", config.model)
                .put("prompt", request.prompt)
                .put("seconds", request.durationSeconds.toString())
                .apply {
                    sizeForAspectRatio(request.aspectRatio)?.let { put("size", it) }
                }
            VideoGenBackend.DOUBAO_ARK -> JSONObject()
                .put("model", config.model)
                .put(
                    "content",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "text")
                            .put(
                                "text",
                                "${request.prompt} --ratio ${request.aspectRatio} " +
                                    "--duration ${request.durationSeconds}",
                            ),
                    ),
                )
            VideoGenBackend.KLING -> JSONObject()
                .put("model_name", config.model)
                .put("prompt", request.prompt)
                .put("duration", snapDuration(request.durationSeconds, listOf(5, 10)).toString())
                .put("aspect_ratio", request.aspectRatio)
            VideoGenBackend.MINIMAX -> JSONObject()
                .put("model", config.model)
                .put("prompt", request.prompt)
                .put("duration", snapDuration(request.durationSeconds, listOf(6, 10)))
                .put("resolution", "1080P")
            VideoGenBackend.ALIYUN_BAILIAN_WAN -> JSONObject()
                .put("model", config.model)
                .put("input", JSONObject().put("prompt", request.prompt))
                .put(
                    "parameters",
                    JSONObject()
                        .put("size", wanSizeForAspectRatio(request.aspectRatio))
                        .put("duration", request.durationSeconds.coerceIn(2, 15)),
                )
            VideoGenBackend.VIDU -> JSONObject()
                .put("model", config.model)
                .put("prompt", request.prompt)
                .put("duration", request.durationSeconds.coerceIn(1, 16))
                .put("aspect_ratio", request.aspectRatio)
                .put("resolution", "720p")
            VideoGenBackend.ZHIPU_COGVIDEOX -> JSONObject()
                .put("model", config.model)
                .put("prompt", request.prompt)
                .put("duration", snapDuration(request.durationSeconds, listOf(5, 10)))
                .apply {
                    sizeForAspectRatio(request.aspectRatio, hd = true)?.let { put("size", it) }
                }
            VideoGenBackend.HUNYUAN -> JSONObject()
                .put("model", config.model)
                .put("prompt", request.prompt.trim())
                .put("resolution", "720p")
            VideoGenBackend.RUNWAY -> JSONObject()
                .put("model", config.model)
                .put("promptText", request.prompt)
                .put("ratio", runwayRatio(request.aspectRatio))
                .put("duration", request.durationSeconds.coerceIn(2, 10))
            VideoGenBackend.LUMA -> JSONObject()
                .put("model", config.model)
                .put("prompt", request.prompt)
                .put("aspect_ratio", request.aspectRatio)
                .put("duration", "${snapDuration(request.durationSeconds, listOf(5, 9))}s")
                .put("resolution", "720p")
            VideoGenBackend.PIKA -> JSONObject()
                .put("prompt", request.prompt)
                .put("duration_s", snapDuration(request.durationSeconds, listOf(5, 10)))
                .put("aspect_ratio", request.aspectRatio)
                .put("resolution", "720p")
            VideoGenBackend.GEMINI_VEO -> JSONObject()
                .put(
                    "instances",
                    JSONArray().put(JSONObject().put("prompt", request.prompt)),
                )
                .put(
                    "parameters",
                    JSONObject()
                        .put("aspectRatio", request.aspectRatio)
                        .put("durationSeconds", snapDuration(request.durationSeconds, listOf(4, 6, 8)))
                        .put("resolution", "720p"),
                )
        }

        internal fun sizeForAspectRatio(aspectRatio: String, hd: Boolean = false): String? =
            when (aspectRatio.trim()) {
                "16:9" -> if (hd) "1920x1080" else "1280x720"
                "9:16" -> if (hd) "1080x1920" else "720x1280"
                else -> null
            }

        /** 通义万相 size 用星号分隔，如 1280*720。 */
        internal fun wanSizeForAspectRatio(aspectRatio: String): String =
            when (aspectRatio.trim()) {
                "9:16" -> "720*1280"
                "1:1" -> "960*960"
                "4:3" -> "1104*832"
                "3:4" -> "832*1104"
                else -> "1280*720"
            }

        internal fun runwayRatio(aspectRatio: String): String =
            when (aspectRatio.trim()) {
                "9:16" -> "720:1280"
                else -> "1280:720"
            }

        internal fun parseTaskId(backend: VideoGenBackend, json: JSONObject): String? {
            val candidates = listOf(
                json.optString("id"),
                json.optString("task_id"),
                json.optString("job_id"),
                json.optString("name"), // Veo operation name
                json.optJSONObject("data")?.optString("task_id").orEmpty(),
                json.optJSONObject("data")?.optString("id").orEmpty(),
                json.optJSONObject("output")?.optString("task_id").orEmpty(),
                json.optJSONObject("Response")?.optString("JobId").orEmpty(),
            )
            return candidates.firstOrNull { it.isNotBlank() }?.trim()
        }

        internal fun parseTaskState(backend: VideoGenBackend, json: JSONObject): TaskState {
            // Veo：done 布尔 + response.generateVideoResponse.generatedSamples[].video.uri
            if (backend == VideoGenBackend.GEMINI_VEO) {
                if (!json.optBoolean("done", false)) return TaskState.Running
                json.optJSONObject("error")?.let { error ->
                    return TaskState.Failed(
                        error.optString("message").ifBlank { "Veo 生成失败" },
                    )
                }
                val uri = json.optJSONObject("response")
                    ?.optJSONObject("generateVideoResponse")
                    ?.optJSONArray("generatedSamples")?.optJSONObject(0)
                    ?.optJSONObject("video")?.optString("uri")?.trim().orEmpty()
                return if (uri.isNotBlank()) {
                    TaskState.Done(uri)
                } else {
                    TaskState.Failed("Veo 未返回视频地址（可能被安全过滤）")
                }
            }
            val status = listOf(
                json.optString("status"),
                json.optString("state"),
                json.optString("task_status"),
                json.optJSONObject("data")?.optString("task_status").orEmpty(),
                json.optJSONObject("data")?.optString("status").orEmpty(),
                json.optJSONObject("output")?.optString("task_status").orEmpty(),
                json.optJSONObject("Response")?.optString("Status").orEmpty(),
            ).firstOrNull { it.isNotBlank() }?.trim()?.lowercase().orEmpty()
            return when (status) {
                "completed", "succeeded", "success", "succeed", "done" -> TaskState.Done(
                    videoUrl = extractVideoUrl(backend, json),
                )
                "failed", "fail", "cancelled", "canceled", "expired", "error" ->
                    TaskState.Failed(
                        message = extractErrorMessage(json.toString()).trim()
                            .removePrefix("：").ifBlank { "服务端状态 $status" },
                    )
                else -> TaskState.Running
            }
        }

        internal fun extractVideoUrl(backend: VideoGenBackend, json: JSONObject): String {
            // 海螺：成功给 file_id，下载地址二段换取。
            if (backend == VideoGenBackend.MINIMAX) {
                val fileId = json.optString("file_id").trim()
                if (fileId.isNotBlank()) return MINIMAX_FILE_PREFIX + fileId
            }
            val direct = listOf(
                json.optJSONObject("content")?.optString("video_url").orEmpty(),
                json.optString("video_url"),
                json.optJSONObject("output")?.optString("video_url").orEmpty(),
                json.optJSONObject("assets")?.optString("video").orEmpty(),
                json.optJSONArray("output")?.optString(0).orEmpty(), // Runway output[0]
                json.optJSONObject("data")?.optJSONObject("task_result")
                    ?.optJSONArray("videos")?.optJSONObject(0)?.optString("url").orEmpty(),
                json.optJSONArray("video_result")?.optJSONObject(0)?.optString("url").orEmpty(),
                json.optJSONArray("creations")?.optJSONObject(0)?.optString("url").orEmpty(),
                json.optJSONObject("result")?.optString("url").orEmpty(),
                json.optJSONObject("result")?.optString("video_url").orEmpty(),
                json.optJSONObject("data")?.optString("video_url").orEmpty(),
                json.optJSONObject("data")?.optString("url").orEmpty(),
                json.optJSONObject("Response")?.optString("ResultUrl").orEmpty(),
                json.optString("url"),
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (direct.isNotBlank()) return direct
            // 混元 TokenHub 等返回结构不一：递归找第一个像 mp4 的 URL。
            return findVideoUrlRecursive(json).orEmpty()
        }

        private fun findVideoUrlRecursive(value: Any?): String? {
            when (value) {
                is JSONObject -> {
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val child = value.opt(key)
                        if (child is String && child.startsWith("http") &&
                            (key.contains("url", ignoreCase = true) ||
                                child.contains(".mp4", ignoreCase = true))
                        ) {
                            return child
                        }
                        findVideoUrlRecursive(child)?.let { return it }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until value.length()) {
                        findVideoUrlRecursive(value.opt(i))?.let { return it }
                    }
                }
            }
            return null
        }

        internal fun extractErrorMessage(body: String): String {
            val message = runCatching {
                val json = JSONObject(body)
                json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: json.optJSONObject("output")?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: json.optString("message").takeIf { it.isNotBlank() }
                    ?: json.optString("failure").takeIf { it.isNotBlank() }
                    ?: json.optString("fail_reason").takeIf { it.isNotBlank() }
            }.getOrNull().orEmpty().trim()
            return if (message.isBlank()) "" else "：${message.take(300)}"
        }
    }
}
