package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/** 余额悬浮胶囊刷新间隔。手动 = 仅首次进入 / 切供应商 / 点刷新按钮时请求。 */
@Serializable
enum class BalanceRefreshInterval(val persistedValue: String, val intervalMs: Long) {
    MANUAL("manual", 0L),
    MIN_1("1m", 60_000L),
    MIN_5("5m", 300_000L);

    companion object {
        fun fromPersistedValue(value: String?): BalanceRefreshInterval =
            entries.firstOrNull { it.persistedValue == value } ?: MIN_5
    }
}

/** 胶囊显示内容：仅余额 / 仅 token / 两者。 */
@Serializable
enum class BalanceDisplayContent(val persistedValue: String) {
    BALANCE("balance"),
    TOKEN("token"),
    BOTH("both");

    val showsBalance: Boolean get() = this != TOKEN
    val showsToken: Boolean get() = this != BALANCE

    companion object {
        fun fromPersistedValue(value: String?): BalanceDisplayContent =
            entries.firstOrNull { it.persistedValue == value } ?: BOTH
    }
}

/**
 * 某个供应商的自定义余额接口（通用兜底，适配任意中转站）。
 *
 * [url] 可为绝对 http(s) 地址，或以 `/` 开头的相对路径（拼到供应商站点根目录）；
 * [fieldPath] 为 JSON 字段路径，如 `data.balance`、`data.items.0.remain`（数字段为数组下标）；
 * [currency] 为该字段的原币种，仅支持 USD / CNY，美元按设置汇率换算人民币。
 * 请求统一带供应商已配置 API Key 的 Authorization 头，不支持把密钥写进 URL。
 */
@Serializable
data class CustomBalanceEndpoint(
    val url: String = "",
    val fieldPath: String = "",
    val currency: String = CURRENCY_USD,
    /** 火山引擎账户 AK/SK（方舟 API Key 查不了账单，须 AK/SK 签名 QueryBalanceAcct）。 */
    val volcAccessKey: String = "",
    val volcSecretKey: String = "",
) {
    val isConfigured: Boolean get() = url.isNotBlank() && fieldPath.isNotBlank()
    val isVolcConfigured: Boolean get() = volcAccessKey.isNotBlank() && volcSecretKey.isNotBlank()

    fun normalized(): CustomBalanceEndpoint = copy(
        url = url.trim(),
        fieldPath = fieldPath.trim().trim('.'),
        currency = if (currency.trim().uppercase() == CURRENCY_CNY) CURRENCY_CNY else CURRENCY_USD,
        volcAccessKey = volcAccessKey.trim(),
        volcSecretKey = volcSecretKey.trim(),
    )

    companion object {
        const val CURRENCY_USD = "USD"
        const val CURRENCY_CNY = "CNY"
    }
}

/**
 * 余额悬浮胶囊设置。存 SettingsDataStore 的独立 JSON 键，不改 Room 结构；
 * 自定义余额接口按供应商 id 存 [customEndpoints]，避免给供应商表加列做迁移。
 */
@Serializable
data class BalanceCapsuleSettings(
    val enabled: Boolean = true,
    val refreshInterval: BalanceRefreshInterval = BalanceRefreshInterval.MIN_5,
    val displayContent: BalanceDisplayContent = BalanceDisplayContent.BOTH,
    /** 美元兑人民币汇率，用户可改，不联网拉取。 */
    val usdToCnyRate: Double = DEFAULT_USD_TO_CNY_RATE,
    /** 胶囊在聊天页内的位置（可移动范围内的比例 0..1），默认右上。 */
    val positionXFraction: Float = 1f,
    val positionYFraction: Float = 0.08f,
    // ---- 外观（设置页母项内调节，胶囊渲染共用同一配置） ----
    /** 胶囊整体缩放倍率，1 = 默认大小。范围 [SIZE_SCALE_MIN]..[SIZE_SCALE_MAX]。 */
    val sizeScale: Float = 1f,
    /** 胶囊底色 ARGB（0xAARRGGBB）；0 = 跟随主题（surfaceElevated）。 */
    val backgroundColorArgb: Long = 0L,
    /** 胶囊整体不透明度 0.4..1，默认 0.97 与原渲染一致。 */
    val opacity: Float = DEFAULT_OPACITY,
    /** 是否显示投影。 */
    val shadowEnabled: Boolean = true,
    /** 投影强度，0..32，默认 6 = Token 用量面板同款阴影（GlassShadows.Regular）原样。 */
    val shadowElevationDp: Float = DEFAULT_SHADOW_ELEVATION_DP,
    val customEndpoints: Map<String, CustomBalanceEndpoint> = emptyMap(),
) {
    fun customEndpointFor(providerId: String): CustomBalanceEndpoint? =
        customEndpoints[providerId]?.normalized()?.takeIf { it.isConfigured || it.isVolcConfigured }

    fun normalized(): BalanceCapsuleSettings = copy(
        usdToCnyRate = normalizeUsdToCnyRate(usdToCnyRate),
        positionXFraction = positionXFraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
        positionYFraction = positionYFraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.08f,
        sizeScale = sizeScale.takeIf { it.isFinite() }?.coerceIn(SIZE_SCALE_MIN, SIZE_SCALE_MAX) ?: 1f,
        backgroundColorArgb = backgroundColorArgb and 0xFFFFFFFFL,
        opacity = opacity.takeIf { it.isFinite() }?.coerceIn(OPACITY_MIN, 1f) ?: DEFAULT_OPACITY,
        shadowElevationDp = shadowElevationDp.takeIf { it.isFinite() }
            ?.coerceIn(0f, SHADOW_ELEVATION_MAX_DP) ?: DEFAULT_SHADOW_ELEVATION_DP,
        customEndpoints = customEndpoints
            .mapValues { it.value.normalized() }
            .filterValues { it.url.isNotBlank() || it.fieldPath.isNotBlank() || it.isVolcConfigured },
    )

    companion object {
        const val DEFAULT_USD_TO_CNY_RATE = 7.20
        const val SIZE_SCALE_MIN = 0.8f
        const val SIZE_SCALE_MAX = 1.4f
        const val OPACITY_MIN = 0.4f
        const val DEFAULT_OPACITY = 0.97f
        const val SHADOW_ELEVATION_MAX_DP = 32f
        const val DEFAULT_SHADOW_ELEVATION_DP = 6f

        /** backgroundColorArgb 的「跟随主题」哨兵值。 */
        const val COLOR_FOLLOW_THEME = 0L
    }
}

internal fun normalizeUsdToCnyRate(value: Double): Double =
    if (value.isFinite() && value > 0.0) value.coerceIn(0.01, 100.0)
    else BalanceCapsuleSettings.DEFAULT_USD_TO_CNY_RATE
