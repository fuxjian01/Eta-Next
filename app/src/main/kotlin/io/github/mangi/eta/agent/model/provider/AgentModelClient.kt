package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.armor.ArmorConfig
import io.github.mangi.eta.agent.armor.CommanderModelResolver
import io.github.mangi.eta.agent.armor.CommanderPlanner
import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import io.github.mangi.eta.agent.insight.ContextComposition
import io.github.mangi.eta.agent.insight.ContextCompositionStore
import io.github.mangi.eta.agent.insight.VisionBridge
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.lore.ContextExtensionsRunContext
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.humanFailureReason
import io.github.mangi.eta.core.readableMessage
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.CustomHeader
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import org.json.JSONArray
import org.json.JSONObject

import io.github.mangi.eta.agent.model.AgentContextSnapshot
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.ToolLoadPolicy
import io.github.mangi.eta.agent.model.AgentLoopGuard
import io.github.mangi.eta.agent.model.AgentToolProfile
import io.github.mangi.eta.agent.model.AgentLoop
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.AgentToolBatchRecovery
import io.github.mangi.eta.agent.model.AssistantScreenContextProjection
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.gemini.GeminiEphemeralState

/** 支持 Responses 内置 image_generation 工具的模型（服务端生图，base64 回传）。 */
internal val HOSTED_IMAGE_GENERATION_MODELS = setOf(
    "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6-astra",
    "gpt-6.1-terra", "gpt-6.1-sol", "gpt-6-sol", "gpt-6-luna",
)

internal object AgentModelClient {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val traceFormatter = AgentTraceFormatter()

