package io.github.mangi.eta.agent.inspect

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * app_inspect 的安全策略（纯逻辑，可单测）。
 *
 * 透视是只读能力，但读到的可能是别的 App 的界面文本与堆对象，
 * 因此三道闸都在执行层强制，不靠提示词自觉：
 * 1. 金融 / 密码管理器 / 身份验证器黑名单：整包拒绝，连 View 树都不读。
 * 2. FLAG_SECURE 窗口拦截：目标窗口带安全标记时不返回任何文本内容。
 * 3. 敏感过滤：密码框、验证码、银行卡、身份证、令牌类文本一律脱敏后再出工具。
 */
internal object AppInspectPolicy {

    // ---- 更严黑名单包单与末道脱敏（2.1.8 移植自 eta-flat 4.7.0
    // AppInspectPolicy，GPL-3.0；2.1.9 引擎换回 artseek 后保留，准入取
    // 与 Next 原有黑名单的并集，Next 自身恒拒绝，脱敏口径不变）。

    val DEFAULT_SENSITIVE_PACKAGES: Set<String> = setOf(
        "com.eg.android.alipaygphone",
        "com.icbc",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.chinamworld.bocmbci",
        "cmb.pb",
        "com.bankcomm.bankcomm",
        "com.unionpay",
        "com.pingan.paces.ccms",
        "com.cib.cibmb",
        "com.spdb.mobilebank.per",
        "com.x8bit.bitwarden",
        "com.bitwarden.authenticator",
        "com.agilebits.onepassword",
        "com.onepassword.android",
        "keepass2android.keepass2android",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.duosecurity.duomobile",
        "com.android.keychain",
        "com.android.settings.password",
        "com.android.systemui.keyguard",
    )

    private val SENSITIVE_PACKAGE_PREFIXES = listOf(
        "com.icbc.", "com.cmb.", "com.unionpay.", "com.paypal.", "com.binance.", "com.okinc.",
    )

    private val PASSWORD_FIELD_KEYS = setOf(
        "password", "passwd", "pwd", "pin_code", "pincode", "passcode", "passphrase",
    )

    private val SENSITIVE_FIELD_FRAGMENTS = listOf(
        "password", "passwd", "pwd", "token", "access_token", "refresh_token",
        "cookie", "secret", "authorization", "auth_header", "session_id",
        "sessionid", "private_key", "credential", "access_key", "secret_key",
        "api_key", "apikey", "id_card", "bank_card", "cvv", "pin_code",
    )

    fun isPackageBlocked(
        packageName: String?,
        config: AppInspectConfig,
        ownPackage: String = "",
    ): Boolean {
        val normalized = packageName?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        if (ownPackage.isNotEmpty() && normalized == ownPackage.lowercase()) return true
        if (config.customBlockedPackages.any { it.lowercase() == normalized }) return true
        val inDefault = normalized in DEFAULT_SENSITIVE_PACKAGES ||
            SENSITIVE_PACKAGE_PREFIXES.any { normalized.startsWith(it) } ||
            blacklistReason(normalized, ownPackage) != null
        if (!inDefault) return false
        if (config.effectiveTier == AppInspectTier.ADVANCED &&
            config.customAllowedPackages.any { it.lowercase() == normalized }
        ) {
            return false
        }
        return true
    }

    /**
     * 出工具前最后一道脱敏：密码键恒掩；脱敏开时敏感键整值掩，
     * 其余字符串再过 Next 原有 [maskText]（卡号/身份证/手机号/令牌形态）。
     * URL/类名/引用/包名键不做形态掩，避免误伤列表链接与 target_ref。
     */
    fun redactJson(root: JSONObject, redactSensitiveFields: Boolean): JSONObject {
        val copy = JSONObject(root.toString())
        redactObjectInPlace(copy, redactSensitiveFields)
        return copy
    }

