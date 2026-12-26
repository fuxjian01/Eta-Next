package io.github.mangi.eta.agent.virtualdisplay

/**
 * 虚拟屏帧管线与创建重试的纯数值策略（无 Android 依赖，可单测）。
 *
 * 帧节流必须发生在全尺寸解码之前：只节流 UI 发布仍会让 ImageReader 以生产者帧率
 * 持续做整屏 Bitmap 拷贝（约 10MB/帧），是收起态功耗与展开态卡顿的主要来源。
 */
internal object VirtualDisplayFramePolicy {

    /** 展开态（画廊视窗/接管/破壁）约 30fps。 */
    const val HIGH_FREQUENCY_MIN_INTERVAL_MS = 33L

    /** 收起态仅微缩镜可见，约 6fps 足够呈现动感。 */
    const val LOW_FREQUENCY_MIN_INTERVAL_MS = 160L

    /** 微缩镜只有 18×32dp，预览高度 320px 已是数倍过采样。 */
    const val LOW_FREQUENCY_PREVIEW_HEIGHT_PX = 320

    /**
     * 展开态预览不降采样：上限 4096px 覆盖主屏全分辨率（如 1272×2772），
     * 舞台放大到接近屏宽时仍清晰。解码本就是全尺寸，省掉缩放拷贝；
     * 帧内存靠旧帧回收控制，30fps 节流不变。
     */
    const val HIGH_FREQUENCY_PREVIEW_HEIGHT_PX = 4096

    /** 创建失败后仅重试一次；单次尝试已耗时过久（桥接超时）时不再叠加等待。 */
    const val MAX_CREATION_ATTEMPTS = 2
    const val CREATION_RETRY_DELAY_MS = 250L
    const val CREATION_RETRY_MAX_ATTEMPT_MS = 2_500L

    fun minDecodeIntervalMs(highFrequency: Boolean): Long =
        if (highFrequency) HIGH_FREQUENCY_MIN_INTERVAL_MS else LOW_FREQUENCY_MIN_INTERVAL_MS

    fun previewHeightPx(highFrequency: Boolean): Int =
        if (highFrequency) HIGH_FREQUENCY_PREVIEW_HEIGHT_PX else LOW_FREQUENCY_PREVIEW_HEIGHT_PX

    fun shouldDecode(
        nowElapsedMs: Long,
        lastDecodeAtElapsedMs: Long,
        highFrequency: Boolean,
        hasDecodedFrame: Boolean,
        forceNextFrame: Boolean,
    ): Boolean {
        if (!hasDecodedFrame || forceNextFrame) return true
        return nowElapsedMs - lastDecodeAtElapsedMs >= minDecodeIntervalMs(highFrequency)
    }

    fun shouldRetryCreation(
        attempt: Int,
        attemptElapsedMs: Long,
        failureCode: String?,
    ): Boolean {
        if (attempt >= MAX_CREATION_ATTEMPTS) return false
        if (failureCode == VirtualDisplayFailureCodes.SESSION_INVALIDATED) return false
        return attemptElapsedMs <= CREATION_RETRY_MAX_ATTEMPT_MS
    }
}

/** 创建/移交失败的结构化原因码，供日志、工具结果与 UI 提示共用。 */
internal object VirtualDisplayFailureCodes {
    const val NO_DISPLAY_MANAGER = "NO_DISPLAY_MANAGER"
    const val ROOT_BRIDGE_FAILED = "ROOT_BRIDGE_FAILED"
    const val IN_PROCESS_UNAVAILABLE = "IN_PROCESS_UNAVAILABLE"
    const val DISPLAY_NOT_USABLE = "DISPLAY_NOT_USABLE"
    const val SESSION_INVALIDATED = "SESSION_INVALIDATED"
    const val CREATE_EXCEPTION = "CREATE_EXCEPTION"
    const val HANDOFF_FAILED = "HANDOFF_FAILED"
}
