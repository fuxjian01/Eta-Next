package io.github.mangi.eta.agent.cloudlink

import android.content.ContentValues
import android.content.Context
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import io.github.mangi.eta.agent.quark.QuarkFileNames
import io.github.mangi.eta.agent.quark.QuarkSettings
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class CloudDownloadStatus { QUEUED, RUNNING, DONE, FAILED }

internal data class CloudDownloadTask(
    val id: String,
    val providerLabel: String,
    val name: String,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val status: CloudDownloadStatus = CloudDownloadStatus.QUEUED,
    val message: String = "",
    val displayPath: String = "",
)

/**
 * 分享链接直链下载引擎：单连接 Range 续传落私有 .part，完成后按原文件名
 * 发布到下载目录（与夸克下载同一目录设置与命名核对规则）。入队即返回，
 * 下载不耗 token；进度供 cloud_link status 与标题模型胶囊浅蓝填充共用。
 */
internal object CloudDirectDownloader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _tasks = MutableStateFlow<List<CloudDownloadTask>>(emptyList())
    val tasks: StateFlow<List<CloudDownloadTask>> = _tasks.asStateFlow()
    private val jobs = HashMap<String, Job>()
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun enqueue(
        context: Context,
        providerLabel: String,
        file: CloudResolvedFile,
    ): CloudDownloadTask {
        val app = context.applicationContext
        val task = CloudDownloadTask(
            id = UUID.randomUUID().toString().replace("-", "").take(16),
            providerLabel = providerLabel,
            name = QuarkFileNames.sanitize(file.name),
            totalBytes = file.sizeBytes,
        )
        _tasks.value = listOf(task) + _tasks.value
        jobs[task.id] = scope.launch {
            try {
                runDownload(app, task.id, file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                update(task.id) {
                    it.copy(
                        status = CloudDownloadStatus.FAILED,
                        message = error.message ?: "下载失败，检查网络后重新发链接重试",
                    )
                }
            } finally {
                jobs.remove(task.id)
            }
        }
        return task
    }

    fun task(taskId: String): CloudDownloadTask? =
        _tasks.value.firstOrNull { it.id == taskId }

    private fun runDownload(context: Context, taskId: String, file: CloudResolvedFile) {
        val dir = File(context.filesDir, "cloud_downloads").apply { mkdirs() }
        val part = File(dir, "$taskId.part")
        update(taskId) { it.copy(status = CloudDownloadStatus.RUNNING, message = "下载中") }
        var attempt = 0
        while (true) {
            attempt++
            val existing = if (part.isFile) part.length() else 0L
            val builder = Request.Builder().url(file.url)
            file.headers.forEach { (key, value) -> builder.header(key, value) }
            if (existing > 0) builder.header("Range", "bytes=$existing-")
            http.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw CloudLinkException(
                        "直链下载被服务端拒绝（${response.code}），链接可能已过期，重新发链接解析再试。",
                    )
                }
                val append = existing > 0 && response.code == 206
                val total = when {
                    file.sizeBytes > 0 -> file.sizeBytes
                    response.header("Content-Range") != null ->
                        response.header("Content-Range")!!
                            .substringAfter('/').toLongOrNull() ?: -1L
                    else -> response.body?.contentLength() ?: -1L
                }
                // 服务端原名回填：占位名时用 Content-Disposition。
                val disposition = QuarkFileNames.contentDispositionName(
                    response.header("Content-Disposition"),
                )
                val current = task(taskId)
                if (current != null) {
                    val resolved = QuarkFileNames.resolveName(current.name, disposition, null)
                    update(taskId) { it.copy(name = resolved, totalBytes = total) }
                }
                val body = response.body ?: throw CloudLinkException("下载响应为空，稍后再试。")
                java.io.FileOutputStream(part, append).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var done = if (append) existing else 0L
                        var lastReport = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (done - lastReport >= 512 * 1024) {
                                lastReport = done
                                update(taskId) { it.copy(downloadedBytes = done) }
                            }
                        }
                        update(taskId) { it.copy(downloadedBytes = done) }
                    }
                }
            }
            val expected = task(taskId)?.totalBytes ?: -1L
            if (expected <= 0 || part.length() >= expected || attempt >= 3) break
            // 未下满自动续传重试（直链未过期时 Range 接上）。
        }
        val finalName = task(taskId)?.name ?: QuarkFileNames.sanitize(file.name)
        val displayPath = publish(context, part, finalName)
        part.delete()
        val actualName = displayPath.substringAfterLast('/')
        update(taskId) {
            it.copy(
                name = actualName.ifBlank { finalName },
                status = CloudDownloadStatus.DONE,
                downloadedBytes = if (it.totalBytes > 0) it.totalBytes else it.downloadedBytes,
                message = "下载完成：$actualName",
                displayPath = displayPath,
            )
        }
        notifyDone(context, actualName, displayPath)
    }

    /** 下载完成通知（1.7.6，全部网盘直下统一）。 */
    private fun notifyDone(context: Context, name: String, displayPath: String) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        "cloud_download", "网盘下载",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val notification = NotificationCompat.Builder(context, "cloud_download")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("下载完成")
                .setContentText("$name 已保存到 $displayPath")
                .setAutoCancel(true)
                .build()
            manager.notify(name.hashCode(), notification)
        }
    }

    /** 发布到下载目录并回读实际名核对（与夸克下载同一规则）。 */
    private fun publish(context: Context, part: File, name: String): String {
        val relativeDir = if (QuarkSettings.downloadDirCustom(context)) {
            QuarkSettings.customDownloadDir(context)
                .ifBlank { QuarkSettings.DEFAULT_DOWNLOAD_DIR }
        } else {
            QuarkSettings.DEFAULT_DOWNLOAD_DIR
        }
        runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, QuarkFileNames.mimeFor(name))
                put(MediaStore.Downloads.RELATIVE_PATH, relativeDir)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法写入 $relativeDir")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    part.inputStream().use { it.copyTo(output) }
                } ?: error("无法打开目标文件")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) > 0) { "发布下载文件失败" }
            } catch (error: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
            val actual = runCatching {
                resolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()?.takeIf(String::isNotBlank) ?: name
            return "$relativeDir/$actual"
        }
        val fallbackDir = File(context.getExternalFilesDir(null), "CloudLink")
            .apply { mkdirs() }
        var target = File(fallbackDir, name)
        var suffix = 1
        while (target.exists()) {
            val stem = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            target = File(
                fallbackDir,
                if (ext.isEmpty()) "$stem ($suffix)" else "$stem ($suffix).$ext",
            )
            suffix++
        }
        part.inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target.absolutePath
    }

    private fun update(taskId: String, transform: (CloudDownloadTask) -> CloudDownloadTask) {
        _tasks.value = _tasks.value.map { if (it.id == taskId) transform(it) else it }
    }
}
