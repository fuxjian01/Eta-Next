package io.github.mangi.eta.agent.device

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * 点击组合第 4 级的保活执行器：虚拟屏前台应用任务期间防误杀/速冻。
 *
 * root 只做补读保活，不当点击主力。每个包名在本进程内只执行一次
 * （命令幂等，重复执行只会拖慢任务）；异步执行，不阻塞启动/观察；
 * 失败静默（ROM 差异常见），不把保活失败变成任务线红色失败。
 * 不切主屏、不改权限/安全默认；命令清单见 [ClickLadderPolicy.keepAliveCommands]。
 */
internal object RootForegroundKeepAlive {

    private val attemptedPackages = ConcurrentHashMap.newKeySet<String>()

    fun ensure(
        context: Context,
        packageName: String,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) {
        val pkg = packageName.trim()
        val appContext = context.applicationContext
        if (!ClickLadderPolicy.shouldKeepAlive(
                virtualDisplay = true,
                rootAvailable = rootAvailable(),
                packageName = pkg,
                ownPackage = appContext.packageName,
            )
        ) {
            return
        }
        if (!attemptedPackages.add(pkg)) return
        val commands = ClickLadderPolicy.keepAliveCommands(
            packageName = pkg,
            userId = DeviceToolContract.appUserId(appContext),
        )
        if (commands.isEmpty()) return
        thread(name = "eta-vd-keepalive", isDaemon = true) {
            val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
            try {
                commands.forEach { command ->
                    runCatching { exec.execute(command, timeoutMillis = 3_000L) }
                }
                AndroidAgentLogger.debug {
                    "Agent click-ladder keepalive applied package=$pkg commands=${commands.size}"
                }
            } catch (_: Throwable) {
                // 保活是 best-effort，失败不影响任务本身。
            } finally {
                exec.close()
            }
        }
    }
}
