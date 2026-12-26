package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/**
 * 1.3.2 P1 四块的统一开关与细项：上下文构成面板、预算告警、
 * MCP 健康诊断、图片理解桥。存 SettingsDataStore 的独立 JSON 键
 * （insight_settings_v1），设置页母选项与功能总览共用这一份，不做第二套存储。
 *
 * 预算口径：费用按用户自填单价（元/百万 token）估算，未填单价时只显示
 * token 与余额、不估费用；告警只提醒，永不自动停任务（方案默认取向）。
 */
@Serializable
internal data class InsightSettings(
    /** 上下文构成面板（设置页查看）。关掉后入口隐藏。 */
    val contextPanelEnabled: Boolean = true,
    /** 预算告警总开关；关掉后设置/用量页不做超限提示。 */
    val budgetAlertEnabled: Boolean = true,
    /** 每日费用预算（元），0 = 未设。 */
    val dailyBudgetCny: Double = 0.0,
    /** 每月费用预算（元，自然月），0 = 未设。 */
    val monthlyBudgetCny: Double = 0.0,
    /** 达到预算的该百分比时先提醒（50..100）。 */
    val budgetWarnPercent: Int = DEFAULT_WARN_PERCENT,
    /** 输入单价（元/百万 token），0 = 未配置，不估费用。 */
    val inputPriceCnyPerMillion: Double = 0.0,
    /** 输出单价（元/百万 token），0 = 未配置。 */
    val outputPriceCnyPerMillion: Double = 0.0,
    /** MCP 页「一键诊断」入口。 */
    val mcpHealthEnabled: Boolean = true,
    /** 纯文本模型发图时经视觉模型转文字描述。 */
    val visionBridgeEnabled: Boolean = true,
    /** 桥用视觉模型 id（Model.id）；空 = 自动挑第一个已启用且支持视觉的模型。 */
    val visionBridgeModelId: String = "",
    /** 单轮最多转述的图片数，超出部分在转述里注明未转述。 */
    val visionBridgeMaxImages: Int = DEFAULT_BRIDGE_MAX_IMAGES,
) {
    val hasPricing: Boolean
        get() = inputPriceCnyPerMillion > 0.0 || outputPriceCnyPerMillion > 0.0

    fun normalized(): InsightSettings = copy(
        dailyBudgetCny = dailyBudgetCny.takeIf { it.isFinite() && it > 0.0 }?.coerceAtMost(MAX_BUDGET_CNY) ?: 0.0,
        monthlyBudgetCny = monthlyBudgetCny.takeIf { it.isFinite() && it > 0.0 }?.coerceAtMost(MAX_BUDGET_CNY) ?: 0.0,
        budgetWarnPercent = budgetWarnPercent.coerceIn(50, 100),
        inputPriceCnyPerMillion = inputPriceCnyPerMillion
            .takeIf { it.isFinite() && it > 0.0 }?.coerceAtMost(MAX_PRICE_CNY) ?: 0.0,
        outputPriceCnyPerMillion = outputPriceCnyPerMillion
            .takeIf { it.isFinite() && it > 0.0 }?.coerceAtMost(MAX_PRICE_CNY) ?: 0.0,
        visionBridgeModelId = visionBridgeModelId.trim(),
        visionBridgeMaxImages = visionBridgeMaxImages.coerceIn(1, 8),
    )

    companion object {
        const val DEFAULT_WARN_PERCENT = 80
        const val DEFAULT_BRIDGE_MAX_IMAGES = 4
        const val MAX_BUDGET_CNY = 1_000_000.0
        const val MAX_PRICE_CNY = 100_000.0
    }
}