    fun loadConfig(): ModelConfig {
        val runtimeJson = Prefs.getString(Prefs.Keys.AGENT_RUNTIME_CONFIG_JSON)
        if (runtimeJson.isNotBlank()) {
            runCatching {
                json.decodeFromString<ModelConfig>(runtimeJson)
            }.getOrNull()?.let { runtime ->
                val thinkingAllowed = Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED)
                val effort = if (thinkingAllowed) {
                    runtime.effectiveReasoningEffort
                } else {
                    ReasoningEffort.OFF
                }
                return runtime.copy(
                    terminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
                    browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
                    deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
                    deviceSensitiveReadTools =
                        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
                    deviceSensitiveActionTools =
                        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
                    thinkingEnabled = effort.enablesReasoning,
                    reasoningEffort = effort,
                    autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
                    subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
                )
            }
        }
        return ModelConfig(
            providerId = "builtin-openai",
            providerName = "OpenAI",
            providerType = ProviderTypes.OPENAI_COMPATIBLE,
            providerSourceType = ProviderSourceRegistry.resolve(
                providerId = "builtin-openai",
                baseUrl = "https://api.openai.com/v1",
                providerType = ProviderTypes.OPENAI_COMPATIBLE,
            ),
            baseUrl = "https://api.openai.com/v1",
            apiKey = "",
            model = "gpt-5.5",
            modelDisplayName = "GPT-5.5",
            systemPrompt = BuiltinProviders.DEFAULT_SYSTEM_PROMPT,
            autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
            subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
            terminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
            browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
            deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
            deviceSensitiveReadTools =
                Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
            deviceSensitiveActionTools =
                Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
            thinkingEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED),
            reasoningEffort = ReasoningEffort.fromLegacy(
                Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED)
            ),
        )
    }

    fun complete(
        config: ModelConfig,
        prompt: String,
        toolExecutor: ToolExecutor,
        images: List<ModelImage> = emptyList(),
        history: List<ConversationMessage> = emptyList(),
        provider: AgentProviderClient = ProviderClientFactory.getClient(config),
        runController: AgentRunController = AgentRunController(),
        skillContext: SkillContext = SkillContext.EMPTY,
        memoryContext: AgentMemoryContext = AgentMemoryContext.DISABLED,
        additionalTools: JSONArray = JSONArray(),
        executionContext: TerminalExecutionContext? = null,
        capabilitiesProvider: () -> AgentToolCapabilities = { AgentToolCapabilities(rootAvailable = false) },
        sessionId: String = java.util.UUID.randomUUID().toString(),
        compactOnly: Boolean = false,
        operationId: String = sessionId,
        initialUserMessageId: String = "user-$operationId",
        initialSupplementIndex: Int = 0,
        roleplayContext: RoleplayRunContext? = null,
        extensionContext: ContextExtensionsRunContext? = null,
        rewriteReply: Boolean = false,
        assistantScreenContext: String = "",
        extraSystemContext: String = "",
        toolFilter: ((JSONArray) -> JSONArray)? = null,
        onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
        onTranscript: (List<ConversationMessage>) -> Unit = {},
        armorIntent: String = "",
        armorActive: Boolean = !rewriteReply && !compactOnly,
        commanderActive: Boolean = false,
        commanderModelId: String = "",
        plannerNotes: String = "",
        usePlanner: Boolean = true,
        // 双阶段编排钩子（2.1.7 eta 移植）：执行层独立守卫配置强制启用、熔断不弹卡回交。
        loopGuardConfig: AgentLoopGuard.Config? = null,
        emitLoopGuardHardStopToUser: Boolean = true,
        externalSteeringPending: (() -> Boolean)? = null,
        earlyStopToolName: String? = null,
        onLoopStopMeta: ((AgentLoop.StopMeta) -> Unit)? = null,
        orchestratorActive: Boolean = false,
        onEvent: (AgentEvent) -> Unit = {},
    ): ModelResponse.Text {
        // 分工模式的指挥官模型只替换服务商与模型名，工具权限仍沿用会话主模型。
        val resolvedCommander = if (commanderActive) {
            CommanderModelResolver.resolve(config, commanderModelId.ifBlank { ArmorConfig.commanderModelId() })
        } else {
            null
        }
        val effectiveConfig = resolvedCommander?.config ?: config
        // 未真正换指挥官模型时沿用调用方 provider（默认即按 config 构造的同一客户端）；
        // 只有 overridden 时才按指挥官模型重建，避免无谓丢弃注入的 provider。
        val effectiveProvider = resolvedCommander?.takeIf { it.overridden }
            ?.let { ProviderClientFactory.getClient(it.config) } ?: provider
        // 图片理解桥：纯文本模型带图时先经视觉模型转文字描述并标明桥转述，
        // 图片本身不再发给纯文本模型；历史图片部件换占位，避免请求被拒。
        val bridged = if (!effectiveConfig.supportsImageInput && !rewriteReply && !compactOnly &&
            (images.isNotEmpty() || history.any { it.contentJson.contains("image") })
        ) {
            val bridgedPrompt = if (images.isNotEmpty()) {
                VisionBridge.bridgeBlocking(prompt, images, excludeModelId = null)
            } else {
                prompt
            }
            Triple(bridgedPrompt, emptyList<ModelImage>(), VisionBridge.stripHistoryImages(history))
        } else {
            Triple(prompt, images, history)
        }
        val effectivePrompt = bridged.first
        val effectiveImages = bridged.second
        val effectiveHistory = bridged.third
        // 规划层：每轮首次请求前生成步骤级方案，作为 <planner_notes> 注入主代理。
        // 只受规划层自己的开关控制（CommanderPlanner 内判定），与破甲、分工开关互不绑架：
        // 分工开启时方案是给指挥官的初稿，关闭时供对话模型参考执行。
        val autoPlannerNotes = if (usePlanner && plannerNotes.isBlank() && roleplayContext == null) {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                CommanderPlanner.plan(prompt, effectiveConfig, commanderActive = commanderActive)
            }?.notes.orEmpty()
        } else {
            plannerNotes
        }
        val mergedExtraSystemContext = if (autoPlannerNotes.isBlank()) {
            extraSystemContext
        } else {
            listOf(autoPlannerNotes, extraSystemContext).filter { it.isNotBlank() }.joinToString("\n\n")
        }
        effectiveConfig.validate()
        val initialCapabilities = capabilitiesProvider()
        // 工具按需加载：闲聊只带核心工具+精简系统提示，任务才全带（1.5.2）。
        // 编排规划/执行态不走闲聊精简，否则 handoff 与执行写工具会被核心集过滤掉（2.1.7）。
        val casualChat = !orchestratorActive && !rewriteReply && !compactOnly && ToolLoadPolicy.isCasualChat(
            prompt = effectivePrompt,
            hasImages = effectiveImages.isNotEmpty(),
            // 1.5.8 真修：此前 effectiveHistory.isNotEmpty() 让任何有历史的对话
            // 闲聊都全量带工具（你好 33K）；只有历史真含工具调用才全量。
            historyHasToolCalls = effectiveHistory.any {
                it.toolCallsJson.isNotBlank() || it.role == "tool"
            },
            commanderActive = commanderActive,
            roleplayActive = roleplayContext != null,
        )
        var fullToolsLoaded = !casualChat
        val messages = AgentPromptBuilder.buildInitialMessages(
            effectiveConfig,
            effectivePrompt,
            effectiveImages,
            effectiveHistory,
            skillContext,
            memoryContext,
            rootAvailable = initialCapabilities.rootAvailable,
            roleplayContext = roleplayContext,
            executionContext = executionContext,
            extraSystemContext = mergedExtraSystemContext,
            armorIntent = armorIntent,
            armorActive = armorActive,
            commanderActive = commanderActive,
            slimChat = casualChat,
        )
        if (rewriteReply) {
            messages.put(messages.length() - 1, AgentConversationCodec.userTextMessage(
                "请只改写下面这条角色回复，保持已有事实与实际工具结果，以当前角色设定改善表达。" +
                    "这不是重新执行任务；不得调用任何工具、重读设备、更新记忆或编造缺失证据。只输出替代正文。\n" +
                    "<reply_to_rewrite>\n$prompt\n</reply_to_rewrite>",
            ))
        } else if (!compactOnly) {
            messages.getJSONObject(messages.length() - 1).put("_eta_message_id", initialUserMessageId)
            AssistantScreenContextProjection.attach(messages.getJSONObject(messages.length() - 1), assistantScreenContext)
        }
        if (!compactOnly && config.providerType == ProviderTypes.GEMINI) {
            GeminiEphemeralState.markRunStart(messages.getJSONObject(messages.length() - 1))
        }
        if (compactOnly) messages.remove(messages.length() - 1)
        val transcript = JSONArray()
        // 旧 history 中的无效消息可能在组装时被跳过，系统边界不能由 history 条数倒推。
        val systemCount = AgentPromptBuilder.buildSystemMessages(
            effectiveConfig,
            skillContext,
            memoryContext,
            initialCapabilities.rootAvailable,
            roleplayContext,
            executionContext,
            mergedExtraSystemContext,
            armorIntent = armorIntent,
            armorActive = armorActive,
            commanderActive = commanderActive,
            slimChat = casualChat,
            includeDynamic = false,
        ).length()
        fun toolsFor(capabilities: AgentToolCapabilities): JSONArray {
            if (rewriteReply) return JSONArray()
            val tools = AgentToolCatalog.build(
                terminalTools = effectiveConfig.terminalTools,
                browserTools = effectiveConfig.browserTools,
                deviceDirectTools = effectiveConfig.deviceDirectTools,
                deviceSensitiveReadTools = effectiveConfig.deviceSensitiveReadTools,
                deviceSensitiveActionTools = effectiveConfig.deviceSensitiveActionTools,
                skillGitHubDiscovery = true,
                skillGitHubInstall = true,
                memoryTools = memoryContext.enabled,
                memoryWritable = roleplayContext == null,
                capabilities = capabilities,
                localWebSearch = !effectiveConfig.usesHostedWebSearch,
                disabledTools = Prefs.disabledTools(),
                appInspectTools = Prefs.isEnabled(Prefs.Keys.AGENT_APP_INSPECT_ENABLED),
                appInspectAdvanced = Prefs.isEnabled(Prefs.Keys.AGENT_APP_INSPECT_ADVANCED),
            )
            // 附加工具（子代理/定时/历史/MCP/插件/生图等）与静态目录走同一禁用开关：
            // 之前无条件追加，用户在工具列表关闭后模型仍能看到并调用。
            val disabledAdditional = Prefs.disabledTools()
            for (index in 0 until additionalTools.length()) {
                val tool = additionalTools.optJSONObject(index)
                val name = tool?.optJSONObject("function")?.optString("name").orEmpty()
                if (name.isNotBlank() && !Prefs.isToolEnabledInSet(name, disabledAdditional)) continue
                tools.put(additionalTools.opt(index))
            }
            var filtered = toolFilter?.invoke(tools) ?: tools
            // 工具三档（2.1.6 eta 移植）：纯聊零工具、开发档只留开发面，先于闲聊精简。
            val toolProfile = AgentToolProfile.fromWireValue(Prefs.toolProfileWire())
            if (toolProfile == AgentToolProfile.PURE_CHAT) return JSONArray()
            filtered = toolProfile.filterTools(filtered)
            // 分工模式下主代理只保留派活、记忆、技能与上下文工具，技术执行交给工人；
            // 但虚拟屏/GUI 操作独占同一块画布、子智能体被禁止使用，若指挥官也拿不到，
            // 打开/操作应用就无人能做、模型只能误报「工具未接入」。因此虚拟屏画布
            // 工具面（launch_app/observe_screen/手势/输入等）由指挥官亲自保留，
            // 其余执行类工具仍按 CommanderToolPolicy 交给工人。
            if (casualChat && !fullToolsLoaded) {
                val core = JSONArray()
                for (index in 0 until filtered.length()) {
                    val tool = filtered.getJSONObject(index)
                    if (toolName(tool) in ToolLoadPolicy.CORE_TOOLS) core.put(tool)
                }
                core.put(loadToolsDefinition())
                return sortToolsByName(core)
            }
            if (commanderActive) {
                val kept = CommanderToolPolicy.filter(filtered)
                val keptNames = toolNames(kept)
                for (index in 0 until filtered.length()) {
                    val tool = filtered.getJSONObject(index)
                    val name = toolName(tool)
                    if (name != null && name !in keptNames &&
                        AgentToolRequirements.isGuiCanvasTool(name)
                    ) {
                        kept.put(tool)
                    }
                }
                filtered = kept
            }
            return sortToolsByName(filtered)
        }
        val tools = toolsFor(initialCapabilities)
        onEvent(
            AgentEvent.RunStarted(
                initialImages = effectiveImages.size,
                initialImageBytes = effectiveImages.sumOf { it.bytes },
                toolCount = tools.length(),
                terminalTools = effectiveConfig.terminalTools
            )
        )
        // 上下文构成面板：按本轮真实组装的 messages+tools 捕获计数（不存正文）。
        if (!rewriteReply && !compactOnly) {
            runCatching {
                ContextCompositionStore.publish(
                    ContextComposition.capture(
                        sessionId = sessionId,
                        messages = messages,
                        systemCount = systemCount,
                        tools = tools,
                        contextWindow = effectiveConfig.knownContextWindow,
                    ),
                )
            }
        }
        // 工具目录与系统提示都是请求前缀，按轮重算会让一次瞬时状态抖动废掉整段缓存。
        // Root 授权真正变化时整体重建；其余能力只增不减：短暂不可用的工具仍保留，执行时自行报告错误码。
        var promptRootAvailable = initialCapabilities.rootAvailable
        var publishedTools = tools
        var publishedToolProfile = AgentToolProfile.fromWireValue(Prefs.toolProfileWire())
        fun toolsForRound(): JSONArray {
            val capabilities = capabilitiesProvider()
            // 切档后工具清单快照失效：下一轮按新档全量重建（纯聊零工具、
            // 开发只留开发面），不再只增不减沿用旧档目录。
            val currentToolProfile = AgentToolProfile.fromWireValue(Prefs.toolProfileWire())
            if (currentToolProfile != publishedToolProfile) {
                publishedToolProfile = currentToolProfile
                publishedTools = toolsFor(capabilities)
                return publishedTools
            }
            if (capabilities.rootAvailable != promptRootAvailable) {
                val systemMessages = AgentPromptBuilder.buildSystemMessages(
                    effectiveConfig,
                    skillContext,
                    memoryContext,
                    capabilities.rootAvailable,
                    roleplayContext,
                    executionContext,
                    mergedExtraSystemContext,
                    armorIntent = armorIntent,
                    armorActive = armorActive,
                    commanderActive = commanderActive,
                    slimChat = casualChat,
                    includeDynamic = false,
                )
                for (index in 0 until systemMessages.length()) {
                    messages.put(index, systemMessages.getJSONObject(index))
                }
                promptRootAvailable = capabilities.rootAvailable
                publishedTools = toolsFor(capabilities)
                return publishedTools
            }
            val published = toolNames(publishedTools)
            val added = toolsFor(capabilities).let { fresh ->
                (0 until fresh.length()).map(fresh::getJSONObject).filter { toolName(it) !in published }
            }
            if (added.isNotEmpty()) {
                publishedTools = JSONArray(publishedTools.toString()).also { merged -> added.forEach(merged::put) }
            }
            return publishedTools
        }
        val loop = AgentLoop(
            transcript = transcript,
            systemCount = systemCount,
            operationId = operationId,
            onContextSnapshot = if (rewriteReply) ({ _ -> }) else onContextSnapshot,
            onTranscript = onTranscript,
            sessionId = sessionId,
            config = effectiveConfig,
            messages = messages,
            tools = tools,
            provider = effectiveProvider,
            // 目录在运行内只增不减，可见不再等于可用：执行前用同一规则复核，
            // 中途失去的能力返回与目录过滤一致的错误码，而不是让底层接口给出含糊的失败。
            toolExecutor = AgentModelClient.ToolExecutor { call ->
                // 工具三档派发硬校验：按调用时当前档位复核，目录外/旧快照/
                // 插件技能 MCP 附加工具一律拒绝，不靠提示词或 UI 隐藏。
                val profileRejection = AgentToolProfile
                    .fromWireValue(Prefs.toolProfileWire())
                    .rejectionJson(call.name)
                if (profileRejection != null) {
                    return@ToolExecutor ToolResult(profileRejection)
                }
                if (call.name == ToolLoadPolicy.LOAD_TOOLS) {
                    fullToolsLoaded = true
                    return@ToolExecutor ToolResult(
                        JSONObject().put("ok", true)
                            .put("message", "全量工具已加载，下一轮即可调用全部工具继续完成任务")
                            .toString(),
                    )
                }
                val unavailable = AgentToolRequirements.find(call.name)?.let {
                    val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()
                    capabilitiesProvider().unavailableCode(call.name, args)
                }?.takeUnless { it == AgentToolCapabilities.ACCESSIBILITY_UNAVAILABLE }
                // 无障碍瞬时未连接不在这里拦截：交给执行层 keeper 先尝试恢复重绑，
                // 仍不可用时由它返回精确错误码与开启指引；其余能力缺失照常拦截。
                if (unavailable == null) {
                    toolExecutor.execute(call)
                } else {
                    ToolResult(
                        JSONObject().put("ok", false).put("code", unavailable)
                            .put("message", "该工具当前不可用（$unavailable），本次未执行").toString(),
                    )
                }
            },
            runController = runController,
            traceFormatter = traceFormatter,
            onEvent = onEvent,
            purpose = if (rewriteReply) ProviderRequestPurpose.REPLY_REWRITE else ProviderRequestPurpose.CHAT,
            roleplayContext = roleplayContext,
            extensionContext = extensionContext,
            armorHoldFirstText = armorActive && roleplayContext == null,
            commanderActive = commanderActive,
            initialSupplementIndex = initialSupplementIndex,
            toolsForRound = ::toolsForRound,
            loopGuard = when {
                loopGuardConfig != null -> AgentLoopGuard(loopGuardConfig)
                Prefs.isEnabled(Prefs.Keys.AGENT_LOOP_GUARD_ENABLED) -> AgentLoopGuard()
                else -> null
            },
            emitLoopGuardHardStopToUser = emitLoopGuardHardStopToUser,
            externalSteeringPending = externalSteeringPending,
            earlyStopToolName = earlyStopToolName,
        )
        val result = try {
            if (compactOnly) loop.compactOnly() else loop.run()
        } catch (throwable: Throwable) {
            // 恢复快照本身失败不能掩盖原始失败：逐项兜底，阶段/工具名随异常上抛，
            // Runtime 据此区分「真模型请求失败」与「工具执行阶段失败」。
            throw AgentModelExecutionException(
                cause = throwable,
                stage = loop.failureStage,
                toolName = loop.failureToolName,
                contextSnapshot = if (rewriteReply) {
                    null
                } else {
                    runCatching { loop.contextSnapshot() }.getOrNull()
                },
                reasoningContent = runCatching { loop.reasoningSnapshot() }.getOrDefault(""),
                transcript = runCatching {
                    AgentToolBatchRecovery.completeInterrupted(AgentConversationCodec.transcript(
                        transcript,
                        0,
                        loop.sensitiveToolCallIdsSnapshot(),
                    ))
                }.getOrDefault(emptyList()),
            )
        }
        onLoopStopMeta?.invoke(result.stopMeta)
        return ModelResponse.Text(
            content = result.content,
            contextSnapshot = if (rewriteReply) null else loop.contextSnapshot(),
            reasoningContent = result.reasoningContent,
            transcript = AgentConversationCodec.transcript(
                transcript,
                0,
                result.sensitiveToolCallIds,
            ),
        )
    }

    private fun toolName(tool: JSONObject): String? = tool.optJSONObject("function")?.optString("name")

    /**
     * 工具定义是请求前缀的一部分（1.5.6）：按工具名稳定排序，
     * 附加工具（MCP/插件等）注册顺序抖动不再打断前缀缓存。
     */
    private fun sortToolsByName(tools: JSONArray): JSONArray {
        val sorted = (0 until tools.length())
            .map { tools.getJSONObject(it) }
            .sortedBy { toolName(it).orEmpty() }
        return JSONArray().also { out -> sorted.forEach(out::put) }
    }

    private fun loadToolsDefinition(): JSONObject = JSONObject()
        .put("type", "function")
        .put(
            "function",
            JSONObject()
                .put("name", ToolLoadPolicy.LOAD_TOOLS)
                .put(
                    "description",
                    "加载全量工具。本轮闲聊只带核心工具；需要操作手机/文件/终端/浏览器/生图等任务能力时先调用它，下一轮全部工具可用。",
                )
                .put(
                    "parameters",
                    JSONObject().put("type", "object").put("properties", JSONObject()),
                ),
        )

    private fun toolNames(tools: JSONArray): Set<String> =
        (0 until tools.length()).mapNotNullTo(mutableSetOf()) { toolName(tools.getJSONObject(it)) }

    private fun ModelConfig.validate() {
        require(baseUrl.isNotBlank()) {
            AppStrings.get(R.string.model_err_base_url_required, "请先配置 API 地址")
        }
        when {
            authMode == ProviderAuthModes.API_KEY -> require(apiKey.isNotBlank()) {
                AppStrings.get(R.string.model_err_api_key_required, "请先配置 API Key")
            }
            ProviderAuthModes.isOAuth(authMode) -> {
                require(providerId.isNotBlank()) {
                    AppStrings.get(
                        R.string.model_err_oauth_provider_required,
                        "账号登录缺少服务商标识，请重新选择服务商",
                    )
                }
                require(apiKey.isEmpty() && extraApiKeys.isEmpty()) {
                    AppStrings.get(
                        R.string.model_err_oauth_api_key_forbidden,
                        "账号登录配置不能包含 API Key",
                    )
                }
            }
            else -> error(
                AppStrings.get(R.string.model_err_auth_mode_unsupported, "不支持的服务商认证方式")
            )
        }
        require(model.isNotBlank()) {
            AppStrings.get(R.string.model_err_model_required, "请先配置模型名")
        }
        require(
            reasoningCapabilities?.mandatory != true ||
                effectiveReasoningEffort != ReasoningEffort.OFF
        ) {
            AppStrings.get(
                R.string.model_err_mandatory_thinking,
                "当前模型强制启用思考，不能选择 Off 或禁用思考权限",
            )
        }
        if (extraBodyJson.isNotBlank()) {
            runCatching { JSONObject(extraBodyJson) }
                .getOrElse { throwable ->
                    error(
                        AppStrings.get(
                            R.string.model_err_extra_body_invalid,
                            "额外请求体 JSON 无效：%1\$s",
                            throwable.message ?: throwable.javaClass.simpleName,
                        )
                    )
                }
        }
    }

    fun buildUserHistoryMessage(
        text: String,
        images: List<ModelImage>,
    ): ConversationMessage =
        AgentConversationCodec.durableMessage(AgentConversationCodec.userMessage(text, images))

    internal fun summarizeOpenUriArguments(argumentsJson: String): String =
        traceFormatter.summarizeOpenUriArguments(argumentsJson)

    internal fun summarizeBrowserToolArguments(argumentsJson: String): String =
        traceFormatter.summarizeBrowserArguments(argumentsJson)

    internal fun summarizeToolResult(toolName: String, result: ToolResult): String =
        traceFormatter.summarizeResult(toolName, result)

    @Serializable
    data class ModelConfig(
        val providerId: String = "",
        val providerName: String = "",
        val providerType: String = ProviderTypes.OPENAI_COMPATIBLE,
        val providerSourceType: String = "",
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val modelDisplayName: String = "",
        val contextWindow: Int? = null,
        val maxOutputTokens: Int? = null,
        val supportsImageInput: Boolean = true,
        val supportsTemperature: Boolean? = null,
        val reasoningReplayField: String? = null,
        val systemPrompt: String,
        val anthropicVersion: String = AnthropicProviderSetting.DEFAULT_ANTHROPIC_VERSION,
        val openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
        val geminiEndpointMode: String = GeminiEndpointMode.AI_STUDIO,
        val vertexProject: String = "",
        val vertexLocation: String = GeminiProviderSetting.DEFAULT_VERTEX_LOCATION,
        val hostedWebSearchEnabled: Boolean = false,
        // 默认与 Prefs 全局开关一致（true）；运行时仍与全局开关取交集，关全局即关终端。
        val terminalTools: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_TERMINAL_TOOLS),
        val browserTools: Boolean = true,
        val deviceDirectTools: Boolean = true,
        val deviceSensitiveReadTools: Boolean = false,
        val deviceSensitiveActionTools: Boolean = false,
        val thinkingEnabled: Boolean = false,
        val reasoningEffort: ReasoningEffort? = null,
        val reasoningCapabilities: ModelReasoningCapabilities? = null,
        val extraBodyJson: String = "",
        val customHeaders: List<CustomHeader> = emptyList(),
        val customBody: List<CustomBody> = emptyList(),
        val autoCompactionEnabled: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
        val subagentTools: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
        val authMode: String = ProviderAuthModes.API_KEY,
        /** 多 Key 轮换备用 Key（主 Key 为 [apiKey]）；OAuth 模式恒为空。 */
        val extraApiKeys: List<String> = emptyList(),
    ) {
        val usesHostedWebSearch: Boolean
            get() = hostedWebSearchEnabled && when (providerType) {
                ProviderTypes.OPENAI_COMPATIBLE -> openAiEndpointMode == OpenAiEndpointMode.RESPONSES
                ProviderTypes.GEMINI -> GeminiEndpointMode.normalize(geminiEndpointMode) == GeminiEndpointMode.AI_STUDIO &&
                    GeminiModelCapabilities.supportsHostedSearch(model)
                else -> false
            }

        /** GPT-6 系列 Responses 内置生图工具（image_generation），如 gpt-6.2-astra。 */
        val usesHostedImageGeneration: Boolean
            get() = providerType == ProviderTypes.OPENAI_COMPATIBLE &&
                openAiEndpointMode == OpenAiEndpointMode.RESPONSES &&
                model.trim().lowercase() in HOSTED_IMAGE_GENERATION_MODELS

        val hostedWebSearchToolName: String
            get() = if (providerType == ProviderTypes.GEMINI) "google_search" else "web_search"

        val effectiveReasoningEffort: ReasoningEffort
            get() = reasoningEffort ?: ReasoningEffort.fromLegacy(thinkingEnabled)

        /** 未知窗口不阻断对话：只关闭依赖窗口的自动压缩，手动压缩与服务商溢出错误照常可用。 */
        val knownContextWindow: Int?
            get() = contextWindow?.takeIf { it > 0 }

        val knownMaxOutputTokens: Int?
            get() = maxOutputTokens?.takeIf { it > 0 }
    }

    @Serializable
    data class ConversationMessage(
        val role: String,
        val content: String = "",
        val contentJson: String = "",
        val toolCallId: String = "",
        val reasoningContent: String = "",
        val toolCallsJson: String = "",
        val contextSummary: Boolean = false,
        val compactedUserTurns: Int = 0,
        val summaryThroughUserTurn: Int = 0,
        val messageId: String = "",
        val compactionArchiveId: String = "",
    )

    fun interface ToolExecutor {
        fun execute(toolCall: ToolCall): ToolResult
    }

    data class ToolCall(
        val id: String,
        val name: String,
        val argumentsJson: String,
        val round: Int = 1,
    )

    data class ToolResult(
        val content: String,
        val images: List<ModelImage> = emptyList(),
        /**
         * 敏感结果仍会供当前 Agent loop 使用，但工具参数与原始结果不会进入持久会话。
         * 最终 assistant 自己组织的答复不受此标记影响。
         */
        val sensitive: Boolean = false,
        val command: String? = null,
    )

    /** 图片引用：入口侧可为本地 URI/路径，进入模型协议前必须解析为远程 URL 或 data URL。 */
    data class ModelImage(
        val reference: String,
        val mimeType: String,
        val bytes: Int,
        val width: Int? = null,
        val height: Int? = null,
        val source: String = "unknown",
        /** 截图已具有可上传编码，跨进程物化时保留字节，不走附件转码。 */
        val preserveOriginal: Boolean = false,
    )

    sealed interface ModelResponse {
        data class Text(
            val content: String,
            val reasoningContent: String = "",
            val transcript: List<ConversationMessage> = emptyList(),
            val contextSnapshot: AgentContextSnapshot? = null,
        ) : ModelResponse
    }

}

