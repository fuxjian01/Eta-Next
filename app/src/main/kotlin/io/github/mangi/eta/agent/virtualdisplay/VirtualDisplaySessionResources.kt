package io.github.mangi.eta.agent.virtualdisplay

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.HandlerThread
import io.github.mangi.eta.agent.device.DeviceToolContract
import io.github.mangi.eta.agent.terminal.ShellProcessSupervisor
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.json.JSONObject

/** 已分离的资源只在工作线程回收，不再持有 Controller 的状态锁。 */
internal class VirtualDisplaySessionResources(
    val reader: ImageReader?,
    val frameWorker: HandlerThread?,
    val virtualDisplay: VirtualDisplay?,
    val bridge: RootVirtualDisplayBridge?,
    val manager: DisplayManager?,
    val listener: DisplayManager.DisplayListener?,
) {
    private val closed = AtomicBoolean(false)

    /** 幂等：创建失败回收、显式释放、显示移除回调可能并发触发，只真正回收一次。 */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        fun closePart(block: () -> Unit) {
            try {
                block()
            } catch (exception: Exception) {
                AndroidAgentLogger.warnThrottled("virtual_display_cleanup_failed") {
                    "Virtual display cleanup failed: type=${exception.safeLogType()}"
                }
            }
        }
        closePart { listener?.let { manager?.unregisterDisplayListener(it) } }
        // 先停生产者（虚拟屏/桥进程）再关 ImageReader。
        closePart { virtualDisplay?.release() }
        closePart { bridge?.close() }
        closePart { reader?.setOnImageAvailableListener(null, null) }
        closePart { reader?.close() }
        closePart {
            frameWorker?.quitSafely()
            if (frameWorker != null && Thread.currentThread() !== frameWorker) {
                frameWorker.join(400L)
            }
        }
    }
}

