package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.armor.ArmorConfig
import io.github.mangi.eta.agent.armor.CommanderToolPolicy
import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.appknowledge.AppKnowledgeStore
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.tool.chat.ConversationHistoryTool
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.widget.InlineWidget
import io.github.mangi.eta.agent.widget.InlineWidgetToolCatalog
import io.github.mangi.eta.agent.widget.InlineWidgetToolExecutor
import io.github.mangi.eta.agent.widget.WebViewInlineWidgetVerifier
import io.github.mangi.eta.agent.imagegen.ImageGenToolExecutor
import io.github.mangi.eta.agent.videogen.VideoGenToolCatalog
import io.github.mangi.eta.agent.videogen.VideoGenToolExecutor
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.memory.AgentMemoryContextBuilder
import io.github.mangi.eta.agent.memory.ConversationMemoryPins
import io.github.mangi.eta.agent.memory.MemoryEntries
import io.github.mangi.eta.agent.memory.MemorySediment
import io.github.mangi.eta.agent.project.ProjectRunContext
import io.github.mangi.eta.agent.lore.ContextExtensionsRunContext
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolExecutor
import io.github.mangi.eta.agent.model.AgentToolProfile
import io.github.mangi.eta.agent.orchestrator.AgentOrchestratorToolCatalog
import io.github.mangi.eta.agent.orchestrator.OrchestratorExecutorRunner
import io.github.mangi.eta.agent.orchestrator.OrchestratorPlannerPolicy
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentSessionStore
import io.github.mangi.eta.agent.subagent.SubagentExecutor
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpToolExecutor
import io.github.mangi.eta.agent.mcp.RoutingToolExecutor
import io.github.mangi.eta.agent.plugin.tool.PluginRunSnapshot
import io.github.mangi.eta.agent.plugin.tool.PluginToolExecutor
import io.github.mangi.eta.agent.overlay.AgentOverlayVisibilityPolicy
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.agent.skill.PublicGitHubSkillSource
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.agent.tool.device.ToolSelfHealPolicy
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.PendingSkillConflictCapabilityParser
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.agent.voice.EtaAssistantOverlayService
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.BuildWorkCleanup
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.readableMessage
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointRecorder
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointStore
import io.github.mangi.eta.agent.runtime.archive.recoveryProjection
import io.github.mangi.eta.agent.replay.TaskReplayRecorder
import io.github.mangi.eta.agent.review.AnswerReviewSettings
import io.github.mangi.eta.agent.review.AnswerReviewStore
import io.github.mangi.eta.agent.review.AnswerReviewToolEvidence
import io.github.mangi.eta.agent.review.AnswerReviewer
import io.github.mangi.eta.agent.taskinsurance.TaskInsuranceRecorder
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload

/**
 * 单次 Runtime run 的阻塞执行器。
 *
 * 它只拥有模型、工具和终态提交，不持有 Service、Messenger、Compose 或 WindowManager 状态。
 * 所有外部副作用都通过窄回调交回宿主。
 */
