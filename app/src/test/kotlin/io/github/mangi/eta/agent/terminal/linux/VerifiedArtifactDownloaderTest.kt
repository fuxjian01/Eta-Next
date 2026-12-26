package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VerifiedArtifactDownloaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun contentRangeStart_parsesOnlyWellFormedHeaders() {
        assertEquals(1024L, VerifiedArtifactDownloader.contentRangeStart("bytes 1024-2047/4096"))
        assertEquals(0L, VerifiedArtifactDownloader.contentRangeStart("Bytes 0-99/100"))
        assertNull(VerifiedArtifactDownloader.contentRangeStart(null))
        assertNull(VerifiedArtifactDownloader.contentRangeStart("items 0-99/100"))
        assertNull(VerifiedArtifactDownloader.contentRangeStart("bytes abc-99/100"))
    }

    @Test
    fun download_resumesFromPartFileAfterConnectionDrops() = runBlocking {
        val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
        val artifact = artifact(payload)
        val requests = AtomicInteger(0)
        val rangeHeaders = mutableListOf<String?>()
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            // 第一次只发一半就断开，第二次应带 Range 续传剩余部分。
            repeat(2) {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    var range: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", ignoreCase = true)) {
                            range = line.substringAfter(':').trim()
                        }
                    }
                    synchronized(rangeHeaders) { rangeHeaders += range }
                    val attempt = requests.incrementAndGet()
                    val output = socket.getOutputStream()
                    if (attempt == 1) {
                        val half = payload.size / 2
                        output.write(
                            (
                                "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(),
                        )
                        output.write(payload, 0, half)
                        output.flush()
                    } else {
                        val start = range!!.removePrefix("bytes=").removeSuffix("-").toInt()
                        output.write(
                            (
                                "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                                    "Content-Length: ${payload.size - start}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(),
                        )
                        output.write(payload, start, payload.size - start)
                        output.flush()
                    }
                }
            }
        }
        try {
            val target = File(temporaryFolder.root, "artifact.bin")
            val downloader = VerifiedArtifactDownloader(logger = NoOpLogger)
            val url = "http://127.0.0.1:${server.localPort}/artifact.bin"
            val ok = downloader.download(artifact.copy(url = url), target)
            assertTrue(ok)
            assertTrue(target.readBytes().contentEquals(payload))
            assertFalse(VerifiedArtifactDownloader.partFile(target).exists())
            assertEquals(2, requests.get())
            synchronized(rangeHeaders) {
                assertNull(rangeHeaders[0])
                assertEquals("bytes=${payload.size / 2}-", rangeHeaders[1])
            }
        } finally {
            server.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun download_keepsPartFileForNextRetryWhenAllMirrorsFail() = runBlocking {
        val payload = ByteArray(32 * 1024) { (it % 241).toByte() }
        val artifact = artifact(payload)
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            // 两轮尝试都只发一半：.part 应保留，下次重试可续传而不是从零开始。
            repeat(2) {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        var range: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                range = line.substringAfter(':').trim()
                            }
                        }
                        val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                        val output = socket.getOutputStream()
                        val sendBytes = (payload.size - start) / 2
                        if (start > 0) {
                            output.write(
                                (
                                    "HTTP/1.1 206 Partial Content\r\n" +
                                        "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                                        "Content-Length: ${payload.size - start}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(),
                            )
                        } else {
                            output.write(
                                (
                                    "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(),
                            )
                        }
                        output.write(payload, start, sendBytes)
                        output.flush()
                    }
                }
            }
        }
        try {
            val target = File(temporaryFolder.root, "artifact.bin")
            val downloader = VerifiedArtifactDownloader(logger = NoOpLogger)
            val url = "http://127.0.0.1:${server.localPort}/artifact.bin"
            val ok = downloader.download(artifact.copy(url = url), target)
            assertFalse(ok)
            val part = VerifiedArtifactDownloader.partFile(target)
            assertTrue(part.isFile)
            assertTrue(part.length() > payload.size / 2)
            assertTrue(part.length() < payload.size)
        } finally {
            server.close()
            serverThread.join(2_000)
        }
    }

    private fun artifact(payload: ByteArray): VerifiedArtifact = VerifiedArtifact(
        id = "test-artifact",
        version = "1",
        fileName = "artifact.bin",
        url = "http://127.0.0.1/artifact.bin",
        sha256 = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) },
        sizeBytes = payload.size.toLong(),
    )

    private object NoOpLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
