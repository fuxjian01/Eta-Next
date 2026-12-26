package io.github.mangi.eta.agent.terminal.linux

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ProxySelector
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class VerifiedArtifact(
    val id: String,
    val version: String,
    val fileName: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    /** 首个镜像在官方地址前尝试，其余留作兜底；完整大小和摘要校验仍以制品清单为准。 */
    val preferredUrls: List<String> = emptyList(),
    val fallbackUrls: List<String> = emptyList(),
)

internal sealed interface ArtifactDownloadResult {
    data object Verified : ArtifactDownloadResult
    data class Failed(val failure: InstallFailure) : ArtifactDownloadResult
}

/**
 * 固定制品下载器：大小 + SHA-256 双校验，支持断点续传。
 *
 * 未完成内容写在 `<target>.part`：镜像超时/断网/进程被杀后，下一个镜像或下次重试
 * 用 Range 从已下载偏移继续，而不是从零重下（慢镜像下 35MB rootfs 从零重下正是
 * 此前「Linux 环境装不上」的同类故障）。`.part` 只在校验通过后改名为 target，
 * 调用方删除 target 也不会误删续传进度；校验不通过的完整文件会被丢弃重下。
 * 每次尝试的地址与结果写进安装日志，全部失败时返回最后一个源的真实原因。
 */
