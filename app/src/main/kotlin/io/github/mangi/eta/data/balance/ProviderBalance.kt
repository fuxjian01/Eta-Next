package io.github.mangi.eta.data.balance

import com.gaeul.allin.AllInHostBridge
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.CustomBalanceEndpoint
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.normalizeUsdToCnyRate
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal enum class BalanceCurrency { CNY, USD, POINTS }

internal enum class BalanceSource {
    DEEPSEEK,
    OPENROUTER,
    SILICONFLOW,
    MOONSHOT,
    /** 中转站 NewAPI / OneAPI 的 /api/user/self。 */
    RELAY_SELF,
    /** 中转站 OpenAI 兼容计费接口（dashboard billing）。 */
    RELAY_BILLING,
    CUSTOM,
    ALLIN,
    VOLCENGINE,
}

internal data class ProviderBalance(
    /** 原币种金额；[isUnlimited] 时无意义。 */
    val amount: Double,
    val currency: BalanceCurrency,
    val source: BalanceSource,
    val fetchedAtMs: Long,
    val isUnlimited: Boolean = false,
) {
    fun amountInCny(usdToCnyRate: Double): Double =
        convertToCny(amount, currency, usdToCnyRate)

    val isPoints: Boolean get() = currency == BalanceCurrency.POINTS
}

internal fun convertToCny(amount: Double, currency: BalanceCurrency, usdToCnyRate: Double): Double =
    when (currency) {
        BalanceCurrency.CNY -> amount
        BalanceCurrency.USD -> amount * normalizeUsdToCnyRate(usdToCnyRate)
        BalanceCurrency.POINTS -> amount
    }

/** ¥ 金额格式：两位小数，千分位；负数保留负号（如欠费）。 */
internal fun formatCny(amountCny: Double): String {
    if (!amountCny.isFinite()) return "¥--"
    val sign = if (amountCny < 0) "-" else ""
    return sign + "¥" + String.format(Locale.US, "%,.2f", kotlin.math.abs(amountCny))
}

internal fun formatOriginalAmount(balance: ProviderBalance): String {
    if (balance.isUnlimited) return "∞"
    if (balance.isPoints) return formatPoints(balance.amount)
    val symbol = when (balance.currency) {
        BalanceCurrency.USD -> "$"
        BalanceCurrency.CNY -> "¥"
        BalanceCurrency.POINTS -> ""
    }
    val sign = if (balance.amount < 0) "-" else ""
    return sign + symbol + String.format(Locale.US, "%,.2f", kotlin.math.abs(balance.amount))
}

internal fun formatRate(rate: Double): String =
    String.format(Locale.US, "%.2f", normalizeUsdToCnyRate(rate))

/** All-in 网关积分格式：积分 xxx分，不显示元（1.5.4 用户定版）。 */
internal fun formatPoints(amount: Double): String {
    if (!amount.isFinite()) return "积分 --分"
    val value = if (amount == kotlin.math.floor(amount)) {
        String.format(Locale.US, "%,.0f", amount)
    } else {
        String.format(Locale.US, "%,.2f", amount).trimEnd('0').trimEnd('.')
    }
    return "积分 ${value}分"
}

/** 是否 All-in 网关供应商（一键导入固定 id，或本机网关端口）。 */
internal fun isAllInGatewayProvider(provider: ProviderSetting): Boolean {
    if (provider.id == "allin-gateway") return true
    val url = provider.baseUrl.trim().toHttpUrlOrNull() ?: return false
    return (url.host == "127.0.0.1" || url.host == "localhost") &&
        url.port in 1024..65535
}

/** 余额查询结果。失败时携带上次成功缓存（可能为空），UI 显示缓存 + 时间或「--」。 */
internal sealed interface BalanceFetchResult {
    data class Success(val balance: ProviderBalance, val fromCache: Boolean = false) : BalanceFetchResult

    /** 官方无余额接口（OpenAI / Anthropic / Gemini 等官方直连或账号登录），只显示 token。 */
    data object UnsupportedOfficial : BalanceFetchResult

    data object NoApiKey : BalanceFetchResult

    data class Failed(
        val cached: ProviderBalance?,
        /** 人话失败原因（超时/无接口等），UI 直接显示，不再一直「查询中」。 */
        val reason: String = "没查到余额，该供应商可能没有余额接口",
    ) : BalanceFetchResult
}