internal class AgentRuntimeRunExecutor(
    context: Context,
    private val currentPermissions: () -> AgentRuntimePolicy.Permissions,
    private val snapshotRequest: (AgentRuntimeWire.RunRequest) -> AgentRuntimeWire.RunRequest,
    private val guiControl: GuiControlCoordinator,
    private val onAcceptedEvent: (AgentEvent, EntrySurfaceGuard?) -> Unit,
    private val onFinalizing: () -> Unit = {},
    private val persistArtifacts: (
        AgentRuntimeWire.RunRequest,
        AgentRuntimeWire.RunResult,
        List<AgentEvent>,
    ) -> Unit,
) {
    data class Outcome(
        val result: AgentRuntimeWire.RunResult,
        val entrySurfaceGuard: EntrySurfaceGuard?,
        val completedRequest: AgentRuntimeWire.RunRequest? = null,
        val response: AgentModelClient.ModelResponse.Text? = null,
        val shouldUpdateHost: Boolean,
    )

    private val appContext = context.applicationContext

    fun execute(
        session: AgentRuntimeSession,
        request: AgentRuntimeWire.RunRequest,
    ): Outcome {
        val runController = session.controller
        val archivedEvents = AgentRunArchiveStore.createEventBuffer(request.handoff)
        var entrySurfaceGuard: EntrySurfaceGuard? = null
        var pluginExecutor: PluginToolExecutor? = null
        var toolExecutor: AutoCloseable? = null
        var toolsBinding: AgentRunController.ResourceBinding? = null
        var guiRun: GuiControlCoordinator.RunControl? = null
        var browserBinding: AutoCloseable? = null
        var response: AgentModelClient.ModelResponse.Text? = null
        var cancelled = false
        var checkpointRecorder: AgentRunCheckpointRecorder? = null
        var insuranceRecorder: TaskInsuranceRecorder? = null
        val timing = AgentRunTiming(AndroidAgentLogger)

        // 失败清理需要在 try 外拿到会话 id。
        var memoryConversationId: String? = null
        var memorySedimentEnabled = false
        val result = try {
            val contextWindow = request.config.knownContextWindow
            checkpointRecorder = AgentRunCheckpointRecorder.create(appContext, request)
            entrySurfaceGuard = EntrySurfaceGuard.from(
                handoff = request.handoff,
                logger = AndroidAgentLogger,
                etaVoiceSurfaceDismissal = {
                    EtaAssistantOverlayService.dismissForForegroundOperation(appContext)
                },
            )
            val skillIndexService = SkillRuntime.createIndexService(appContext)
            val skillLoader = SkillRuntime.createLoader(appContext)
            val skillResourceReader = SkillRuntime.createResourceReader(appContext)
            val skillPackageInstaller = SkillRuntime.createPackageInstaller(appContext)
            val githubSkillSource = PublicGitHubSkillSource(
                cacheRoot = appContext.cacheDir,
                baseClient = AgentHttpClient.client,
            )
            val skillContext = SkillContext(
                installedSkills = skillIndexService.listInstalledSkills()
                    .filter { SkillCompatibilityChecker.evaluate(it).available },
            )
            val memoryEnabled = runBlocking { AgentMemoryRepository.isEnabled() }
            val uiPayload = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
                ?.let { AgentUiHandoffPayload.from(it.payload) }
            val scheduledRunContext = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE }
                ?.let { AgentExternalArchivePayload.from(it.payload)?.adapterPayload }
                ?.let(ScheduledTaskRunContext::fromAdapterPayload)
            val conversationId = uiPayload?.conversationId
                ?.takeIf { it.isNotBlank() }
            memoryConversationId = conversationId
            val roleplayContext = conversationId?.let { id ->
                runBlocking { RoleplayRunContext.resolve(appContext, id, contextWindow, memoryEnabled) }
            }
            // 任务保险（1.3.1）：普通对话任务建检查点持续落盘；说「继续」命中旧检查点时
            // 保留原目标与已完成步骤，下方注入恢复上下文断点续跑。设置关闭时不落盘。
            if (roleplayContext == null && request.operation == AgentRuntimeWire.OP_CHAT) {
                insuranceRecorder = runCatching {
                    TaskInsuranceRecorder.create(
                        context = appContext,
                        conversationId = conversationId,
                        runId = request.runId,
                        prompt = request.prompt,
                        preserveExisting = uiPayload?.promptSupplement != null,
                    )
                }.getOrNull()
            }
            // 世界书与正则规则在 run 开始时冻结；读取失败只跳过这部分投影，不影响本次运行。
            val extensionContext = runCatching {
                ContextExtensionsRunContext.capture(
                    io.github.mangi.eta.data.lore.ContextExtensionsRepository.snapshotBlocking(appContext),
                    contextWindow,
                )
            }.getOrElse { throwable ->
                AndroidAgentLogger.warnThrottled("context_extensions_unavailable") {
                    "Context extensions unavailable: type=${throwable.safeLogType()}"
                }
                null
            }
            val baseTerminalContext = TerminalExecutionContext.capture(appContext)
            val projectContext = conversationId?.let { id ->
                runBlocking { ProjectRunContext.resolve(appContext, id, baseTerminalContext) }
            }
            val effectiveTerminalContext = projectContext?.applyTo(baseTerminalContext) ?: baseTerminalContext
            if (request.operation == AgentRuntimeWire.OP_REWRITE_REPLY) {
                require(roleplayContext != null) {
                    AppStrings.get(R.string.runtime_err_rewrite_roleplay_only, "只有角色会话可以改写角色回复")
                }
                val target = request.rewriteTargetMessageId?.takeIf { it.isNotBlank() && it.length <= 256 }
                    ?: throw IllegalArgumentException(
                        AppStrings.get(R.string.runtime_err_rewrite_target_missing, "缺少有效的角色回复目标")
                    )
                require(runBlocking {
                    EtaDatabase.get(appContext).conversationDao().hasAssistantMessage(conversationId, target)
                }) {
                    AppStrings.get(
                        R.string.runtime_err_rewrite_target_not_found,
                        "角色回复目标不存在或不属于当前会话",
                    )
                }
            }
            val characterMemoryTools = roleplayContext?.let { roleplay ->
                CharacterMemoryTools(appContext, roleplay.characterId) {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                }
            }
            memorySedimentEnabled = memoryEnabled && roleplayContext == null &&
                request.operation == AgentRuntimeWire.OP_CHAT
            val memoryContext = if (memoryEnabled) {
                runCatching {
                    ConversationMemoryPins.contextFor(
                        conversationId = conversationId,
                        snapshot = AgentMemoryRepository.snapshot(),
                        contextWindow = request.config.contextWindow,
                        query = request.prompt,
                        budgetChars = runBlocking { AgentMemoryRepository.injectBudgetChars() },
                    )
                }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_memory_context_failed") {
                        "Agent memory context unavailable: type=${throwable.safeLogType()}"
                    }
                    AgentMemoryContextBuilder.empty(request.config.contextWindow)
                }
            } else {
                AgentMemoryContext.DISABLED
            }
            if (request.config.terminalTools || request.config.deviceDirectTools) {
                // 启动探测由 App 拥有；模型首轮等待其结果，并在历史曾授权但临时未就绪时自动复检。
                runController.throwIfCancelled()
                io.github.mangi.eta.agent.device.RootAccess.awaitOrRetryIfPreviouslyGranted(appContext)
            }
            val pendingSkillConflict = PendingSkillConflictCapabilityParser.parse(request.history)
            val mcpSnapshot = if (scheduledRunContext?.capabilities?.mcpTools == false) {
                McpRunSnapshot.EMPTY
            } else {
                runBlocking {
                    runCatching { McpRunSnapshot.load() }.getOrElse { throwable ->
                        AndroidAgentLogger.warnThrottled("agent_mcp_snapshot_failed") {
                            "MCP tool snapshot unavailable: type=${throwable.safeLogType()}"
                        }
                        McpRunSnapshot.EMPTY
                    }
                }
            }
            val mcpTools = JSONArray().also(mcpSnapshot::appendModelTools)
            val pluginSnapshot = if (request.operation == AgentRuntimeWire.OP_CHAT) {
                runCatching { PluginRunSnapshot.load(appContext) }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_plugin_snapshot_failed") {
                        "Plugin tool snapshot unavailable: type=${throwable.safeLogType()}"
                    }
                    PluginRunSnapshot.EMPTY
                }
            } else {
                PluginRunSnapshot.EMPTY
            }
            val pluginTools = JSONArray().also(pluginSnapshot::appendModelTools)
            val activePluginExecutor = PluginToolExecutor(appContext, pluginSnapshot)
            pluginExecutor = activePluginExecutor
            val browserKey = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            browserBinding = BrowserSessionRegistry.acquireRun(browserKey, request.runId)
            guiRun = guiControl.openRun(request.runId, runController) { status ->
                acceptEvent(
                    session, AgentEvent.GuiControlChanged(status), archivedEvents,
                    entrySurfaceGuard, checkpointRecorder,
                )
            }
            val executor = AgentLocalTools(
                context = appContext,
                logger = AndroidAgentLogger,
                browserRunId = request.runId,
                browserSession = BrowserSessionRegistry.get(browserKey),
                guiControl = guiRun,
                imageBudgetProvider = {
                    io.github.mangi.eta.agent.media.ModelImageBudget.forProviderType(request.config.providerType)
                },
                browserToolsEnabled = {
                    request.config.browserTools && currentPermissions().browserTools
                },
                terminalToolsEnabled = {
                    request.config.terminalTools && currentPermissions().terminalTools
                },
                deviceDirectToolsEnabled = {
                    request.config.deviceDirectTools && currentPermissions().deviceDirectTools
                },
                deviceSensitiveReadToolsEnabled = {
                    request.config.deviceSensitiveReadTools &&
                        currentPermissions().deviceSensitiveReadTools
                },
                deviceSensitiveActionToolsEnabled = {
                    request.config.deviceSensitiveActionTools &&
                        currentPermissions().deviceSensitiveActionTools
                },
                memoryToolsEnabled = {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                },
                memoryWritable = roleplayContext == null,
                screenshotExcludedPackages = {
                    entrySurfaceGuard?.consumeScreenshotExcludedPackages().orEmpty()
                },
                beforeToolExecution = { toolName ->
                    val requiresAccessibility =
                        AgentToolRequirements.requiresAccessibility(toolName)
                    if (
                        !requiresAccessibility &&
                        !AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(toolName)
                    ) {
                        ToolExecutionDecision.Allow
                    } else {
                        val accessibility = if (requiresAccessibility) {
                            AgentAccessibilityKeeper.ensureEnabledForGuiOperation(appContext)
                        } else {
                            null
                        }
                        when {
                            accessibility != null && !accessibility.available ->
                                ToolExecutionDecision.Reject(
                                    code = accessibility.code,
                                    message = accessibility.message,
                                )
                            entrySurfaceGuard?.dismissOnce() == false ->
                                ToolExecutionDecision.Reject(
                                    code = "ENTRY_SURFACE_NOT_READY",
                                    message = "入口窗口关闭未完成；本次工具未执行，请勿在当前任务中重复调用",
                                )
                            else -> ToolExecutionDecision.Allow
                        }
                    }
                },
                skillIndexService = skillIndexService,
                skillLoader = skillLoader,
                skillResourceReader = skillResourceReader,
                githubSkillSource = githubSkillSource,
                skillPackageInstaller = skillPackageInstaller,
                runAvailableSkillIds = skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
                pendingSkillConflict = pendingSkillConflict,
                virtualDisplayEnabled = { currentPermissions().virtualDisplay },
                terminalExecutionContextOverride = effectiveTerminalContext,
                contextWindow = contextWindow,
            )
            val routingExecutor = RoutingToolExecutor(
                local = executor,
                mcp = McpToolExecutor(mcpSnapshot),
            )
            toolExecutor = routingExecutor
            toolsBinding = runController.register(routingExecutor::close)
            timing.preparationFinished(skillContext.installedSkills.size)
            // 手动压缩复用主会话工具目录以保持 Provider 前缀缓存，必须暴露与 OP_CHAT 一致的 conversation_history。
            val historyTool = if (supportsHistoryTool(request.operation)) {
                val id = conversationId
                if (id != null) {
                    ConversationHistoryTool {
                        val checkpoint = runBlocking { EtaDatabase.get(appContext).conversationDao().contextCheckpoint(id) }
                        val journal = AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                            .ifEmpty { AgentConversationCodec.decodeTranscript(checkpoint?.historyJson) }
                        journal + session.transcript
                    }
                } else {
                    val baseHistory = request.history + listOfNotNull(
                        request.prompt.takeIf { it.isNotBlank() || request.images.isNotEmpty() }?.let { prompt ->
                            AgentModelClient.buildUserHistoryMessage(prompt, request.images)
                                .copy(messageId = "user-${request.runId}")
                        },
                    )
                    ConversationHistoryTool { baseHistory + session.transcript }
                }
            } else null
            val subagentAllowed = {
                request.config.subagentTools && currentPermissions().subagentTools
            }
            // 双阶段编排（2.1.7 eta 移植）：按会话开关，纯聊档/角色/定时不激活。
            fun orchestratorActive(): Boolean =
                // 只认真实会话 id：草稿开关首条消息已迁移，无会话入口（语音等）不串草稿态。
                conversationId != null &&
                    Prefs.orchestratorEnabled(conversationId) &&
                    request.operation == AgentRuntimeWire.OP_CHAT &&
                    roleplayContext == null &&
                    scheduledRunContext == null &&
                    AgentToolProfile.fromWireValue(Prefs.toolProfileWire()) != AgentToolProfile.PURE_CHAT
            // 分工模式：指挥官只拆活派活，技术执行交给工人；角色扮演、改写与压缩不启用。
            // 与双阶段编排互斥，避免双重派发套娃；armor 本体不动。
            fun commanderActive(): Boolean =
                ArmorConfig.commanderEnabled() &&
                    !orchestratorActive() &&
                    roleplayContext == null &&
                    request.operation == AgentRuntimeWire.OP_CHAT &&
                    subagentAllowed()
            // 引用对话展开：标记只含标题与 id，必须在此把被引用会话正文读进来，
            // 否则模型看不到引用内容。读取失败明确告知，不静默当作没有引用。
            val referencedConversationsContext = if (
                request.operation == AgentRuntimeWire.OP_CHAT &&
                ConversationReferenceExpander.parse(request.prompt).isNotEmpty()
            ) {
                runCatching {
                    runBlocking {
                        ConversationReferenceExpander.expand(appContext, request.prompt, conversationId)
                    }
                }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("conversation_reference_expand_failed") {
                        "Conversation reference expand failed: type=${throwable.safeLogType()}"
                    }
                    "用户引用了其他对话，但引用内容读取失败；请如实说明无法读取，不要凭标题推测其中细节。"
                }
            } else {
                null
            }
            val subagentExecutor = SubagentExecutor(
                conversationKey = browserKey,
                parentController = runController,
                configProvider = {
                    val rawSubagentConfig = runBlocking {
                        RuntimeConfigRepository.subagentRuntimeConfig(request.config)
                    }
                    AgentRuntimePolicy.constrain(rawSubagentConfig, currentPermissions())
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                baseToolExecutor = routingExecutor,
                skillContext = skillContext,
                memoryContext = memoryContext,
                mcpTools = mcpTools,
                executionContext = executor.terminalExecutionContext,
                onProgress = { progressEvent ->
                    acceptEvent(
                        session,
                        progressEvent,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                },
            )
            val scheduledToolExecutor = ScheduledTaskToolExecutor(
                context = appContext,
                activeRunContext = scheduledRunContext,
            )
            // 生图（1.3.4）：与生视频一致，未启用/未配置也注入，模型能拿到明确缺失项
            // （去设置开启/配置）而非误判工具不存在或假装能画；配置状态在执行时判定。
            val isVoiceOverlay = request.handoff?.source == AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE
            val imageGenToolExecutor = ImageGenToolExecutor(
                context = appContext,
                conversationId = conversationId,
                sessionKey = conversationId ?: request.effectiveModelSessionId,
                currentTurnUserImages = {
                    // 助手浮层自动采集的屏幕截图不属于用户授权附件，避免误传给第三方生图服务。
                    if (isVoiceOverlay) emptyList()
                    else request.images.filterNot { it.preserveOriginal }
                },
                runController = runController,
            )
            // 生视频（1.3.2）：未配置也注入，模型能拿到明确缺失项而非假装能做；
            // 仅受工具列表开关与对话操作类型约束，配置状态在执行时判定。
            val videoGenToolExecutor = VideoGenToolExecutor(
                context = appContext,
                runController = runController,
            )
            val widgetToolEnabled = !isVoiceOverlay && scheduledRunContext == null &&
                request.operation == AgentRuntimeWire.OP_CHAT
            val widgetToolExecutor = InlineWidgetToolExecutor(
                verifier = WebViewInlineWidgetVerifier(appContext),
                cancelled = { runController.isCancelled },
            )
            val runTools = buildRunTools(
                mcpTools = JSONArray().apply {
                    for (i in 0 until mcpTools.length()) put(mcpTools.get(i))
                    for (i in 0 until pluginTools.length()) put(pluginTools.get(i))
                },
                subagentAllowed = subagentAllowed(),
                includeHistoryTool = historyTool != null,
                includeCharacterMemoryTools = characterMemoryTools != null && memoryEnabled,
                includeScheduledManageTool = scheduledRunContext == null &&
                    supportsHistoryTool(request.operation),
                includeScheduledSelfRunTools = scheduledRunContext != null,
                includeImageGenTool = Prefs.isToolEnabled(ImageGenToolCatalog.TOOL_NAME) &&
                    request.operation == AgentRuntimeWire.OP_CHAT,
                includeVideoGenTool = Prefs.isToolEnabled(VideoGenToolCatalog.TOOL_NAME) &&
                    request.operation == AgentRuntimeWire.OP_CHAT,
                includeWidgetTool = widgetToolEnabled,
            ).also { tools ->
                if (orchestratorActive()) {
                    tools.put(AgentOrchestratorToolCatalog.handoffSchema())
                }
            }
            // 编排执行层工具集：无子代理/角色记忆，加 report 战报工具（2.1.7）。
            val executorRunTools = if (orchestratorActive()) {
                buildRunTools(
                    mcpTools = JSONArray().apply {
                        for (i in 0 until mcpTools.length()) put(mcpTools.get(i))
                        for (i in 0 until pluginTools.length()) put(pluginTools.get(i))
                    },
                    subagentAllowed = false,
                    includeHistoryTool = historyTool != null,
                    includeCharacterMemoryTools = false,
                    includeScheduledManageTool = scheduledRunContext == null &&
                        supportsHistoryTool(request.operation),
                    includeScheduledSelfRunTools = false,
                    includeImageGenTool = Prefs.isToolEnabled(ImageGenToolCatalog.TOOL_NAME) &&
                        request.operation == AgentRuntimeWire.OP_CHAT,
                    includeVideoGenTool = Prefs.isToolEnabled(VideoGenToolCatalog.TOOL_NAME) &&
                        request.operation == AgentRuntimeWire.OP_CHAT,
                    includeWidgetTool = widgetToolEnabled,
                ).also { tools ->
                    tools.put(AgentOrchestratorToolCatalog.reportSchema())
                }
            } else {
                null
            }
            val scheduledToolFilter: ((JSONArray) -> JSONArray)? =
                if (scheduledRunContext != null && !scheduledRunContext.capabilities.guiTools) {
                    { sourceTools ->
                        JSONArray().also { filtered ->
                            for (index in 0 until sourceTools.length()) {
                                val tool = sourceTools.getJSONObject(index)
                                val name = tool.optJSONObject("function")?.optString("name").orEmpty()
                                if (!AgentToolRequirements.requiresGuiControl(name)) {
                                    filtered.put(tool)
                                }
                            }
                        }
                    }
                } else {
                    null
                }
            val effectiveToolFilter: ((JSONArray) -> JSONArray)? = when {
                orchestratorActive() && scheduledToolFilter != null -> { source ->
                    OrchestratorPlannerPolicy.filterPlannerTools(scheduledToolFilter(source))
                }
                orchestratorActive() -> OrchestratorPlannerPolicy::filterPlannerTools
                else -> scheduledToolFilter
            }
            val rawRunToolExecutor = AgentModelClient.ToolExecutor { call ->
                val profileRejection = AgentToolProfile
                    .fromWireValue(Prefs.toolProfileWire())
                    .rejectionJson(call.name)
                if (profileRejection != null) {
                    AgentModelClient.ToolResult(profileRejection)
                } else if (!Prefs.isToolEnabled(call.name)) {
                    // 工具列表禁用开关在执行层统一复核：子代理/定时/历史/MCP/插件等
                    // 附加工具此前不走 AgentLocalTools 的检查，关闭后仍可被调用。
                    AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", false)
                            .put("code", "TOOL_DISABLED")
                            .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                            .toString(),
                    )
                } else if (commanderActive() && !CommanderToolPolicy.allows(call.name) &&
                    !AgentToolRequirements.isGuiCanvasTool(call.name)
                ) {
                    // 分工模式的工具边界在执行层同样生效，不只靠工具目录过滤：
                    // 指挥官即使发出目录外的执行类调用也不会被执行，只能派给工人。
                    // 例外：虚拟屏/GUI 画布工具子智能体被禁止使用，只能由指挥官亲自执行，
                    // 与 AgentModelClient 的目录保留保持一致。
                    AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", false)
                            .put("code", "COMMANDER_TOOL_NOT_ALLOWED")
                            .put(
                                "message",
                                "分工模式下指挥官不能亲自调用 ${call.name}；" +
                                    "这不是失败，请立即把这项技术执行派给 subagent coder 工人。",
                            )
                            .put(
                                "self_heal_alternative",
                                "立即调用 subagent(subagent_type=\"coder\") 派发同一任务；" +
                                    "不要重试亲自调用 ${call.name}。",
                            )
                            .put("do_not_retry_same_path", true)
                            .toString(),
                    )
                } else if (call.name == InlineWidget.TOOL_NAME) {
                    if (!widgetToolEnabled) {
                        AgentModelClient.ToolResult(JSONObject().put("ok", false).put("code", "TOOL_NOT_AVAILABLE")
                            .put("message", "show_widget is not available in this run").toString())
                    } else {
                        widgetToolExecutor.execute(call)
                    }
                } else if (call.name in ImageGenToolCatalog.names) {
                    if (!Prefs.isToolEnabled(call.name)) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "TOOL_DISABLED")
                                .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                                .toString(),
                        )
                    } else {
                        imageGenToolExecutor.execute(call)
                    }
                } else if (call.name in VideoGenToolCatalog.names) {
                    videoGenToolExecutor.execute(call)
                } else if (call.name in ScheduledTaskToolCatalog.manageNames) {
                    scheduledToolExecutor.executeManage(call)
                } else if (call.name in ScheduledTaskToolCatalog.selfRunNames) {
                    scheduledToolExecutor.executeSelfRun(call)
                } else if (scheduledRunContext != null &&
                    !scheduledRunContext.capabilities.guiTools &&
                    AgentToolRequirements.requiresGuiControl(call.name)
                ) {
                    AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", false)
                            .put("code", "GUI_DISABLED_IN_SCHEDULED_TASK")
                            .put("message", "当前定时任务未开启应用界面（GUI）操作权限，本次未执行")
                            .toString(),
                    )
                } else if (call.name in AgentSubagentToolCatalog.names) {
                    if (!subagentAllowed()) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "SUBAGENT_DISABLED")
                                .put("message", "Subagent 权限已关闭")
                                .toString(),
                        )
                    } else if (call.name == AgentSubagentToolCatalog.PROFILE_TOOL_NAME) {
                        subagentExecutor.executeProfileManagement(call)
                    } else {
                        subagentExecutor.execute(call.round, call)
                    }
                } else if (call.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null) {
                    historyTool.execute(call)
                } else if (call.name in CharacterMemoryTools.NAMES && characterMemoryTools != null) {
                    if (!Prefs.isToolEnabled(call.name)) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "TOOL_DISABLED")
                                .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                                .toString(),
                        )
                    } else {
                        characterMemoryTools.execute(call)
                    }
                } else if (activePluginExecutor.contains(call.name)) {
                    activePluginExecutor.execute(call)
                } else routingExecutor.execute(call).also { result ->
                    if (call.name == "memory_write") {
                        runCatching { JSONObject(result.content) }.getOrNull()
                            ?.takeIf { it.optBoolean("ok") }
                            ?.let { ConversationMemoryPins.recordOwnWrite(conversationId, it.optString("revision")) }
                    }
                }
            }
            // 失败自愈闭环（1.3.1）：任意工具 ok=false 时统一分类并附自愈建议
            // （先查日志/状态、改参数、替代路径、同路径重试上限），模型据此换路而非盲重试；
            // 经验只记工具名/错误码/分类/替代路径进错误日志，下次任务常驻注入绕开旧路径。
            // SKIPPED_BY_STEERING 是插话跳过未执行，不是失败，不分类不记录。
            val toolFailureAttempts = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val recordedFailureSignatures =
                java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            // 回答审查（1.3.2）：收集本轮工具证据（名/成败/错误码/交付路径），
            // 收尾对照用户要求核查；敏感结果不记路径。收集失败不影响工具执行。
            val reviewEvidence =
                java.util.Collections.synchronizedList(mutableListOf<AnswerReviewToolEvidence>())
            val runToolExecutor = AgentModelClient.ToolExecutor { call ->
                val result = rawRunToolExecutor.execute(call)
                val json = runCatching { JSONObject(result.content) }.getOrNull()
                runCatching {
                    val args = runCatching { JSONObject(call.argumentsJson) }.getOrNull()
                    val path = if (result.sensitive) {
                        ""
                    } else {
                        listOf("display_path", "path", "file_path")
                            .firstNotNullOfOrNull { key ->
                                json?.optString(key)?.takeIf(String::isNotBlank)
                            }
                            ?: (args?.optString("path")?.takeIf(String::isNotBlank) ?: "")
                    }
                    // 1.6.2：成功删除/清理的路径单独记证据，回答审查不把
                    // 已清理文件误报为「路径不存在」。
                    val toolOk = when {
                        json == null -> null
                        json.opt("ok") == false -> false
                        json.opt("ok") == true -> true
                        else -> null
                    }
                    val argsText = call.argumentsJson
                    val isDeletion = toolOk == true && !result.sensitive && (
                        "delete" in call.name || "remove" in call.name ||
                            Regex("""(^|[;&|]\s*)(rm|unlink|rmdir)\s""")
                                .containsMatchIn(argsText)
                        )
                    val deletedPaths = if (isDeletion) {
                        Regex("(/storage/emulated/0/[^\\s`\"'，。；）)]+|/sdcard/[^\\s`\"'，。；）)]+)")
                            .findAll(argsText + " " + path)
                            .map { it.value.trimEnd('。', '，', ',', '；', ';', '）', ')') }
                            .distinct().toList()
                    } else {
                        emptyList()
                    }
                    reviewEvidence += AnswerReviewToolEvidence(
                        name = call.name,
                        ok = toolOk,
                        code = json?.optString("code").orEmpty(),
                        path = path,
                        deletedPaths = deletedPaths,
                    )
                }
                if (json?.optString("code") != "SKIPPED_BY_STEERING") {
                    // 任务回放 + 任务保险（1.3.1）：关键步骤时间线与已完成步骤同步落盘，
                    // 记录失败不影响工具结果本身。
                    runCatching {
                        TaskReplayRecorder.recordToolResult(
                            context = appContext,
                            runId = request.runId,
                            conversationId = conversationId,
                            call = call,
                            result = result,
                        )
                    }
                    runCatching { insuranceRecorder?.onToolResult(appContext, call, result) }
                }
                if (json == null || json.opt("ok") != false ||
                    json.optString("code") == "SKIPPED_BY_STEERING"
                ) {
                    result
                } else {
                    val code = json.optString("code")
                    // 主动巡检：工具红字失败入台账（只记工具名/错误码/时间）。
                    io.github.mangi.eta.agent.patrol.ToolFailureLedger.record(
                        appContext, call.name, code,
                    )
                    val message = listOf("message", "error", "detail")
                        .firstNotNullOfOrNull { key ->
                            (json.opt(key) as? String)?.takeIf { it.isNotBlank() }
                        }.orEmpty()
                    val advice = ToolSelfHealPolicy.classifyFailure(call.name, code, message)
                    val signature =
                        ToolSelfHealPolicy.failureSignature(call.name, advice, code)
                    val attempt = toolFailureAttempts.merge(signature, 1, Int::plus) ?: 1
                    val retryAllowed =
                        ToolSelfHealPolicy.shouldRetrySamePath(advice, attempt)
                    var totalCount = attempt
                    if (memorySedimentEnabled && recordedFailureSignatures.add(signature)) {
                        // 每轮同签名只沉淀一次，避免一轮内多次失败把次数刷高；
                        // 跨轮累计靠错误日志条目里的 ×N。
                        runCatching {
                            val key = "${call.name}:${code.ifBlank { "NO_CODE" }}"
                            val previous = MemoryEntries.parse(
                                AgentMemoryRepository.snapshot().content,
                            ).firstOrNull { it.category == "错误日志" && it.key == key }
                            val (point, count) = MemorySediment.toolFailurePoint(
                                toolName = call.name,
                                code = code,
                                kindLabel = advice.kind.label,
                                alternativePath = advice.alternativePath,
                                previousText = previous?.text,
                            )
                            totalCount = count
                            AgentMemoryRepository.upsertEntry(
                                point.category, point.key, point.text,
                            )
                        }
                    }
                    json.put("failure_kind", advice.kind.name)
                        .put("failure_kind_label", advice.kind.label)
                        .put("self_heal_check_first", advice.checkFirst)
                        .put("self_heal_alternative", advice.alternativePath)
                        .put("failure_attempt", attempt)
                        .put("retry_limit", advice.maxRetries)
                        .put("do_not_retry_same_path", !retryAllowed)
                    ToolSelfHealPolicy.skillSedimentHint(call.name, advice, totalCount)
                        ?.let { json.put("skill_sediment_hint", it) }
                    result.copy(content = json.toString())
                }
            }
            // 双阶段编排运行器与规划只读锁执行层（2.1.7）：目录过滤之外再拦越权调用。
            val orchestratorRunner = if (orchestratorActive()) {
                OrchestratorExecutorRunner(
                    conversationKey = browserKey,
                    parentController = runController,
                    executorConfigProvider = {
                        val rawExecutorConfig = runBlocking {
                            RuntimeConfigRepository.executorRuntimeConfig(request.config)
                        }
                        AgentRuntimePolicy.constrain(rawExecutorConfig, currentPermissions())
                    },
                    capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                    baseToolExecutor = runToolExecutor,
                    skillContext = skillContext,
                    memoryContext = memoryContext,
                    executorAdditionalTools = executorRunTools ?: JSONArray(),
                    executionContext = executor.terminalExecutionContext,
                    baseExtraSystemContext = listOfNotNull(
                        projectContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
                    ).joinToString("\n\n"),
                    onParentEvent = { orchestratorEvent ->
                        timing.accept(orchestratorEvent)
                        acceptEvent(
                            session,
                            orchestratorEvent,
                            archivedEvents,
                            entrySurfaceGuard,
                            checkpointRecorder,
                        )
                    },
                )
            } else {
                null
            }
            val effectiveToolExecutor = if (orchestratorRunner != null) {
                AgentModelClient.ToolExecutor { call ->
                    if (call.name == AgentOrchestratorToolCatalog.HANDOFF_TOOL_NAME) {
                        orchestratorRunner.execute(call.round, call)
                    } else {
                        when (
                            val decision = OrchestratorPlannerPolicy.validatePlannerToolCall(call) { resumeId ->
                                SubagentSessionStore.get(browserKey, resumeId)?.profile?.name == "explore"
                            }
                        ) {
                            is OrchestratorPlannerPolicy.PlannerToolDecision.Allow ->
                                runToolExecutor.execute(decision.effectiveCall)
                            is OrchestratorPlannerPolicy.PlannerToolDecision.Reject ->
                                AgentModelClient.ToolResult(
                                    JSONObject()
                                        .put("ok", false)
                                        .put("code", decision.code)
                                        .put("message", decision.message)
                                        .put(
                                            "self_heal_alternative",
                                            "完成只读摸底后调用 handoff_to_executor 交接执行层，不要重试亲自调用 ${call.name}。",
                                        )
                                        .put("do_not_retry_same_path", true)
                                        .toString(),
                                )
                        }
                    }
                }
            } else {
                runToolExecutor
            }
            val completedResponse = AgentModelClient.complete(
                config = request.config,
                sessionId = request.effectiveModelSessionId,
                operationId = request.runId,
                initialUserMessageId = uiPayload?.promptMessageId(request.runId) ?: "user-${request.runId}",
                initialSupplementIndex = uiPayload?.lastSupplementIndex ?: 0,
                roleplayContext = roleplayContext,
                extensionContext = extensionContext,
                rewriteReply = request.operation == AgentRuntimeWire.OP_REWRITE_REPLY,
                compactOnly = request.operation == AgentRuntimeWire.OP_COMPACT,
                onContextSnapshot = { snapshot ->
                    // 压缩会把历史里的记忆写入摘要掉，下一轮需要重新注入最新记忆。
                    ConversationMemoryPins.forget(conversationId)
                    val committed = snapshot.copy(operationId = request.runId)
                    AgentRunCheckpointStore.saveContext(appContext, request.runId, committed)
                    session.updateContext(committed)
                    runCatching {
                        committed.messages.lastOrNull { it.contextSummary }
                            ?.content
                            ?.let { summary -> insuranceRecorder?.onContextSummary(summary) }
                    }
                },
                onTranscript = { transcript ->
                    AgentRunCheckpointStore.saveTranscript(appContext, request.runId, transcript)
                    session.updateTranscript(transcript)
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                prompt = request.prompt,
                assistantScreenContext = request.assistantScreenContext,
                extraSystemContext = listOfNotNull(
                    insuranceRecorder?.resumePromptOrNull(),
                    // 应用知识按需注入：只带本轮 prompt 匹配到的应用（深链/路径），无命中不占上下文。
                    if (roleplayContext == null) {
                        AppKnowledgeStore.promptContextFor(appContext, request.prompt)
                            .takeIf { it.isNotBlank() }
                    } else {
                        null
                    },
                    projectContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
                    scheduledRunContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
                    referencedConversationsContext?.takeIf { it.isNotBlank() },
                    if (orchestratorActive()) {
                        OrchestratorPlannerPolicy.buildPlannerSystemGuidance()
                    } else {
                        null
                    },
                ).joinToString("\n\n"),
                toolFilter = effectiveToolFilter,
                toolExecutor = effectiveToolExecutor,
                images = request.images,
                history = request.history,
                runController = runController,
                skillContext = skillContext,
                memoryContext = memoryContext,
                additionalTools = runTools,
                executionContext = executor.terminalExecutionContext,
                armorIntent = request.prompt,
                armorActive = roleplayContext == null && request.operation != AgentRuntimeWire.OP_REWRITE_REPLY &&
                    request.operation != AgentRuntimeWire.OP_COMPACT,
                commanderActive = commanderActive(),
                // 编排规划层自身即规划者，不再叠加自动规划层 notes 省 token 防冲突。
                usePlanner = !orchestratorActive(),
                orchestratorActive = orchestratorActive(),
            ) { event ->
                timing.accept(event)
                acceptEvent(
                    session,
                    event,
                    archivedEvents,
                    entrySurfaceGuard,
                    checkpointRecorder,
                )
            }
            response = completedResponse
            if (memorySedimentEnabled) {
                // 自动沉淀：只提炼要点，不存聊天原文；失败不影响本轮结果。
                runCatching {
                    MemorySediment.extract(request.prompt).forEach { point ->
                        AgentMemoryRepository.upsertEntry(point.category, point.key, point.text)
                    }
                }
            }
            // 回答审查（1.3.2）：任务类回答收尾对照要求/工具记录/交付文件核查，
            // 只在回答下方标问题、不拦截；纯聊天与角色扮演不审。审查失败不影响结果。
            val reviewedContent = runCatching {
                if (roleplayContext != null ||
                    request.operation != AgentRuntimeWire.OP_CHAT ||
                    !AnswerReviewSettings.isEnabled()
                ) {
                    completedResponse.content
                } else {
                    val report = AnswerReviewer.review(
                        prompt = request.prompt,
                        answer = completedResponse.content,
                        tools = synchronized(reviewEvidence) { reviewEvidence.toList() },
                        runId = request.runId,
                        conversationId = conversationId.orEmpty(),
                        fileExists = { path ->
                            runCatching { java.io.File(path).exists() }.getOrNull()
                        },
                    )
                    if (report.reviewed) {
                        AnswerReviewStore.save(
                            AnswerReviewStore.rootDir(appContext.filesDir),
                            report,
                        )
                    }
                    completedResponse.content + report.toMarkdownFooter()
                }
            }.getOrDefault(completedResponse.content)
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = true,
                content = reviewedContent,
                reasoningContent = completedResponse.reasoningContent,
                transcript = completedResponse.transcript,
                contextSnapshot = completedResponse.contextSnapshot?.copy(operationId = request.runId),
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } catch (throwable: Throwable) {
            // 失败时历史是否完整落盘不确定，放弃固定的记忆快照；记忆未变时重新注入的内容逐字节相同。
            ConversationMemoryPins.forget(memoryConversationId)
            cancelled = runController.isCancelled || throwable is AgentRunCancelledException
            val modelFailure = throwable as? AgentModelExecutionException
            val message = if (cancelled) {
                AppStrings.get(R.string.runtime_err_stopped, "已停止")
            } else {
                // 混淆代号（如 li0）禁止外露到界面/落库，统一人话兜底（E-006）。
                throwable.readableMessage("运行失败，请重试；若反复出现，先观察当前状态再继续")
            }
            if (cancelled) {
                AndroidAgentLogger.info("Agent runtime stopped")
            } else {
                val requestFailure = modelFailure?.cause as? AgentModelFailure
                AndroidAgentLogger.error(
                    "Agent runtime failed: type=${throwable.safeLogType()}, " +
                        "stage=${modelFailure?.stage?.name.orEmpty()}, " +
                        "tool=${modelFailure?.toolName.orEmpty()}, " +
                        "model_code=${requestFailure?.code.orEmpty()}, " +
                        "cause_type=${(modelFailure?.cause ?: throwable).safeLogType()}"
                )
                if (memorySedimentEnabled) {
                    // 习惯学习：即便本轮失败，用户纠正/以后类原话也要沉淀为习惯，
                    // 否则纠正只在成功轮生效；extract 已做秘密过滤与去重，重复写入无副作用。
                    runCatching {
                        MemorySediment.extract(request.prompt).forEach { point ->
                            AgentMemoryRepository.upsertEntry(point.category, point.key, point.text)
                        }
                    }
                    // 任务失败自动记入错误日志，同类错误累加次数。
                    runCatching {
                        val previous = MemoryEntries.parse(AgentMemoryRepository.snapshot().content)
                            .firstOrNull { it.category == "错误日志" && it.key == message.replace(Regex("\\s+"), " ").trim().take(40) }
                        val point = MemorySediment.failurePoint(request.prompt, message, previous?.text)
                        AgentMemoryRepository.upsertEntry(point.category, point.key, point.text)
                    }
                }
                val event = AgentEvent.RunFailed(message)
                runCatching {
                    acceptEvent(
                        session,
                        event,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                }.onFailure { checkpointFailure ->
                    AndroidAgentLogger.error(
                        "Agent runtime failure checkpoint failed: " +
                            "type=${checkpointFailure.safeLogType()}"
                    )
                    session.emit(event)
                }
            }
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = false,
                content = "",
                error = message,
                reasoningContent = modelFailure?.reasoningContent.orEmpty(),
                transcript = modelFailure?.transcript.orEmpty(),
                contextSnapshot = modelFailure?.contextSnapshot?.copy(operationId = request.runId) ?: session.contextSnapshot,
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } finally {
            // 先标记收尾，再释放 GUI 控制权，防止释放胶囊到 session.complete 落盘之间出现灵动岛误提升空窗。
            try {
                onFinalizing()
            } catch (_: Exception) {
                // 收尾标记失败不影响后续资源释放。
            }
            runCatching { pluginExecutor?.close() }
            runCatching { toolsBinding?.close() }
            runCatching { toolExecutor?.close() }
            runCatching { guiRun?.close() }
            runCatching { browserBinding?.close() }
            // 构建工作目录用完自动删：成功/失败/取消都走 finally，手机不留残留。
            BuildWorkCleanup.cleanupAsync()
        }

        runCatching { insuranceRecorder?.finish(ok = result.ok, cancelled = cancelled) }

        if (cancelled && session.isTerminal) {
            runCatching {
                persistArtifacts(snapshotRequest(request), result, snapshotArchivedEvents(archivedEvents))
            }.onFailure { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime cancelled result persistence failed: " +
                        "type=${throwable.safeLogType()}"
                )
            }
            return Outcome(
                result = result,
                entrySurfaceGuard = entrySurfaceGuard,
                shouldUpdateHost = true,
            )
        }

        val completedRequest = runCatching { snapshotRequest(request) }
            .getOrElse { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime request snapshot failed: type=${throwable.safeLogType()}"
                )
                request
            }
        val committed = session.complete(result) {
            runCatching { checkpointRecorder?.seal() }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime checkpoint seal failed: type=${throwable.safeLogType()}"
                    )
                }
            runCatching { persistArtifacts(completedRequest, result, snapshotArchivedEvents(archivedEvents)) }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime artifact persistence failed: type=${throwable.safeLogType()}"
                    )
                }
        }
        return Outcome(
            result = result,
            entrySurfaceGuard = entrySurfaceGuard,
            completedRequest = completedRequest.takeIf { committed },
            response = response.takeIf { committed },
            shouldUpdateHost = committed,
        )
    }

    private fun acceptEvent(
        session: AgentRuntimeSession,
        event: AgentEvent,
        archivedEvents: MutableList<AgentEvent>?,
        entrySurfaceGuard: EntrySurfaceGuard?,
        checkpointRecorder: AgentRunCheckpointRecorder?,
    ) {
        checkpointRecorder?.accept(event)
        if (!session.emit(event)) return
        // 多 Subagent 并发会跨线程回调 acceptEvent；只缓存可落盘事件，避免瞬态进度堆积内存。
        if (archivedEvents != null) {
            event.recoveryProjection()?.let { durable ->
                synchronized(archivedEvents) {
                    archivedEvents.add(durable)
                }
            }
        }
        if (event is AgentEvent.ModelRetryScheduled) {
            AndroidAgentLogger.warn("Agent runtime event: ${event.toLogLine()}")
        } else if (event !is AgentEvent.AssistantBlockDelta) {
            AndroidAgentLogger.debug { "Agent runtime event: ${event.toLogLine()}" }
        }
        runCatching { onAcceptedEvent(event, entrySurfaceGuard) }
            .onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_event_projection_failed") {
                    "Agent runtime event projection failed: type=${throwable.safeLogType()}"
                }
            }
    }

    private fun snapshotArchivedEvents(archivedEvents: MutableList<AgentEvent>?): List<AgentEvent> {
        if (archivedEvents == null) return emptyList()
        return synchronized(archivedEvents) { archivedEvents.toList() }
    }

    companion object {
        internal fun supportsHistoryTool(operation: String): Boolean =
            operation == AgentRuntimeWire.OP_CHAT || operation == AgentRuntimeWire.OP_COMPACT

        internal fun buildRunTools(
            mcpTools: JSONArray,
            subagentAllowed: Boolean,
            includeHistoryTool: Boolean,
            includeCharacterMemoryTools: Boolean,
            isToolEnabled: (String) -> Boolean = Prefs::isToolEnabled,
            includeScheduledManageTool: Boolean = false,
            includeScheduledSelfRunTools: Boolean = false,
            includeImageGenTool: Boolean = false,
            includeVideoGenTool: Boolean = false,
            includeWidgetTool: Boolean = false,
        ): JSONArray = JSONArray().also { tools ->
            // 全部附加工具统一过工具列表禁用开关（含传入的 MCP/插件工具），
            // 与静态目录的 disabledTools 过滤保持一致，不再静默绕过。
            fun appendEnabled(source: JSONArray) {
                for (index in 0 until source.length()) {
                    val schema = source.optJSONObject(index) ?: continue
                    val name = schema.optJSONObject("function")?.optString("name").orEmpty()
                    if (name.isBlank() || isToolEnabled(name)) tools.put(schema)
                }
            }
            appendEnabled(JSONArray(mcpTools.toString()))
            if (subagentAllowed) appendEnabled(JSONArray().also { AgentSubagentToolCatalog.appendSchemas(it) })
            if (includeHistoryTool) appendEnabled(JSONArray().put(AgentConversationToolCatalog.schema()))
            if (includeScheduledManageTool) {
                appendEnabled(JSONArray().also(ScheduledTaskToolCatalog::appendManageTool))
            }
            if (includeScheduledSelfRunTools) {
                appendEnabled(JSONArray().also(ScheduledTaskToolCatalog::appendSelfRunTools))
            }
            if (includeImageGenTool) appendEnabled(JSONArray().also(ImageGenToolCatalog::appendTo))
            if (includeVideoGenTool) appendEnabled(JSONArray().also(VideoGenToolCatalog::appendTo))
            if (includeWidgetTool && isToolEnabled(InlineWidget.TOOL_NAME)) tools.put(InlineWidgetToolCatalog.schema())
            if (includeCharacterMemoryTools) {
                appendEnabled(JSONArray().also(CharacterMemoryTools::appendSchemas))
            }
        }
    }
}
