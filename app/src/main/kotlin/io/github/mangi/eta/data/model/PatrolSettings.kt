package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/**
 * 主动巡检设置与状态（1.5.0 功能块3）。
 *
 * 默认关闭：主动开口必须用户手动开启。存 SettingsDataStore 独立 JSON 键
 * （patrol_settings_v1），与 InsightSettings 同一套存储方式，不改 Room 结构。
 * 设置与巡检状态（最近结果、防重复提醒记录）放同一份，读写都走
 * SettingsDataStore.patrolSettingsFlow / updatePatrolSettings，不要第二套存储。
 */
@Serializable
internal data class PatrolSettings(
    /** 总开关。默认关，关掉后闹钟取消、不再主动汇报。 */
    val enabled: Boolean = false,
    /** 巡检间隔（小时），只取 [INTERVAL_OPTIONS_HOURS] 之一。 */
    val intervalHours: Int = DEFAULT_INTERVAL_HOURS,
    /** 低余额阈值（元，人民币口径）；供应商余额低于此值时提醒。 */
    val lowBalanceThresholdCny: Double = DEFAULT_LOW_BALANCE_THRESHOLD_CNY,
    /** 最近一次巡检完成时间（毫秒）；0 = 从未巡检。 */
    val lastPatrolAtMs: Long = 0L,
    /** 最近一次巡检结论（克制一句话/几行）；空 = 从未巡检。 */
    val lastSummary: String = "",
    /** 最近一次巡检发现的问题数（冷却过滤前）。 */
    val lastIssueCount: Int = 0,
    /**
     * 已提醒问题指纹 -> 提醒时间（毫秒），防重复提醒冷却用。
     * 超过保留期的记录在写入时清理，见 PatrolLogic.pruneNotified。
     */
    val notifiedAtByKey: Map<String, Long> = emptyMap(),
) {
    val intervalMs: Long get() = intervalHours * 3_600_000L

    fun normalized(): PatrolSettings = copy(
        intervalHours = INTERVAL_OPTIONS_HOURS.minByOrNull {
            kotlin.math.abs(it - intervalHours)
        } ?: DEFAULT_INTERVAL_HOURS,
        lowBalanceThresholdCny = lowBalanceThresholdCny
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceAtMost(MAX_THRESHOLD_CNY)
            ?: DEFAULT_LOW_BALANCE_THRESHOLD_CNY,
        lastPatrolAtMs = lastPatrolAtMs.coerceAtLeast(0L),
        lastIssueCount = lastIssueCount.coerceAtLeast(0),
    )

    companion object {
        const val DEFAULT_INTERVAL_HOURS = 6
        const val DEFAULT_LOW_BALANCE_THRESHOLD_CNY = 5.0
        const val MAX_THRESHOLD_CNY = 100_000.0
        val INTERVAL_OPTIONS_HOURS = listOf(1, 3, 6, 12, 24)
        /** 阈值可选档位（元），详情页下拉与归一化共用。 */
        val THRESHOLD_OPTIONS_CNY = listOf(1.0, 5.0, 10.0, 20.0, 50.0)
    }
}
