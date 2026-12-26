package io.github.mangi.eta.agent.inspect

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppInspectPolicyTest {

    @Test
    fun blacklistBlocksFinanceAndPasswordManagers() {
        val own = "io.github.mangi.eta"
        assertNotNull(AppInspectPolicy.blacklistReason("com.eg.android.AlipayGphone", own))
        assertNotNull(AppInspectPolicy.blacklistReason("com.x8bit.bitwarden", own))
        assertNotNull(AppInspectPolicy.blacklistReason("com.example.mobilebank", own))
        assertNotNull(AppInspectPolicy.blacklistReason("com.example.wallet", own))
        assertNotNull(AppInspectPolicy.blacklistReason(own, own))
        assertNull(AppInspectPolicy.blacklistReason("com.example.notes", own))
        assertNull(AppInspectPolicy.blacklistReason("tv.danmaku.bili", own))
    }

    @Test
    fun maskTextRedactsCardsPhonesTokensAndIdCards() {
        assertEquals("••••••", AppInspectPolicy.maskText("hunter2", sensitiveContext = true))
        val card = AppInspectPolicy.maskText("卡号 6222 0212 3456 7890 已绑定")
        assertFalse(card.contains("6222"))
        assertTrue(card.contains("7890"))
        val phone = AppInspectPolicy.maskText("联系 13812345678")
        assertEquals("联系 138****5678", phone)
        val id = AppInspectPolicy.maskText("身份证 110101199001011234")
        assertFalse(id.contains("110101"))
        val token = AppInspectPolicy.maskText("key=sk-abcdefghijklmnopqrstuvwx")
        assertFalse(token.contains("sk-"))
        assertEquals("普通标题文本", AppInspectPolicy.maskText("普通标题文本"))
    }

    @Test
    fun sensitiveNamesCoverCredentialFields() {
        assertTrue(AppInspectPolicy.isSensitiveName("access_token"))
        assertTrue(AppInspectPolicy.isSensitiveName("et_password"))
        assertTrue(AppInspectPolicy.isSensitiveName("验证码"))
        assertFalse(AppInspectPolicy.isSensitiveName("tv_title"))
    }

    @Test
    fun secureStatusParsesTargetWindowOnly() {
        val secure = """
            Window #1 Window{a1 u0 com.example.app/com.example.app.Main}:
              mDisplayId=0
              mAttrs={(0,0)(fillxfill) fl=FLAG_HARDWARE_ACCELERATED FLAG_SECURE}
            Window #2 Window{b2 u0 com.other/com.other.Main}:
              mDisplayId=0
              mAttrs={(0,0)(fillxfill) fl=FLAG_HARDWARE_ACCELERATED}
        """.trimIndent()
        assertEquals(
            AppInspectPolicy.SecureStatus.SECURE,
            AppInspectPolicy.secureStatus(secure, "com.example.app", 0),
        )
        assertEquals(
            AppInspectPolicy.SecureStatus.NOT_SECURE,
            AppInspectPolicy.secureStatus(secure, "com.other", 0),
        )
        assertEquals(
            AppInspectPolicy.SecureStatus.UNKNOWN,
            AppInspectPolicy.secureStatus(secure, "com.missing", 0),
        )
        // 显示屏不匹配时不拿主屏窗口冒充虚拟屏结论。
        assertEquals(
            AppInspectPolicy.SecureStatus.UNKNOWN,
            AppInspectPolicy.secureStatus(secure, "com.example.app", 7),
        )
    }

    @Test
    fun settingsDenialHonorsCustomBlockAndAdvancedExemption() {
        val own = "io.github.mangi.eta"
        val standard = AppInspectSettings.State(enabled = true)
        assertNotNull(
            AppInspectSettings.denialReason(standard, "com.x8bit.bitwarden", own),
        )
        val advancedExempt = standard.copy(
            advanced = true,
            allowedPackages = setOf("com.x8bit.bitwarden"),
        )
        assertNull(
            AppInspectSettings.denialReason(advancedExempt, "com.x8bit.bitwarden", own),
        )
        // 自定义禁止恒拒绝，豁免也压不过；自身包恒拒绝。
        val both = advancedExempt.copy(blockedPackages = setOf("com.x8bit.bitwarden"))
        assertNotNull(AppInspectSettings.denialReason(both, "com.x8bit.bitwarden", own))
        val selfExempt = advancedExempt.copy(allowedPackages = setOf(own.lowercase()))
        assertNotNull(AppInspectSettings.denialReason(selfExempt, own, own))
    }

    @Test
    fun tierGatesSecureAndRedactRelaxation() {
        val standard = AppInspectSettings.State(
            enabled = true,
            allowSecureWindow = true,
            redactSensitive = false,
        )
        assertFalse(standard.effectiveAllowSecure)
        assertTrue(standard.effectiveRedact)
        val advanced = standard.copy(advanced = true)
        assertTrue(advanced.effectiveAllowSecure)
        assertFalse(advanced.effectiveRedact)
    }

    // ---- 更严包单与末道脱敏（2.1.9 换 artseek 引擎后保留，口径不变）----

    @Test
    fun tierProjectionGatesSecureAndRedact() {
        val unaccepted = AppInspectConfig(
            enabled = true,
            tier = AppInspectTier.ADVANCED,
            advancedRiskAccepted = false,
        )
        assertEquals(AppInspectTier.STANDARD, unaccepted.effectiveTier)
        assertFalse(unaccepted.effectiveAllowSecureWindow)
        assertTrue(unaccepted.effectiveRedactSensitiveFields)
        val accepted = unaccepted.copy(advancedRiskAccepted = true)
        assertEquals(AppInspectTier.ADVANCED, accepted.effectiveTier)
    }

    @Test
    fun sensitivePackagesBlockedAndOwnPackageAlwaysBlocked() {
        val standard = AppInspectConfig(enabled = true, tier = AppInspectTier.STANDARD)
        assertTrue(
            AppInspectPolicy.isPackageBlocked(
                "com.eg.android.AlipayGphone", standard, "io.github.mangi.eta",
            ),
        )
        val advancedWithAllow = AppInspectConfig(
            enabled = true,
            tier = AppInspectTier.ADVANCED,
            advancedRiskAccepted = true,
            customAllowedPackages = setOf("com.eg.android.AlipayGphone", "io.github.mangi.eta"),
        )
        assertFalse(
            AppInspectPolicy.isPackageBlocked(
                "com.eg.android.AlipayGphone", advancedWithAllow, "io.github.mangi.eta",
            ),
        )
        // Next 自身豁免也不放行
        assertTrue(AppInspectPolicy.isPackageBlocked("io.github.mangi.eta", advancedWithAllow, "io.github.mangi.eta"))
    }

    @Test
    fun denialReasonUsesBlacklistUnion() {
        // com.android.keychain 只在更严包单里、原有规则
        // 不命中：准入仍须拒绝（换 artseek 引擎后黑名单不弱化）。
        val standard = AppInspectSettings.State(enabled = true)
        assertNull(
            AppInspectPolicy.blacklistReason(
                "com.android.keychain", "io.github.mangi.eta",
            ),
        )
        assertNotNull(
            AppInspectSettings.denialReason(
                standard, "com.android.keychain", "io.github.mangi.eta",
            ),
        )
        assertNull(AppInspectSettings.denialReason(standard, "com.tencent.mm", "io.github.mangi.eta"))
        assertNull(
            AppInspectSettings.denialReason(
                standard, "com.ss.android.ugc.aweme", "io.github.mangi.eta",
            ),
        )
    }

    @Test
    fun redactionKeepsBooleanPasswordMarker() {
        // artseek 适配节点带 "password": Boolean 标记，末道脱敏不得掩成字符串。
        val node = JSONObject().put("password", false).put("text", "微信")
        val out = AppInspectPolicy.redactJson(node, redactSensitiveFields = true)
        assertEquals(false, out.getBoolean("password"))
        assertEquals("微信", out.getString("text"))
    }

    @Test
    fun redactionMasksSecretsAndPasswordsWhilePreservingPublicUrls() {
        val raw = JSONObject()
            .put("ok", true)
            .put(
                "items",
                JSONArray().put(
                    JSONObject()
                        .put("title", "酷安热帖")
                        .put("pic_url", "https://image.coolapk.com/feed/123.jpg")
                        .put("access_token", "secret-token-value")
                        .put("password", "123456"),
                ),
            )
        val item = AppInspectPolicy.redactJson(raw, redactSensitiveFields = true)
            .getJSONArray("items").getJSONObject(0)
        assertEquals("酷安热帖", item.getString("title"))
        assertEquals("https://image.coolapk.com/feed/123.jpg", item.getString("pic_url"))
        assertEquals("[REDACTED]", item.getString("access_token"))
        assertEquals("[REDACTED_PASSWORD]", item.getString("password"))

        val unredacted = AppInspectPolicy.redactJson(raw, redactSensitiveFields = false)
            .getJSONArray("items").getJSONObject(0)
        assertEquals("secret-token-value", unredacted.getString("access_token"))
        assertEquals("[REDACTED_PASSWORD]", unredacted.getString("password"))
    }
}