    private fun redactObjectInPlace(obj: JSONObject, redactSensitiveFields: Boolean) {
        val keys = obj.keys().asSequence().toList()
        for (key in keys) {
            val lower = key.lowercase(Locale.ROOT)
            val value = obj.opt(key)
            if (isAlwaysPasswordKey(lower)) {
                // 只掩字符串值：自写引擎节点带 "password": Boolean 标记，
                // 不能把布尔标记也掩成字符串（消费方按布尔解析）。
                if (value is String) {
                    obj.put(key, "[REDACTED_PASSWORD]")
                }
                continue
            }
            if (redactSensitiveFields && isSensitiveKey(lower)) {
                if (value != null && value != JSONObject.NULL) {
                    obj.put(key, "[REDACTED]")
                }
                continue
            }
            when (value) {
                is JSONObject -> redactObjectInPlace(value, redactSensitiveFields)
                is JSONArray -> redactArrayInPlace(value, redactSensitiveFields)
                is String -> if (redactSensitiveFields && lower !in MASK_EXEMPT_KEYS &&
                    !lower.endsWith("_class") && lower != "class" && lower != "_class"
                ) {
                    val masked = maskText(value, isSensitiveName(lower))
                    if (masked != value) obj.put(key, masked)
                }
            }
        }
    }

    private fun redactArrayInPlace(arr: JSONArray, redactSensitiveFields: Boolean) {
        for (i in 0 until arr.length()) {
            when (val elem = arr.opt(i)) {
                is JSONObject -> redactObjectInPlace(elem, redactSensitiveFields)
                is JSONArray -> redactArrayInPlace(elem, redactSensitiveFields)
                is String -> if (redactSensitiveFields) {
                    val masked = maskText(elem)
                    if (masked != elem) arr.put(i, masked)
                }
            }
        }
    }

    private val MASK_EXEMPT_KEYS = setOf(
        "url", "image_url", "cover", "cover_url", "avatar", "pic", "pic_url",
        "ref", "_ref", "target_ref", "adapter_ref", "view_ref", "data_list_ref",
        "package_name", "class_query", "backend", "tier", "code",
        "engine", "source", "secure_status",
    )

    private fun isAlwaysPasswordKey(lowerKey: String): Boolean =
        lowerKey in PASSWORD_FIELD_KEYS || lowerKey.endsWith("_password")

    private fun isSensitiveKey(lowerKey: String): Boolean {
        if (lowerKey in MASK_EXEMPT_KEYS) return false
        return SENSITIVE_FIELD_FRAGMENTS.any { lowerKey.contains(it) }
    }

    /** 黑名单命中原因；null 表示放行。ownPackage 为 Next 自身（堆里有供应商密钥，整包拒绝）。 */
    fun blacklistReason(packageName: String, ownPackage: String): String? {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return null
        if (pkg == ownPackage.lowercase()) return "不能透视 Next 自身（进程内含供应商密钥与会话数据）"
        if (pkg in BLOCKED_PACKAGES) return "金融、支付、密码管理器与身份验证器应用不透视"
        val segments = pkg.split('.')
        if (segments.any { it in BLOCKED_SEGMENTS }) {
            return "金融、支付、密码管理器与身份验证器应用不透视"
        }
        if (BLOCKED_SUBSTRINGS.any { it in pkg }) {
            return "金融、支付、密码管理器与身份验证器应用不透视"
        }
        return null
    }

    private val BLOCKED_SEGMENTS = setOf(
        "bank", "banking", "wallet", "password", "passwd", "keepass",
        "authenticator", "onepassword", "bitwarden", "lastpass", "dashlane",
        "nordpass", "enpass", "authy", "paypal", "venmo", "coinbase",
        "binance", "robinhood", "unionpay", "alipay",
    )

    private val BLOCKED_SUBSTRINGS = listOf(
        "keepass", "passwordmanager", "pwdmanager", "mobilebank", "ebank",
        "netbank", "bankcard", "creditcard",
    )

