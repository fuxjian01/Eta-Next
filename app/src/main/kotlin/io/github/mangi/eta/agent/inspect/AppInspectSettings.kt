package io.github.mangi.eta.agent.inspect

import io.github.mangi.eta.config.Prefs
import org.json.JSONArray

/**
 * app_inspect 设置的唯一读写口：设置页写入、工具执行与目录投影读取同一份。
 * 默认全保守：功能关、默认档、FLAG_SECURE 拦截、敏感字段过滤开、无豁免包。
 */
internal object AppInspectSettings {

    data class State(
        val enabled: Boolean = false,
        val advanced: Boolean = false,
        val allowSecureWindow: Boolean = false,
        val redactSensitive: Boolean = true,
        val blockedPackages: Set<String> = emptySet(),
        val allowedPackages: Set<String> = emptySet(),
    ) {
        /** 安全窗放行与敏感过滤放宽只在高级档生效，默认档恒拦截/恒过滤。 */
        val effectiveAllowSecure: Boolean get() = advanced && allowSecureWindow
        val effectiveRedact: Boolean get() = !advanced || redactSensitive
    }

    fun read(): State = State(
        enabled = Prefs.isEnabled(Prefs.Keys.AGENT_APP_INSPECT_ENABLED),
        advanced = Prefs.isEnabled(Prefs.Keys.AGENT_APP_INSPECT_ADVANCED),
        allowSecureWindow = Prefs.isEnabled(Prefs.Keys.AGENT_APP_INSPECT_ALLOW_SECURE),
        redactSensitive = Prefs.isEnabled(Prefs.Keys.AGENT_APP_INSPECT_REDACT),
        blockedPackages = readPackages(Prefs.Keys.AGENT_APP_INSPECT_BLOCKED_PACKAGES),
        allowedPackages = readPackages(Prefs.Keys.AGENT_APP_INSPECT_ALLOWED_PACKAGES),
    )

    fun writeBoolean(key: String, value: Boolean): Boolean {
        val prefs = Prefs.localAgentPreferences() ?: return false
        return prefs.edit().putBoolean(key, value).commit()
    }

    fun writePackages(key: String, packages: Collection<String>): Boolean {
        val prefs = Prefs.localAgentPreferences() ?: return false
        val cleaned = packages.map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
        return prefs.edit()
            .putString(key, JSONArray(cleaned).toString())
            .commit()
    }

    private fun readPackages(key: String): Set<String> {
        val raw = Prefs.localAgentPreferences()?.getString(key, null).orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            buildSet {
                for (index in 0 until array.length()) {
                    array.optString(index).trim().lowercase()
                        .takeIf(String::isNotEmpty)?.let(::add)
                }
            }
        }.getOrDefault(emptySet())
    }

    /**
     * 包级准入：自定义禁止名单恒拒绝；内置黑名单仅在高级档且包名在豁免名单时放行；
     * Next 自身恒拒绝（豁免也不行）。返回拒绝原因，null 为放行。
     */
    fun denialReason(state: State, packageName: String, ownPackage: String): String? {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return null
        if (pkg in state.blockedPackages) return "该应用在自定义禁止透视名单中"
        if (pkg == ownPackage.lowercase()) {
            return AppInspectPolicy.blacklistReason(pkg, ownPackage)
                ?: "Next 自身不透视"
        }
        if (state.advanced && pkg in state.allowedPackages) return null
        // 黑名单取 Next 原有规则与更严包单的并集（2.1.9 换 artseek 引擎后不变）。
        return AppInspectPolicy.blacklistReason(pkg, ownPackage)
            ?: if (AppInspectPolicy.isPackageBlocked(pkg, state.toConfig(), ownPackage)) {
                "该应用在金融/支付/密码管理器黑名单中"
            } else {
                null
            }
    }
}

/** 透视档位：标准档 view_tree/extract_list，高级档加对象图下钻。 */
internal enum class AppInspectTier(val wireValue: String) {
    STANDARD("standard"),
    ADVANCED("advanced"),
}

/**
 * 透视配置视图：由 Next 现有设置键投影，不新增持久化键。
 * Next 设置页开启高级档前已弹风险确认，故 advanced 即视为风险已接受；
 * 脱敏默认开（Prefs 默认 true），标准档恒脱敏、恒拦截 FLAG_SECURE。
 */
internal data class AppInspectConfig(
    val enabled: Boolean = false,
    val tier: AppInspectTier = AppInspectTier.STANDARD,
    val advancedRiskAccepted: Boolean = false,
    val allowSecureWindow: Boolean = false,
    val redactSensitiveFields: Boolean = true,
    val customBlockedPackages: Set<String> = emptySet(),
    val customAllowedPackages: Set<String> = emptySet(),
) {
    val effectiveTier: AppInspectTier
        get() = if (tier == AppInspectTier.ADVANCED && advancedRiskAccepted) {
            AppInspectTier.ADVANCED
        } else {
            AppInspectTier.STANDARD
        }

    val effectiveAllowSecureWindow: Boolean
        get() = effectiveTier == AppInspectTier.ADVANCED && allowSecureWindow

    val effectiveRedactSensitiveFields: Boolean
        get() = if (effectiveTier == AppInspectTier.STANDARD) true else redactSensitiveFields
}

internal fun AppInspectSettings.State.toConfig(): AppInspectConfig = AppInspectConfig(
    enabled = enabled,
    tier = if (advanced) AppInspectTier.ADVANCED else AppInspectTier.STANDARD,
    advancedRiskAccepted = advanced,
    allowSecureWindow = allowSecureWindow,
    redactSensitiveFields = redactSensitive,
    customBlockedPackages = blockedPackages,
    customAllowedPackages = allowedPackages,
)
