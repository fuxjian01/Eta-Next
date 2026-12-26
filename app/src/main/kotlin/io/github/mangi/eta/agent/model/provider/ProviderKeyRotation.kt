package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.normalizeExtraApiKeys

/**
 * 多 Key 轮换判定（Next 1.3.2 P2）：同一供应商主 Key 失效时按序切备用 Key。
 *
 * 只对「换 Key 可能解决」的失败轮换：认证失败（401 / PROVIDER_AUTH_FAILED）、
 * 权限拒绝（403，常见于单 Key 被禁用）、余额/额度不足（402）、限流/额度（429，含 insufficient_quota）。
 * 参数错误（400）、模型不存在（404）、服务端错误（5xx）与网络中断换 Key 无用，不轮换，
 * 继续走原有重试/报错路径。OAuth 账号登录不参与轮换。
 */
internal object ProviderKeyRotation {
    private val rotatableCodes = setOf(
        "PROVIDER_AUTH_FAILED",
        "HTTP_401",
        "HTTP_402",
        "HTTP_403",
        "HTTP_429",
    )

    fun shouldRotate(failure: AgentModelFailure): Boolean = failure.code in rotatableCodes

    /** 轮换顺序：主 Key 在前，备用 Key 按配置顺序（已规范化去重）。 */
    fun keysFor(config: AgentModelClient.ModelConfig): List<String> {
        if (config.authMode != ProviderAuthModes.API_KEY) return emptyList()
        return (listOf(config.apiKey.trim()) +
            normalizeExtraApiKeys(config.apiKey, config.extraApiKeys))
            .filter { it.isNotEmpty() }
    }
}

/**
 * 单次模型请求内的 Key 游标。每个 AgentModelRetry.complete 调用新建，
 * 不跨轮次/会话记忆坏 Key，避免把临时限流误判为长期失效。
 */
internal class ProviderKeyRotator(private val keys: List<String>) {
    /** 当前 Key 的 1-based 序号；无 Key 时为 0。 */
    var currentIndex: Int = if (keys.isEmpty()) 0 else 1
        private set

    val keyCount: Int get() = keys.size

    val hasNext: Boolean get() = currentIndex in 1 until keys.size

    /** 切到下一个 Key 并返回它；没有下一个时返回 null。 */
    fun nextKey(): String? {
        if (!hasNext) return null
        currentIndex += 1
        return keys[currentIndex - 1]
    }
}