    /** 常见金融 / 支付 / 密码管理器包名（段匹配覆盖不到的品牌包）。 */
    private val BLOCKED_PACKAGES = setOf(
        // 支付与金融（国内）
        "com.eg.android.alipaygphone", // 支付宝
        "com.unionpay", // 云闪付
        "com.icbc", "com.icbcim", // 工商银行
        "com.chinamworld.main", // 建设银行
        "com.ccb.longjiLife", "com.ccb.ccbnetpay",
        "com.cmbchina.ccd.pluto.cmbActivity", "cmb.pb", // 招商银行
        "com.bankcomm.Bankcomm", "com.bankcomm.maidanba", // 交通银行
        "com.android.bankabc", "com.abchina.ebank", // 农业银行
        "com.psbc.mobilebank", "com.yitong.mbank.psbc", // 邮储银行
        "com.spdb.mobilebank", // 浦发银行
        "com.cib.cibmb", // 兴业银行
        "com.cebbank.mobile.cemb", // 光大银行
        "cn.com.cmbc.newmbank", // 民生银行
        "com.hxb.mobilebank", // 华夏银行
        "com.pingan.paces.ccms", "com.pingan.bank", // 平安银行
        "com.sdb.mobilebank", // 平安口袋银行旧包
        "com.citiccard.mobilebank", "com.ecitic.bank.mobile", // 中信银行
        "com.webank.wemoney", // 微众银行
        "com.mybank.android.phone", // 网商银行
        "com.jd.jrapp", "com.jingdong.app.mall", // 京东金融/京东（含支付）
        "com.suning.mobile.ebuy", // 苏宁易购（含支付）
        "com.tencent.wepay", "com.tencent.wxpay",
        "com.xiaomi.jr", "com.miui.tsmclient", // 小米金融/钱包
        "com.huawei.wallet", "com.huawei.android.hwmywallet",
        "com.samsung.android.spay", "com.samsung.android.spayfw",
        "com.google.android.apps.walletnfcrel", // Google Wallet
        "com.paypal.android.p2pmobile",
        "com.venmo", "com.squareup.cash", "com.zellepay.zelle",
        "com.coinbase.android", "com.binance.dev", "com.okinc.okex.gp",
        "com.robinhood.android", "com.etrade.mobilepro.activity",
        "com.fidelity.android", "com.schwab.mobile",
        // 密码管理器与身份验证器
        "com.agilebits.onepassword",
        "com.lastpass.lpandroid",
        "com.x8bit.bitwarden",
        "com.dashlane",
        "com.nordpass.android.app",
        "com.enpass.app",
        "keepass2android.keepass2android",
        "org.keepassxc.keepassxc",
        "com.kunzisoft.keepass.free",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.microsoft.identity.client",
        "org.fedorahosted.freeotp",
        "com.beemdevelopment.aegis",
        "com.twofasapp",
        "com.proton.pass", "me.proton.android.vpn",
        "com.google.android.apps.walletnfcrel",
    ).map { it.lowercase() }.toSet()

    // ---- 敏感文本过滤 ----

    /** 字段名 / viewId / hint 是否指向凭据类内容。 */
    fun isSensitiveName(name: String): Boolean {
        val n = name.lowercase()
        return SENSITIVE_NAME_TOKENS.any { it in n }
    }

    private val SENSITIVE_NAME_TOKENS = listOf(
        "password", "passwd", "pwd", "pin", "otp", "totp", "captcha",
        "verifycode", "verification", "smscode", "token", "secret",
        "apikey", "api_key", "credential", "authcode", "cvv", "cvc",
        "cardnumber", "card_number", "bankcard", "idcard", "id_card",
        "密码", "验证码", "口令", "银行卡", "身份证", "支付密码", "交易密码",
    )