/** 供应商余额适配类型，由来源类型 + baseUrl 主机判定。 */
internal enum class BalanceAdapterKind {
    DEEPSEEK,
    OPENROUTER,
    SILICONFLOW,
    MOONSHOT,
    /** 中转站：依次尝试 NewAPI/OneAPI self 接口与 OpenAI 计费接口。 */
    RELAY,
    CUSTOM,
    /** All-in 网关：管理接口汇总各账号常规积分（1.5.5 真读，此前误走中转站接口读不到）。 */
    ALLIN,
    /** 火山引擎：AK/SK 签名 Billing QueryBalanceAcct（方舟 API Key 查不了账单）。 */
    VOLCENGINE,
    UNSUPPORTED_OFFICIAL,
}

/**
 * 各供应商余额接口的纯解析与 URL 拼装（无 IO，可单测）。
 *
 * 接口一览（均 GET，带已配置 API Key，不打日志）：
 * - DeepSeek：`{root}/user/balance`，CNY
 * - OpenRouter：`{api}/auth/key`（即 /api/v1/auth/key），USD
 * - 硅基流动：`{api}/user/info`（即 /v1/user/info），CNY
 * - Moonshot：`{api}/users/me/balance`（即 /v1/users/me/balance），.cn 为 CNY、.ai 为 USD
 * - 中转站：`{root}/api/user/self`（quota/500000 = USD），失败再试
 *   `{api}/dashboard/billing/subscription` + `{api}/dashboard/billing/usage`
 *   （hard_limit_usd - total_usage/100 = USD）
 * - 自定义：用户填的 URL + JSON 字段路径
 */
internal object ProviderBalanceAdapters {

    /** NewAPI / OneAPI 默认 quota 换算：500000 quota = 1 USD。 */
    const val QUOTA_PER_USD = 500_000.0

    private val OFFICIAL_HOSTS = mapOf(
        ProviderSourceTypes.OPENAI to setOf("api.openai.com"),
        ProviderSourceTypes.ANTHROPIC to setOf("api.anthropic.com"),
        ProviderSourceTypes.GEMINI to setOf(
            "generativelanguage.googleapis.com",
            "aiplatform.googleapis.com",
        ),
        ProviderSourceTypes.XAI to setOf("api.x.ai", "cli-chat-proxy.grok.com"),
        ProviderSourceTypes.BAILIAN to setOf("dashscope.aliyuncs.com"),
        ProviderSourceTypes.MIMO to setOf("api.xiaomimimo.com"),
        ProviderSourceTypes.MINIMAX to setOf("api.minimax.io", "api.minimaxi.com"),
        ProviderSourceTypes.STEPFUN to setOf("api.stepfun.com"),
        ProviderSourceTypes.META_MUSE to setOf("api.meta.ai"),
    )

    fun resolveKind(provider: ProviderSetting, custom: CustomBalanceEndpoint?): BalanceAdapterKind {
        // 用户显式配置的自定义接口优先（兜底任意中转站，也可覆盖已知供应商）。
        if (custom?.isConfigured == true) return BalanceAdapterKind.CUSTOM
        // All-in 网关没有中转站余额接口，积分在管理接口的额度总览里。
        if (isAllInGatewayProvider(provider)) return BalanceAdapterKind.ALLIN
        // 账号登录（ChatGPT / Grok 订阅）无 API Key 余额概念。
        if (ProviderAuthModes.isOAuth(provider.authMode)) {
            return BalanceAdapterKind.UNSUPPORTED_OFFICIAL
        }
        val host = hostOf(provider.baseUrl)
        if (host != null && (host.contains("volces.com") || host.contains("volcengine"))) {
            return BalanceAdapterKind.VOLCENGINE
        }
        return when (ProviderSourceRegistry.resolve(provider)) {
            ProviderSourceTypes.DEEPSEEK ->
                if (host == "api.deepseek.com") BalanceAdapterKind.DEEPSEEK else BalanceAdapterKind.RELAY
            ProviderSourceTypes.OPENROUTER ->
                if (host == "openrouter.ai") BalanceAdapterKind.OPENROUTER else BalanceAdapterKind.RELAY
            ProviderSourceTypes.SILICONFLOW ->
                if (host == "api.siliconflow.cn" || host == "api.siliconflow.com") {
                    BalanceAdapterKind.SILICONFLOW
                } else {
                    BalanceAdapterKind.RELAY
                }
            ProviderSourceTypes.MOONSHOT ->
                if (host == "api.moonshot.cn" || host == "api.moonshot.ai") {
                    BalanceAdapterKind.MOONSHOT
                } else {
                    BalanceAdapterKind.RELAY
                }
            ProviderSourceTypes.OPENAI,
            ProviderSourceTypes.ANTHROPIC,
            ProviderSourceTypes.GEMINI,
            ProviderSourceTypes.XAI,
            ProviderSourceTypes.BAILIAN,
            ProviderSourceTypes.MIMO,
            ProviderSourceTypes.MINIMAX,
            ProviderSourceTypes.STEPFUN,
            ProviderSourceTypes.META_MUSE,
            -> {
                // 官方类型但 baseUrl 指向中转站时按中转站适配；官方直连无余额接口。
                val officialHosts = OFFICIAL_HOSTS[ProviderSourceRegistry.resolve(provider)].orEmpty()
                val isOfficialHost = host != null && (
                    host in officialHosts || officialHosts.any { host.endsWith(".$it") } ||
                        host.endsWith(".maas.aliyuncs.com")
                    )
                // 所有供应商自动获取（1.7.5）：官方直连也依次试通用余额接口，读不到再人话提示。
                BalanceAdapterKind.RELAY
            }
            else -> BalanceAdapterKind.RELAY
        }
    }

