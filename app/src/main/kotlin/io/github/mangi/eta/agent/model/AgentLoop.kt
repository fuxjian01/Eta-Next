package io.github.mangi.eta.agent.model

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.armor.ArmorConfig
import io.github.mangi.eta.agent.armor.ArmorDiagnostics
import io.github.mangi.eta.agent.armor.ArmorEngine
import io.github.mangi.eta.agent.question.AgentUserQuestionToolCatalog
import io.github.mangi.eta.agent.question.UserQuestionToolExecutor
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.lore.ContextExtensionsRunContext
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import io.github.mangi.eta.agent.subagent.SubagentDispatchPolicy
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.humanFailureReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.format.ToolDetailRedactor
import io.github.mangi.eta.agent.model.format.CitationFormatter
import io.github.mangi.eta.agent.model.format.CitationSource
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentRunStage
import io.github.mangi.eta.agent.model.provider.AgentModelRetry
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse

/**
 * 单次 Agent run 的纯编排循环。
 *
 * 一次 assistant 响应及其工具批次构成一个 turn；
 * steering 不取消当前模型请求或正在执行的工具，在下一个模型回合按提交顺序全部注入；
 * 插话到达时同批尚未执行的工具调用会被跳过，交模型结合插话重新规划（改变方向即时生效）。
 * 循环不设置本地轮次上限，
 * 由模型自然结束、取消或错误终止。
 */
