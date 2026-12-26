package io.github.mangi.eta.agent.plugin.js

import java.util.concurrent.atomic.AtomicBoolean

/**
 * QuickJS-NG 原生库 JNI 桥接。
 *
 * 使用惰性加载避免纯 JVM 单元测试加载类时直接触发 UnsatisfiedLinkError。
 */
internal object QuickJsNativeBridge {
    interface HostBridge {
        fun call(method: String, argsJson: String): String
    }

    private val loaded = AtomicBoolean(false)
    private val loadLock = Any()

    @Volatile
    private var loadError: Throwable? = null

    fun isAvailable(): Boolean = ensureLoaded()

    fun ensureLoaded(): Boolean {
        if (loaded.get()) return true
        if (loadError != null) return false
        return synchronized(loadLock) {
            if (loaded.get()) return@synchronized true
            if (loadError != null) return@synchronized false
            try {
                System.loadLibrary("eta_quickjs")
                // 探活一次 JNI 绑定: .so 若经等长二进制改名而未同步 .gnu.hash,
                // loadLibrary 能成功但 native 方法查找会抛 UnsatisfiedLinkError。
                // 在此提前暴露并记为不可用, 避免启用插件时才崩溃。
                nativeCheckSyntax("1", "<jni-probe>")
                loaded.set(true)
                true
            } catch (t: Throwable) {
                loadError = t
                false
            }
        }
    }

    fun unavailableReason(): String? = loadError?.let { "${it::class.java.simpleName}: ${it.message.orEmpty()}" }

    external fun nativeCreate(memoryLimitBytes: Long, maxStackSizeBytes: Long): Long

    external fun nativeDestroy(handle: Long)

    external fun nativeSetTimeoutMs(handle: Long, timeoutMs: Long)

    external fun nativeEval(handle: Long, code: String, filename: String, bridge: HostBridge?): String

    external fun nativeCheckSyntax(code: String, filename: String): String
}
