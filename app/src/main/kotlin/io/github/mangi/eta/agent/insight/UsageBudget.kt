package io.github.mangi.eta.agent.insight

import android.content.Context
import io.github.mangi.eta.data.balance.BalanceFetchResult
import io.github.mangi.eta.data.balance.ProviderBalanceClient
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.repository.ProviderRepository
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一段时间的用量汇总（账本口径：输入含缓存）。 */
internal data class UsageTotals(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val requestCount: Int = 0,
) {
    val totalTokens: Long get() = inputTokens + outputTokens
}

internal enum class BudgetAlertLevel { NONE, WARN, EXCEEDED }

/**
 * 一条预算告警。只用于提醒展示，任何级别都不阻断发送/任务
 * （方案默认：只提醒不自动停）。
 */
internal data class BudgetAlert(
    val level: BudgetAlertLevel,
    /** 人读说明，如「今日费用 ¥4.20 / 预算 ¥5.00（84%）」。 */
    val message: String,
    val ratio: Double,
)

internal object UsageBudget {
    /** 按用户自填单价估费用（元）；未配置单价返回 null，不编造费用。 */
    fun estimateCostCny(totals: UsageTotals, settings: InsightSettings): Double? {
        if (!settings.hasPricing) return null
        return totals.inputTokens / 1_000_000.0 * settings.inputPriceCnyPerMillion +
            totals.outputTokens / 1_000_000.0 * settings.outputPriceCnyPerMillion
    }

    /**
     * 评估全部预算（日费用/月费用/既有日 token 预算），返回最严重的一条；
     * 全部未设或未达提醒阈值返回 null。纯函数，便于单测。
     */
    fun evaluate(
        settings: InsightSettings,
        today: UsageTotals,
        month: UsageTotals,
        dailyTokenBudget: Long,
    ): BudgetAlert? {
        if (!settings.budgetAlertEnabled) return null
        val warnRatio = settings.budgetWarnPercent / 100.0
        val alerts = mutableListOf<BudgetAlert>()

        fun check(label: String, spent: Double, budget: Double, spentText: String, budgetText: String) {
            if (budget <= 0.0 || !spent.isFinite()) return
            val ratio = spent / budget
            val level = when {
                ratio >= 1.0 -> BudgetAlertLevel.EXCEEDED
                ratio >= warnRatio -> BudgetAlertLevel.WARN
                else -> return
            }
            alerts += BudgetAlert(
                level = level,
                message = "$label $spentText / 预算 $budgetText（${(ratio * 100).toInt()}%）" +
                    if (level == BudgetAlertLevel.EXCEEDED) "，已超预算，仅提醒不中断" else "",
                ratio = ratio,
            )
        }

        estimateCostCny(today, settings)?.let { cost ->
            check("今日费用", cost, settings.dailyBudgetCny, formatCnyAmount(cost), formatCnyAmount(settings.dailyBudgetCny))
        }
        estimateCostCny(month, settings)?.let { cost ->
            check("本月费用", cost, settings.monthlyBudgetCny, formatCnyAmount(cost), formatCnyAmount(settings.monthlyBudgetCny))
        }
        if (dailyTokenBudget > 0L) {
            check(
                "今日 token",
                today.totalTokens.toDouble(),
                dailyTokenBudget.toDouble(),
                formatTokenCount(today.totalTokens),
                formatTokenCount(dailyTokenBudget),
            )
        }
        return alerts.maxWithOrNull(
            compareBy<BudgetAlert> { it.level.ordinal }.thenBy { it.ratio },
        )
    }

    fun formatCnyAmount(amount: Double): String =
        if (amount.isFinite()) "¥" + String.format(java.util.Locale.US, "%,.2f", amount) else "¥--"

    fun formatTokenCount(tokens: Long): String = when {
        tokens >= 1_000_000L -> String.format(java.util.Locale.US, "%.2fM", tokens / 1_000_000.0)
        tokens >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", tokens / 1_000.0)
        else -> tokens.toString()
    }
}

/** 状态条一次加载的全部数据；余额失败时 balanceCny 为 null，界面显示 --。 */
internal data class UsageStripData(
    val today: UsageTotals,
    val month: UsageTotals,
    val todayCostCny: Double?,
    val balanceCny: Double?,
    val balanceUnlimited: Boolean,
    val alert: BudgetAlert?,
    val loadedAtMs: Long,
)

internal object UsageStripLoader {
    /**
     * 从账本汇总今日/本月用量，并按当前供应商查余额（复用余额胶囊的
     * 适配与缓存，含自定义接口与汇率）。任何一步失败都降级为缺省值，
     * 不让状态条拖垮输入栏。
     */
    suspend fun load(
        context: Context,
        settings: InsightSettings,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): UsageStripData {
        val (today, month, dailyTokenBudget) = withContext(Dispatchers.IO) {
            val dao = EtaDatabase.get(context).tokenUsageDao()
            val todayDate = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(nowMs), zoneId)
            val dayStartMs = todayDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val monthStartMs = todayDate.withDayOfMonth(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val monthEntries = runCatching { dao.entriesSince(monthStartMs) }.getOrDefault(emptyList())
            val todayEntries = monthEntries.filter { it.timestampMs >= dayStartMs }
            Triple(
                todayEntries.toTotals(),
                monthEntries.toTotals(),
                runCatching { SettingsDataStore.settings().appearance.dailyTokenBudget }
                    .getOrDefault(0L),
            )
        }
        val balance = loadBalanceCny()
        return UsageStripData(
            today = today,
            month = month,
            todayCostCny = UsageBudget.estimateCostCny(today, settings),
            balanceCny = balance?.first,
            balanceUnlimited = balance?.second == true,
            alert = UsageBudget.evaluate(settings, today, month, dailyTokenBudget),
            loadedAtMs = nowMs,
        )
    }

    private fun List<io.github.mangi.eta.data.db.TokenUsageEntity>.toTotals(): UsageTotals =
        UsageTotals(
            inputTokens = sumOf { it.inputTokens.toLong() },
            outputTokens = sumOf { it.outputTokens.toLong() },
            requestCount = size,
        )

    /** 当前选中供应商余额（人民币）；无供应商/不支持/失败返回 null。 */
    private suspend fun loadBalanceCny(): Pair<Double, Boolean>? {
        val provider: ProviderSetting = runCatching {
            val selectedId = SettingsDataStore.settings().selectedProviderId
            ProviderRepository.allProviders().firstOrNull { it.id == selectedId && it.isEnabled }
        }.getOrNull() ?: return null
        val capsule = runCatching { SettingsDataStore.balanceCapsuleSettings() }.getOrNull()
        val result = runCatching {
            ProviderBalanceClient.fetch(provider, capsule?.customEndpointFor(provider.id))
        }.getOrNull() ?: return null
        val balance = when (result) {
            is BalanceFetchResult.Success -> result.balance
            is BalanceFetchResult.Failed -> result.cached
            else -> null
        } ?: return null
        val rate = capsule?.usdToCnyRate ?: io.github.mangi.eta.data.model.BalanceCapsuleSettings.DEFAULT_USD_TO_CNY_RATE
        return balance.amountInCny(rate) to balance.isUnlimited
    }
}
