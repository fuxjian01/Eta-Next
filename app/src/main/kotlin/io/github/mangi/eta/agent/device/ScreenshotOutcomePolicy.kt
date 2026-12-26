package io.github.mangi.eta.agent.device

internal enum class ScreenshotQuality(val wireName: String) {
    NOT_REQUESTED("not_requested"),
    COMPLETE("complete"),
    PARTIAL("partial"),
    FAILED("failed"),

    /** 节点树足够丰富而主动不附图（提速），不是截图失败。 */
    SUPPRESSED("suppressed"),
}

internal object ScreenshotOutcomePolicy {
    fun classify(
        requested: Boolean,
        hasImage: Boolean,
        complete: Boolean,
        suppressed: Boolean = false,
    ): ScreenshotQuality = when {
        suppressed -> ScreenshotQuality.SUPPRESSED
        !requested -> ScreenshotQuality.NOT_REQUESTED
        hasImage && complete -> ScreenshotQuality.COMPLETE
        hasImage -> ScreenshotQuality.PARTIAL
        else -> ScreenshotQuality.FAILED
    }

    fun mayFallbackToRoot(
        excludedPackagesPresent: Boolean,
        criticalWindowMissing: Boolean,
    ): Boolean = !excludedPackagesPresent && !criticalWindowMissing
}