    fun hostOf(baseUrl: String): String? =
        baseUrl.trim().toHttpUrlOrNull()?.host?.lowercase()

    /**
     * 站点根：去掉尾部 `/v1`、`/v1beta`、`/api/v1`、`/compatible-mode/v1` 等 API 前缀，
     * 保留中转站可能的子路径前缀（如 https://example.com/proxy/v1 -> https://example.com/proxy）。
     */
    fun siteRoot(baseUrl: String): String {
        var root = baseUrl.trim().trimEnd('/')
        val suffixes = listOf("/compatible-mode/v1", "/api/v1", "/v1beta", "/v1")
        for (suffix in suffixes) {
            if (root.endsWith(suffix, ignoreCase = true)) {
                root = root.dropLast(suffix.length).trimEnd('/')
                break
            }
        }
        return root
    }

    /** OpenAI 兼容 API 基址（以 /v1 结尾）；OpenRouter 保留其 /api/v1。 */
    fun apiBase(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/v1", ignoreCase = true) -> trimmed
            trimmed.endsWith("/v1beta", ignoreCase = true) -> trimmed.dropLast("/v1beta".length) + "/v1"
            else -> "$trimmed/v1"
        }
    }

    fun deepSeekBalanceUrl(baseUrl: String): String = "${siteRoot(baseUrl)}/user/balance"

    fun openRouterKeyUrl(baseUrl: String): String = "${apiBase(baseUrl)}/auth/key"

    fun siliconFlowInfoUrl(baseUrl: String): String = "${apiBase(baseUrl)}/user/info"

    fun moonshotBalanceUrl(baseUrl: String): String = "${apiBase(baseUrl)}/users/me/balance"

    fun relaySelfUrl(baseUrl: String): String = "${siteRoot(baseUrl)}/api/user/self"

    fun relaySubscriptionUrl(baseUrl: String): String =
        "${apiBase(baseUrl)}/dashboard/billing/subscription"

    fun relayUsageUrl(baseUrl: String, startDate: LocalDate? = null, endDate: LocalDate? = null): String {
        val base = "${apiBase(baseUrl)}/dashboard/billing/usage"
        return if (startDate != null && endDate != null) {
            "$base?start_date=$startDate&end_date=$endDate"
        } else {
            base
        }
    }

    /** 自定义 URL：绝对地址原样用；相对路径拼到供应商站点根。 */
    fun customBalanceUrl(baseUrl: String, customUrl: String): String? {
        val trimmed = customUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed.takeIf { it.toHttpUrlOrNull() != null }
        }
        val root = siteRoot(baseUrl)
        if (root.isEmpty()) return null
        return root + "/" + trimmed.trimStart('/')
    }

    // ---------- 纯解析：字段缺失 / 类型不符一律返回 null，不抛异常 ----------

    fun parseDeepSeek(json: JSONObject, fetchedAtMs: Long): ProviderBalance? {
        val infos = json.optJSONArray("balance_infos") ?: return null
        var fallback: ProviderBalance? = null
        for (i in 0 until infos.length()) {
            val item = infos.optJSONObject(i) ?: continue
            val amount = item.optAmount("total_balance") ?: continue
            val currency = when (item.optString("currency").uppercase()) {
                "CNY" -> BalanceCurrency.CNY
                "USD" -> BalanceCurrency.USD
                else -> BalanceCurrency.CNY
            }
            val balance = ProviderBalance(amount, currency, BalanceSource.DEEPSEEK, fetchedAtMs)
            if (currency == BalanceCurrency.CNY) return balance
            if (fallback == null) fallback = balance
        }
        return fallback
    }

    fun parseOpenRouter(json: JSONObject, fetchedAtMs: Long): ProviderBalance? {
        val data = json.optJSONObject("data") ?: return null
        data.optAmount("limit_remaining")?.let { remaining ->
            return ProviderBalance(remaining, BalanceCurrency.USD, BalanceSource.OPENROUTER, fetchedAtMs)
        }
        val limit = data.optAmount("limit")
        val usage = data.optAmount("usage")
        if (limit != null && usage != null) {
            return ProviderBalance(limit - usage, BalanceCurrency.USD, BalanceSource.OPENROUTER, fetchedAtMs)
        }
        // limit 为 null 表示该 Key 不限额。
        if (data.has("limit") && data.isNull("limit")) {
            return ProviderBalance(
                amount = 0.0,
                currency = BalanceCurrency.USD,
                source = BalanceSource.OPENROUTER,
                fetchedAtMs = fetchedAtMs,
                isUnlimited = true,
            )
        }
        return null
    }

    fun parseSiliconFlow(json: JSONObject, fetchedAtMs: Long): ProviderBalance? {
        val data = json.optJSONObject("data") ?: return null
        val amount = data.optAmount("totalBalance")
            ?: data.optAmount("balance")
            ?: data.optAmount("chargeBalance")
            ?: return null
        return ProviderBalance(amount, BalanceCurrency.CNY, BalanceSource.SILICONFLOW, fetchedAtMs)
    }

    fun parseMoonshot(json: JSONObject, fetchedAtMs: Long, host: String?): ProviderBalance? {
        val data = json.optJSONObject("data") ?: return null
        val amount = data.optAmount("available_balance")
            ?: data.optAmount("cash_balance")
            ?: return null
        val currency = if (host == "api.moonshot.ai") BalanceCurrency.USD else BalanceCurrency.CNY
        return ProviderBalance(amount, currency, BalanceSource.MOONSHOT, fetchedAtMs)
    }

    fun parseRelaySelf(json: JSONObject, fetchedAtMs: Long): ProviderBalance? {
        val data = json.optJSONObject("data")
        // 字段兼容：data.quota / quota / data.remain_quota / data.user.quota 等，均为 quota 单位。
        val quota = data?.optAmount("quota")
            ?: json.optAmount("quota")
            ?: data?.optAmount("remain_quota")
            ?: data?.optJSONObject("user")?.optAmount("quota")
            ?: return null
        return ProviderBalance(
            amount = quotaToUsd(quota),
            currency = BalanceCurrency.USD,
            source = BalanceSource.RELAY_SELF,
            fetchedAtMs = fetchedAtMs,
        )
    }

    fun quotaToUsd(quota: Double): Double = quota / QUOTA_PER_USD

    /**
     * OpenAI 计费接口：subscription 的 hard_limit_usd 减 usage 的 total_usage（美分）。
     * [usageJson] 为 null（用量接口失败）时按已用 0 处理，只显示额度上限。
     */
    fun parseRelayBilling(
        subscriptionJson: JSONObject,
        usageJson: JSONObject?,
        fetchedAtMs: Long,
    ): ProviderBalance? {
        val hardLimit = subscriptionJson.optAmount("hard_limit_usd")
            ?: subscriptionJson.optJSONObject("data")?.optAmount("hard_limit_usd")
            ?: return null
        val totalUsageCents = usageJson?.optAmount("total_usage")
            ?: usageJson?.optJSONObject("data")?.optAmount("total_usage")
            ?: 0.0
        return ProviderBalance(
            amount = hardLimit - totalUsageCents / 100.0,
            currency = BalanceCurrency.USD,
            source = BalanceSource.RELAY_BILLING,
            fetchedAtMs = fetchedAtMs,
        )
    }

    fun parseCustom(
        json: JSONObject,
        fieldPath: String,
        currency: BalanceCurrency,
        fetchedAtMs: Long,
    ): ProviderBalance? {
        val value = extractJsonPath(json, fieldPath) ?: return null
        val amount = value.toAmountOrNull() ?: return null
        return ProviderBalance(amount, currency, BalanceSource.CUSTOM, fetchedAtMs)
    }

    /** 额度总览可读供应商（与面板 homeQuotaProviders 同一份名单）。 */
    val ALLIN_READABLE_PROVIDERS = setOf(
        "trae-cn", "doubao-work", "workbuddy", "workbuddy-ai", "raccoon", "loomy",
        "qoder_cn", "catpaw", "codex", "cline", "github-copilot", "minimax-code", "zcode",
    )

    /** /api/config 里启用且可读额度的供应商 id（有启用账号才查）。 */
    fun parseAllInReadableProviders(config: JSONObject): List<String> {
        val providers = config.optJSONArray("providers") ?: return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until providers.length()) {
            val provider = providers.optJSONObject(i) ?: continue
            val id = provider.optString("id")
            if (id !in ALLIN_READABLE_PROVIDERS) continue
            if (!provider.optBoolean("enabled", true)) continue
            val accounts = provider.optJSONArray("accounts") ?: continue
            var hasEnabled = false
            for (j in 0 until accounts.length()) {
                val account = accounts.optJSONObject(j) ?: continue
                if (account.optString("id").isBlank()) continue
                if (!account.optBoolean("enabled", true)) continue
                if (account.optBoolean("off", false)) continue
                if (account.optString("status").equals("off", ignoreCase = true)) continue
                hasEnabled = true
                break
            }
            if (hasEnabled) result += id
        }
        return result
    }

    /**
     * 单供应商 billing 响应汇总常规积分（与面板 homeQuotaCredits 同口径）：
     * allowance.scope=account、unit=credits、非不限额；trae-cn 无 direct 时取
     * 唯一 Credits 窗口；loomy 永久+每日钱包相加。无可汇总账号返回 null。
     */
    fun parseAllInBillingPoints(providerId: String, json: JSONObject): Double? {
        val accounts = json.optJSONArray("accounts") ?: return null
        var total = 0.0
        var known = 0
        for (i in 0 until accounts.length()) {
            val allowance = accounts.optJSONObject(i)?.optJSONObject("allowance") ?: continue
            if (allowance.optString("scope") != "account") continue
            if (allowance.optString("unit") != "credits") continue
            if (allowance.optBoolean("unlimited", false)) continue
            fun read(value: Any?): Double? =
                (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
            val direct = read(allowance.opt("remaining"))
            val windows = allowance.optJSONArray("windows")
            val amount: Double? = when {
                providerId == "trae-cn" && direct == null -> {
                    val totals = mutableListOf<Double>()
                    if (windows != null) {
                        for (j in 0 until windows.length()) {
                            val w = windows.optJSONObject(j) ?: continue
                            if (w.optString("name") == "Credits" && w.optString("unit") == "credits" &&
                                w.optString("scope") != "model" && !w.optBoolean("aside", false)
                            ) {
                                read(w.opt("remaining"))?.let { totals += it }
                            }
                        }
                    }
                    if (totals.size == 1) totals[0] else null
                }
                providerId == "loomy" -> {
                    var daily: Double? = null
                    var hasDaily = false
                    if (windows != null) {
                        for (j in 0 until windows.length()) {
                            val w = windows.optJSONObject(j) ?: continue
                            if (w.optString("name") == "daily" && w.optString("unit") == "credits" &&
                                w.optString("scope") != "model"
                            ) {
                                hasDaily = true
                                daily = read(w.opt("remaining"))
                            }
                        }
                    }
                    when {
                        hasDaily && (direct == null || daily == null) -> null
                        daily != null && direct != null -> direct + daily
                        else -> direct
                    }
                }
                else -> direct
            }
            if (amount != null) {
                total += amount
                known++
            }
        }
        return if (known > 0) total else null
    }

    /** 点分路径提取，数字段为数组下标，如 `data.items.0.remain`。 */
    fun extractJsonPath(root: Any, fieldPath: String): Any? {
        var current: Any? = root
        for (segment in fieldPath.trim().trim('.').split('.')) {
            if (segment.isEmpty()) continue
            current = when (val node = current) {
                is JSONObject -> if (node.has(segment) && !node.isNull(segment)) node.opt(segment) else return null
                is JSONArray -> segment.toIntOrNull()
                    ?.takeIf { it in 0 until node.length() }
                    ?.let { node.opt(it) }
                    ?: return null
                else -> return null
            }
        }
        return current
    }

    private fun JSONObject.optAmount(name: String): Double? {
        if (!has(name) || isNull(name)) return null
        return opt(name).toAmountOrNull()
    }

    private fun Any?.toAmountOrNull(): Double? = when (this) {
        is Number -> toDouble().takeIf { it.isFinite() }
        is String -> trim().replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}

/**
 * 余额请求客户端：复用全局 OkHttp 连接池，单请求 callTimeout 10 秒；
 * 内存缓存防限流（成功结果 45 秒内、强制刷新 5 秒内直接回缓存），失败回上次缓存。
 * API Key 只进请求头，绝不写日志。
 */
internal object ProviderBalanceClient {

    private const val SUCCESS_CACHE_MS = 45_000L
    private const val FORCE_GUARD_MS = 5_000L
    private const val MAX_BODY_BYTES = 256L * 1024L

    private val httpClient: OkHttpClient by lazy {
        AgentHttpClient.client.newBuilder()
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private data class CacheEntry(val balance: ProviderBalance, val storedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    suspend fun fetch(
        provider: ProviderSetting,
        custom: CustomBalanceEndpoint?,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): BalanceFetchResult {
        var kind = ProviderBalanceAdapters.resolveKind(provider, custom)
        if (kind == BalanceAdapterKind.UNSUPPORTED_OFFICIAL) {
            // 手动刷新允许重试一次（2.0.2）：无接口标记的供应商点刷新时
            // 仍按通用接口真查一次；没 Key 的查不了，如实返回。
            if (force && provider.apiKey.isNotBlank()) {
                kind = BalanceAdapterKind.RELAY
            } else {
                return BalanceFetchResult.UnsupportedOfficial
            }
        }
        if (provider.apiKey.isBlank() && kind != BalanceAdapterKind.ALLIN) return BalanceFetchResult.NoApiKey

        val cacheKey = cacheKey(provider, custom)
        cache[cacheKey]?.let { entry ->
            val ageMs = nowMs - entry.storedAtMs
            if (ageMs in 0 until if (force) FORCE_GUARD_MS else SUCCESS_CACHE_MS) {
                return BalanceFetchResult.Success(entry.balance, fromCache = true)
            }
        }

        // 总超时封顶（1.7.6）：中转站要串行试多个接口，火山等无余额接口的
        // 官方站每个都等满会「查询中」几十秒；12 秒查不到就人话报原因。
        var timedOut = false
        var completed = false
        val balance = try {
            withTimeoutOrNull(12_000L) {
                withContext(Dispatchers.IO) { fetchRemote(provider, custom, kind) }
                    .also { completed = true }
            }.also { if (!completed) timedOut = true }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            null
        }
        val tagged = if (balance != null && isAllInGatewayProvider(provider)) {
            balance.copy(currency = BalanceCurrency.POINTS, source = BalanceSource.ALLIN)
        } else {
            balance
        }
        return if (tagged != null) {
            cache[cacheKey] = CacheEntry(tagged, System.currentTimeMillis())
            BalanceFetchResult.Success(tagged)
        } else {
            BalanceFetchResult.Failed(
                cached = cache[cacheKey]?.balance,
                reason = if (kind == BalanceAdapterKind.VOLCENGINE &&
                    custom?.isVolcConfigured != true
                ) {
                    "火山方舟 API Key 查不了账单，请在供应商页填火山 AK/SK（BillingReadOnlyAccess）"
                } else if (timedOut) {
                    "查询超时，该供应商可能没有余额接口，可填自定义余额接口"
                } else {
                    "没查到余额，该供应商可能没有余额接口，可填自定义余额接口"
                },
            )
        }
    }

    private fun cacheKey(provider: ProviderSetting, custom: CustomBalanceEndpoint?): String =
        listOf(
            provider.id,
            provider.baseUrl.trim(),
            provider.apiKey.hashCode().toString(),
            custom?.url.orEmpty(),
            custom?.fieldPath.orEmpty(),
        ).joinToString("|")

    private fun fetchRemote(
        provider: ProviderSetting,
        custom: CustomBalanceEndpoint?,
        kind: BalanceAdapterKind,
    ): ProviderBalance? {
        val fetchedAtMs = System.currentTimeMillis()
        return when (kind) {
            BalanceAdapterKind.DEEPSEEK -> getJson(
                provider,
                ProviderBalanceAdapters.deepSeekBalanceUrl(provider.baseUrl),
            )?.let { ProviderBalanceAdapters.parseDeepSeek(it, fetchedAtMs) }

            BalanceAdapterKind.OPENROUTER -> getJson(
                provider,
                ProviderBalanceAdapters.openRouterKeyUrl(provider.baseUrl),
            )?.let { ProviderBalanceAdapters.parseOpenRouter(it, fetchedAtMs) }

            BalanceAdapterKind.SILICONFLOW -> getJson(
                provider,
                ProviderBalanceAdapters.siliconFlowInfoUrl(provider.baseUrl),
            )?.let { ProviderBalanceAdapters.parseSiliconFlow(it, fetchedAtMs) }

            BalanceAdapterKind.MOONSHOT -> getJson(
                provider,
                ProviderBalanceAdapters.moonshotBalanceUrl(provider.baseUrl),
            )?.let {
                ProviderBalanceAdapters.parseMoonshot(
                    it,
                    fetchedAtMs,
                    ProviderBalanceAdapters.hostOf(provider.baseUrl),
                )
            }

            BalanceAdapterKind.CUSTOM -> {
                val endpoint = custom?.normalized() ?: return null
                val url = ProviderBalanceAdapters.customBalanceUrl(provider.baseUrl, endpoint.url)
                    ?: return null
                val currency = if (endpoint.currency == CustomBalanceEndpoint.CURRENCY_CNY) {
                    BalanceCurrency.CNY
                } else {
                    BalanceCurrency.USD
                }
                getJson(provider, url)?.let {
                    ProviderBalanceAdapters.parseCustom(it, endpoint.fieldPath, currency, fetchedAtMs)
                }
            }

            BalanceAdapterKind.ALLIN -> fetchAllInPoints(provider, fetchedAtMs)

            BalanceAdapterKind.RELAY -> fetchRelay(provider, fetchedAtMs)

            BalanceAdapterKind.VOLCENGINE -> fetchVolcBalance(custom, fetchedAtMs)

            BalanceAdapterKind.UNSUPPORTED_OFFICIAL -> null
        }
    }

    /** 中转站依次尝试：NewAPI/OneAPI self 接口 -> OpenAI 计费接口。 */
    private fun fetchRelay(provider: ProviderSetting, fetchedAtMs: Long): ProviderBalance? {
        getJson(provider, ProviderBalanceAdapters.relaySelfUrl(provider.baseUrl))
            ?.let { ProviderBalanceAdapters.parseRelaySelf(it, fetchedAtMs) }
            ?.let { return it }

        val subscription = getJson(
            provider,
            ProviderBalanceAdapters.relaySubscriptionUrl(provider.baseUrl),
        ) ?: return null
        // 用量接口先不带日期（多数中转站返回累计用量）；失败再带本月范围重试。
        val usage = getJson(provider, ProviderBalanceAdapters.relayUsageUrl(provider.baseUrl))
            ?: run {
                val today = LocalDate.now()
                getJson(
                    provider,
                    ProviderBalanceAdapters.relayUsageUrl(
                        provider.baseUrl,
                        startDate = today.withDayOfMonth(1),
                        endDate = today.plusDays(1),
                    ),
                )
            }
        return ProviderBalanceAdapters.parseRelayBilling(subscription, usage, fetchedAtMs)
    }

    /**
     * All-in 积分真读（1.5.5）：管理凭证调 /api/config 列可读供应商，
     * 再并行调 /api/providers/billing 汇总常规积分（面板额度总览同口径）。
     * 网关未启动/凭证不可用/无可汇总账号一律 null，胶囊显示 -- 不编造。
     */
    private fun fetchAllInPoints(provider: ProviderSetting, fetchedAtMs: Long): ProviderBalance? {
        val credential = AllInHostBridge.managementCredential()
        if (credential.isBlank()) return null
        val root = ProviderBalanceAdapters.siteRoot(provider.baseUrl)
        if (root.isEmpty()) return null
        val headers = mapOf("x-all-in-management" to credential)
        val config = getJson(provider, "$root/api/config", headers) ?: return null
        val providerIds = ProviderBalanceAdapters.parseAllInReadableProviders(config)
        if (providerIds.isEmpty()) return null
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = providerIds.map { id ->
                pool.submit<Double?> {
                    getJson(provider, "$root/api/providers/billing?provider=$id", headers)
                        ?.let { ProviderBalanceAdapters.parseAllInBillingPoints(id, it) }
                }
            }
            var total = 0.0
            var known = 0
            futures.forEach { future ->
                val amount = runCatching {
                    future.get(12, java.util.concurrent.TimeUnit.SECONDS)
                }.getOrNull()
                if (amount != null) {
                    total += amount
                    known++
                }
            }
            if (known == 0) return null
            return ProviderBalance(total, BalanceCurrency.POINTS, BalanceSource.ALLIN, fetchedAtMs)
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * 火山引擎账户余额真查（1.7.7）：Billing OpenAPI QueryBalanceAcct，
     * AK/SK HMAC-SHA256 签名（service=billing, region=cn-north-1）。
     * 方舟推理 API Key 无账单权限，必须用户填 AK/SK；没填返回 null 由上层人话提示。
     */
    private fun fetchVolcBalance(
        custom: CustomBalanceEndpoint?,
        fetchedAtMs: Long,
    ): ProviderBalance? {
        val endpoint = custom?.normalized() ?: return null
        if (!endpoint.isVolcConfigured) return null
        val ak = endpoint.volcAccessKey
        val sk = endpoint.volcSecretKey
        val now = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
        val xDate = now.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
        val shortDate = now.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"))
        val region = "cn-north-1"
        val service = "billing"
        val query = "Action=QueryBalanceAcct&Version=2022-01-01"
        fun sha256Hex(text: String): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        fun hmac(key: ByteArray, text: String): ByteArray =
            javax.crypto.Mac.getInstance("HmacSHA256").apply {
                init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
            }.doFinal(text.toByteArray(Charsets.UTF_8))
        val canonicalRequest = listOf(
            "GET", "/", query,
            "host:billing.volcengineapi.com\nx-date:$xDate\n",
            "host;x-date", sha256Hex(""),
        ).joinToString("\n")
        val scope = "$shortDate/$region/$service/request"
        val stringToSign = listOf(
            "HMAC-SHA256", xDate, scope, sha256Hex(canonicalRequest),
        ).joinToString("\n")
        var signingKey = hmac(sk.toByteArray(Charsets.UTF_8), shortDate)
        signingKey = hmac(signingKey, region)
        signingKey = hmac(signingKey, service)
        signingKey = hmac(signingKey, "request")
        val signature = hmac(signingKey, stringToSign)
            .joinToString("") { "%02x".format(it) }
        val request = Request.Builder()
            .url("https://billing.volcengineapi.com/?$query")
            .get()
            .header("X-Date", xDate)
            .header(
                "Authorization",
                "HMAC-SHA256 Credential=$ak/$scope, SignedHeaders=host;x-date, " +
                    "Signature=$signature",
            )
            .header("Accept", "application/json")
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val json = JSONObject(response.peekBody(MAX_BODY_BYTES).string())
                val result = json.optJSONObject("Result") ?: return null
                val available = result.optString("AvailableBalance").toDoubleOrNull()
                    ?: result.optDouble("AvailableBalance", Double.NaN)
                        .takeIf { it.isFinite() }
                    ?: return null
                ProviderBalance(available, BalanceCurrency.CNY, BalanceSource.VOLCENGINE, fetchedAtMs)
            }
        }.getOrNull()
    }

    /** GET JSON；非 2xx / 非 JSON / 超限一律返回 null。请求头含密钥，不记录任何日志。 */
    private fun getJson(
        provider: ProviderSetting,
        url: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject? {
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val builder = Request.Builder()
            .url(httpUrl)
            .get()
            .header("Authorization", "Bearer ${provider.apiKey.trim()}")
            .header("Accept", "application/json")
        when (provider) {
            is AnthropicProviderSetting -> {
                builder.header("x-api-key", provider.apiKey.trim())
                builder.header("anthropic-version", provider.anthropicVersion)
            }
            is GeminiProviderSetting -> builder.header("x-goog-api-key", provider.apiKey.trim())
            else -> Unit
        }
        extraHeaders.forEach { (name, value) -> builder.header(name, value) }
        // 供应商自定义头（如中转站要求的 New-Api-User）仅在同主机时透传，避免跨主机泄漏。
        if (httpUrl.host.equals(ProviderBalanceAdapters.hostOf(provider.baseUrl), ignoreCase = true)) {
            provider.customHeaders.forEach { header ->
                val name = header.name.trim()
                if (name.isNotEmpty() && !name.equals("Authorization", ignoreCase = true)) {
                    runCatching { builder.header(name, header.value) }
                }
            }
        }
        return runCatching {
            httpClient.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.peekBody(MAX_BODY_BYTES).string()
                JSONObject(body)
            }
        }.getOrNull()
    }
}
