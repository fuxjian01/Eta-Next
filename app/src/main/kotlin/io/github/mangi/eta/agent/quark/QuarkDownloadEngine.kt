package io.github.mangi.eta.agent.quark

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal enum class QuarkDownloadStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

internal data class QuarkDownloadTask(
    val id: String,
    val fid: String,
    val name: String,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val status: QuarkDownloadStatus = QuarkDownloadStatus.QUEUED,
    val message: String = "",
    val displayPath: String = "",
    /** 免转存直下（自分享）：非空时取链带分享凭证，不走转存后 fid。 */
    val sharePwdId: String = "",
    val sharePasscode: String = "",
) {
    val progress: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

/**
 * 夸克下载引擎：Range 分片并发（并发数读设置，默认 16）+ 断点续传 + 暂停/继续/取消。
 *
 * 分片落应用私有目录（每片一个文件，已下字节数即文件长度，杀进程后按 meta 恢复为
 * 已暂停任务），全部片齐后拼装发布到设置里的下载目录（默认 Download/Next）。
 * 引擎独立于对话运行，下载本身不耗 token；对话工具只负责入队并回报任务 id。
 * 服务端若按账号限速，多连接也提不上去——速度以真机实测为准，不承诺满速。
 */
internal object QuarkDownloadEngine {
    private const val PART_BYTES = 4L * 1024 * 1024
    private const val META_DIR = "quark_downloads"
    private const val CHANNEL_ID = "quark_downloads"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _tasks = MutableStateFlow<List<QuarkDownloadTask>>(emptyList())
    val tasks: StateFlow<List<QuarkDownloadTask>> = _tasks.asStateFlow()

    private val jobs = HashMap<String, Job>()
    @Volatile private var restored = false

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 入队下载（同 fid 已在下则直接返回已有任务）。返回任务快照。 */
    fun enqueue(context: Context, file: QuarkFile): QuarkDownloadTask {
        val app = context.applicationContext
        restore(app)
        _tasks.value.firstOrNull {
            it.fid == file.fid && it.status in ACTIVE_STATUSES
        }?.let { return it }
        val task = QuarkDownloadTask(
            id = UUID.randomUUID().toString().replace("-", "").take(16),
            fid = file.fid,
            name = QuarkFileNames.sanitize(file.name),
            totalBytes = file.size.takeIf { it > 0 } ?: -1L,
        )
        writeMeta(app, task)
        upsert(task)
        start(app, task.id)
        return task
    }

    /** 免转存直下入队：分享条目 fid + 分享凭证，引擎取链时绕过转存。 */
    fun enqueueShare(context: Context, file: QuarkFile, share: QuarkShareLink): QuarkDownloadTask {
        val app = context.applicationContext
        restore(app)
        _tasks.value.firstOrNull {
            it.fid == file.fid && it.status in ACTIVE_STATUSES
        }?.let { return it }
        val task = QuarkDownloadTask(
            id = UUID.randomUUID().toString().replace("-", "").take(16),
            fid = file.fid,
            name = QuarkFileNames.sanitize(file.name),
            totalBytes = file.size.takeIf { it > 0 } ?: -1L,
            sharePwdId = share.pwdId,
            sharePasscode = share.passcode,
        )
        writeMeta(app, task)
        upsert(task)
        start(app, task.id)
        return task
    }

    fun pause(taskId: String) {
        jobs.remove(taskId)?.cancel()
        update(taskId) {
            if (it.status == QuarkDownloadStatus.RUNNING || it.status == QuarkDownloadStatus.QUEUED) {
                it.copy(status = QuarkDownloadStatus.PAUSED, speedBytesPerSec = 0, message = "已暂停，可继续")
            } else it
        }
    }

    fun resume(context: Context, taskId: String) {
        val app = context.applicationContext
        restore(app)
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (task.status == QuarkDownloadStatus.RUNNING) return
        start(app, taskId)
    }

    fun cancel(context: Context, taskId: String) {
        val app = context.applicationContext
        jobs.remove(taskId)?.cancel()
        deleteTaskFiles(app, taskId)
        _tasks.value = _tasks.value.filterNot { it.id == taskId }
    }

    fun task(taskId: String): QuarkDownloadTask? = _tasks.value.firstOrNull { it.id == taskId }

    /** 进程重启后把未完成任务恢复为已暂停（分片在盘上，继续即断点续传）。 */
    fun restore(context: Context) {
        if (restored) return
        synchronized(this) {
            if (restored) return
            restored = true
            val dir = metaDir(context)
            val metas = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            val recovered = metas.mapNotNull { meta ->
                runCatching {
                    val json = JSONObject(meta.readText())
                    val id = json.optString("id")
                    if (id.isBlank() || _tasks.value.any { it.id == id }) return@mapNotNull null
                    QuarkDownloadTask(
                        id = id,
                        fid = json.optString("fid"),
                        name = json.optString("name").ifBlank { "夸克文件" },
                        totalBytes = json.optLong("total", -1L),
                        downloadedBytes = downloadedOnDisk(context, id),
                        status = QuarkDownloadStatus.PAUSED,
                        message = "上次未下完，可继续",
                        sharePwdId = json.optString("share_pwd_id"),
                        sharePasscode = json.optString("share_passcode"),
                    )
                }.getOrNull()
            }
            if (recovered.isNotEmpty()) _tasks.value = recovered + _tasks.value
        }
    }

    private fun start(context: Context, taskId: String) {
        if (jobs[taskId]?.isActive == true) return
        update(taskId) { it.copy(status = QuarkDownloadStatus.QUEUED, message = "准备下载…") }
        jobs[taskId] = scope.launch {
            try {
                runDownload(context, taskId)
            } catch (cancelled: CancellationException) {
                // 暂停/取消已在入口处改状态，这里不覆盖。
                throw cancelled
            } catch (error: Exception) {
                update(taskId) {
                    it.copy(
                        status = QuarkDownloadStatus.FAILED,
                        speedBytesPerSec = 0,
                        message = (error as? QuarkException)?.message
                            ?: "下载失败，检查网络后点继续重试",
                    )
                }
            } finally {
                jobs.remove(taskId)
            }
        }
    }

    private suspend fun runDownload(context: Context, taskId: String) {
        val task = task(taskId) ?: return
        if (QuarkSettings.wifiOnly(context) && !isOnWifi(context)) {
            update(taskId) {
                it.copy(status = QuarkDownloadStatus.PAUSED, message = "已设仅 Wi-Fi 下载，连上 Wi-Fi 后点继续")
            }
            return
        }
        val cookie = QuarkSessionStore.cookie(context) ?: throw QuarkLoginExpiredException()
        val api = QuarkApiClient(cookie)
        update(taskId) { it.copy(status = QuarkDownloadStatus.RUNNING, message = "取下载直链…") }
        var link = if (task.sharePwdId.isNotBlank()) api.shareDownloadLink(QuarkShareLink(task.sharePwdId, task.sharePasscode), QuarkFile(task.fid, task.name, false, task.totalBytes, 0L)) else api.downloadLink(task.fid)
        var url = link.url
        var freshCookie = api.cookie
        val probe = try {
            probe(url, freshCookie)
        } catch (failure: QuarkException) {
            if (failure.httpCode != 412 && failure.httpCode != 403) throw failure
            // 直链被防盗链拦（412）：重新取一条新链再换请求头法子试，不拿旧链死撞。
            update(taskId) { it.copy(message = "直链被夸克拦截，正在刷新会话换法重试…") }
            api.refreshSession()
            link = if (task.sharePwdId.isNotBlank()) api.shareDownloadLink(QuarkShareLink(task.sharePwdId, task.sharePasscode), QuarkFile(task.fid, task.name, false, task.totalBytes, 0L)) else api.downloadLink(task.fid)
            url = link.url
            freshCookie = api.cookie
            probe(url, freshCookie)
        }
        val total = when {
            probe.total > 0 -> probe.total
            task.totalBytes > 0 -> task.totalBytes
            else -> -1L
        }
        // 原文件名保留：占位名（夸克文件）用服务端 file_name / 探活
        // Content-Disposition 回填真原名原后缀，落盘不改名。
        val resolvedName = QuarkFileNames.resolveName(task.name, link.fileName, probe.fileName)
        update(taskId) {
            it.copy(
                name = resolvedName,
                totalBytes = total, message = "",
                downloadedBytes = downloadedOnDisk(context, taskId),
            )
        }
        writeMeta(context, task(taskId) ?: task)

        val counter = AtomicLong(downloadedOnDisk(context, taskId))
        val speedJob = scope.launch { reportSpeed(taskId, counter) }
        try {
            if (total > 0 && probe.rangeSupported) {
                downloadParts(context, taskId, url, freshCookie, total, counter, probe.profile)
            } else {
                downloadWhole(context, taskId, url, freshCookie, counter, probe.profile)
            }
        } finally {
            speedJob.cancel()
        }

        val finalName = task(taskId)?.name ?: task.name
        val displayPath = publish(context, taskId, finalName)
        deleteTaskFiles(context, taskId)
        // 落盘核对：实际落盘名以 publish 回读为准（重名被系统加序号时如实显示）。
        val actualName = displayPath.substringAfterLast('/')
        update(taskId) {
            it.copy(
                name = actualName.ifBlank { finalName },
                status = QuarkDownloadStatus.DONE,
                downloadedBytes = if (total > 0) total else it.downloadedBytes,
                speedBytesPerSec = 0,
                message = "下载完成：$actualName",
                displayPath = displayPath,
            )
        }
        notifyDone(context, actualName.ifBlank { finalName }, displayPath)
    }

    /** CDN 请求头法子：412 多半缺 Referer 防盗链，逐法换 UA/Referer/Cookie 组合。 */
    private data class HeaderProfile(val ua: String, val referer: Boolean, val sendCookie: Boolean)

    private fun headerProfiles(): List<HeaderProfile> = listOf(
        HeaderProfile(QuarkApiClient.CLIENT_UA, referer = true, sendCookie = true),
        HeaderProfile(QuarkApiClient.WEB_UA, referer = true, sendCookie = true),
        HeaderProfile(QuarkApiClient.CLIENT_UA, referer = true, sendCookie = false),
        HeaderProfile(QuarkApiClient.WEB_UA, referer = false, sendCookie = true),
    )

    private fun cdnRequest(url: String, cookie: String, profile: HeaderProfile): Request.Builder {
        val builder = Request.Builder().url(url)
            .header("User-Agent", profile.ua)
            .header("Accept", "*/*")
        if (profile.referer) builder.header("Referer", "https://pan.quark.cn/")
        if (profile.sendCookie) builder.header("Cookie", cookie)
        return builder
    }

    private data class Probe(
        val total: Long,
        val rangeSupported: Boolean,
        val profile: HeaderProfile,
        val fileName: String? = null,
    )

    private fun probe(url: String, cookie: String): Probe {
        var lastCode = -1
        for (profile in headerProfiles()) {
            val request = cdnRequest(url, cookie, profile)
                .header("Range", "bytes=0-0")
                .build()
            try {
                http.newCall(request).execute().use { response ->
                    val dispositionName = QuarkFileNames.contentDispositionName(
                        response.header("Content-Disposition"),
                    )
                    if (response.code == 206) {
                        val range = response.header("Content-Range").orEmpty()
                        val total = range.substringAfter('/').toLongOrNull() ?: -1L
                        return Probe(
                            total, rangeSupported = true, profile = profile,
                            fileName = dispositionName,
                        )
                    }
                    if (response.isSuccessful) {
                        return Probe(
                            response.body?.contentLength() ?: -1L,
                            rangeSupported = false,
                            profile = profile,
                            fileName = dispositionName,
                        )
                    }
                    lastCode = response.code
                }
            } catch (error: IOException) {
                throw QuarkException("连不上夸克下载服务器，检查网络后点继续重试")
            }
        }
        throw QuarkException(
            if (lastCode == 412) {
                "夸克下载直链被防盗链拦截（412），换了请求头和新直链仍没成，" +
                    "可能是账号或文件受限，稍后再试或在夸克 App 里下"
            } else {
                "下载直链失效了（夸克返回 $lastCode），点继续会重新取链"
            },
            httpCode = lastCode.takeIf { it > 0 },
        )
    }

    private suspend fun downloadParts(
        context: Context,
        taskId: String,
        url: String,
        cookie: String,
        total: Long,
        counter: AtomicLong,
        profile: HeaderProfile,
    ) {
        val partCount = ((total + PART_BYTES - 1) / PART_BYTES).toInt()
        val concurrency = QuarkSettings.concurrency(context)
        val semaphore = Semaphore(concurrency)
        coroutineScope {
            (0 until partCount).map { index ->
                async {
                    semaphore.withPermit {
                        downloadPart(context, taskId, url, cookie, index, total, counter, profile)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun downloadPart(
        context: Context,
        taskId: String,
        url: String,
        cookie: String,
        index: Int,
        total: Long,
        counter: AtomicLong,
        profile: HeaderProfile,
    ) {
        val start = index * PART_BYTES
        val end = minOf(start + PART_BYTES, total) - 1
        val partFile = partFile(context, taskId, index)
        partFile.parentFile?.mkdirs()
        var attempt = 0
        while (true) {
            val existing = if (partFile.exists()) partFile.length() else 0L
            if (start + existing > end) return
            try {
                fetchRange(url, cookie, start + existing, end, partFile, append = existing > 0, counter, profile)
                if (partFile.length() >= end - start + 1) return
                throw IOException("分片未下完整")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!currentCoroutineContext().isActive) throw CancellationException()
                attempt++
                if (attempt >= 3) {
                    throw QuarkException("网络不稳，分片多次失败，点继续可断点续传")
                }
                delay(800L * attempt)
            }
        }
    }

    private suspend fun fetchRange(
        url: String,
        cookie: String,
        from: Long,
        to: Long,
        file: File,
        append: Boolean,
        counter: AtomicLong,
        profile: HeaderProfile,
    ) {
        val call = http.newCall(
            cdnRequest(url, cookie, profile)
                .header("Range", "bytes=$from-$to")
                .build(),
        )
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { if (it is CancellationException) call.cancel() }
        try {
            call.execute().use { response ->
                if (response.code != 206) {
                    throw QuarkException("夸克没按分片返回数据（${response.code}），稍后点继续重试")
                }
                val body = response.body ?: throw IOException("空响应")
                body.byteStream().use { input ->
                    java.io.FileOutputStream(file, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            counter.addAndGet(read.toLong())
                        }
                    }
                }
            }
        } finally {
            handle?.dispose()
        }
    }

    /** 服务端不支持 Range / 总大小未知：单连接整下（不支持断点，页面小字已标注）。 */
    private suspend fun downloadWhole(
        context: Context,
        taskId: String,
        url: String,
        cookie: String,
        counter: AtomicLong,
        profile: HeaderProfile,
    ) {
        val file = partFile(context, taskId, 0)
        file.parentFile?.mkdirs()
        counter.set(0)
        val call = http.newCall(cdnRequest(url, cookie, profile).build())
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { if (it is CancellationException) call.cancel() }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw QuarkException("下载失败（夸克返回 ${response.code}）")
                val body = response.body ?: throw IOException("空响应")
                val length = body.contentLength()
                if (length > 0) update(taskId) { it.copy(totalBytes = length) }
                body.byteStream().use { input ->
                    java.io.FileOutputStream(file, false).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            counter.addAndGet(read.toLong())
                        }
                    }
                }
            }
        } finally {
            handle?.dispose()
        }
    }

    private suspend fun reportSpeed(taskId: String, counter: AtomicLong) {
        var lastBytes = counter.get()
        var lastAt = System.currentTimeMillis()
        while (currentCoroutineContext().isActive) {
            delay(500)
            val now = System.currentTimeMillis()
            val bytes = counter.get()
            val elapsed = (now - lastAt).coerceAtLeast(1)
            val speed = (bytes - lastBytes) * 1000 / elapsed
            lastBytes = bytes
            lastAt = now
            update(taskId) {
                if (it.status == QuarkDownloadStatus.RUNNING) {
                    it.copy(downloadedBytes = bytes, speedBytesPerSec = speed.coerceAtLeast(0))
                } else it
            }
        }
    }

    /** 拼装分片发布到下载目录；MediaStore 失败回退应用外部目录并如实回报路径。 */
    private fun publish(context: Context, taskId: String, rawName: String): String {
        val name = QuarkFileNames.sanitize(rawName)
        val parts = partDir(context, taskId).listFiles()
            ?.filter { it.name.startsWith("part_") }
            ?.sortedBy { it.name.removePrefix("part_").toIntOrNull() ?: 0 }
            .orEmpty()
        check(parts.isNotEmpty()) { "下载分片丢失，请重新下载" }
        // 自定义目录（系统选目录）：经 SAF 写入所选目录，失败回退默认目录。
        val treeUri = QuarkSettings.customTreeUri(context)
        if (QuarkSettings.downloadDirCustom(context) && treeUri.isNotBlank()) {
            runCatching {
                val tree = Uri.parse(treeUri)
                val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                    tree,
                    DocumentsContract.getTreeDocumentId(tree),
                )
                val docUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDoc,
                    QuarkFileNames.mimeFor(name),
                    name,
                ) ?: error("无法在所选目录创建文件")
                context.contentResolver.openOutputStream(docUri)?.use { output ->
                    parts.forEach { part -> part.inputStream().use { it.copyTo(output) } }
                } ?: error("无法打开所选目录文件")
                val actual = queryDisplayName(context, docUri) ?: name
                return "${QuarkSettings.downloadDir(context)}/$actual"
            }
        }
        val relativeDir = if (QuarkSettings.downloadDirCustom(context)) {
            QuarkSettings.customDownloadDir(context).ifBlank { QuarkSettings.DEFAULT_DOWNLOAD_DIR }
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
                    parts.forEach { part -> part.inputStream().use { it.copyTo(output) } }
                } ?: error("无法打开目标文件")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) > 0) { "发布下载文件失败" }
            } catch (error: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
            val actual = queryDisplayName(context, uri) ?: name
            return "$relativeDir/$actual"
        }
        val fallbackDir = File(context.getExternalFilesDir(null), "Quark").apply { mkdirs() }
        // 回退目录同名不覆盖旧文件：序号加在后缀前，实际名如实回报。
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
        target.outputStream().use { output ->
            parts.forEach { part -> part.inputStream().use { it.copyTo(output) } }
        }
        return target.absolutePath
    }

    /** 落盘后回读实际显示名核对（系统重名改名时以实际为准）。 */
    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf(String::isNotBlank) else null
        }
    }.getOrNull()

    private fun notifyDone(context: Context, name: String, displayPath: String) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "夸克下载", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("夸克下载完成")
                .setContentText("$name 已保存到 $displayPath")
                .setAutoCancel(true)
                .build()
            manager.notify(name.hashCode(), notification)
        }
    }

    private fun isOnWifi(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private val ACTIVE_STATUSES = setOf(
        QuarkDownloadStatus.QUEUED,
        QuarkDownloadStatus.RUNNING,
        QuarkDownloadStatus.PAUSED,
    )

    private fun upsert(task: QuarkDownloadTask) {
        _tasks.value = listOf(task) + _tasks.value.filterNot { it.id == task.id }
    }

    private fun update(taskId: String, transform: (QuarkDownloadTask) -> QuarkDownloadTask) {
        _tasks.value = _tasks.value.map { if (it.id == taskId) transform(it) else it }
    }

    private fun metaDir(context: Context): File =
        File(context.filesDir, META_DIR).apply { mkdirs() }

    private fun partDir(context: Context, taskId: String): File =
        File(metaDir(context), taskId)

    private fun partFile(context: Context, taskId: String, index: Int): File =
        File(partDir(context, taskId), "part_$index")

    private fun downloadedOnDisk(context: Context, taskId: String): Long =
        partDir(context, taskId).listFiles()
            ?.filter { it.name.startsWith("part_") }
            ?.sumOf { it.length() } ?: 0L

    private fun writeMeta(context: Context, task: QuarkDownloadTask) {
        runCatching {
            File(metaDir(context), "${task.id}.json").writeText(
                JSONObject()
                    .put("id", task.id)
                    .put("fid", task.fid)
                    .put("name", task.name)
                    .put("total", task.totalBytes)
                    .put("share_pwd_id", task.sharePwdId)
                    .put("share_passcode", task.sharePasscode)
                    .toString(),
            )
        }
    }

    private fun deleteTaskFiles(context: Context, taskId: String) {
        runCatching { partDir(context, taskId).deleteRecursively() }
        runCatching { File(metaDir(context), "$taskId.json").delete() }
    }
}