internal class RootVirtualDisplayBridge private constructor(
    val displayId: Int,
    val process: Process,
    private val supervisor: ShellProcessSupervisor,
    private val disconnected: AtomicBoolean,
) {
    val isAlive: Boolean
        get() = !disconnected.get() && process.isAlive

    private val closed = AtomicBoolean(false)

    /** 向特权桥进程发一行命令（如 ime_local/ime_hide），失败静默（键盘不显示时仍可剪贴板粘贴）。 */
    fun sendCommand(command: String) {
        if (closed.get() || !isAlive) return
        runCatching {
            synchronized(process.outputStream) {
                process.outputStream.write("$command\n".toByteArray(Charsets.UTF_8))
                process.outputStream.flush()
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            process.outputStream.write("release\n".toByteArray(Charsets.UTF_8))
            process.outputStream.flush()
            process.outputStream.close()
        } catch (_: Exception) {
            // 断开的管道交给下面的进程树回收处理。
        }
        // 给子进程留出释放 VirtualDisplay 并自行退出的窗口。
        runCatching { process.waitFor(300L, TimeUnit.MILLISECONDS) }
        supervisor.beginClosing()
        try {
            if (process.isAlive) supervisor.terminateAndReap(process) else supervisor.reapProcess(process)
        } finally {
            supervisor.unregisterProcess(process)
        }
    }

    companion object {
        fun create(
            appContext: Context,
            surface: android.view.Surface,
            width: Int,
            height: Int,
            densityDpi: Int,
            rootAvailable: () -> Boolean,
            onDisconnected: (Process) -> Unit,
        ): RootVirtualDisplayBridge? {
            val token = VirtualDisplaySurfaceRegistry.register(surface)
            val supervisor = ShellProcessSupervisor(rootAvailable = rootAvailable)
            var process: Process? = null
            var accepted = false
            try {
                val apkPath = appContext.applicationInfo.sourceDir
                val command = "CLASSPATH=${DeviceToolContract.quote(apkPath)} app_process /system/bin " +
                    "io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayCommandMain"
                val started = supervisor.startShellProcess("root", command, mergeStderr = true) ?: return null
                process = started
                val readyLatch = CountDownLatch(1)
                val disconnected = AtomicBoolean(false)
                var resolvedDisplayId: Int? = null
                var failureResultLine: String? = null
                val payload = JSONObject()
                    .put("action", "hold_display")
                    .put("user_id", DeviceToolContract.appUserId(appContext))
                    .put("surface_token", token)
                    .put("width", width)
                    .put("height", height)
                    .put("density_dpi", densityDpi)
                    .toString() + "\n"

                thread(name = "eta-vd-bridge-stdout", isDaemon = true) {
                    try {
                        BufferedReader(InputStreamReader(started.inputStream, Charsets.UTF_8)).use { reader ->
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.startsWith(VirtualDisplayCommandMain.READY_PREFIX)) {
                                    resolvedDisplayId = line.removePrefix(VirtualDisplayCommandMain.READY_PREFIX)
                                        .trim().toIntOrNull()
                                    readyLatch.countDown()
                                } else if (line.startsWith(VirtualDisplayCommandMain.RESULT_PREFIX)) {
                                    failureResultLine = line
                                    readyLatch.countDown()
                                }
                            }
                        }
                    } catch (_: java.io.IOException) {
                        // 管道关闭与子进程退出共用失效路径。
                    } finally {
                        disconnected.set(true)
                        readyLatch.countDown()
                        onDisconnected(started)
                    }
                }
                started.outputStream.write(payload.toByteArray(Charsets.UTF_8))
                started.outputStream.flush()
                val awaited = try {
                    readyLatch.await(4, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
                val id = resolvedDisplayId
                if (!awaited || id == null || !CanvasRoutingPolicy.isVirtualDisplay(id) ||
                    disconnected.get() || !started.isAlive
                ) {
                    AndroidAgentLogger.warn(
                        formatFailureSummary(
                            resultLine = failureResultLine,
                            awaited = awaited,
                            resolvedDisplayId = id,
                            disconnected = disconnected.get(),
                            alive = started.isAlive,
                        ),
                    )
                    return null
                }
                accepted = true
                return RootVirtualDisplayBridge(id, started, supervisor, disconnected)
            } catch (exception: Exception) {
                AndroidAgentLogger.warn("Virtual display bridge failed: type=${exception.safeLogType()}")
                return null
            } finally {
                VirtualDisplaySurfaceRegistry.unregister(token)
                if (!accepted) {
                    supervisor.beginClosing()
                    process?.let { failed ->
                        try {
                            if (failed.isAlive) supervisor.terminateAndReap(failed) else supervisor.reapProcess(failed)
                        } finally {
                            supervisor.unregisterProcess(failed)
                        }
                    }
                }
            }
        }

        internal fun formatFailureSummary(
            resultLine: String?,
            awaited: Boolean,
            resolvedDisplayId: Int?,
            disconnected: Boolean,
            alive: Boolean,
        ): String {
            val rawJson = resultLine?.removePrefix(VirtualDisplayCommandMain.RESULT_PREFIX)?.trim()
            val parsed = rawJson?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (parsed != null) {
                val parts = buildList {
                    parsed.optString("code").takeIf { it.isNotBlank() }?.let { add("code=$it") }
                    parsed.optString("reason").takeIf { it.isNotBlank() }?.let { add("reason=$it") }
                    parsed.optString("flags").takeIf { it.isNotBlank() }?.let { add("flags=$it") }
                    parsed.optString("missing").takeIf { it.isNotBlank() }?.let { add("missing=$it") }
                    if (parsed.has("actual_policy")) add("actualPolicy=${parsed.opt("actual_policy")}")
                    parsed.optString("error_type").takeIf { it.isNotBlank() }?.let { add("errorType=$it") }
                    parsed.optString("type").takeIf { it.isNotBlank() }?.let { add("type=$it") }
                    if (parsed.has("uid")) add("uid=${parsed.opt("uid")}")
                }
                if (parts.isNotEmpty()) {
                    return "Virtual display bridge rejected: ${parts.joinToString(" ")}"
                }
            }
            return "Virtual display bridge rejected: awaited=$awaited displayId=$resolvedDisplayId disconnected=$disconnected alive=$alive"
        }
    }
}
