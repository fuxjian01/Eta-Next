package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController

/** 重试只包围模型请求；完整响应返回前不提交历史或执行本地工具。 */
internal class AgentModelRetry(
    private val maxRetries: Int = MAX_RETRIES,
    private val waitBeforeRetry: (AgentRunController, Long) -> Unit = { controller, delay ->
        controller.awaitRetryDelay(delay)
    },
) {
    data class Result(val round: Int, val response: ProviderResponse)

    fun complete(
        initialRound: Int,
        request: ProviderRequest,
        provider: AgentProviderClient,
        controller: AgentRunController,
        onEvent: (AgentEvent) -> Unit,
        onProviderEvent: (Int, ProviderEvent) -> Unit,
        discardAttemptReasoning: () -> Unit,
    ): Result {
        var round = initialRound
        var retries = 0
        var currentRequest = request
        // 多 Key 轮换：游标只活在本次请求内，坏 Key 不跨轮次记忆。
        val keyRotator = ProviderKeyRotator(ProviderKeyRotation.keysFor(request.config))
        var rotated = false
        while (true) {
            controller.throwIfCancelled()
            onEvent(AgentEvent.RoundStarted(round, currentRequest.messages.length()))
            var hostedToolStarted = false
            var callbackFailed = false
            try {
                val response = provider.complete(currentRequest, controller) { event ->
                    if (event is ProviderEvent.HostedToolStarted) hostedToolStarted = true
                    try {
                        onProviderEvent(round, event)
                    } catch (failure: Exception) {
                        callbackFailed = true
                        throw failure
                    }
                }
                return Result(round, response)
            } catch (failure: Exception) {
                controller.throwIfCancelled()
                if (callbackFailed || Thread.currentThread().isInterrupted) throw failure
                val classified = AgentModelFailure.transport(failure) ?: throw failure
                if (hostedToolStarted) throw withProviderContext(
                    AgentModelFailure(classified.code, false, classified.message.orEmpty(), classified),
                    currentRequest.config,
                )
                // 当前 Key 认证/权限/额度失败且还有备用 Key：立即切换重试，不占退避重试预算，
                // 并通过 ModelRetryScheduled 的 keyIndex/keyCount 明确提示用户已切换。
                if (ProviderKeyRotation.shouldRotate(classified) && keyRotator.hasNext) {
                    val nextKey = keyRotator.nextKey()
                    if (nextKey != null) {
                        rotated = true
                        currentRequest = currentRequest.copy(
                            config = currentRequest.config.copy(apiKey = nextKey),
                        )
                        onEvent(
                            AgentEvent.ModelRetryScheduled(
                                round = round,
                                attempt = keyRotator.currentIndex,
                                maxAttempts = keyRotator.keyCount,
                                delayMs = 0,
                                reasonCode = "KEY_ROTATED_${classified.code}",
                                keyIndex = keyRotator.currentIndex,
                                keyCount = keyRotator.keyCount,
                            ),
                        )
                        discardAttemptReasoning()
                        round += 1
                        continue
                    }
                }
                if (!classified.retryable) throw withProviderContext(
                    exhaustedKeysFailure(classified, rotated, keyRotator),
                    currentRequest.config,
                )
                val retryLimit = maxRetries.coerceAtLeast(0)
                if (retries == retryLimit) {
                    if (retryLimit == 0) throw classified
                    throw withProviderContext(
                        AgentModelFailure(
                            classified.code, false,
                            "${classified.message} 已重试 $retryLimit 次仍未恢复，已保留此前完成的工具结果。",
                            classified,
                        ),
                        currentRequest.config,
                    )
                }
                retries += 1
                val delayMs = minOf(BASE_DELAY_MS shl (retries - 1), MAX_DELAY_MS)
                onEvent(AgentEvent.ModelRetryScheduled(round, retries, retryLimit, delayMs.toInt(), classified.code))
                waitBeforeRetry(controller, delayMs)
                controller.throwIfCancelled()
                // 展示保留失败尝试，模型上下文与最终思考摘要只接纳成功尝试。
                discardAttemptReasoning()
                round += 1
            }
        }
    }

    /** 最终报错带供应商名+模型名，用户能一眼看出是哪家哪模型出的问题。 */
    private fun withProviderContext(
        failure: AgentModelFailure,
        config: AgentModelClient.ModelConfig,
    ): AgentModelFailure {
        val provider = config.providerName.trim()
            .ifBlank { config.providerId.trim() }
            .ifBlank { config.providerType.trim() }
        val model = config.modelDisplayName.trim().ifBlank { config.model.trim() }
        if (provider.isBlank() && model.isBlank()) return failure
        val context = listOfNotNull(
            provider.takeIf { it.isNotBlank() }?.let { "供应商「$it」" },
            model.takeIf { it.isNotBlank() }?.let { "模型「$it」" },
        ).joinToString("")
        val message = failure.message.orEmpty()
        if (message.startsWith(context)) return failure
        return AgentModelFailure(failure.code, failure.retryable, "$context：$message", failure)
    }

    /** 全部 Key 都试过仍失败时把这件事说清，不让用户以为只试了一个。 */
    private fun exhaustedKeysFailure(
        classified: AgentModelFailure,
        rotated: Boolean,
        keyRotator: ProviderKeyRotator,
    ): AgentModelFailure = if (rotated && keyRotator.keyCount > 1) {
        AgentModelFailure(
            classified.code, false,
            "${classified.message}（已自动切换尝试全部 ${keyRotator.keyCount} 个 API Key，仍未成功）",
            classified,
        )
    } else {
        classified
    }

    companion object {
        internal const val MAX_RETRIES = 8
        private const val BASE_DELAY_MS = 2_000L
        private const val MAX_DELAY_MS = 30_000L
    }
}
