package io.github.mangi.eta.agent.virtualdisplay

import io.github.mangi.eta.config.Prefs
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 实时观察事件总线（2.0.4，默认关）：无障碍窗口/内容变化、通知到达、
 * 虚拟屏帧变化统一唤醒等待类工具，替代固定秒数轮询。
 * 事件只唤醒、不携带界面内容；唤醒后仍走节点优先读取、截图兜底，
 * 不额外耗 token（无事件不观察）。防抖在等待方合并连发。
 */
internal object RealtimeObservation {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var generation = 0L
    private var lastPackage = ""
    private var lastSource = ""

    fun enabled(): Boolean = Prefs.isEnabled(Prefs.Keys.VD_REALTIME_OBSERVE)

    fun signal(source: String, packageName: String = "") {
        if (!enabled()) return
        lock.withLock {
            generation++
            lastSource = source
            lastPackage = packageName
            changed.signalAll()
        }
    }

    fun currentGeneration(): Long = lock.withLock { generation }

    /**
     * 等待下一次相关事件，最多 [timeoutMs]（超时兜底由调用方轮询复查）。
     * 指定盯的软件非空时，其他软件事件不唤醒（帧变化无包名，始终唤醒）。
     * 返回是否被事件唤醒。
     */
    fun awaitChange(sinceGeneration: Long, timeoutMs: Long): Boolean {
        if (!enabled() || timeoutMs <= 0) return false
        val watched = Prefs.vdRealtimeWatchedPackage()
        val deadline = System.currentTimeMillis() + timeoutMs
        var seen = sinceGeneration
        lock.withLock {
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return false
                try {
                    changed.await(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
                if (generation == seen) continue
                seen = generation
                if (watched.isNotEmpty() && lastPackage.isNotEmpty() &&
                    lastPackage != watched
                ) {
                    // 不是盯的软件：继续等剩余时间。
                    continue
                }
                return true
            }
        }
    }
}