internal class VerifiedArtifactDownloader(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val logger: AgentLogger = AndroidAgentLogger,
    private val retryDelayMillis: Long = RETRY_DELAY_MILLIS,
) {
    suspend fun download(
        artifact: VerifiedArtifact,
        target: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Boolean = fetch(artifact, target, InstallLogSink.None, onProgress) == ArtifactDownloadResult.Verified

    /**
     * 先试首选镜像，再试官方，最后才尝试其他镜像与兜底，避免慢镜像拖住可用的官方地址；
     * 每个地址只尝试一次并带续传，传输中途断开时在同一地址再试一次。
     * 全部失败时返回最后一个地址的真实原因，而不是只给出“下载失败”。
     */
    suspend fun fetch(
        artifact: VerifiedArtifact,
        target: File,
        log: InstallLogSink,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): ArtifactDownloadResult {
        coroutineContext.ensureActive()
        target.parentFile?.mkdirs()
        if (verify(artifact, target)) {
            log.line("${artifact.fileName}: cached copy verified (sha256)")
            onProgress(artifact.sizeBytes, artifact.sizeBytes)
            return ArtifactDownloadResult.Verified
        }
        val part = partFile(target)
        // 已下满但未改名（进程在改名窗口被杀）：直接校验复用。
        if (verify(artifact, part)) {
            return if (promote(artifact, part, target)) {
                log.line("${artifact.fileName}: cached copy verified (sha256)")
                onProgress(artifact.sizeBytes, artifact.sizeBytes)
                ArtifactDownloadResult.Verified
            } else {
                ArtifactDownloadResult.Failed(InstallFailure.Error("cannot activate downloaded ${artifact.fileName}"))
            }
        }
        if (part.isFile && part.length() > artifact.sizeBytes) part.delete()

        // 空间预检：剩余空间连制品都放不下时快速失败并记录原因，避免下到一半写满分区。
        val parent = target.parentFile
        if (parent != null) {
            val usable = runCatching { parent.usableSpace }.getOrDefault(0L)
            val remaining = artifact.sizeBytes - part.length().coerceAtLeast(0L)
            if (usable in 1 until remaining + STORAGE_RESERVE_BYTES) {
                logger.warn(
                    "Verified artifact action=download id=${artifact.id} outcome=failed " +
                        "reason=insufficient_storage usableBytes=$usable requiredBytes=${remaining + STORAGE_RESERVE_BYTES}",
                )
                val failure = InstallFailure.NoSpace(remaining + STORAGE_RESERVE_BYTES, usable)
                log.line(failure.logText())
                return ArtifactDownloadResult.Failed(failure)
            }
        }

        val candidates = (artifact.preferredUrls.take(1) + artifact.url +
            artifact.preferredUrls.drop(1) + artifact.fallbackUrls).distinct()
        var lastFailure: InstallFailure? = null
        var attempt = 0
        for (url in candidates) {
            attempt += 1
            log.line("GET $url")
            if (part.length() in 1 until artifact.sizeBytes) {
                log.line("  resume at ${part.length()} of ${artifact.sizeBytes} bytes")
            }
            var failure = downloadOnce(artifact, part, url, attempt, onProgress)
            if (failure == null) {
                log.line("${artifact.fileName}: ${artifact.sizeBytes} bytes, sha256 verified")
                return if (promote(artifact, part, target)) {
                    ArtifactDownloadResult.Verified
                } else {
                    ArtifactDownloadResult.Failed(
                        InstallFailure.Error("cannot activate downloaded ${artifact.fileName}"),
                    )
                }
            }
            log.line("  ${failure.failure.logText()}")
            // 传输中途断开多半是瞬时网络抖动：同一地址再试一次，比直接换到可能更慢的下一个源更快。
            // 连不上、HTTP 错误或校验不符换源处理，不在同一地址上重复等待。
            if (failure.interruptedMidTransfer) {
                delay(retryDelayMillis)
                log.line("  retrying the same source once")
                attempt += 1
                failure = downloadOnce(artifact, part, url, attempt, onProgress)
                if (failure == null) {
                    log.line("${artifact.fileName}: ${artifact.sizeBytes} bytes, sha256 verified")
                    return if (promote(artifact, part, target)) {
                        ArtifactDownloadResult.Verified
                    } else {
                        ArtifactDownloadResult.Failed(
                            InstallFailure.Error("cannot activate downloaded ${artifact.fileName}"),
                        )
                    }
                }
                log.line("  ${failure.failure.logText()}")
            }
            lastFailure = failure.failure
            coroutineContext.ensureActive()
        }
        // 保留 .part 供下次重试续传；只清理无效的 target 占位。
        if (target.isFile && !verify(artifact, target)) target.delete()
        val last = lastFailure ?: InstallFailure.Error("no download source")
        return ArtifactDownloadResult.Failed(
            if (candidates.size > 1) InstallFailure.AllSourcesFailed(candidates.size, last) else last,
        )
    }

    private fun promote(artifact: VerifiedArtifact, part: File, target: File): Boolean {
        if (target.exists()) target.delete()
        if (part.renameTo(target)) return true
        // 同目录改名理论上不会失败；失败时回退拷贝并再次校验，避免把已验证内容丢掉。
        return runCatching {
            part.inputStream().buffered().use { input ->
                target.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            part.delete()
            verify(artifact, target)
        }.getOrDefault(false)
    }

    private class AttemptFailure(val failure: InstallFailure, val interruptedMidTransfer: Boolean = false)

    /** 成功返回 null；失败返回真实原因，`.part` 按情况保留供续传或丢弃重下。 */
    private suspend fun downloadOnce(
        artifact: VerifiedArtifact,
        part: File,
        url: String,
        attempt: Int,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): AttemptFailure? = coroutineScope {
        var resumeFrom = if (part.isFile) part.length() else 0L
        if (resumeFrom >= artifact.sizeBytes) {
            // 已下满但校验不过（fetch 入口已处理校验通过的情况）：内容已损坏，丢弃重下。
            part.delete()
            resumeFrom = 0L
        }
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/octet-stream")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .apply { if (resumeFrom > 0L) header("Range", "bytes=$resumeFrom-") }
            .get().build()
        val call = httpClient.newCall(request)
        // 同时覆盖等待响应头与阻塞读取正文，停止安装时立即关闭网络调用。
        val cancellationWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        var bytesRead = 0L
        try {
            coroutineContext.ensureActive()
            call.execute().use responseUse@ { response ->
                if (response.code == HTTP_RANGE_NOT_SATISFIABLE && resumeFrom > 0L) {
                    logger.warn(
                        "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                            "outcome=failed httpCode=${response.code} resumeFrom=$resumeFrom",
                    )
                    part.delete()
                    return@responseUse AttemptFailure(InstallFailure.Http(response.code, url))
                }
                if (!response.isSuccessful) {
                    logger.warn(
                        "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                            "outcome=failed httpCode=${response.code}",
                    )
                    return@responseUse AttemptFailure(InstallFailure.Http(response.code, url))
                }
                val declaredLength = response.body.contentLength()
                val partial = response.code == HTTP_PARTIAL_CONTENT
                if (partial && resumeFrom <= 0L) {
                    // 未请求 Range 却返回 206：这是不完整的响应，不能当成完整制品写入。
                    part.delete()
                    return@responseUse AttemptFailure(InstallFailure.Error("unsolicited partial response from $url"))
                }
                val appending = partial && resumeFrom > 0L && contentRangeMatches(
                    response.header("Content-Range"),
                    resumeFrom,
                    declaredLength,
                    artifact.sizeBytes,
                )
                if (partial && resumeFrom > 0L && !appending) {
                    // 无效 Content-Range 的后续不能接在旧 .part 上；丢弃进度，换源从零重下。
                    part.delete()
                    return@responseUse AttemptFailure(InstallFailure.Error("invalid Content-Range from $url"))
                }
                if (resumeFrom > 0L && !appending) {
                    // 服务器忽略 Range 返回全量：从零重写，不能把全量内容接在旧进度后面。
                    resumeFrom = 0L
                }
                if (declaredLength > artifact.sizeBytes - resumeFrom) {
                    return@responseUse AttemptFailure(
                        InstallFailure.SizeMismatch(url, declaredLength, artifact.sizeBytes - resumeFrom),
                    )
                }

                val digest = MessageDigest.getInstance("SHA-256")
                if (appending) {
                    // 摘要必须覆盖已下载前缀，否则续传完成也无法校验完整性。
                    part.inputStream().buffered().use { existing ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = existing.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                }
                bytesRead = resumeFrom
                var lastReported = resumeFrom
                var lastReportedAt = System.nanoTime()
                var tooLarge = false
                if (resumeFrom > 0L) onProgress(resumeFrom, artifact.sizeBytes)
                FileOutputStream(part, appending).buffered().use { output ->
                    response.body.byteStream().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytesRead += count.toLong()
                            if (bytesRead > artifact.sizeBytes) {
                                tooLarge = true
                                break
                            }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            // 按字节或按时间节流：慢速网络下进度条也能持续前进，而不是每 256 KB 才跳一次。
                            val now = System.nanoTime()
                            if (bytesRead - lastReported >= PROGRESS_INTERVAL_BYTES ||
                                now - lastReportedAt >= PROGRESS_INTERVAL_NANOS
                            ) {
                                lastReported = bytesRead
                                lastReportedAt = now
                                onProgress(bytesRead, artifact.sizeBytes)
                            }
                        }
                    }
                }
                if (tooLarge) {
                    part.delete()
                    return@responseUse AttemptFailure(
                        InstallFailure.SizeMismatch(url, bytesRead, artifact.sizeBytes),
                    )
                }
                onProgress(bytesRead, artifact.sizeBytes)
                if (bytesRead < artifact.sizeBytes) {
                    // 连接提前结束：保留 .part，下一个镜像/下一轮从此处续传。
                    logger.warn(
                        "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                            "outcome=incomplete bytes=$bytesRead totalBytes=${artifact.sizeBytes}",
                    )
                    return@responseUse AttemptFailure(
                        InstallFailure.SizeMismatch(url, bytesRead, artifact.sizeBytes),
                        interruptedMidTransfer = bytesRead > resumeFrom,
                    )
                }
                val accepted = digest.digest().toHexString() == artifact.sha256.lowercase()
                logger.info(
                    "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                        "outcome=${if (accepted) "succeeded" else "rejected"} bytes=$bytesRead " +
                        "resumedFrom=$resumeFrom",
                )
                if (!accepted) {
                    part.delete()
                    return@responseUse AttemptFailure(InstallFailure.ChecksumMismatch(url))
                }
                onProgress(artifact.sizeBytes, artifact.sizeBytes)
                null
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            coroutineContext.ensureActive()
            // 断网/超时等瞬时失败保留 .part 续传；日志只记录脱敏类型，不记录 URL。
            logger.warn(
                "Verified artifact action=download id=${artifact.id} attempt=$attempt outcome=failed " +
                    "errorType=${throwable.safeLogType()} partBytes=${if (part.isFile) part.length() else 0L}",
            )
            AttemptFailure(
                InstallFailure.Network(url, throwable.asInstallFailure().message),
                interruptedMidTransfer = throwable is IOException && bytesRead > 0L,
            )
        } finally {
            cancellationWatcher.cancel()
        }
    }

    fun verify(artifact: VerifiedArtifact, file: File): Boolean {
        if (!file.isFile || file.length() != artifact.sizeBytes) return false
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().toHexString() == artifact.sha256.lowercase()
        }.getOrDefault(false)
    }

    companion object {
        private const val USER_AGENT = "Next"
        private const val PROGRESS_INTERVAL_BYTES = 256L * 1024L
        private const val PROGRESS_INTERVAL_NANOS = 250_000_000L
        private const val RETRY_DELAY_MILLIS = 1_500L
        private const val STORAGE_RESERVE_BYTES = 64L * 1024L * 1024L
        private const val HTTP_PARTIAL_CONTENT = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        internal fun partFile(target: File): File =
            File(target.parentFile, target.name + ".part")

        /** 解析 `Content-Range: bytes <start>-<end>/<total>` 的起始偏移，格式异常返回 null。 */
        internal fun contentRangeStart(header: String?): Long? {
            val value = header?.trim() ?: return null
            if (!value.startsWith("bytes ", ignoreCase = true)) return null
            return value.substring("bytes ".length)
                .substringBefore('-').trim().toLongOrNull()
        }

        /** 校验 `Content-Range` 与续传起点、响应长度及完整制品大小一致。 */
        internal fun contentRangeMatches(
            header: String?,
            start: Long,
            bodyLength: Long,
            totalLength: Long,
        ): Boolean {
            val value = header?.trim() ?: return false
            if (!value.startsWith("bytes ", ignoreCase = true)) return false
            val rangeAndTotal = value.substring("bytes ".length).trim()
            val rangePart = rangeAndTotal.substringBefore('/').trim()
            val totalPart = rangeAndTotal.substringAfter('/', missingDelimiterValue = "").trim()
            if (totalPart != "*") {
                val total = totalPart.toLongOrNull() ?: return false
                if (total != totalLength) return false
            }
            val rangeStart = rangePart.substringBefore('-').trim().toLongOrNull() ?: return false
            val rangeEnd = rangePart.substringAfter('-', missingDelimiterValue = "").trim().toLongOrNull()
                ?: return false
            if (rangeStart != start || rangeEnd < rangeStart) return false
            if (bodyLength >= 0L && rangeEnd != start + bodyLength - 1L) return false
            return true
        }

        fun defaultHttpClient(context: Context? = null): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.MINUTES)
                .proxySelector(LoopbackProxyFallbackSelector(ProxySelector.getDefault()))
                .apply { if (context != null) dns(ActiveNetworkInstallerDns(context)) }
                .build()
    }
}

/** 日志里的单行说明：只放事实（状态码、字节数、异常），便于对照服务端或系统给出的原因。 */
internal fun InstallFailure.logText(): String = when (this) {
    is InstallFailure.Http -> "HTTP $status"
    is InstallFailure.Network -> error
    is InstallFailure.SizeMismatch -> "size mismatch: received $receivedBytes bytes, expected $expectedBytes"
    is InstallFailure.ChecksumMismatch -> "sha256 mismatch"
    is InstallFailure.AllSourcesFailed -> "all $attempts sources failed; last: ${last.logText()}"
    is InstallFailure.Exit -> "exit $code"
    is InstallFailure.Timeout -> "timed out after ${seconds}s"
    InstallFailure.StartFailed -> "command could not start"
    is InstallFailure.NoSpace -> "not enough storage: need $requiredBytes bytes, $availableBytes available"
    is InstallFailure.Error -> message
}

private fun ByteArray.toHexString(): String =
    joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