    /**
     * 对一段界面 / 字段文本脱敏：整段是凭据形态时全掩，
     * 混在句子里的卡号、身份证、手机号、令牌只掩命中片段。
     */
    fun maskText(raw: String, sensitiveContext: Boolean = false): String {
        if (raw.isEmpty()) return raw
        if (sensitiveContext) return MASK
        var text = raw
        text = ID_CARD.replace(text, MASK)
        text = BANK_CARD.replace(text) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length in 13..19) "**** **** **** ${digits.takeLast(4)}" else m.value
        }
        text = PHONE.replace(text) { m -> "${m.value.take(3)}****${m.value.takeLast(4)}" }
        text = TOKEN_LIKE.replace(text, MASK)
        text = EMAIL.replace(text) { m ->
            val local = m.value.substringBefore('@')
            val head = local.take(1)
            "$head***@${m.value.substringAfter('@')}"
        }
        return text
    }

    const val MASK = "••••••"

    // 18 位身份证（末位可为 X），先于银行卡匹配避免被拆开。
    private val ID_CARD = Regex("""(?<!\d)\d{17}[\dXx](?!\d)""")
    // 13–19 位连续数字或空格/横线分组的卡号形态。
    private val BANK_CARD = Regex("""(?<!\d)(?:\d[ -]?){12,18}\d(?!\d)""")
    private val PHONE = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    // sk- 风格密钥、Bearer 令牌、长十六进制 / base64 串。
    private val TOKEN_LIKE = Regex(
        """(?i)(?:sk-[A-Za-z0-9_-]{16,}|bearer\s+[A-Za-z0-9._-]{16,}""" +
            """|[A-Fa-f0-9]{40,}|[A-Za-z0-9+/]{48,}={0,2})""",
    )
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    // ---- FLAG_SECURE 解析 ----

    enum class SecureStatus { SECURE, NOT_SECURE, UNKNOWN }

    /**
     * 从 `dumpsys window windows`（可已 grep 过滤）里判断目标包窗口是否带 FLAG_SECURE。
     * 只认目标包自己的窗口块；找不到目标窗口返回 UNKNOWN，调用方按「文本全掩」降级，
     * 绝不把未知当安全。
     */
    fun secureStatus(dumpsysOutput: String, packageName: String, displayId: Int? = null): SecureStatus {
        var inTargetWindow = false
        var targetDisplayMatches = displayId == null
        var sawTargetWindow = false
        var sawSecure = false
        var anySecureWindow = false

        fun flushWindow() {
            if (inTargetWindow && targetDisplayMatches) {
                sawTargetWindow = true
                if (sawSecure) anySecureWindow = true
            }
            inTargetWindow = false
            targetDisplayMatches = displayId == null
            sawSecure = false
        }

        for (rawLine in dumpsysOutput.lineSequence()) {
            val line = rawLine.trim()
            val header = WINDOW_HEADER.find(line)
            if (header != null) {
                flushWindow()
                val title = header.groupValues[1].trim()
                val pkg = title.substringBefore('/').takeIf { '/' in title }.orEmpty()
                inTargetWindow = pkg == packageName
                continue
            }
            if (!inTargetWindow) continue
            DISPLAY_ID.find(line)?.let {
                if (displayId != null) {
                    targetDisplayMatches = it.groupValues[1].toIntOrNull() == displayId
                }
            }
            if ("FLAG_SECURE" in line || SECURE_FLAG_VALUE.containsMatchIn(line)) {
                sawSecure = true
            }
        }
        flushWindow()
        return when {
            // 任一目标窗口带安全标记即拦截：宁可多拦，不漏放。
            anySecureWindow -> SecureStatus.SECURE
            sawTargetWindow -> SecureStatus.NOT_SECURE
            else -> SecureStatus.UNKNOWN
        }
    }

    private val WINDOW_HEADER = Regex("""Window #\d+ Window\{[0-9a-fA-F]+ u\d+ ([^}]+)\}:""")
    private val DISPLAY_ID = Regex("""mDisplayId=(\d+)""")
    // 个别 ROM 只打印数值 flags：fl=0x...2000（FLAG_SECURE=0x2000）形态保守识别整行含 secure 字样已覆盖；
    // 这里再认 mAttrs 行里独立的 SECURE 词。
    private val SECURE_FLAG_VALUE = Regex("""(?<![A-Za-z_])SECURE(?![A-Za-z_])""")
}