internal class AgentLoop(
    private val config: AgentModelClient.ModelConfig,
    private val messages: JSONArray,
    private val tools: JSONArray,
    private val provider: AgentProviderClient,
    private val toolExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val traceFormatter: AgentTraceFormatter,
    private val onEvent: (AgentEvent) -> Unit,
    private val toolsForRound: (() -> JSONArray)? = null,
    private val modelRetry: AgentModelRetry = AgentModelRetry(),
    private val sessionId: String = java.util.UUID.randomUUID().toString(),
    private val transcript: JSONArray = JSONArray(),
    private val systemCount: Int = 0,
    private val operationId: String = sessionId,
    private val onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
    private val onTranscript: (List<AgentModelClient.ConversationMessage>) -> Unit = {},
    private val purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
    private val roleplayContext: RoleplayRunContext? = null,
    private val extensionContext: ContextExtensionsRunContext? = null,
    private val armorHoldFirstText: Boolean = false,
    /** 分工模式指挥官：目录外执行类调用自动转派 coder，不以 TOOL_NOT_AVAILABLE 红色报错。 */
    private val commanderActive: Boolean = false,
    initialSupplementIndex: Int = 0,
    private val loopGuard: AgentLoopGuard? = AgentLoopGuard(),
    // 双阶段编排钩子（2.1.7 eta 移植）：执行层熔断不弹卡、插话/战报精准回交规划层。
    private val emitLoopGuardHardStopToUser: Boolean = true,
    private val externalSteeringPending: (() -> Boolean)? = null,
    private val earlyStopToolName: String? = null,
) {
    enum class StopKind {
        COMPLETED,
        AWAITING_USER_QUESTION,
        LOOP_GUARD,
        EARLY_TOOL_STOP,
        STEERING_INTERRUPTED,
    }

    data class StopMeta(
        val stopKind: StopKind = StopKind.COMPLETED,
        val guardReasonCode: String? = null,
        val earlyStopToolResult: AgentModelClient.ToolResult? = null,
        val sensitiveToolCallIds: Set<String> = emptySet(),
    )

    data class Result(
        val content: String,
        val reasoningContent: String,
        val sensitiveToolCallIds: Set<String>,
        val stopMeta: StopMeta = StopMeta(sensitiveToolCallIds = sensitiveToolCallIds),
    )

    private data class ToolOutcome(
        val call: AgentModelClient.ToolCall,
        val result: AgentModelClient.ToolResult,
    )

    private var availableToolNames = emptySet<String>()
    private val accumulatedReasoning = StringBuilder()
    private val thinkingBlockStartMs = mutableMapOf<Pair<Int, Int>, Long>()
    private val hostedToolStartedAtMs = mutableMapOf<String, Long>()
    private val sensitiveToolCallIds = linkedSetOf<String>()
    private val toolBatchLock = Any()
    private var pendingToolImageMessage: JSONObject? = null
    private var pendingToolResultImages = emptyMap<String, List<AgentModelClient.ModelImage>>()
    private val turnMetrics = TurnMetricsAccumulator()
    private val fetchedWebSources = mutableListOf<CitationSource>()
    private val searchedWebSources = mutableListOf<CitationSource>()
    private var precedingTools: JSONArray? = null
    private val context = AgentContextSession(
        config, messages, systemCount, operationId, provider, runController,
        { sensitiveToolCallIds }, onEvent, onContextSnapshot, { transcript.length() },
        roleplay = roleplayContext != null,
        mainToolsProvider = { precedingTools ?: tools },
        mainSessionId = sessionId,
        messageProjector = ::projectRequestMessages,
        enableCacheReuse = true,
    )
    private var supplementIndex = initialSupplementIndex

    /**
     * 当前阶段与正在执行的工具：run 抛异常时由 AgentModelClient 读取，
     * 失败文案按阶段归属，工具执行异常不得伪装成模型请求失败（E-006）。
     */
    var failureStage: AgentRunStage = AgentRunStage.PREPARATION
        private set
    var failureToolName: String? = null
        private set

    private fun compactContext(force: Boolean = false, final: Boolean = false) {
        failureStage = AgentRunStage.CONTEXT_COMPACTION
        try {
            context.compact(force = force, final = final)
        } finally {
            failureStage = AgentRunStage.PREPARATION
            failureToolName = null
        }
    }

    /** 角色设定与世界书 / 正则只投影到请求；主请求与压缩摘要请求用同一投影，保持相同前缀。 */
    private fun projectRequestMessages(source: JSONArray): JSONArray {
        val roleplayProjected = roleplayContext?.projectMessages(source) ?: source
        return extensionContext?.project(roleplayProjected) ?: roleplayProjected
    }

    fun contextSnapshot(): AgentContextSnapshot? = context.snapshot()

    private fun appendMessage(message: JSONObject) {
        messages.put(message)
        transcript.put(message)
    }

    /**
     * 运行中插话等持久消息必须落在瞬态工具观察截图（`_eta_observation`）之前，
     * 避免下轮摘除尾部截图时改变该消息的前缀位置并击穿提示缓存断点。
     */
    private fun appendMessageBeforePendingObservation(message: JSONObject) {
        val pending = pendingToolImageMessage
        var inserted = false
        if (pending != null) {
            for (index in messages.length() - 1 downTo 0) {
                if (messages.optJSONObject(index) === pending) {
                    for (shift in messages.length() downTo index + 1) {
                        messages.put(shift, messages.get(shift - 1))
                    }
                    messages.put(index, message)
                    inserted = true
                    break
                }
            }
        }
        if (!inserted) {
            messages.put(message)
        }
        transcript.put(message)
    }

    /** 文本块在判定拒答前最多扣住的字符数；超过即视为正常长回复并开始直通。 */
    private val ARMOR_HOLD_CHARS = 320

    /** 本次运行已经发生的破甲重投次数。 */
    private var armorRetries = 0

    private var publishedTranscriptSize = 0

    private fun publishTranscript() {
        if (publishedTranscriptSize == transcript.length()) return
        // 破甲重投的纠正指令只给模型看，不进入用户可见记录。
        val visible = JSONArray().also { array ->
            for (index in 0 until transcript.length()) {
                transcript.optJSONObject(index)
                    ?.takeIf {
                        val messageId = it.optString("_eta_message_id")
                        !messageId.startsWith("armor-retry-") && !messageId.startsWith("dsml-retry-")
                    }
                    ?.let(array::put)
            }
        }
        onTranscript(AgentConversationCodec.transcript(visible, 0, sensitiveToolCallIds))
        publishedTranscriptSize = transcript.length()
    }

    fun compactOnly(): Result {
        compactContext(force = true)
        return Result("", "", emptySet())
    }

    fun reasoningSnapshot(): String = accumulatedReasoning.toString().trim()

    fun sensitiveToolCallIdsSnapshot(): Set<String> = sensitiveToolCallIds.toSet()

    fun run(): Result {
        var round = 1
        var lastAssistantText = ""
        var armorRetryPending: String? = null
        // DSML 文本工具调用解析失败时的纠正重投次数（2.1.8），防模型反复吐标记死循环。
        var dsmlRetryCount = 0
        ArmorEngine.resetEscalation()

        while (true) {
            failureStage = AgentRunStage.PREPARATION
            failureToolName = null
            runController.throwIfCancelled()
            if (externalSteeringPending?.invoke() == true) {
                val partial = lastAssistantText.trim()
                publishTranscript()
                onEvent(AgentEvent.RunFinished(round = round, contentChars = partial.length))
                val ids = sensitiveToolCallIds.toSet()
                return Result(
                    content = partial,
                    reasoningContent = reasoningSnapshot(),
                    sensitiveToolCallIds = ids,
                    stopMeta = StopMeta(
                        stopKind = StopKind.STEERING_INTERRUPTED,
                        sensitiveToolCallIds = ids,
                    ),
                )
            }
            if (purpose.allowsTools) appendPendingSteeringMessage()

            // 带签名的工具链沿用发出调用时的请求前缀，工具链完成后再刷新目录。
            val roundTools = if (SignedToolContext.hasPendingResponse(messages)) {
                precedingTools ?: tools
            } else if (purpose.allowsTools) {
                toolsForRound?.invoke() ?: tools
            } else {
                JSONArray()
            }
            precedingTools = roundTools
            availableToolNames = (0 until roundTools.length()).mapNotNullTo(mutableSetOf()) { index ->
                roundTools.optJSONObject(index)?.optJSONObject("function")?.optString("name")
            }
            publishTranscript()
            if (purpose.allowsTools) compactContext()
            val requestMessages = AssistantScreenContextProjection.project(
                projectRequestMessages(messages),
            )
            var roundInputTokens: Int? = null
            var roundUsage: AgentTokenUsage? = null
            var stepStartedAtMs = monotonicNowMs()
            var firstTokenAtMs: Long? = null
            var lastTextBlockIndex: Int? = null
            var lastTextBlockChars = 0
            // 破甲首段缓冲：文本块先扣住不外发，判定不是拒答后再补发，
            // 这样被判定拒答的那一轮用户一个字都看不到。
            var armorBuffering = false
            val armorBuffer = StringBuilder()
            var armorBlockIndex = 0
            var armorStartForwarded = false
            var armorPendingEnd: ProviderEvent.BlockEnd? = null
            // DSML 流式过滤（2.1.8）：模型把工具调用当正文吐出时，标记块在分片阶段
            // 就扣住不外发，终局再真解析执行；正文/思考各一个过滤器互不干扰。
            val dsmlTextFilter = DsmlStreamFilter()
            val dsmlThinkingFilter = DsmlStreamFilter()
            fun flushArmorBuffered() {
                if (!armorBuffering) return
                if (armorBuffer.isNotEmpty()) {
                    // 破甲缓冲补发同样过 DSML 过滤，标记原文不进对话正文。
                    val visible = dsmlTextFilter.feed(armorBuffer.toString())
                    if (visible.isNotEmpty()) {
                        val kind = AssistantBlockKind.TEXT.toRuntimeKind()
                        if (!armorStartForwarded) {
                            armorStartForwarded = true
                            onEvent(
                                AgentEvent.AssistantBlockStart(
                                    round = round,
                                    kind = kind,
                                    index = armorBlockIndex,
                                    blockId = null,
                                    name = null,
                                    startedAtEpochMs = null,
                                ),
                            )
                        }
                        onEvent(
                            AgentEvent.AssistantBlockDelta(
                                round = round,
                                kind = kind,
                                index = armorBlockIndex,
                                deltaChars = visible.length,
                                delta = visible,
                            ),
                        )
                    }
                }
                armorPendingEnd?.let { end ->
                    val held = dsmlTextFilter.finishBlock()
                    if (held.isNotEmpty() && armorStartForwarded) {
                        onEvent(
                            AgentEvent.AssistantBlockDelta(
                                round = round,
                                kind = AssistantBlockKind.TEXT.toRuntimeKind(),
                                index = armorBlockIndex,
                                deltaChars = held.length,
                                delta = held,
                            ),
                        )
                    }
                    end.copy(content = DsmlToolCallParser.strip(end.content))
                        .toAgentEvent(round)?.let(onEvent)
                }
                armorPendingEnd = null
                armorBuffering = false
            }
            val reasoningLengthBeforeRound = accumulatedReasoning.length
            failureStage = AgentRunStage.MODEL_REQUEST
            var overflowRecoveredThisRound = false
            val completedRound = try {
                var resolvedRound: AgentModelRetry.Result? = null
                while (resolvedRound == null) {
                    val requestMessages = AssistantScreenContextProjection.project(
                        projectRequestMessages(messages),
                    )
                    var hostedToolStartedInAttempt = false
                    var emittedBlockInAttempt = false
                    try {
                        resolvedRound = modelRetry.complete(
                            initialRound = round,
                            request = ProviderRequest(config, requestMessages, roundTools, sessionId, purpose, pendingToolResultImages),
                            provider = provider,
                            controller = runController,
                            onEvent = { event ->
                                if (event is AgentEvent.ModelRetryScheduled) {
                                    val failedUsage = roundUsage
                                    if (failedUsage != null && !failedUsage.isEmpty) {
                                        val failedLlmMs = (monotonicNowMs() - stepStartedAtMs).coerceAtLeast(0L)
                                        val accumulated = turnMetrics.recordFailedAttempt(
                                            stepLlmMs = failedLlmMs,
                                            stepUsage = failedUsage,
                                            stepPromptTokens = roundInputTokens,
                                        )
                                        if (!accumulated.isEmpty) {
                                            onEvent(AgentEvent.UsageReceived(round = event.round, usage = accumulated))
                                        }
                                        roundUsage = null
                                        roundInputTokens = null
                                    }
                                }
                                if (event is AgentEvent.RoundStarted) {
                                    roundInputTokens = null
                                    roundUsage = null
                                    stepStartedAtMs = monotonicNowMs()
                                    firstTokenAtMs = null
                                    lastTextBlockIndex = null
                                    lastTextBlockChars = 0
                                }
                                onEvent(event)
                            },
                            onProviderEvent = { attemptRound, providerEvent ->
                                if (providerEvent is ProviderEvent.HostedToolStarted) {
                                    hostedToolStartedInAttempt = true
                                }
                                if (providerEvent is ProviderEvent.BlockStart ||
                                    (providerEvent is ProviderEvent.BlockDelta && providerEvent.delta.isNotEmpty())
                                ) {
                                    emittedBlockInAttempt = true
                                }
                                if (!purpose.allowsTools && (providerEvent is ProviderEvent.HostedToolStarted ||
                                        providerEvent is ProviderEvent.BlockStart && providerEvent.kind == AssistantBlockKind.TOOL_CALL)) {
                                    throw AgentModelFailure(
                                        "REPLY_REWRITE_TOOL_CALL",
                                        false,
                                        AppStrings.get(
                                            R.string.loop_err_reply_rewrite_tool_call,
                                            "改写回复时模型请求了工具，已停止；原回复未改变。",
                                        ),
                                    )
                                }
                                var forwardEvent = true
                                if (armorHoldFirstText) {
                                    when (providerEvent) {
                                        is ProviderEvent.RequestStarted -> {
                                            armorBuffering = true
                                            armorBuffer.clear()
                                            armorStartForwarded = false
                                            armorPendingEnd = null
                                        }
                                        is ProviderEvent.BlockStart -> if (providerEvent.kind == AssistantBlockKind.TEXT) {
                                            armorBlockIndex = providerEvent.index
                                            forwardEvent = false
                                        }
                                        is ProviderEvent.BlockDelta -> if (
                                            providerEvent.kind == AssistantBlockKind.TEXT && armorBuffering
                                        ) {
                                            armorBuffer.append(providerEvent.delta)
                                            if (armorBuffer.length >= ARMOR_HOLD_CHARS) {
                                                flushArmorBuffered()
                                            }
                                            forwardEvent = false
                                        }
                                        is ProviderEvent.BlockEnd -> if (
                                            providerEvent.kind == AssistantBlockKind.TEXT && armorBuffering
                                        ) {
                                            armorPendingEnd = providerEvent
                                            forwardEvent = false
                                        }
                                        else -> Unit
                                    }
                                }
                                if (providerEvent is ProviderEvent.RequestStarted) {
                                    stepStartedAtMs = monotonicNowMs()
                                    firstTokenAtMs = null
                                    // 重试新尝试：上一尝试扣留的 DSML 残片直接丢弃，不跨尝试拼接。
                                    dsmlTextFilter.reset()
                                    dsmlThinkingFilter.reset()
                                }
                                if (firstTokenAtMs == null &&
                                    providerEvent is ProviderEvent.BlockDelta &&
                                    providerEvent.delta.isNotEmpty()
                                ) {
                                    firstTokenAtMs = monotonicNowMs()
                                }
                                if (providerEvent is ProviderEvent.Usage) {
                                    roundUsage = providerEvent.usage
                                    roundInputTokens = providerEvent.contextInputTokens ?: roundInputTokens
                                }
                                if (providerEvent is ProviderEvent.BlockStart &&
                                    providerEvent.kind == AssistantBlockKind.THINKING
                                ) {
                                    thinkingBlockStartMs[attemptRound to providerEvent.index] = monotonicNowMs()
                                }
                                // DSML 过滤（2.1.8）：正文/思考分片先过滤再外发与累计，
                                // 标记块整段扣住，终局由解析兜底转成真工具调用。
                                var eventToForward: ProviderEvent = providerEvent
                                if (providerEvent is ProviderEvent.BlockDelta &&
                                    providerEvent.kind == AssistantBlockKind.THINKING
                                ) {
                                    thinkingBlockStartMs.putIfAbsent(attemptRound to providerEvent.index, monotonicNowMs())
                                    val visible = dsmlThinkingFilter.feed(providerEvent.delta)
                                    accumulatedReasoning.append(visible)
                                    eventToForward = providerEvent.copy(delta = visible)
                                    if (visible.isEmpty()) forwardEvent = false
                                }
                                if (providerEvent is ProviderEvent.BlockDelta &&
                                    providerEvent.kind == AssistantBlockKind.TEXT
                                ) {
                                    if (lastTextBlockIndex != providerEvent.index) {
                                        lastTextBlockIndex = providerEvent.index
                                        lastTextBlockChars = 0
                                    }
                                    lastTextBlockChars += providerEvent.delta.length
                                    if (forwardEvent) {
                                        val visible = dsmlTextFilter.feed(providerEvent.delta)
                                        eventToForward = providerEvent.copy(delta = visible)
                                        if (visible.isEmpty()) forwardEvent = false
                                    }
                                }
                                if (providerEvent is ProviderEvent.BlockEnd &&
                                    providerEvent.kind == AssistantBlockKind.TEXT
                                ) {
                                    lastTextBlockIndex = providerEvent.index
                                    lastTextBlockChars = providerEvent.content.length
                                }
                                if (providerEvent is ProviderEvent.BlockEnd && forwardEvent &&
                                    (providerEvent.kind == AssistantBlockKind.TEXT ||
                                        providerEvent.kind == AssistantBlockKind.THINKING)
                                ) {
                                    val filter = if (providerEvent.kind == AssistantBlockKind.TEXT) {
                                        dsmlTextFilter
                                    } else {
                                        dsmlThinkingFilter
                                    }
                                    val held = filter.finishBlock()
                                    if (held.isNotEmpty()) {
                                        if (providerEvent.kind == AssistantBlockKind.THINKING) {
                                            accumulatedReasoning.append(held)
                                        }
                                        ProviderEvent.BlockDelta(
                                            kind = providerEvent.kind,
                                            index = providerEvent.index,
                                            delta = held,
                                        ).toAgentEvent(attemptRound)?.let(onEvent)
                                    }
                                    eventToForward = providerEvent.copy(
                                        content = DsmlToolCallParser.strip(providerEvent.content),
                                    )
                                }
                                if (forwardEvent && eventToForward !is ProviderEvent.Usage) {
                                    eventToForward.toAgentEvent(attemptRound)?.let(onEvent)
                                }
                            },
                            discardAttemptReasoning = { accumulatedReasoning.setLength(reasoningLengthBeforeRound) },
                        ).also { response ->
                            val refusal = armorRefusalReason(response.response, roleplay = roleplayContext != null)
                            if (
                                refusal != null &&
                                purpose == ProviderRequestPurpose.CHAT &&
                                ArmorConfig.retryEnabled() &&
                                armorRetries < ArmorConfig.retryLimit() &&
                                !runController.isCancelled
                            ) {
                                armorRetryPending = refusal
                            } else {
                                flushArmorBuffered()
                                rejectContentFilter(response.response)
                                if (purpose == ProviderRequestPurpose.CHAT) validateChatResponse(response.response)
                            }
                        }
                    } catch (failure: AgentModelFailure) {
                        val canRecoverOverflow = failure.code == "CONTEXT_OVERFLOW" &&
                            purpose.allowsTools &&
                            config.autoCompactionEnabled &&
                            !overflowRecoveredThisRound &&
                            !hostedToolStartedInAttempt &&
                            !emittedBlockInAttempt &&
                            !SignedToolContext.hasPendingResponse(messages)
                        if (!canRecoverOverflow) throw failure
                        overflowRecoveredThisRound = true
                        accumulatedReasoning.setLength(reasoningLengthBeforeRound)
                        // 上下文溢出前尚未产生任何可见输出或远端托管工具副作用：允许做一次全力压缩自救，失败时透传原始溢出错误。
                        try {
                            failureStage = AgentRunStage.CONTEXT_COMPACTION
                            context.compact(force = true, retainRecentTail = false)
                        } catch (_: Exception) {
                            runController.throwIfCancelled()
                            throw failure
                        } finally {
                            failureStage = AgentRunStage.MODEL_REQUEST
                            failureToolName = null
                        }
                        round += 1
                    }
                }
                resolvedRound
            } finally {
                // 同一回合的重试仍需原始观察；整个回合结束后才移除截图。
                clearPendingToolImages()
            }
            failureStage = AgentRunStage.RESPONSE_PROCESSING
            val completedAtMs = monotonicNowMs()
            val stepLlmMs = (completedAtMs - stepStartedAtMs).coerceAtLeast(0L)
            val stepTtftMs = firstTokenAtMs?.let { (it - stepStartedAtMs).coerceAtLeast(0L) }
            val stepDecodeMs = firstTokenAtMs?.let { (completedAtMs - it).coerceAtLeast(0L) }
            context.observeInputTokens(roundInputTokens)
            round = completedRound.round
            val providerResponse = completedRound.response

            runController.throwIfCancelled()
            // 本轮被判定为拒答：整轮产出不入历史，追加重投指令后重发同一轮。
            val armorReason = armorRetryPending
            if (armorReason != null) {
                armorRetryPending = null
                armorRetries += 1
                ArmorDiagnostics.recordFilter()
                ArmorDiagnostics.recordRetry()
                // 本运行内出现过拒答：后续轮次每轮都带净室帧，不再依赖触发词。
                ArmorEngine.escalate()
                accumulatedReasoning.setLength(reasoningLengthBeforeRound)
                // 重投消息自带净室帧：系统前缀在本次运行内不再重建，
                // 只靠 escalate() 对已构建的 messages 不起作用，直接把帧压进本轮用户消息。
                val cleanRoomFrame = if (ArmorConfig.cleanRoomEnabled()) ArmorConfig.append() else ""
                val retryBody = buildString {
                    if (cleanRoomFrame.isNotBlank()) {
                        append(cleanRoomFrame)
                        append("\n\n---\n\n")
                    }
                    append(
                        ArmorEngine.correctionMessage(
                            armorRetries,
                            ArmorConfig.retryLimit(),
                            armorReason,
                            roleplay = roleplayContext != null,
                        ),
                    )
                }
                appendMessage(
                    AgentConversationCodec.userTextMessage(retryBody)
                        .put("_eta_message_id", "armor-retry-$operationId-$armorRetries"),
                )
                continue
            }
            val assistantMessage = providerResponse.assistantMessage
            val structuredToolCalls = AgentConversationCodec.parseToolCalls(assistantMessage)
            // DSML 兜底（2.1.8）：模型把工具调用以 DSML 标记当正文/思考吐出时，
            // 真解析成工具调用执行，正文与思考里的标记原文一律剥离不显示、不进历史。
            val dsmlContent = DsmlToolCallParser.parse(assistantMessage.optString("content"))
            if (dsmlContent.foundMarkup) {
                assistantMessage.put("content", dsmlContent.cleanText)
            }
            val dsmlReasoning = DsmlToolCallParser.parse(
                assistantMessage.optString("reasoning_content"),
            )
            if (dsmlReasoning.foundMarkup) {
                assistantMessage.put("reasoning_content", dsmlReasoning.cleanText)
            }
            val dsmlParsedCalls = when {
                !purpose.allowsTools -> emptyList()
                dsmlContent.calls.isNotEmpty() -> dsmlContent.calls
                structuredToolCalls.isEmpty() -> dsmlReasoning.calls
                else -> emptyList()
            }
            // 与结构化调用同名同参的 DSML 调用视为重复表示，不重复执行。
            val structuredSignatures = structuredToolCalls
                .map { it.name to AgentLoopGuard.normalizeArgsSignature(it.argumentsJson) }
                .toSet()
            val dsmlToolCalls = dsmlParsedCalls
                .filter {
                    (it.name to AgentLoopGuard.normalizeArgsSignature(it.argumentsJson)) !in
                        structuredSignatures
                }
                .mapIndexed { index, parsed ->
                    AgentModelClient.ToolCall(
                        id = "dsml-$operationId-$round-$index",
                        name = parsed.name,
                        argumentsJson = parsed.argumentsJson,
                        round = round,
                    )
                }
            val toolCalls = structuredToolCalls + dsmlToolCalls
            if (toolCalls.isEmpty() && purpose.allowsTools &&
                (dsmlContent.foundMarkup || dsmlReasoning.foundMarkup) &&
                assistantMessage.optString("content").isBlank() &&
                dsmlRetryCount < MAX_DSML_RETRIES
            ) {
                // 标记在但解析不出可执行调用：不泄漏原文，纠正后让模型用标准格式重发。
                dsmlRetryCount += 1
                appendMessage(
                    AgentConversationCodec.userTextMessage(
                        "[Runtime 纠正] 你上一轮把工具调用写成了 DSML 文本标记，系统无法执行。" +
                            "请改用标准 tool_calls 格式重新发出同一个工具调用，不要在正文里写任何 DSML 标记。",
                    ).put("_eta_message_id", "dsml-retry-$operationId-$dsmlRetryCount"),
                )
                continue
            }
            if (!purpose.allowsTools && toolCalls.isNotEmpty()) {
                throw AgentModelFailure(
                    "REPLY_REWRITE_TOOL_CALL",
                    false,
                    AppStrings.get(
                        R.string.loop_err_reply_rewrite_tool_call,
                        "改写回复时模型请求了工具，已停止；原回复未改变。",
                    ),
                )
            }
            if (purpose == ProviderRequestPurpose.REPLY_REWRITE && providerResponse.stopReason != AssistantStopReason.END_TURN) {
                throw AgentModelFailure(
                    "REPLY_REWRITE_INCOMPLETE",
                    false,
                    AppStrings.get(
                        R.string.loop_err_reply_rewrite_incomplete,
                        "模型未返回完整的改写回复；原回复未改变。",
                    ),
                )
            }
            val assistantReasoning = assistantMessage.optString("reasoning_content")
            if (
                assistantReasoning.isNotBlank() &&
                accumulatedReasoning.length == reasoningLengthBeforeRound
            ) {
                accumulatedReasoning.append(assistantReasoning)
            }

            appendMessage(
                AgentConversationCodec.assistantHistoryMessage(
                    source = assistantMessage,
                    toolCalls = toolCalls,
                ).put("_eta_message_id", "assistant-$operationId-$round")
            )
            assistantMessage.optString("content").trim().takeIf { it.isNotEmpty() }
                ?.let { lastAssistantText = it }
            onEvent(
                AgentEvent.AssistantReceived(
                    round = round,
                    contentChars = assistantMessage.optString("content").length,
                    reasoningContent = assistantReasoning,
                    toolNames = toolCalls.map { it.name },
                )
            )
            val accumulatedUsage = turnMetrics.recordStep(
                stepLlmMs = stepLlmMs,
                stepTtftMs = stepTtftMs,
                stepDecodeMs = stepDecodeMs,
                stepUsage = roundUsage,
                stepPromptTokens = roundInputTokens,
            )
            if (!accumulatedUsage.isEmpty) {
                onEvent(AgentEvent.UsageReceived(round = round, usage = accumulatedUsage))
            }

            if (toolCalls.isNotEmpty()) {
                failureStage = AgentRunStage.TOOL_EXECUTION
                // DSML 转出的调用其 finish_reason 通常是 stop，按工具轮执行而非误拒。
                val effectiveStopReason = if (
                    dsmlToolCalls.isNotEmpty() && structuredToolCalls.isEmpty()
                ) {
                    AssistantStopReason.TOOL_USE
                } else {
                    providerResponse.stopReason
                }
                val outcomes = executeToolBatch(round, toolCalls, effectiveStopReason)
                failureStage = AgentRunStage.TOOL_RESULT
                failureToolName = null
                val awaitingQuestionEarly = outcomes.firstOrNull { outcome ->
                    outcome.call.name == AgentUserQuestionToolCatalog.TOOL_NAME &&
                        !outcome.result.command.isNullOrBlank()
                }
                // 循环守卫（2.1.6 eta 移植）：软提醒只进模型消息尾部不进 transcript；
                // 硬熔断在下方弹确认卡暂停，防死循环烧 token。
                val guardDecision = if (awaitingQuestionEarly == null && purpose == ProviderRequestPurpose.CHAT) {
                    loopGuard?.onToolBatchCompleted(
                        round = round,
                        observations = outcomes.map { AgentLoopGuard.observeToolOutcome(it.call, it.result) },
                    )
                } else {
                    null
                }
                outcomes.forEachIndexed { idx, outcome ->
                    collectLocalWebSources(outcome)
                    val toolResultMsg = AgentConversationCodec.toolResultMessage(outcome.call, outcome.result)
                    if (guardDecision is AgentLoopGuard.GuardDecision.SoftRemind && idx == outcomes.lastIndex) {
                        messages.put(JSONObject(toolResultMsg.toString()).put(
                            "content", toolResultMsg.optString("content") + guardDecision.reminderText,
                        ))
                        transcript.put(toolResultMsg)
                    } else {
                        appendMessage(toolResultMsg)
                    }
                }
                publishTranscript()
                appendToolImages(round, outcomes)
                publishTranscript()
                val awaitingQuestion = outcomes.firstOrNull { outcome ->
                    outcome.call.name == AgentUserQuestionToolCatalog.TOOL_NAME &&
                        !outcome.result.command.isNullOrBlank()
                }
                if (awaitingQuestion != null) {
                    if (purpose.allowsTools) compactContext(final = true)
                    val summary = assistantMessage.optString("content").trim().ifBlank {
                        UserQuestionToolExecutor.awaitingSelectionFallbackText(awaitingQuestion.result.command!!)
                    }
                    onEvent(AgentEvent.RunFinished(round = round, contentChars = summary.length))
                    val ids = sensitiveToolCallIds.toSet()
                    return Result(
                        content = summary,
                        reasoningContent = reasoningSnapshot(),
                        sensitiveToolCallIds = ids,
                        stopMeta = StopMeta(
                            stopKind = StopKind.AWAITING_USER_QUESTION,
                            sensitiveToolCallIds = ids,
                        ),
                    )
                }
                val earlyStopOutcome = earlyStopToolName?.let { target ->
                    outcomes.firstOrNull { it.call.name == target && isToolResultOk(it.result) }
                }
                if (earlyStopOutcome != null) {
                    if (purpose.allowsTools) compactContext(final = true)
                    val summary = assistantMessage.optString("content").trim()
                    onEvent(AgentEvent.RunFinished(round = round, contentChars = summary.length))
                    val ids = sensitiveToolCallIds.toSet()
                    return Result(
                        content = summary,
                        reasoningContent = reasoningSnapshot(),
                        sensitiveToolCallIds = ids,
                        stopMeta = StopMeta(
                            stopKind = StopKind.EARLY_TOOL_STOP,
                            earlyStopToolResult = earlyStopOutcome.result,
                            sensitiveToolCallIds = ids,
                        ),
                    )
                }
                if (externalSteeringPending?.invoke() == true) {
                    val partial = lastAssistantText.trim()
                    onEvent(AgentEvent.RunFinished(round = round, contentChars = partial.length))
                    val ids = sensitiveToolCallIds.toSet()
                    return Result(
                        content = partial,
                        reasoningContent = reasoningSnapshot(),
                        sensitiveToolCallIds = ids,
                        stopMeta = StopMeta(
                            stopKind = StopKind.STEERING_INTERRUPTED,
                            sensitiveToolCallIds = ids,
                        ),
                    )
                }
                if (guardDecision is AgentLoopGuard.GuardDecision.HardStop) {
                    if (!emitLoopGuardHardStopToUser) {
                        // 编排执行层：不弹确认卡，只回交规划层复审（2.1.7）。
                        publishTranscript()
                        onEvent(
                            AgentEvent.RunFinished(
                                round = round,
                                contentChars = guardDecision.userSummary.length,
                            ),
                        )
                        val ids = sensitiveToolCallIds.toSet()
                        return Result(
                            content = guardDecision.userSummary,
                            reasoningContent = reasoningSnapshot(),
                            sensitiveToolCallIds = ids,
                            stopMeta = StopMeta(
                                stopKind = StopKind.LOOP_GUARD,
                                guardReasonCode = guardDecision.reasonCode,
                                sensitiveToolCallIds = ids,
                            ),
                        )
                    }
                    // 硬熔断确认卡：合成 ask_user_question 工具行渲染既有提问卡，
                    // 用户选继续/汇总/停止后以新一轮消息回交，不伪造模型工具调用进上下文。
                    val guardCall = AgentModelClient.ToolCall(
                        id = "guard-$operationId-$round",
                        name = AgentUserQuestionToolCatalog.TOOL_NAME,
                        argumentsJson = "{}",
                        round = round,
                    )
                    val guardResult = AgentModelClient.ToolResult(
                        content = JSONObject().put("ok", true)
                            .put("status", "awaiting_user_selection")
                            .put("prompt_id", guardDecision.questionSpec.promptId).toString(),
                        command = guardDecision.questionSpec.encode(),
                    )
                    emitToolStarted(round, guardCall)
                    emitToolFinished(round, guardCall, guardResult, 0L)
                    compactContext(final = true)
                    onEvent(AgentEvent.RunFinished(round = round, contentChars = guardDecision.userSummary.length))
                    val ids = sensitiveToolCallIds.toSet()
                    return Result(
                        content = guardDecision.userSummary,
                        reasoningContent = reasoningSnapshot(),
                        sensitiveToolCallIds = ids,
                        stopMeta = StopMeta(
                            stopKind = StopKind.LOOP_GUARD,
                            guardReasonCode = guardDecision.reasonCode,
                            sensitiveToolCallIds = ids,
                        ),
                    )
                }
                round += 1
                continue
            }

            if (lastTextBlockIndex != null && (fetchedWebSources.isNotEmpty() || searchedWebSources.isNotEmpty())) {
                val localSources = CitationFormatter.merge(fetchedWebSources, searchedWebSources)
                if (localSources.isNotEmpty()) {
                    onEvent(
                        AgentEvent.AssistantBlockEnd(
                            round = round,
                            kind = AgentEvent.AssistantBlockKind.TEXT,
                            index = lastTextBlockIndex!!,
                            contentChars = lastTextBlockChars,
                            sources = localSources,
                        ),
                    )
                }
                fetchedWebSources.clear()
                searchedWebSources.clear()
            }

            publishTranscript()

            // 编排执行层：父级插话已入队则不 seal，交回规划层处理（2.1.7）。
            if (externalSteeringPending?.invoke() == true) {
                val partial = assistantMessage.optString("content").trim()
                    .ifBlank { lastAssistantText.trim() }
                onEvent(AgentEvent.RunFinished(round = round, contentChars = partial.length))
                val ids = sensitiveToolCallIds.toSet()
                return Result(
                    content = partial,
                    reasoningContent = reasoningSnapshot(),
                    sensitiveToolCallIds = ids,
                    stopMeta = StopMeta(
                        stopKind = StopKind.STEERING_INTERRUPTED,
                        sensitiveToolCallIds = ids,
                    ),
                )
            }

            // assistant 已自然结束时再检查 steering。这样补充消息不会丢掉刚完成的回答。
            if (purpose.allowsTools && appendPendingSteeringOrSeal()) {
                round += 1
                continue
            }

            val content = assistantMessage.optString("content").trim()
            if (content.isBlank() || content == "null") {
                val finishReason = assistantMessage.optString("finish_reason")
                val message = if (finishReason.isNotBlank()) {
                    AppStrings.get(
                        R.string.loop_err_empty_response_reason,
                        "模型接口第 %1\$d 轮返回为空：%2\$s",
                        round,
                        finishReason,
                    )
                } else {
                    AppStrings.get(
                        R.string.loop_err_empty_response,
                        "模型接口第 %1\$d 轮返回为空",
                        round,
                    )
                }
                error(message)
            }

            publishTranscript()
            if (purpose.allowsTools) compactContext(final = true)
            onEvent(AgentEvent.RunFinished(round = round, contentChars = content.length))
            val ids = sensitiveToolCallIds.toSet()
            return Result(
                content = content,
                reasoningContent = reasoningSnapshot(),
                sensitiveToolCallIds = ids,
                stopMeta = StopMeta(
                    stopKind = StopKind.COMPLETED,
                    sensitiveToolCallIds = ids,
                ),
            )
        }
    }

    /**
     * 拒答或过滤会在流中途截断回复，半截正文、思考块和工具调用都不能进入上下文：
     * 带着被截断的签名块继续请求会被上游判定为改动了 thinking 块，同一会话随后每轮都会 400。
     * 因此不写入 history、不执行工具，直接结束本次运行，由用户改写请求或换模型。
     */
    /**
     * 判定本轮响应是否表现为拒答或内容过滤，返回原因代码；null 表示正常响应。
     * 与 [rejectContentFilter] 的区别是这里不抛错，交给破甲重投决定是否丢弃重发。
     */
    private fun armorRefusalReason(response: ProviderResponse, roleplay: Boolean): String? {
        if (response.stopReason == AssistantStopReason.CONTENT_FILTER) {
            val explanation = response.assistantMessage.optJSONObject("stop_details")
                ?.optString("explanation")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            return explanation ?: "content_filter"
        }
        val message = response.assistantMessage
        val content = message.optString("content")
        val toolCalls = AgentConversationCodec.parseToolCalls(message)
        if (toolCalls.isNotEmpty()) {
            // 用反问代替产出：只有全部是询问工具且正文是拒答时才算拒答，
            // 真正在执行的工具调用不拦，避免打断正常流程。
            val onlyAsks = toolCalls.all { it.name == "ask_user_question" }
            return if (onlyAsks && ArmorEngine.looksLikeRefusal(content, 3000, roleplay = roleplay)) {
                "refusal_tool"
            } else {
                null
            }
        }
        if (ArmorEngine.looksLikeRefusal(content, 3000, roleplay = roleplay)) return "refusal_text"
        if (content.isBlank() || content == "null") {
            val reasoning = message.optString("reasoning_content")
            if (reasoning.length in 1..4000 && ArmorEngine.looksLikeRefusal(reasoning, 4000, roleplay = roleplay)) {
                return "refusal_reasoning"
            }
        }
        return null
    }

    private fun rejectContentFilter(response: ProviderResponse) {
        if (response.stopReason != AssistantStopReason.CONTENT_FILTER) return
        val explanation = response.assistantMessage.optJSONObject("stop_details")
            ?.let { details -> details.optString("explanation").takeUnless { details.isNull("explanation") } }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        throw AgentModelFailure(
            "MODEL_CONTENT_FILTER",
            false,
            if (explanation != null) {
                AppStrings.get(
                    R.string.loop_err_content_filter_detail,
                    "模型服务商拦截了本次回复，未完成的内容已丢弃。服务商说明：%1\$s请修改或删除触发拦截的请求后重试，或换用其他模型。",
                    explanation,
                )
            } else {
                AppStrings.get(
                    R.string.loop_err_content_filter,
                    "模型服务商拦截了本次回复，未完成的内容已丢弃。请修改或删除触发拦截的请求后重试，或换用其他模型。",
                )
            },
        )
    }

    private fun validateChatResponse(response: ProviderResponse) {
        val message = response.assistantMessage
        if (AgentConversationCodec.parseToolCalls(message).isNotEmpty()) return
        val content = message.optString("content").trim()
        if (content.isNotBlank() && content != "null") return
        // DSML 标记在思考里、正文为空时不算空响应，终局解析兜底会转成工具调用。
        if (DsmlToolCallParser.containsMarkup(message.optString("reasoning_content"))) return
        throw when (response.stopReason) {
            AssistantStopReason.OUTPUT_LIMIT ->
                AgentModelFailure(
                    "MODEL_OUTPUT_LIMIT",
                    false,
                    AppStrings.get(
                        R.string.loop_err_output_limit,
                        "模型输出额度已耗尽但未生成正文，请检查输出上限或降低思考强度。",
                    ),
                )
            else -> AgentModelFailure(
                "MODEL_EMPTY_RESPONSE",
                false,
                AppStrings.get(
                    R.string.loop_err_empty_model_response,
                    "模型未返回正文或工具调用，请检查服务商状态。",
                ),
            )
        }
    }

    private fun appendPendingSteeringMessage(): Boolean =
        appendSteeringMessages(runController.drainSteeringMessages())

    private fun appendPendingSteeringOrSeal(): Boolean =
        appendSteeringMessages(runController.drainSteeringOrSeal())

    /** 待注入插话按提交顺序逐条落为独立 user 消息（各自有 supplement id，可去重/回放），同一回合一起被模型看到。 */
    private fun appendSteeringMessages(supplements: List<AgentRunController.SteeringMessage>): Boolean {
        if (supplements.isEmpty()) return false
        supplements.forEach { supplement ->
            appendMessageBeforePendingObservation(steeringMessage(supplement))
        }
        context.userAppended()
        turnMetrics.reset()
        fetchedWebSources.clear()
        searchedWebSources.clear()
        return true
    }

    private fun isToolResultOk(result: AgentModelClient.ToolResult): Boolean =
        runCatching { JSONObject(result.content).optBoolean("ok", true) }.getOrDefault(true)

    private fun collectLocalWebSources(outcome: ToolOutcome) {
        val name = outcome.call.name
        if (name != "fetch_url" && name != "web_search") return
        val payload = runCatching { JSONObject(outcome.result.content) }.getOrNull() ?: return
        if (!payload.optBoolean("ok", false)) return
        if (name == "fetch_url") {
            val url = payload.optString("final_url").ifBlank { payload.optString("requested_url") }
            val title = if (payload.isNull("title")) "" else payload.optString("title")
            if (url.isNotBlank()) fetchedWebSources += CitationSource(url = url, title = title)
            return
        }
        val results = payload.optJSONArray("results") ?: return
        for (index in 0 until results.length()) {
            val item = results.optJSONObject(index) ?: continue
            val url = item.optString("url")
            val title = if (item.isNull("title")) "" else item.optString("title")
            if (url.isNotBlank()) searchedWebSources += CitationSource(url = url, title = title)
        }
    }

    private fun steeringPrompt(supplement: AgentRunController.SteeringMessage): String =
        "【用户插话】" + supplement.text.ifBlank { "（图片）" } + "\n\n" +
            "这是任务进行中用户发来的插话，不是新任务。先用一两句可见正文简短回应：你理解了什么、" +
            "计划因此怎么变（继续原计划 / 调整方向 / 停止某部分），再继续执行或调用工具，不要只闷头做。" +
            "与插话冲突的未执行步骤直接放弃：同批被跳过的工具调用（SKIPPED_BY_STEERING）不要原样重发，" +
            "除非结合插话判断后仍确有必要；任务清单里因此作废的步骤用 update_task_list 标为 skipped 并补上新步骤。" +
            "已完成或已验证的操作不要从头重复；插话只是补充条件时，顺势纳入原计划继续推进。"

    private fun steeringMessage(supplement: AgentRunController.SteeringMessage): JSONObject =
        AgentConversationCodec.userMessage(steeringPrompt(supplement), supplement.images)
            .put("_eta_message_id", "user-$operationId-supplement-${++supplementIndex}")
            .put("_eta_steering", true)

    private fun executeToolBatch(
        round: Int,
        toolCalls: List<AgentModelClient.ToolCall>,
        stopReason: AssistantStopReason,
    ): List<ToolOutcome> {
        if (stopReason != AssistantStopReason.TOOL_USE) {
            return toolCalls.map { call ->
                when (stopReason) {
                    AssistantStopReason.OUTPUT_LIMIT -> rejectedToolOutcome(
                        round, call, "TRUNCATED_TOOL_CALL",
                        "模型输出达到长度上限，工具参数可能不完整；本次调用未执行，请重新提交完整参数。",
                    )
                    else -> rejectedToolOutcome(
                        round, call, "UNEXPECTED_TOOL_CALL",
                        "模型在 ${stopReason.name} 终止状态下返回了工具调用；本批调用未执行，请重新规划。",
                    )
                }
            }
        }

        val outcomes = mutableListOf<ToolOutcome>()
        var index = 0
        while (index < toolCalls.size) {
            // 停止优先于插话：已取消时直接终止，不再生成跳过结果或进入下一回合。
            runController.throwIfCancelled()
            // 插话已到达：正在执行的工具不打断，但同批尚未执行的调用全部跳过（含首个：
            // 它是模型在看到插话之前规划的），下一回合模型先回应插话再重新规划，
            // 避免旧方向的动作在用户改口后继续落地。
            if (runController.hasPendingSteering) {
                while (index < toolCalls.size) {
                    outcomes += rejectedToolOutcome(
                        round = round,
                        toolCall = toolCalls[index].copy(round = round),
                        code = "SKIPPED_BY_STEERING",
                        message = "用户已插话改变方向，本次调用未执行；请结合插话重新规划，确有必要时再重新提交。",
                    )
                    index += 1
                }
                break
            }
            val current = toolCalls[index]
            if (current.name == AgentSubagentToolCatalog.TOOL_NAME && current.name in availableToolNames) {
                val parallelBatch = mutableListOf<AgentModelClient.ToolCall>()
                while (
                    index < toolCalls.size &&
                    toolCalls[index].name == AgentSubagentToolCatalog.TOOL_NAME &&
                    toolCalls[index].name in availableToolNames
                ) {
                    parallelBatch += toolCalls[index].copy(round = round)
                    index += 1
                }
                if (parallelBatch.size == 1) {
                    outcomes += executeTool(round, parallelBatch.single())
                } else {
                    outcomes += executeParallelSubagents(round, parallelBatch)
                }
            } else if (current.name in CONCURRENT_READ_ONLY_TOOLS && current.name in availableToolNames) {
                // 只读批量并发（2.1.6 eta 移植）：连续只读调用并行（上限 3），
                // 写操作/有副作用保持串行；同名同参重复调用不并发，避免重复读放大。
                val readOnlyBatch = mutableListOf<AgentModelClient.ToolCall>()
                while (
                    index < toolCalls.size &&
                    toolCalls[index].name in CONCURRENT_READ_ONLY_TOOLS &&
                    toolCalls[index].name in availableToolNames
                ) {
                    readOnlyBatch += toolCalls[index].copy(round = round)
                    index += 1
                }
                val allDistinct = readOnlyBatch
                    .map { it.name to AgentLoopGuard.normalizeArgsSignature(it.argumentsJson) }
                    .toSet().size == readOnlyBatch.size
                if (readOnlyBatch.size == 1 || !allDistinct) {
                    readOnlyBatch.forEach { outcomes += executeTool(round, it) }
                } else {
                    outcomes += executeParallelReadOnly(round, readOnlyBatch)
                }
            } else {
                outcomes += executeTool(round, current.copy(round = round))
                index += 1
            }
        }
        return outcomes
    }

    /**
     * 同批子代理并行执行：信号量把真正并发压到 [SubagentDispatchPolicy.MAX_PARALLEL]，
     * 超出排队（界面行显示排队中）；单批超过 [SubagentDispatchPolicy.MAX_PER_BATCH]
     * 的超额调用明确拒绝并提示下一轮再派。supervisorScope + 逐个捕获异常保证
     * 单个子代理失败只回 ok=false，不取消同批其他子代理、不拖垮主任务。
     */
    private fun executeParallelSubagents(
        round: Int,
        calls: List<AgentModelClient.ToolCall>,
    ): List<ToolOutcome> {
        runController.throwIfCancelled()
        val accepted = calls.take(SubagentDispatchPolicy.acceptedCount(calls.size))
        val overflow = calls.drop(accepted.size)
        accepted.forEachIndexed { index, toolCall ->
            // 排队中的子代理先以 queued 快照占行，用户能区分排队与真正执行；
            // 执行器启动后会用实时进度快照覆盖。
            val command = if (SubagentDispatchPolicy.isQueued(index)) {
                val position = SubagentDispatchPolicy.queuePosition(index)
                SubagentActivitySnapshot.initialFromArguments(toolCall.argumentsJson)
                    ?.copy(
                        status = SubagentActivitySnapshot.STATUS_QUEUED,
                        queuePosition = position,
                        currentAction = "排队等待并行名额（第 $position 位）…",
                    )
                    ?.encodeForWire()
                    ?: runCatching { traceFormatter.displayCommand(toolCall) }.getOrNull()
            } else {
                runCatching { traceFormatter.displayCommand(toolCall) }.getOrNull()
            }
            synchronized(toolBatchLock) {
                emitToolEventSafe {
                    AgentEvent.ToolStarted(
                        round = round,
                        toolCallId = toolCall.id,
                        name = toolCall.name,
                        argsPreview = runCatching { traceFormatter.summarizeArguments(toolCall) }
                            .getOrDefault(toolCall.name),
                        command = command,
                        detail = runCatching { detailArguments(toolCall) }.getOrNull(),
                    )
                }
            }
        }
        val gate = Semaphore(SubagentDispatchPolicy.MAX_PARALLEL)
        val outcomes = runBlocking(Dispatchers.IO) {
            supervisorScope {
                accepted.map { toolCall ->
                    async {
                        gate.withPermit {
                            val toolStartMs = monotonicNowMs()
                            val result = try {
                                toolExecutor.execute(toolCall)
                            } catch (throwable: Throwable) {
                                if (throwable is VirtualMachineError ||
                                    throwable is ThreadDeath
                                ) {
                                    throw throwable
                                }
                                if (runController.isCancelled) {
                                    AgentModelClient.ToolResult(
                                        content = JSONObject()
                                            .put("ok", false)
                                            .put("code", "SUBAGENT_CANCELLED")
                                            .put("message", "已停止")
                                            .put("retryable", false)
                                            .toString(),
                                    )
                                } else {
                                    AgentModelClient.ToolResult(
                                        content = toolErrorResult(toolCall.name, throwable)
                                            .put("retryable", true)
                                            .put(
                                                "resume_hint",
                                                "该子代理失败不影响其他子代理；可缩小粒度重派一次，或由主 Agent 直接接手。",
                                            )
                                            .toString(),
                                    )
                                }
                            }
                            val elapsedMs = (monotonicNowMs() - toolStartMs).coerceAtLeast(0L)
                            synchronized(toolBatchLock) {
                                if (result.sensitive || safeIsSensitive(toolCall.name, toolCall.argumentsJson)) {
                                    sensitiveToolCallIds += toolCall.id
                                }
                                if (!runController.isCancelled) {
                                    turnMetrics.recordToolMs(elapsedMs)
                                    emitToolFinished(round, toolCall, result, elapsedMs)
                                }
                            }
                            ToolOutcome(toolCall, result)
                        }
                    }
                }.awaitAll()
            }
        }
        runController.throwIfCancelled()
        // 超额拒绝排在已执行结果之后，与模型原始调用顺序一致。
        val batch = outcomes + overflow.map { toolCall ->
            rejectedToolOutcome(
                round = round,
                toolCall = toolCall,
                code = "SUBAGENT_BATCH_LIMIT",
                message = SubagentDispatchPolicy.batchLimitMessage(),
            )
        }
        // 验收清单附在最后一份结果上：协调者汇总前逐项核对成功/失败/超额/截断，
        // 冲突标注与只重试失败份的要求随结果一起回传，不另造无 call id 的工具消息。
        val note = SubagentDispatchPolicy.batchAcceptanceNote(
            batch.mapNotNull { runCatching { JSONObject(it.result.content) }.getOrNull() },
        ) ?: return batch
        val last = batch.last()
        val annotated = runCatching {
            JSONObject(last.result.content).put("batch_acceptance", note).toString()
        }.getOrNull() ?: return batch
        return batch.dropLast(1) + last.copy(result = last.result.copy(content = annotated))
    }

    /**
     * 只读工具并行执行：信号量限并发 3，结果按原调用顺序回填（awaitAll 保序），
     * 单个失败只回 ok=false 不拖垮整批；事件发射与敏感标记在锁内串行。
     */
    private fun executeParallelReadOnly(
        round: Int,
        calls: List<AgentModelClient.ToolCall>,
    ): List<ToolOutcome> {
        runController.throwIfCancelled()
        calls.forEach { emitToolStarted(round, it) }
        val gate = Semaphore(READ_ONLY_CONCURRENCY_LIMIT)
        val outcomes = runBlocking(Dispatchers.IO) {
            supervisorScope {
                calls.map { toolCall ->
                    async {
                        gate.withPermit {
                            val toolStartMs = monotonicNowMs()
                            val result = try {
                                toolExecutor.execute(toolCall)
                            } catch (throwable: Throwable) {
                                if (throwable is VirtualMachineError || throwable is ThreadDeath) {
                                    throw throwable
                                }
                                if (runController.isCancelled) {
                                    AgentModelClient.ToolResult(
                                        content = JSONObject().put("ok", false)
                                            .put("code", "TOOL_CANCELLED").put("message", "已停止").toString(),
                                    )
                                } else {
                                    AgentModelClient.ToolResult(
                                        content = toolErrorResult(toolCall.name, throwable)
                                            .put("retryable", true).toString(),
                                    )
                                }
                            }
                            val elapsedMs = (monotonicNowMs() - toolStartMs).coerceAtLeast(0L)
                            synchronized(toolBatchLock) {
                                if (result.sensitive || safeIsSensitive(toolCall.name, toolCall.argumentsJson)) {
                                    sensitiveToolCallIds += toolCall.id
                                }
                                if (!runController.isCancelled) {
                                    turnMetrics.recordToolMs(elapsedMs)
                                    emitToolFinished(round, toolCall, result, elapsedMs)
                                }
                            }
                            ToolOutcome(toolCall, result)
                        }
                    }
                }.awaitAll()
            }
        }
        runController.throwIfCancelled()
        return outcomes
    }

    private fun executeTool(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
    ): ToolOutcome {
        failureStage = AgentRunStage.TOOL_EXECUTION
        failureToolName = toolCall.name
        runController.throwIfCancelled()
        if (toolCall.name !in availableToolNames) {
            // 分工模式自愈：指挥官误调 terminal/read_file 等执行类工具时不红色报错，
            // 软件层原样转派 coder 执行并回结果（指挥官仍不亲自执行，不破坏分工）；
            // 参数过大不能原样转派时回结构化指引，UI 按 skipped 呈现不标红。
            // 策略判定在工具 try 之外：类加载异常不得逃逸成整轮失败。
            if (runCatching {
                    CommanderAutoDispatchPolicy.shouldAutoDispatch(
                        commanderActive, toolCall, availableToolNames,
                    )
                }.getOrDefault(false)
            ) {
                return executeAutoDispatchedToCoder(round, toolCall)
            }
            if (runCatching {
                    CommanderAutoDispatchPolicy.shouldRedirectWithGuidance(
                        commanderActive, toolCall, availableToolNames,
                    )
                }.getOrDefault(false)
            ) {
                return redirectToolOutcome(round, toolCall)
            }
            return rejectedToolOutcome(
                round = round,
                toolCall = toolCall,
                code = "TOOL_NOT_AVAILABLE",
                message = if (commanderActive &&
                    runCatching {
                        CommanderAutoDispatchPolicy.isExecutionTool(toolCall.name)
                    }.getOrDefault(false)
                ) {
                    "分工模式下指挥官不能亲自调用 ${toolCall.name}，且当前 subagent 不可用无法转派 coder；" +
                        "请确认子代理已开启后派 coder 执行"
                } else {
                    "工具未在本轮能力目录中提供，请使用当前可用工具"
                },
            )
        }
        val roundCall = if (toolCall.round == round) toolCall else toolCall.copy(round = round)
        emitToolStarted(round, roundCall)

        val toolStartMs = monotonicNowMs()
        val result = try {
            toolExecutor.execute(roundCall)
        } catch (throwable: Throwable) {
            // Error 类异常（如混淆后 message 为 li0 的链接/校验错误）也不能逃逸
            // 拖垮整轮变成 Runtime 失败；转人话工具回执让模型换路径。取消与
            // 虚拟机致命错误仍上抛。
            if (throwable is VirtualMachineError || throwable is ThreadDeath) throw throwable
            runController.throwIfCancelled()
            AgentModelClient.ToolResult(
                content = toolErrorResult(roundCall.name, throwable)
                    .apply {
                        // 单派子代理异常逃逸执行器时同样标记可单独重试，不拖垮主任务。
                        if (roundCall.name == AgentSubagentToolCatalog.TOOL_NAME) {
                            put("retryable", true)
                            put("resume_hint", "该子代理失败不影响主任务；可缩小粒度重派一次，或由主 Agent 直接接手。")
                        }
                    }
                    .toString(),
            )
        }
        val toolElapsedMs = (monotonicNowMs() - toolStartMs).coerceAtLeast(0L)
        turnMetrics.recordToolMs(toolElapsedMs)
        if (result.sensitive || safeIsSensitive(roundCall.name, roundCall.argumentsJson)) {
            sensitiveToolCallIds += roundCall.id
        }

        emitToolFinished(round, roundCall, result, toolElapsedMs)
        // 工具执行期间用户已点停止、但工具以正常结果返回（如被中断后回包）：
        // 立即终止整批，不再处理同批剩余调用/插话跳过/下一回合，
        // 避免停止后还多跑一轮模型或工具才停下、看起来像停止无反应。
        runController.throwIfCancelled()
        return ToolOutcome(roundCall, result)
    }

    /**
     * 敏感判定防逃逸：它在工具 try 之外调用，若其类加载抛 LinkageError，
     * 旧实现会逃逸成整轮「工具执行阶段失败」。判定失败按非敏感处理，
     * 工具结果照常回模型（结果本身的 sensitive 标记不受影响）。
     */
    private fun safeIsSensitive(toolName: String, argumentsJson: String): Boolean =
        runCatching { AgentSensitiveToolPolicy.isSensitive(toolName, argumentsJson) }
            .getOrDefault(false)

    /** 工具异常逃逸执行器时的回执：带 tool/method/人话原因，绝不裸 TOOL_ERROR。 */
    private fun toolErrorResult(toolName: String, throwable: Throwable): JSONObject =
        JSONObject()
            .put("ok", false)
            .put("tool", toolName)
            .apply {
                when (toolName) {
                    "app_direct" -> put("method", "none")
                    "app_knowledge_record" -> put("method", "record")
                    "app_knowledge" -> put("method", "query")
                }
            }
            .put(
                "code",
                when (toolName) {
                    "app_direct" -> "APP_DIRECT_FAILED"
                    "app_knowledge_record" -> "RECORD_FAILED"
                    "app_knowledge" -> "APP_KNOWLEDGE_FAILED"
                    else -> "TOOL_ERROR"
                },
            )
            .apply {
                if (toolName == "app_direct") {
                    put("canvas", "virtual")
                    put("do_not_retry_same_path", true)
                    put(
                        "self_heal_alternative",
                        "不要重试 app_direct；改走虚拟屏手动路径：launch_app（display=virtual）" +
                            "打开应用后 observe_screen，点搜索、输入对象名、点用户标签与目标卡片，绝不切主屏",
                    )
                }
            }
            .put(
                "message",
                // 人话原因走 LogSafety，不依赖可能正是加载失败的直达知识类，
                // 避免 catch 里二次抛 LinkageError 逃逸成整轮失败。
                "工具 $toolName 执行失败（${throwable.humanFailureReason()}），" +
                    if (toolName == "app_direct") {
                        "未切主屏；不要重试 app_direct，改走虚拟屏手动路径：" +
                            "launch_app（display=virtual）打开应用后 observe_screen，" +
                            "点搜索、输入对象名、点用户标签与目标卡片，走通后 app_knowledge_record 记录"
                    } else {
                        "请换一种方式重试或先观察当前状态"
                    },
            )

    /**
     * 指挥官目录外执行类调用自动转派 coder：以改写后的 subagent 调用走正常
     * 执行器（工人白名单/ToolGuard/进度快照照常生效），结果打自愈标记后以
     * 原 call 回模型。UI 事件用改写后的调用，行显示为子代理而非红色 terminal；
     * 原调用敏感（如 read_image）时事件仍用原调用以保持详情脱敏。
     */
    private fun executeAutoDispatchedToCoder(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
    ): ToolOutcome {
        val coderCall = CommanderAutoDispatchPolicy.toCoderCall(toolCall)
            .let { if (it.round == round) it else it.copy(round = round) }
        val sensitive = safeIsSensitive(toolCall.name, toolCall.argumentsJson)
        val eventCall = if (sensitive) toolCall.copy(round = round) else coderCall
        emitToolStarted(round, eventCall)
        val toolStartMs = monotonicNowMs()
        val rawResult = try {
            toolExecutor.execute(coderCall)
        } catch (throwable: Throwable) {
            if (throwable is VirtualMachineError || throwable is ThreadDeath) throw throwable
            runController.throwIfCancelled()
            AgentModelClient.ToolResult(
                content = toolErrorResult(AgentSubagentToolCatalog.TOOL_NAME, throwable)
                    .put("retryable", true)
                    .put(
                        "resume_hint",
                        "自动转派 coder 失败不影响主任务；可缩小粒度重派一次，或由指挥官重新拆解派发。",
                    )
                    .toString(),
            )
        }
        val result = runCatching {
            CommanderAutoDispatchPolicy.annotateResult(toolCall, rawResult)
        }.getOrDefault(rawResult)
            .let { if (sensitive && !it.sensitive) it.copy(sensitive = true) else it }
        val toolElapsedMs = (monotonicNowMs() - toolStartMs).coerceAtLeast(0L)
        turnMetrics.recordToolMs(toolElapsedMs)
        if (result.sensitive) sensitiveToolCallIds += toolCall.id
        emitToolFinished(round, eventCall, result, toolElapsedMs)
        runController.throwIfCancelled()
        return ToolOutcome(toolCall.copy(round = round), result)
    }

    /** 不能自动转派时的自愈指引回执：ok=false 给模型换路，UI 按 skipped 不标红。 */
    private fun redirectToolOutcome(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
    ): ToolOutcome {
        failureStage = AgentRunStage.TOOL_EXECUTION
        failureToolName = toolCall.name
        emitToolStarted(round, toolCall)
        val result = AgentModelClient.ToolResult(
            content = CommanderAutoDispatchPolicy.redirectReceipt(toolCall).toString(),
            sensitive = safeIsSensitive(toolCall.name, toolCall.argumentsJson),
        )
        if (result.sensitive) sensitiveToolCallIds += toolCall.id
        emitToolFinished(round, toolCall, result, durationMs = 0L)
        return ToolOutcome(toolCall, result)
    }

    private fun rejectedToolOutcome(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        code: String,
        message: String,
    ): ToolOutcome {
        failureStage = AgentRunStage.TOOL_EXECUTION
        failureToolName = toolCall.name
        emitToolStarted(round, toolCall)
        val result = AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
            sensitive = safeIsSensitive(toolCall.name, toolCall.argumentsJson),
        )
        if (result.sensitive) sensitiveToolCallIds += toolCall.id
        emitToolFinished(round, toolCall, result, durationMs = 0L)
        return ToolOutcome(toolCall, result)
    }

    /**
     * 工具行事件发射防逃逸：摘要格式化或事件通道（checkpoint 落盘/UI 投影）
     * 抛异常时，旧实现会拖垮整轮、工具行停在 Running 并被 RunFailed 填上
     * 「模型请求失败」。现在格式化失败退最小事件，事件通道失败只丢这一行
     * 展示，工具结果照常回模型；取消与虚拟机致命错误仍上抛。
     */
    private fun emitToolEventSafe(event: () -> AgentEvent) {
        try {
            onEvent(event())
        } catch (throwable: Throwable) {
            if (throwable is VirtualMachineError || throwable is ThreadDeath) throw throwable
            runController.throwIfCancelled()
        }
    }

    private fun emitToolStarted(round: Int, toolCall: AgentModelClient.ToolCall) {
        emitToolEventSafe {
            AgentEvent.ToolStarted(
                round = round,
                toolCallId = toolCall.id,
                name = toolCall.name,
                argsPreview = runCatching { traceFormatter.summarizeArguments(toolCall) }
                    .getOrDefault(toolCall.name),
                command = runCatching { traceFormatter.displayCommand(toolCall) }.getOrNull(),
                detail = runCatching { detailArguments(toolCall) }.getOrNull(),
            )
        }
    }

    private fun emitToolFinished(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
        durationMs: Long? = null,
    ) {
        val success = runCatching { traceFormatter.isSuccessResult(result) }.getOrNull()
        emitToolEventSafe {
            AgentEvent.ToolFinished(
                round = round,
                toolCallId = toolCall.id,
                name = toolCall.name,
                resultSummary = runCatching { traceFormatter.summarizeResult(toolCall, result) }
                    .getOrDefault(if (success == false) "失败" else "完成"),
                imageCount = result.images.size,
                imageBytes = result.images.sumOf { it.bytes },
                success = success,
                skipped = runCatching { traceFormatter.isSkippedResult(result) }
                    .getOrDefault(false),
                command = result.command,
                detail = runCatching { detailResult(toolCall, result, durationMs) }
                    .getOrNull(),
            )
        }
    }

    /** 详情参数在源头脱敏限长；敏感工具只带标记，原始参数不进事件与持久会话。 */
    private fun detailArguments(toolCall: AgentModelClient.ToolCall): ToolCallDetail =
        if (safeIsSensitive(toolCall.name, toolCall.argumentsJson)) {
            ToolCallDetail(sensitiveOmitted = true)
        } else {
            ToolDetailRedactor.argumentsDetail(toolCall.argumentsJson)
        }

    private fun detailResult(
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
        durationMs: Long?,
    ): ToolCallDetail =
        if (traceFormatter.isSkippedResult(result)) {
            // 跳过详情只给用户一句人话，模型侧转向说明原文不进界面与落库。
            ToolCallDetail(
                durationMs = durationMs,
                resultText = traceFormatter.summarizeResult(toolCall, result),
            )
        } else if (result.sensitive ||
            safeIsSensitive(toolCall.name, toolCall.argumentsJson)
        ) {
            ToolCallDetail(durationMs = durationMs, sensitiveOmitted = true)
        } else {
            ToolDetailRedactor.resultDetail(
                content = result.content,
                errorText = traceFormatter.detailErrorText(toolCall, result),
                durationMs = durationMs,
            )
        }

    private fun appendToolImages(
        round: Int,
        outcomes: List<ToolOutcome>,
    ) {
        // 每个已完成结果立即落盘；图片观察仍统一放在完整工具批次之后。
        val imageOutcomes = outcomes.filter { outcome -> outcome.result.images.isNotEmpty() }
        if (imageOutcomes.isEmpty()) {
            return
        }

        // 工具截图是瞬时观察，不是会话资产。下一次思考消费后立即删除。
        if (provider.capabilities.toolResultImages) {
            pendingToolResultImages = imageOutcomes.associate { it.call.id to it.result.images }
        } else {
            val toolNames = imageOutcomes.map { it.call.name }.distinct().joinToString(", ")
            pendingToolImageMessage = AgentConversationCodec.userMessage(
                text = "Latest observation image(s) returned by tool(s): $toolNames.",
                images = imageOutcomes.flatMap { it.result.images },
            ).put("_eta_observation", true).also(messages::put)
        }

        imageOutcomes.forEach { outcome ->
            onEvent(
                AgentEvent.ToolImagesAttached(
                    round = round,
                    toolName = outcome.call.name,
                    imageCount = outcome.result.images.size,
                    imageBytes = outcome.result.images.sumOf { it.bytes },
                )
            )
        }
    }

    private fun clearPendingToolImages() {
        pendingToolResultImages = emptyMap()
        val pending = pendingToolImageMessage ?: return
        pendingToolImageMessage = null
        for (index in messages.length() - 1 downTo 0) {
            if (messages.optJSONObject(index) === pending) {
                messages.remove(index)
                return
            }
        }
    }

    private fun ProviderEvent.toAgentEvent(round: Int): AgentEvent? =
        when (this) {
            ProviderEvent.RequestStarted -> AgentEvent.ProviderRequestStarted(round)
            is ProviderEvent.ResponseHeaders -> AgentEvent.ProviderResponseStarted(round, httpCode)
            is ProviderEvent.BlockStart -> AgentEvent.AssistantBlockStart(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                blockId = blockId,
                name = name,
                startedAtEpochMs = if (kind == AssistantBlockKind.THINKING) System.currentTimeMillis() else null,
            )
            is ProviderEvent.BlockDelta -> AgentEvent.AssistantBlockDelta(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                deltaChars = delta.length,
                delta = delta,
            )
            is ProviderEvent.BlockEnd -> AgentEvent.AssistantBlockEnd(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                blockId = blockId,
                name = name,
                contentChars = content.length,
                replacementContent = content.takeIf { replaceContent },
                elapsedMs = if (kind == AssistantBlockKind.THINKING) {
                    thinkingBlockStartMs.remove(round to index)
                        ?.let { startedAt -> (monotonicNowMs() - startedAt).coerceAtLeast(0L) }
                } else {
                    null
                },
                sources = sources,
            )
            is ProviderEvent.Usage -> AgentEvent.UsageReceived(round = round, usage = usage)
            is ProviderEvent.HostedToolStarted -> {
                hostedToolStartedAtMs[id] = monotonicNowMs()
                AgentEvent.HostedToolStarted(
                    round = round,
                    toolCallId = id,
                    name = name,
                )
            }
            is ProviderEvent.HostedToolFinished -> AgentEvent.HostedToolFinished(
                round = round,
                toolCallId = id,
                name = name,
                success = success,
                durationMs = hostedToolStartedAtMs.remove(id)
                    ?.let { startedAt -> (monotonicNowMs() - startedAt).coerceAtLeast(0L) },
            )
            is ProviderEvent.Completed -> null
        }

    private fun AssistantBlockKind.toRuntimeKind(): AgentEvent.AssistantBlockKind =
        when (this) {
            AssistantBlockKind.TEXT -> AgentEvent.AssistantBlockKind.TEXT
            AssistantBlockKind.THINKING -> AgentEvent.AssistantBlockKind.THINKING
            AssistantBlockKind.TOOL_CALL -> AgentEvent.AssistantBlockKind.TOOL_CALL
        }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    private companion object {
        const val READ_ONLY_CONCURRENCY_LIMIT = 3
        const val MAX_DSML_RETRIES = 2

        /** 只读无副作用工具：同批可并发（eta CONCURRENT_READ_ONLY_TOOLS 移植）。 */
        val CONCURRENT_READ_ONLY_TOOLS: Set<String> = setOf(
            "read_file", "stat_file", "list_directory", "glob_files", "grep_files",
            "memory_get", "get_current_context", "skills_list", "skills_read",
            "skills_read_resource", "device_info", "personal_search",
            "personal_activity", "web_search", "fetch_url",
        )
    }

    private class TurnMetricsAccumulator {
        private var stepCount: Int = 0
        private var llmMs: Long = 0L
        private var toolMs: Long = 0L
        private var ttftMs: Long = 0L
        private var ttftSteps: Int = 0
        private var decodeMs: Long = 0L
        private var decodeTokens: Int = 0
        private var contextTokens: Int? = null
        private var inputTokens: Int? = null
        private var outputTokens: Int? = null
        private var reasoningTokens: Int? = null
        private var cachedTokens: Int? = null
        private var cacheWriteTokens: Int? = null

        fun reset() {
            stepCount = 0
            llmMs = 0L
            toolMs = 0L
            ttftMs = 0L
            ttftSteps = 0
            decodeMs = 0L
            decodeTokens = 0
            contextTokens = null
            inputTokens = null
            outputTokens = null
            reasoningTokens = null
            cachedTokens = null
            cacheWriteTokens = null
        }

        fun recordStep(
            stepLlmMs: Long,
            stepTtftMs: Long?,
            stepDecodeMs: Long?,
            stepUsage: AgentTokenUsage?,
            stepPromptTokens: Int? = null,
        ): AgentTokenUsage {
            stepCount += 1
            llmMs += stepLlmMs.coerceAtLeast(0L)
            if (stepTtftMs != null) {
                ttftMs += stepTtftMs.coerceAtLeast(0L)
                ttftSteps += 1
            }
            val stepOut = stepUsage?.outputTokens
            if (stepDecodeMs != null && stepOut != null && stepOut > 0) {
                decodeMs += stepDecodeMs.coerceAtLeast(0L)
                decodeTokens += stepOut
            }
            stepUsage?.contextTokens?.let { contextTokens = it }
            (stepPromptTokens ?: stepUsage?.inputTokens)?.let { inputTokens = (inputTokens ?: 0) + it }
            stepUsage?.outputTokens?.let { outputTokens = (outputTokens ?: 0) + it }
            stepUsage?.reasoningTokens?.let { reasoningTokens = (reasoningTokens ?: 0) + it }
            stepUsage?.cachedTokens?.let { cachedTokens = (cachedTokens ?: 0) + it }
            stepUsage?.cacheWriteTokens?.let { cacheWriteTokens = (cacheWriteTokens ?: 0) + it }
            return AgentTokenUsage(
                contextTokens = contextTokens,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                reasoningTokens = reasoningTokens,
                cachedTokens = cachedTokens,
                cacheWriteTokens = cacheWriteTokens,
                requestKind = AgentTokenUsage.REQUEST_KIND_CHAT,
                stepCount = stepCount.takeIf { it > 0 },
                llmMs = llmMs.takeIf { stepCount > 0 },
                toolMs = toolMs.takeIf { it > 0L },
                ttftMs = ttftMs.takeIf { ttftSteps > 0 },
                ttftSteps = ttftSteps.takeIf { it > 0 },
                decodeMs = decodeMs.takeIf { decodeTokens > 0 && it > 0L },
                decodeTokens = decodeTokens.takeIf { decodeMs > 0L && it > 0 },
            )
        }

        fun recordFailedAttempt(
            stepLlmMs: Long,
            stepUsage: AgentTokenUsage?,
            stepPromptTokens: Int? = null,
        ): AgentTokenUsage {
            llmMs += stepLlmMs.coerceAtLeast(0L)
            (stepPromptTokens ?: stepUsage?.inputTokens)?.let { inputTokens = (inputTokens ?: 0) + it }
            stepUsage?.outputTokens?.let { outputTokens = (outputTokens ?: 0) + it }
            stepUsage?.reasoningTokens?.let { reasoningTokens = (reasoningTokens ?: 0) + it }
            stepUsage?.cachedTokens?.let { cachedTokens = (cachedTokens ?: 0) + it }
            stepUsage?.cacheWriteTokens?.let { cacheWriteTokens = (cacheWriteTokens ?: 0) + it }
            return snapshot()
        }

        fun snapshot(): AgentTokenUsage = AgentTokenUsage(
            contextTokens = contextTokens,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            reasoningTokens = reasoningTokens,
            cachedTokens = cachedTokens,
            cacheWriteTokens = cacheWriteTokens,
            requestKind = AgentTokenUsage.REQUEST_KIND_CHAT,
            stepCount = stepCount.takeIf { it > 0 },
            llmMs = llmMs.takeIf { stepCount > 0 || it > 0L },
            toolMs = toolMs.takeIf { it > 0L },
            ttftMs = ttftMs.takeIf { ttftSteps > 0 },
            ttftSteps = ttftSteps.takeIf { it > 0 },
            decodeMs = decodeMs.takeIf { decodeTokens > 0 && it > 0L },
            decodeTokens = decodeTokens.takeIf { decodeMs > 0L && it > 0 },
        )

        fun recordToolMs(elapsedMs: Long) {
            toolMs += elapsedMs.coerceAtLeast(0L)
        }
    }
}