/** 一次 run 失败时所在的阶段：失败文案必须按阶段归属，禁止一律伪装成模型请求失败。 */
internal enum class AgentRunStage(val label: String) {
    PREPARATION("运行准备"),
    MODEL_REQUEST("模型请求"),
    TOOL_EXECUTION("工具执行"),
    TOOL_RESULT("工具结果处理"),
    RESPONSE_PROCESSING("模型回复处理"),
    CONTEXT_COMPACTION("上下文压缩"),
    UNKNOWN("运行"),
}

/**
 * 阶段化失败文案（E-006 复发修复）：此前 loop 内任何不透明异常（工具执行、
 * 工具事件发射、结果处理、压缩…）都被包装成「模型请求失败，请重试或换一个
 * 模型」，工具行与回答一起误报，用户无从判断该重试模型还是换工具路径。
 * 现在只有真模型请求阶段才这样说；工具阶段带 tool/method/人话原因与
 * 虚拟屏回退指引（绝不落主屏），其余阶段如实标注。
 */
internal fun describeRunFailure(
    cause: Throwable,
    stage: AgentRunStage,
    toolName: String? = null,
): String {
    if (cause is io.github.mangi.eta.agent.runtime.AgentRunCancelledException) return "已停止"
    val reason = cause.humanFailureReason()
    val modelFailure = cause as? AgentModelFailure
    return when (stage) {
        AgentRunStage.TOOL_EXECUTION -> {
            val tool = toolName?.takeIf { it.isNotBlank() } ?: "未知工具"
            val method = when (tool) {
                "app_direct" -> "none"
                "app_knowledge_record" -> "record"
                "app_knowledge" -> "query"
                else -> null
            }
            val head = "工具 $tool 执行阶段失败" +
                (method?.let { "（method=$it，原因：$reason）" } ?: "（原因：$reason）") +
                "，不是模型请求失败"
            if (tool == "app_direct" || tool == "app_knowledge" || tool == "app_knowledge_record") {
                "$head；未切主屏，不要重试 app_direct，改走虚拟屏手动路径：" +
                    "launch_app（display=virtual）打开应用后 observe_screen，" +
                    "点搜索、输入对象名、点用户标签与目标卡片，走通后 app_knowledge_record 记录"
            } else {
                "$head；此前完成的工具结果已保留，请先观察当前状态再重试"
            }
        }
        AgentRunStage.MODEL_REQUEST -> when {
            modelFailure != null && cause.readableMessage("").isNotBlank() ->
                cause.readableMessage("")
            modelFailure != null ->
                "模型请求失败（服务商返回异常，code=${modelFailure.code}），" +
                    "请重试或换一个模型；此前完成的工具结果已保留"
            else ->
                "模型请求阶段失败（原因：$reason），请重试或换一个模型；此前完成的工具结果已保留"
        }
        AgentRunStage.CONTEXT_COMPACTION ->
            "上下文压缩阶段失败（原因：$reason），不是主模型请求失败；" +
                "原始上下文与此前完成的工具结果已保留，请重试"
        AgentRunStage.RESPONSE_PROCESSING ->
            if (modelFailure != null && cause.readableMessage("").isNotBlank()) {
                cause.readableMessage("")
            } else {
                "模型回复处理阶段失败（原因：$reason），不是工具执行失败；" +
                    "此前完成的工具结果已保留，请重试或换一个模型"
            }
        AgentRunStage.TOOL_RESULT ->
            "工具结果处理阶段失败（原因：$reason），不是模型请求失败；" +
                "工具可能已执行，请先观察当前状态确认效果再继续，不要盲目重复执行"
        AgentRunStage.PREPARATION ->
            "运行准备阶段失败（原因：$reason），不是模型请求失败，请重试"
        AgentRunStage.UNKNOWN ->
            if (modelFailure != null && cause.readableMessage("").isNotBlank()) {
                cause.readableMessage("")
            } else {
                "运行失败（原因：$reason），请重试；若反复出现，先观察当前状态再继续"
            }
    }
}

internal class AgentModelExecutionException(
    cause: Throwable,
    val reasoningContent: String,
    val transcript: List<AgentModelClient.ConversationMessage>,
    val contextSnapshot: AgentContextSnapshot? = null,
    val stage: AgentRunStage = AgentRunStage.UNKNOWN,
    val toolName: String? = null,
) : RuntimeException(
    describeRunFailure(cause, stage, toolName),
    cause,
)
