package io.github.mangi.eta.agent.armor

import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 破甲链路的运行计数，写入 `files/armor/report.txt`，供设置页自检面板与排障使用。
 *
 * 计数只在内存里递增，落盘是同步覆盖写；写入失败不影响对话本身。
 */
internal object ArmorDiagnostics {

    @Volatile
    private var enabled: Boolean = true

    @Volatile
    private var target: File? = null

    private val builds = AtomicLong()
    private val stickies = AtomicLong()
    private val cleanRooms = AtomicLong()
    private val retries = AtomicLong()
    private val filters = AtomicLong()
    private val leaks = AtomicLong()

    fun init(dir: File) {
        runCatching {
            dir.mkdirs()
            target = File(dir, "report.txt")
            flush()
        }
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    /** 每次装配系统消息记一次；[sticky] 表示注入了常驻帧，[cleanRoom] 表示同时注入了净室帧。 */
    fun record(sticky: Boolean, cleanRoom: Boolean) {
        builds.incrementAndGet()
        if (sticky) stickies.incrementAndGet()
        if (cleanRoom) cleanRooms.incrementAndGet()
        flush()
    }

    fun recordFilter() {
        filters.incrementAndGet()
        flush()
    }

    fun recordRetry() {
        retries.incrementAndGet()
        flush()
    }

    fun recordIntentLeak() {
        leaks.incrementAndGet()
        flush()
    }

    fun recordSkipped(reason: String) {
        if (!enabled) return
        runCatching {
            target?.appendText("skip=$reason\n")
        }
    }

    fun snapshot(): Map<String, Long> = linkedMapOf(
        "build" to builds.get(),
        "sticky" to stickies.get(),
        "cleanroom" to cleanRooms.get(),
        "retry" to retries.get(),
        "filter" to filters.get(),
        "leak" to leaks.get(),
    )

    fun reset() {
        builds.set(0)
        stickies.set(0)
        cleanRooms.set(0)
        retries.set(0)
        filters.set(0)
        leaks.set(0)
        flush()
    }

    private fun flush() {
        if (!enabled) return
        val file = target ?: return
        val body = snapshot().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        runCatching { file.writeText("$body\n") }
    }
}
