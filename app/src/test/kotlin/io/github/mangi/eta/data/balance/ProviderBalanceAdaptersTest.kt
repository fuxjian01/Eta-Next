package io.github.mangi.eta.data.balance

import io.github.mangi.eta.data.db.TokenUsageEntity
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.BalanceCapsuleSettings
import io.github.mangi.eta.data.model.CustomBalanceEndpoint
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.repository.TokenUsageRepository
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBalanceAdaptersTest {

    private val now = 1_765_500_000_000L

    // ---------- DeepSeek ----------

    @Test
    fun deepSeekPrefersCnyEntry() {
        val json = JSONObject(
            """
            {"is_available":true,"balance_infos":[
              {"currency":"USD","total_balance":"3.00","granted_balance":"0.00","topped_up_balance":"3.00"},
              {"currency":"CNY","total_balance":"21.60","granted_balance":"0.00","topped_up_balance":"21.60"}
            ]}
            """.trimIndent(),
        )
        val balance = ProviderBalanceAdapters.parseDeepSeek(json, now)
        assertEquals(21.60, balance!!.amount, 0.001)
        assertEquals(BalanceCurrency.CNY, balance.currency)
        assertEquals(BalanceSource.DEEPSEEK, balance.source)
    }

    @Test
    fun deepSeekMissingFieldsReturnNull() {
        assertNull(ProviderBalanceAdapters.parseDeepSeek(JSONObject("{}"), now))
        assertNull(
            ProviderBalanceAdapters.parseDeepSeek(
                JSONObject("""{"balance_infos":[{"currency":"CNY"}]}"""),
                now,
            ),
        )
    }

    // ---------- OpenRouter ----------

    @Test
    fun openRouterLimitRemaining() {
        val json = JSONObject(
            """{"data":{"label":"sk-or-...","usage":7.5,"limit":20,"limit_remaining":12.5,"is_free_tier":false}}""",
        )
        val balance = ProviderBalanceAdapters.parseOpenRouter(json, now)
        assertEquals(12.5, balance!!.amount, 0.001)
        assertEquals(BalanceCurrency.USD, balance.currency)
    }

    @Test
    fun openRouterFallsBackToLimitMinusUsage() {
        val json = JSONObject("""{"data":{"usage":7.5,"limit":20}}""")
        assertEquals(12.5, ProviderBalanceAdapters.parseOpenRouter(json, now)!!.amount, 0.001)
    }

    @Test
    fun openRouterUnlimitedKey() {
        val json = JSONObject("""{"data":{"usage":1.25,"limit":null,"limit_remaining":null}}""")
        val balance = ProviderBalanceAdapters.parseOpenRouter(json, now)
        assertTrue(balance!!.isUnlimited)
    }

    @Test
    fun openRouterMissingDataReturnsNull() {
        assertNull(ProviderBalanceAdapters.parseOpenRouter(JSONObject("{}"), now))
        assertNull(ProviderBalanceAdapters.parseOpenRouter(JSONObject("""{"data":{}}"""), now))
    }

    // ---------- 硅基流动 / Moonshot ----------

    @Test
    fun siliconFlowTotalBalanceString() {
        val json = JSONObject(
            """{"code":20000,"message":"OK","data":{"id":"u1","balance":"10.00","chargeBalance":"5.00","totalBalance":"15.00"}}""",
        )
        val balance = ProviderBalanceAdapters.parseSiliconFlow(json, now)
        assertEquals(15.0, balance!!.amount, 0.001)
        assertEquals(BalanceCurrency.CNY, balance.currency)
    }

    @Test
    fun siliconFlowFallsBackAndMissingReturnsNull() {
        val json = JSONObject("""{"data":{"balance":"8.25"}}""")
        assertEquals(8.25, ProviderBalanceAdapters.parseSiliconFlow(json, now)!!.amount, 0.001)
        assertNull(ProviderBalanceAdapters.parseSiliconFlow(JSONObject("""{"data":{}}"""), now))
        assertNull(ProviderBalanceAdapters.parseSiliconFlow(JSONObject("{}"), now))
    }

    @Test
    fun moonshotAvailableBalanceAndCurrencyByHost() {
        val json = JSONObject(
            """{"code":0,"data":{"available_balance":88.5,"voucher_balance":0,"cash_balance":88.5}}""",
        )
        val cn = ProviderBalanceAdapters.parseMoonshot(json, now, "api.moonshot.cn")
        assertEquals(88.5, cn!!.amount, 0.001)
        assertEquals(BalanceCurrency.CNY, cn.currency)
        val ai = ProviderBalanceAdapters.parseMoonshot(json, now, "api.moonshot.ai")
        assertEquals(BalanceCurrency.USD, ai!!.currency)
        assertNull(
            ProviderBalanceAdapters.parseMoonshot(JSONObject("""{"data":{}}"""), now, "api.moonshot.cn"),
        )
    }

    // ---------- 中转站 NewAPI / OneAPI ----------

    @Test
    fun relaySelfQuotaConversion() {
        // 500000 quota = 1 USD
        assertEquals(5.0, ProviderBalanceAdapters.quotaToUsd(2_500_000.0), 0.0001)
        val json = JSONObject(
            """{"success":true,"data":{"id":1,"username":"u","quota":2500000,"used_quota":500000,"group":"default"}}""",
        )
        val balance = ProviderBalanceAdapters.parseRelaySelf(json, now)
        assertEquals(5.0, balance!!.amount, 0.001)
        assertEquals(BalanceCurrency.USD, balance.currency)
        assertEquals(BalanceSource.RELAY_SELF, balance.source)
    }

    @Test
    fun relaySelfFieldCompatibility() {
        val stringQuota = JSONObject("""{"data":{"quota":"1000000"}}""")
        assertEquals(2.0, ProviderBalanceAdapters.parseRelaySelf(stringQuota, now)!!.amount, 0.001)
        val remainQuota = JSONObject("""{"data":{"remain_quota":750000}}""")
        assertEquals(1.5, ProviderBalanceAdapters.parseRelaySelf(remainQuota, now)!!.amount, 0.001)
        val topLevel = JSONObject("""{"quota":500000}""")
        assertEquals(1.0, ProviderBalanceAdapters.parseRelaySelf(topLevel, now)!!.amount, 0.001)
        assertNull(ProviderBalanceAdapters.parseRelaySelf(JSONObject("""{"data":{}}"""), now))
        assertNull(
            ProviderBalanceAdapters.parseRelaySelf(
                JSONObject("""{"success":false,"message":"unauthorized"}"""),
                now,
            ),
        )
    }

    @Test
    fun relayBillingHardLimitMinusUsage() {
        val subscription = JSONObject(
            """{"object":"billing_subscription","has_payment_method":true,"soft_limit_usd":90,"hard_limit_usd":100,"system_hard_limit_usd":100}""",
        )
        // total_usage 单位为美分：1234 = $12.34
        val usage = JSONObject("""{"object":"list","total_usage":1234}""")
        val balance = ProviderBalanceAdapters.parseRelayBilling(subscription, usage, now)
        assertEquals(87.66, balance!!.amount, 0.001)
        assertEquals(BalanceSource.RELAY_BILLING, balance.source)
    }

    @Test
    fun relayBillingMissingFields() {
        val subscription = JSONObject("""{"hard_limit_usd":50}""")
        // 用量接口失败时按已用 0 显示额度上限
        assertEquals(
            50.0,
            ProviderBalanceAdapters.parseRelayBilling(subscription, null, now)!!.amount,
            0.001,
        )
        assertNull(
            ProviderBalanceAdapters.parseRelayBilling(JSONObject("{}"), JSONObject("{}"), now),
        )
    }

    // ---------- 自定义接口 ----------

    @Test
    fun customFieldPathNestedAndArray() {
        val json = JSONObject("""{"data":{"items":[{"remain":"12.30"}]},"balance":99}""")
        val balance = ProviderBalanceAdapters.parseCustom(
            json,
            "data.items.0.remain",
            BalanceCurrency.USD,
            now,
        )
        assertEquals(12.30, balance!!.amount, 0.001)
        assertEquals(BalanceSource.CUSTOM, balance.source)
        val top = ProviderBalanceAdapters.parseCustom(json, "balance", BalanceCurrency.CNY, now)
        assertEquals(99.0, top!!.amount, 0.001)
        assertEquals(BalanceCurrency.CNY, top.currency)
    }

    @Test
    fun customMissingOrNonNumericReturnsNull() {
        val json = JSONObject("""{"data":{"name":"x"}}""")
        assertNull(
            ProviderBalanceAdapters.parseCustom(json, "data.balance", BalanceCurrency.USD, now),
        )
        assertNull(
            ProviderBalanceAdapters.parseCustom(json, "data.name", BalanceCurrency.USD, now),
        )
        assertNull(
            ProviderBalanceAdapters.parseCustom(json, "data.items.3.remain", BalanceCurrency.USD, now),
        )
    }

    // ---------- 汇率换算与格式 ----------

    @Test
    fun usdToCnyConversionWithDefaultRate() {
        assertEquals(7.20, BalanceCapsuleSettings.DEFAULT_USD_TO_CNY_RATE, 0.0001)
        assertEquals(
            88.56,
            convertToCny(12.30, BalanceCurrency.USD, BalanceCapsuleSettings.DEFAULT_USD_TO_CNY_RATE),
            0.001,
        )
        assertEquals(21.60, convertToCny(21.60, BalanceCurrency.CNY, 7.20), 0.001)
        // 非法汇率回退默认 7.20
        assertEquals(72.0, convertToCny(10.0, BalanceCurrency.USD, 0.0), 0.001)
        assertEquals(72.0, convertToCny(10.0, BalanceCurrency.USD, Double.NaN), 0.001)
    }

    @Test
    fun cnyFormatting() {
        assertEquals("¥88.56", formatCny(88.56))
        assertEquals("¥1,234.50", formatCny(1234.5))
        assertEquals("-¥3.20", formatCny(-3.2))
        assertEquals("¥--", formatCny(Double.NaN))
        val usd = ProviderBalance(12.30, BalanceCurrency.USD, BalanceSource.RELAY_SELF, now)
        assertEquals("$12.30", formatOriginalAmount(usd))
        assertEquals("7.20", formatRate(7.2))
    }

    @Test
    fun settingsNormalization() {
        val settings = BalanceCapsuleSettings(
            usdToCnyRate = -1.0,
            positionXFraction = 2f,
            positionYFraction = -0.5f,
            customEndpoints = mapOf(
                "p1" to CustomBalanceEndpoint(" https://x.example/b ", " data.balance ", "usd"),
                "p2" to CustomBalanceEndpoint("", ""),
            ),
        ).normalized()
        assertEquals(7.20, settings.usdToCnyRate, 0.0001)
        assertEquals(1f, settings.positionXFraction, 0.0001f)
        assertEquals(0f, settings.positionYFraction, 0.0001f)
        assertEquals("https://x.example/b", settings.customEndpoints["p1"]!!.url)
        assertEquals("USD", settings.customEndpoints["p1"]!!.currency)
        assertNull(settings.customEndpoints["p2"])
        assertTrue(settings.customEndpointFor("p1")!!.isConfigured)
    }

    // ---------- 适配类型判定 ----------

    private fun openAiCompatible(
        baseUrl: String,
        sourceType: String = ProviderSourceTypes.CUSTOM,
        authMode: String = ProviderAuthModes.API_KEY,
    ) = OpenAiCompatibleProviderSetting(
        id = "p-test",
        name = "Test",
        baseUrl = baseUrl,
        sourceType = sourceType,
        apiKey = "sk-test",
        authMode = authMode,
    )

    @Test
    fun resolveKindKnownProviders() {
        assertEquals(
            BalanceAdapterKind.DEEPSEEK,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://api.deepseek.com", ProviderSourceTypes.DEEPSEEK),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.OPENROUTER,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://openrouter.ai/api/v1", ProviderSourceTypes.OPENROUTER),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.SILICONFLOW,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://api.siliconflow.cn/v1", ProviderSourceTypes.SILICONFLOW),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.MOONSHOT,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://api.moonshot.cn/v1", ProviderSourceTypes.MOONSHOT),
                null,
            ),
        )
    }

    @Test
    fun resolveKindOfficialFallsBackToGenericRelayBalance() {
        // 1.7.5 起官方直连也依次尝试通用余额接口（RELAY），读不到再提示，不再直接判不支持。
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://api.openai.com/v1", ProviderSourceTypes.OPENAI),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                AnthropicProviderSetting(
                    id = "p-anthropic",
                    name = "Anthropic",
                    baseUrl = "https://api.anthropic.com",
                    sourceType = ProviderSourceTypes.ANTHROPIC,
                    apiKey = "sk-ant-test",
                ),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                GeminiProviderSetting(id = "p-gemini", name = "Gemini", apiKey = "test"),
                null,
            ),
        )
        // 账号登录（订阅）无 API Key 余额概念，仍按官方不支持处理
        assertEquals(
            BalanceAdapterKind.UNSUPPORTED_OFFICIAL,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible(
                    "https://api.openai.com/v1",
                    ProviderSourceTypes.OPENAI,
                    ProviderAuthModes.OPENAI_CHATGPT,
                ),
                null,
            ),
        )
    }

    @Test
    fun resolveKindRelayWhenBaseUrlPointsToRelay() {
        // 内置 OpenAI 类型但 baseUrl 改成中转站 -> 按中转站适配
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://relay.example.com/v1", ProviderSourceTypes.OPENAI),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                AnthropicProviderSetting(
                    id = "p-relay-anthropic",
                    name = "Relay",
                    baseUrl = "https://relay.example.com",
                    apiKey = "sk-test",
                ),
                null,
            ),
        )
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                CustomProviderSetting(
                    id = "p-custom",
                    name = "Relay",
                    baseUrl = "https://relay.example.com/v1",
                    apiKey = "sk-test",
                ),
                null,
            ),
        )
    }

    @Test
    fun resolveKindCustomEndpointOverrides() {
        val custom = CustomBalanceEndpoint("https://relay.example.com/balance", "data.balance")
        assertEquals(
            BalanceAdapterKind.CUSTOM,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://api.openai.com/v1", ProviderSourceTypes.OPENAI),
                custom,
            ),
        )
        // 未填完整的自定义配置不生效，官方直连回落通用余额探测（RELAY）
        assertEquals(
            BalanceAdapterKind.RELAY,
            ProviderBalanceAdapters.resolveKind(
                openAiCompatible("https://api.openai.com/v1", ProviderSourceTypes.OPENAI),
                CustomBalanceEndpoint(url = "https://relay.example.com/balance"),
            ),
        )
    }

    // ---------- URL 拼装 ----------

    @Test
    fun balanceUrlBuilding() {
        assertEquals(
            "https://api.deepseek.com/user/balance",
            ProviderBalanceAdapters.deepSeekBalanceUrl("https://api.deepseek.com"),
        )
        assertEquals(
            "https://api.deepseek.com/user/balance",
            ProviderBalanceAdapters.deepSeekBalanceUrl("https://api.deepseek.com/v1"),
        )
        assertEquals(
            "https://openrouter.ai/api/v1/auth/key",
            ProviderBalanceAdapters.openRouterKeyUrl("https://openrouter.ai/api/v1"),
        )
        assertEquals(
            "https://api.siliconflow.cn/v1/user/info",
            ProviderBalanceAdapters.siliconFlowInfoUrl("https://api.siliconflow.cn/v1"),
        )
        assertEquals(
            "https://api.moonshot.cn/v1/users/me/balance",
            ProviderBalanceAdapters.moonshotBalanceUrl("https://api.moonshot.cn/v1"),
        )
        assertEquals(
            "https://relay.example.com/api/user/self",
            ProviderBalanceAdapters.relaySelfUrl("https://relay.example.com/v1"),
        )
        assertEquals(
            "https://relay.example.com/proxy/api/user/self",
            ProviderBalanceAdapters.relaySelfUrl("https://relay.example.com/proxy/v1"),
        )
        assertEquals(
            "https://relay.example.com/v1/dashboard/billing/subscription",
            ProviderBalanceAdapters.relaySubscriptionUrl("https://relay.example.com"),
        )
        assertEquals(
            "https://relay.example.com/v1/dashboard/billing/usage",
            ProviderBalanceAdapters.relayUsageUrl("https://relay.example.com/v1"),
        )
    }

    @Test
    fun customUrlBuilding() {
        assertEquals(
            "https://other.example.com/balance",
            ProviderBalanceAdapters.customBalanceUrl(
                "https://relay.example.com/v1",
                "https://other.example.com/balance",
            ),
        )
        assertEquals(
            "https://relay.example.com/api/balance",
            ProviderBalanceAdapters.customBalanceUrl("https://relay.example.com/v1", "/api/balance"),
        )
        assertNull(
            ProviderBalanceAdapters.customBalanceUrl("https://relay.example.com/v1", "  "),
        )
    }

    // ---------- 账本聚合 ----------

    @Test
    fun capsuleTokenUsageAggregation() {
        fun entry(input: Int, output: Int) = TokenUsageEntity(
            entryKey = "k-$input-$output",
            conversationId = "conv-1",
            conversationTitle = "t",
            messageId = "m-$input",
            providerId = "p",
            providerName = "P",
            modelId = "model",
            modelName = "Model",
            requestKind = "chat",
            inputTokens = input,
            outputTokens = output,
            reasoningTokens = 0,
            cachedTokens = 0,
            cacheWriteTokens = 0,
            contextTokens = 0,
            stepCount = 1,
            llmMs = 0L,
            toolMs = 0L,
            ttftMs = 0L,
            ttftSteps = 0,
            decodeMs = 0L,
            decodeTokens = 0,
            timestampMs = now,
            dayKey = "2026-12-15",
        )
        val usage = TokenUsageRepository.aggregateCapsuleUsage(
            conversationEntries = listOf(entry(1000, 200), entry(500, 100)),
            todayEntries = listOf(entry(2000, 300)),
        )
        assertEquals(1500L, usage.conversationInputTokens)
        assertEquals(300L, usage.conversationOutputTokens)
        assertEquals(1800L, usage.conversationTotalTokens)
        assertEquals(2300L, usage.todayTotalTokens)
    }

    // ---------- All-in 积分（1.5.5） ----------

    @Test
    fun allInReadableProvidersFiltersDisabledAndUnreadable() {
        val config = JSONObject(
            """
            {"providers":[
              {"id":"workbuddy","enabled":true,"accounts":[{"id":"a1","enabled":true}]},
              {"id":"raccoon","enabled":true,"accounts":[{"id":"a2","enabled":false}]},
              {"id":"unknown-x","enabled":true,"accounts":[{"id":"a3","enabled":true}]},
              {"id":"qoder_cn","enabled":false,"accounts":[{"id":"a4","enabled":true}]}
            ]}
            """,
        )
        assertEquals(
            listOf("workbuddy"),
            ProviderBalanceAdapters.parseAllInReadableProviders(config),
        )
    }

    @Test
    fun allInBillingPointsSumsCreditsAccounts() {
        val json = JSONObject(
            """
            {"accounts":[
              {"accountId":"a1","allowance":{"scope":"account","unit":"credits","remaining":120.5}},
              {"accountId":"a2","allowance":{"scope":"account","unit":"credits","remaining":30}},
              {"accountId":"a3","allowance":{"scope":"model","unit":"credits","remaining":999}},
              {"accountId":"a4","allowance":{"scope":"account","unit":"percent","remaining":80}}
            ]}
            """,
        )
        assertEquals(
            150.5,
            ProviderBalanceAdapters.parseAllInBillingPoints("workbuddy", json)!!,
            0.001,
        )
        assertNull(
            ProviderBalanceAdapters.parseAllInBillingPoints(
                "workbuddy",
                JSONObject("""{"accounts":[]}"""),
            ),
        )
    }

    @Test
    fun allInBillingPointsLoomyAddsDailyWallet() {
        val json = JSONObject(
            """
            {"accounts":[{"accountId":"a1","allowance":{"scope":"account","unit":"credits",
              "remaining":100,"windows":[{"name":"daily","unit":"credits","remaining":25}]}}]}
            """,
        )
        assertEquals(
            125.0,
            ProviderBalanceAdapters.parseAllInBillingPoints("loomy", json)!!,
            0.001,
        )
    }
}
