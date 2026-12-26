package io.github.mangi.eta.agent.overlay

import kotlin.math.roundToInt

/**
 * 胶囊计时与闲置收缩的纯数值策略（无 Android 依赖，可单测）。
 */
internal object CapsuleTimingPolicy {

    /** autoCollapseSeconds 的“从不收缩”哨兵值。 */
    const val AUTO_COLLAPSE_NEVER_SECONDS = 0
    const val AUTO_COLLAPSE_MIN_SECONDS = 3
    const val AUTO_COLLAPSE_MAX_SECONDS = 60

    /** 新装/从未设置过该项时的默认值；旧版开关显式关过则迁移为“从不”。 */
    const val AUTO_COLLAPSE_DEFAULT_SECONDS = 10

    /** 失败终态停留时长，之后再用 [COMPLETION_FADE_MS] 淡出挂结果卡。 */
    const val COMPLETION_DWELL_MS = 1_800L

    /** 完成小球默认停留时长（秒）：设置可调 0–10 秒，0 = 完成后立即消失。 */
    const val COMPLETION_BALL_DWELL_MIN_SECONDS = 0
    const val COMPLETION_BALL_DWELL_MAX_SECONDS = 10
    const val COMPLETION_BALL_DWELL_DEFAULT_SECONDS = 10
    const val COMPLETION_BALL_DWELL_MS = 10_000L

    fun coerceCompletionBallDwellSeconds(seconds: Int): Int =
        seconds.coerceIn(
            COMPLETION_BALL_DWELL_MIN_SECONDS,
            COMPLETION_BALL_DWELL_MAX_SECONDS,
        )

    /** 设置滑块值 → 停留秒数（0–10 共 11 档，每档 1 秒，四舍五入防浮点截断）。 */
    fun sliderValueToCompletionBallDwellSeconds(sliderValue: Float): Int =
        coerceCompletionBallDwellSeconds(sliderValue.roundToInt())
    const val COMPLETION_FADE_MS = 750L

    fun coerceAutoCollapseSeconds(seconds: Int): Int = when {
        seconds <= AUTO_COLLAPSE_NEVER_SECONDS -> AUTO_COLLAPSE_NEVER_SECONDS
        seconds < AUTO_COLLAPSE_MIN_SECONDS -> AUTO_COLLAPSE_MIN_SECONDS
        seconds > AUTO_COLLAPSE_MAX_SECONDS -> AUTO_COLLAPSE_MAX_SECONDS
        else -> seconds
    }

    /**
     * 旧版只有 auto_collapse 布尔开关且从未被运行时读取（设置了也不生效）。
     * 迁移时尊重用户显式选择：关过 → 从不收缩；开过 → 默认 10 秒；
     * 从未设置过 → 默认 10 秒。
     */
    fun resolveAutoCollapseSeconds(
        hasStoredSeconds: Boolean,
        storedSeconds: Int,
        hasLegacySwitch: Boolean,
        legacySwitchEnabled: Boolean,
    ): Int = when {
        hasStoredSeconds -> coerceAutoCollapseSeconds(storedSeconds)
        hasLegacySwitch && !legacySwitchEnabled -> AUTO_COLLAPSE_NEVER_SECONDS
        else -> AUTO_COLLAPSE_DEFAULT_SECONDS
    }

    /**
     * 设置滑块值 → 秒数。滑块最右一档（[AUTO_COLLAPSE_MAX_SECONDS] + 1）为「永不」。
     * 必须四舍五入而非截断：滑块吸附可能给出 4.9999 这类浮点值，截断会把
     * 用户选的 5 秒存成 4 秒，运行时便不按设置值收缩。
     */
    fun sliderValueToAutoCollapseSeconds(sliderValue: Float): Int {
        val rounded = sliderValue.roundToInt()
        return if (rounded > AUTO_COLLAPSE_MAX_SECONDS) {
            AUTO_COLLAPSE_NEVER_SECONDS
        } else {
            coerceAutoCollapseSeconds(rounded)
        }
    }

    /** 秒数 → 设置滑块值；「永不」落在最右一档，与 [sliderValueToAutoCollapseSeconds] 互逆。 */
    fun autoCollapseSecondsToSliderValue(seconds: Int): Float =
        if (coerceAutoCollapseSeconds(seconds) == AUTO_COLLAPSE_NEVER_SECONDS) {
            (AUTO_COLLAPSE_MAX_SECONDS + 1).toFloat()
        } else {
            coerceAutoCollapseSeconds(seconds).toFloat()
        }

    /**
     * 距闲置收缩还剩多少毫秒：按设置秒数严格计时，已闲置时长计入在内。
     * 设置变更时用它按新值重算剩余时间（已超过新值则返回 0，立即收缩），
     * 而不是从变更时刻重新等满一个周期。「永不」返回 null 表示不排程。
     */
    fun idleCollapseDelayMs(autoCollapseSeconds: Int, idleElapsedMs: Long): Long? {
        val seconds = coerceAutoCollapseSeconds(autoCollapseSeconds)
        if (seconds == AUTO_COLLAPSE_NEVER_SECONDS) return null
        return (seconds * 1_000L - idleElapsedMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    /** 已用时格式化：mm:ss，超过 1 小时 h:mm:ss；负数按 0 处理。 */
    fun formatElapsed(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs.coerceAtLeast(0L)) / 1_000L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3_600L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }
}
