package io.github.mangi.eta.agent.replay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import io.github.mangi.eta.agent.model.AgentSensitiveToolPolicy
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.config.Prefs
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * 任务回放记录器：把虚拟屏 / 浏览器关键步骤压缩截图与文字时间线落盘。
 *
 * 接线点只有两处：Runtime 工具执行完成（观察截图随工具结果回来，不额外截屏）、
 * 浏览器操作回执生成（复用回执缩略图）。设置关闭或敏感步骤时不存截图；
 * 写入走单线程队列，不阻塞模型下一轮，进程被杀最多丢最后一帧。
 */
internal object TaskReplayRecorder {
    private const val THUMB_MAX_WIDTH = 360
    private const val THUMB_JPEG_QUALITY = 55

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "task-replay-writer").apply { isDaemon = true }
    }

    fun isEnabled(): Boolean = Prefs.isEnabled(Prefs.Keys.AGENT_TASK_REPLAY_ENABLED)

    /** 只有虚拟屏 GUI 工具与浏览器工具进回放时间线，普通工具不记。 */
    fun isReplayTool(toolName: String): Boolean =
        toolName == "browser_use" || AgentToolRequirements.requiresGuiControl(toolName)

    fun recordToolResult(
        context: Context,
        runId: String,
        conversationId: String?,
        call: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
    ) {
        if (!isEnabled() || runId.isBlank() || !isReplayTool(call.name)) return
        val sensitive = result.sensitive ||
            AgentSensitiveToolPolicy.isSensitive(call.name, call.argumentsJson)
        val summary = if (sensitive) {
            TaskReplaySummary.Summary("", null)
        } else {
            TaskReplaySummary.summarize(result.content)
        }
        val frame = TaskReplayFrame(
            id = "tool-${call.round}-${call.id.ifBlank { "unknown" }}",
            toolName = call.name,
            label = toolDisplayName(context.resources, call.name),
            detail = summary.detail,
            timestampMs = System.currentTimeMillis(),
            toolMessageId = "$runId-tool-${call.round}-${call.id.ifBlank { "unknown" }}",
            toolCallId = call.id,
            sensitiveSkipped = sensitive,
            success = summary.success,
        )
        val imageReference = if (sensitive) {
            null
        } else {
            result.images.firstOrNull()?.reference
        }
        val filesDir = context.applicationContext.filesDir
        writer.execute {
            runCatching {
                val imageBytes = imageReference?.let { compressReference(it) }
                TaskReplayStore.appendFrame(
                    root = TaskReplayStore.rootDir(filesDir),
                    runId = runId,
                    conversationId = conversationId.orEmpty(),
                    frame = frame,
                    imageBytes = imageBytes,
                )
            }
        }
    }

    /** 浏览器子步骤：复用回执缩略图，敏感输入只留文字占位（与回执胶片带同一口径）。 */
    fun recordBrowserReceipt(
        context: Context,
        runId: String,
        action: String,
        label: String,
        host: String,
        thumbnail: Bitmap?,
        sensitiveSkipped: Boolean,
    ) {
        if (!isEnabled() || runId.isBlank()) return
        val imageBytes = if (sensitiveSkipped) {
            null
        } else {
            thumbnail?.let { runCatching { compressBitmap(it) }.getOrNull() }
        }
        val frame = TaskReplayFrame(
            id = "browser-${System.currentTimeMillis()}-${action}",
            toolName = "browser_use",
            label = label,
            detail = host,
            timestampMs = System.currentTimeMillis(),
            sensitiveSkipped = sensitiveSkipped,
            success = true,
        )
        val filesDir = context.applicationContext.filesDir
        writer.execute {
            runCatching {
                TaskReplayStore.appendFrame(
                    root = TaskReplayStore.rootDir(filesDir),
                    runId = runId,
                    conversationId = "",
                    frame = frame,
                    imageBytes = imageBytes,
                )
            }
        }
    }

    /** 观察/浏览器截图以 data URL 回来；本地文件引用只读普通文件，不碰 content URI。 */
    private fun compressReference(reference: String): ByteArray? {
        val bitmap = when {
            reference.startsWith("data:") -> {
                val comma = reference.indexOf(',')
                if (comma < 0) return null
                val bytes = runCatching {
                    Base64.decode(reference.substring(comma + 1), Base64.DEFAULT)
                }.getOrNull() ?: return null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            reference.startsWith("/") -> {
                val file = File(reference)
                if (!file.isFile) return null
                BitmapFactory.decodeFile(file.absolutePath)
            }
            else -> return null
        } ?: return null
        return try {
            compressBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun compressBitmap(source: Bitmap): ByteArray? {
        if (source.width <= 0 || source.height <= 0) return null
        val scaled = if (source.width > THUMB_MAX_WIDTH) {
            val height = (source.height * THUMB_MAX_WIDTH.toFloat() / source.width)
                .roundToInt()
                .coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, THUMB_MAX_WIDTH, height, true)
        } else {
            source
        }
        return try {
            ByteArrayOutputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, out)) {
                    null
                } else {
                    out.toByteArray()
                }
            }
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    }
}
