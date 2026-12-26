package io.github.mangi.eta.agent.runtime

import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import android.app.Service
import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import io.github.mangi.eta.ui.MainActivity
import io.github.mangi.eta.ui.conversationHandoffStartMode
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.media.AgentImageCodec
import io.github.mangi.eta.agent.overlay.AgentHapticFeedback
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.AgentOverlayVisibilityPolicy
import io.github.mangi.eta.agent.overlay.CapsuleCompletionPolicy
import io.github.mangi.eta.agent.overlay.CapsuleTimingPolicy
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.agent.overlay.applyEvent
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunner
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.runBlocking
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.archive.AgentRuntimeResultStore
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeImageTransfer
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload
import io.github.mangi.eta.agent.runtime.ipc.AgentWireText

/**
 * 模块进程内的通用 Agent Runtime。
 *
 * Hook 入口只发送请求和接收结果；模型调用、工具执行、运行状态浮窗都在本服务中完成。
 */
internal class AgentRuntimeService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private val mainHandler = Handler(Looper.getMainLooper())
    private val resultIo = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "agent-result-io") }
    private val serviceMessenger = Messenger(IncomingHandler())

    private val runs = RuntimeRunRegistry()
    private val guiControl = GuiControlCoordinator()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var destroyed = false
    @Volatile private var lastGuiOwnerRunId: String? = null
    private var displayedRun: RuntimeRunRegistry.Run? = null
    private var screenWakeLock: PowerManager.WakeLock? = null
    private var localPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var overlaySettingsListenerCleanup: (() -> Unit)? = null
    private var lastKnownUseLiveUpdate: Boolean? = null

    internal val overlayHost by lazy {
        AgentRuntimeOverlayHost(
            serviceContext = this,
            lifecycleOwner = this,
            savedStateRegistryOwner = this,
            mainHandler = mainHandler,
            currentDisplayedRun = { displayedRun },
            isKeepScreenOn = { keepScreenOn.value },
            onPause = ::requestPause,
            onResume = ::requestResume,
            onStop = ::requestStop,
            onSupplement = ::requestSupplement,
            onDismissResult = ::dismissResult,
            onOpenEtaFromResult = ::openEtaFromResult,
            onReturnToConversation = ::returnToConversationFromCapsule,
        )
    }
    private val hideToken = Any()
    /** 终态停留/淡出期间的收尾动作；用户点按时立即执行，不等停留结束。 */
    private var pendingFinalTransition: (() -> Unit)? = null

    /** 当前停留是否为完成小球（10 秒消失、点按回对话），与失败停留区分。 */
    private var completionBallPending = false

    /** 会话结束后按停留时长保留虚拟屏舞台可见；到期/手动停止/新任务时清除。 */
    private var retainedStageVisible = false

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        overlayHost.attach()
        overlayHost.onCapsuleInteraction = {
            pendingFinalTransition?.let { transition ->
                pendingFinalTransition = null
                mainHandler.removeCallbacksAndMessages(hideToken)
                transition()
            }
        }
        // 完成小球拖动/长按是操作：拖动中暂停消失计时，松手后重新计 10 秒。
        overlayHost.onCompletionBallActivity = { dragging ->
            if (completionBallPending && !overlayHost.isCapsuleDismissing) {
                if (dragging) {
                    mainHandler.removeCallbacksAndMessages(hideToken)
                } else {
                    scheduleCompletionBallDismissal()
                }
            }
        }
        Prefs.localAgentPreferences()?.let { prefs ->
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED) {
                    mainHandler.post(::updateKeepScreenOn)
                }
                if (key == Prefs.Keys.AGENT_VIRTUAL_DISPLAY_KEEP_MINUTES) {
                    mainHandler.post(::applyRetentionSettingChange)
                }
            }
            localPrefsListener = listener
            prefs.registerOnSharedPreferenceChangeListener(listener)
        }
        // 胶囊 ↔ 流体云设置切换立即生效：正在跑的任务当场换展示渠道，
        // 不等下次任务。其他悬浮设置变化不触发（闲置秒数由浮窗宿主处理）。
        lastKnownUseLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate
        overlaySettingsListenerCleanup = OverlaySettingsStore.addListener {
            mainHandler.post {
                if (destroyed) return@post
                val useLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate
                if (useLiveUpdate != lastKnownUseLiveUpdate) {
                    lastKnownUseLiveUpdate = useLiveUpdate
                    syncCapsuleVisibility()
                    publishExecutionState()
                }
            }
        }
        serviceScope.launch { guiControl.state.collect(::applyGuiControlState) }
        serviceScope.launch {
            VirtualDisplayController.snapshots.collect { snapshot ->
                if (overlayHost.updateVirtualDisplay(snapshot)) {
                    if (retainedStageVisible && !snapshot.active && runs.all().isEmpty()) {
                        retainedStageVisible = false
                        dismissAndStop()
                    } else {
                        syncCapsuleVisibility()
                        publishExecutionState()
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        if (intent.action != AgentRuntimeWire.ACTION_BIND) return null
        return serviceMessenger.binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_KEEP_ALIVE || runs.all().isEmpty()) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (runs.all().isNotEmpty()) {
            AndroidAgentLogger.debug {
                "Agent runtime client unbound while run is active; detached run continues"
            }
        }
        return false
    }

    override fun onDestroy() {
        destroyed = true
        if (activeInstance === this) activeInstance = null
        localPrefsListener?.let { listener ->
            Prefs.localAgentPreferences()?.unregisterOnSharedPreferenceChangeListener(listener)
        }
        localPrefsListener = null
        overlaySettingsListenerCleanup?.invoke()
        overlaySettingsListenerCleanup = null
        setKeepScreenOn(false)
        runs.all().forEach { run ->
            run.releaseIncoming()
            run.session.cancel(
                AppStrings.get(R.string.runtime_err_service_stopped, "Agent Runtime 服务已停止")
            )
        }
        displayedRun = null
        serviceScope.cancel()
        AgentExecutionService.updateRunStatus(this, null, activeRunCount = 0)
        resultIo.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        overlayHost.detachAndDestroy()
        // 会话结束保留期内的虚拟屏不随服务销毁关闭：计时在控制器单例上，
        // 到时自动关、新会话复用时取消；其余情况（任务中途服务被拆等）照旧立即释放。
        // 关后台不关虚拟屏：开启时服务销毁也保留虚拟屏（进程被系统强杀除外）。
        // 2.2.0：服务进程可能未初始化本地 prefs，不初始化 isEnabled 恒回默认值
        // false，导致「关后台不关虚拟屏」开了也关屏。读开关前先初始化真读。
        Prefs.initLocal(applicationContext)
        if (!VirtualDisplayController.hasPendingRetention() &&
            !Prefs.isEnabled(Prefs.Keys.VD_KEEP_DISPLAY_ON_APP_CLEAR)
        ) {
            VirtualDisplayController.release(this)
        }
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    private inner class IncomingHandler : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (!isMessageSenderAllowed(msg)) {
                if (msg.what == AgentRuntimeWire.MSG_START_RUN) {
                    AgentRuntimeWire.closeImageDescriptors(msg.data)
                } else if (msg.what == AgentRuntimeWire.MSG_STEER) {
                    AgentWireText.close(msg.data)
                }
                return
            }
            when (msg.what) {
                AgentRuntimeWire.MSG_START_RUN -> {
                    val data = msg.data
                    if (data == null) {
                        finishWithFailure(
                            AppStrings.get(R.string.runtime_err_missing_body, "Agent Runtime 请求缺少消息体"),
                            msg.replyTo,
                        )
                        return
                    }
                    val incoming = runCatching {
                        AgentRuntimeWire.incomingRunRequestFromBundle(data)
                    }.getOrElse { throwable ->
                        AndroidAgentLogger.warnThrottled("runtime_invalid_start_request") {
                            "Agent runtime rejected invalid start request: type=${throwable.safeLogType()}"
                        }
                        finishWithFailure(
                            AppStrings.get(R.string.runtime_err_invalid_format, "Agent Runtime 请求格式无效"),
                            msg.replyTo,
                        )
                        return
                    }
                    val request = incoming.request
                    if (request.runId.isBlank() || (request.operation != AgentRuntimeWire.OP_COMPACT && request.prompt.isBlank() && incoming.images.isEmpty() && !incoming.hasDeferredPrompt)) {
                        incoming.close()
                        finishWithFailure(
                            AppStrings.get(
                                R.string.runtime_err_missing_input,
                                "Agent Runtime 请求缺少 runId 或用户输入",
                            ),
                            msg.replyTo,
                        )
                        return
                    }
                    ingestRunRequest(incoming, msg.replyTo)
                }

                AgentRuntimeWire.MSG_CANCEL -> {
                    val runId = msg.data?.let(AgentRuntimeWire::runIdFromBundle).orEmpty()
                    if (runId.isNotBlank()) cancelRun(runId)
                }

                AgentRuntimeWire.MSG_STEER -> {
                    steerRun(msg.data, msg.replyTo)
                }

                AgentRuntimeWire.MSG_ACK_RESULT -> {
                    val runId = AgentRuntimeWire.runIdFromBundle(msg.data ?: return)
                    dispatchResultIo { AgentRuntimeResultStore.remove(this@AgentRuntimeService, runId) }
                }

                AgentRuntimeWire.MSG_READ_CONTEXT_RESULT -> {
                    val runId = AgentRuntimeWire.runIdFromBundle(msg.data ?: return)
                    val owner = msg.data.getString("context_owner").orEmpty()
                    val replyTo = msg.replyTo
                    dispatchResultIo {
                        val target = AgentRuntimeResultStore.readOwned(this@AgentRuntimeService, runId, owner)
                        sendResultNow(
                            replyTo,
                            target?.result ?: AgentRuntimeWire.RunResult(
                                runId,
                                false,
                                "",
                                AppStrings.get(
                                    R.string.runtime_err_full_result_unavailable,
                                    "完整运行结果不可用",
                                ),
                                contextSnapshotRef = runId,
                            ),
                        )
                    }
                }

                AgentRuntimeWire.MSG_DRAIN_RESULTS -> {
                    sendDrainedResults(msg.replyTo, msg.data?.getBoolean("complete_result_refs") == true)
                }

                AgentRuntimeWire.MSG_QUERY_ACTIVE_RUN -> {
                    sendActiveRun(msg.replyTo)
                }

                AgentRuntimeWire.MSG_QUERY_ACTIVE_RUNS -> {
                    sendActiveRuns(msg.replyTo)
                }

                AgentRuntimeWire.MSG_ATTACH_RUN -> {
                    attachRun(
                        runId = AgentRuntimeWire.runIdFromBundle(msg.data ?: return),
                        replyTo = msg.replyTo,
                    )
                }
            }
        }
    }

    private fun ingestRunRequest(
        incoming: AgentRuntimeWire.IncomingRunRequest,
        replyTo: Messenger?,
    ) {
        val run = admitRun(incoming.request, replyTo, incoming) ?: return
        thread(name = "agent-runtime-image-ingest") {
            val prepared = runCatching {
                run.session.controller.throwIfCancelled()
                run.awaitPredecessors()
                val request = AgentRuntimeImageTransfer.materialize(incoming)
                if (!AgentRuntimeRequestConfigResolver.requiresRuntimeConfig(request)) {
                    request
                } else {
                    val runtimeConfig = runBlocking {
                        if (AgentRuntimeRequestConfigResolver.usesDefaultRuntimeConfig(request)) {
                            RuntimeConfigRepository.assistantOverlayRuntimeConfig()
                        } else {
                            RuntimeConfigRepository.oauthRuntimeConfigFor(
                                providerId = request.config.providerId,
                                authMode = request.config.authMode,
                                modelName = request.config.model,
                            )
                        }
                    } ?: throw RuntimeConfigUnavailableException()
                    AgentRuntimeRequestConfigResolver.applyRuntimeConfig(request, runtimeConfig)
                }
            }
            mainHandler.post {
                run.releaseIncoming()
                if (destroyed || !runs.contains(run) || run.session.controller.isCancelled) return@post
                prepared.fold(
                    onSuccess = { request ->
                        val permissions = AgentRuntimePolicy.permissions(
                            Prefs.localAgentPreferences()
                        )
                        run.prepared(
                            request.copy(
                                config = AgentRuntimePolicy.constrain(request.config, permissions),
                            ),
                        )
                        executePreparedRun(run)
                    },
                    onFailure = { throwable ->
                        AndroidAgentLogger.warnThrottled("runtime_request_prepare_failed") {
                            "Agent runtime request preparation failed: type=${throwable.safeLogType()}"
                        }
                        failBeforeExecution(
                            run,
                            when (throwable) {
                                is AgentRuntimeImageTransfer.ImageTransferException ->
                                    throwable.message ?: AppStrings.get(
                                        R.string.runtime_err_read_image_failed,
                                        "Agent Runtime 无法读取图片",
                                    )
                                is RuntimeConfigUnavailableException ->
                                    AppStrings.get(
                                        R.string.runtime_err_no_model_configured,
                                        "请先在 Eta 中配置可用的模型",
                                    )
                                else -> AppStrings.get(
                                    R.string.runtime_err_prepare_failed,
                                    "Agent Runtime 无法准备请求",
                                )
                            },
                        )
                    },
                )
            }
        }
    }

    private fun startRun(
        request: AgentRuntimeWire.RunRequest,
        replyTo: Messenger? = null,
    ) {
        val run = admitRun(request, replyTo) ?: return
        run.prepared(request)
        executePreparedRun(run)
    }

    private fun admitRun(
        request: AgentRuntimeWire.RunRequest,
        replyTo: Messenger?,
        incoming: AgentRuntimeWire.IncomingRunRequest? = null,
    ): RuntimeRunRegistry.Run? {
        if (destroyed) {
            incoming?.close()
            sendRequestIngestedTo(replyTo, request.runId)
            sendResultTo(
                replyTo,
                AgentRuntimeWire.RunResult(
                    request.runId,
                    false,
                    "",
                    AppStrings.get(R.string.runtime_err_service_stopped, "Agent Runtime 服务已停止"),
                ),
            )
            return null
        }
        val admission = runs.admit(request) {
            lateinit var session: AgentRuntimeSession
            session = AgentRuntimeSession(
                runId = request.runId,
                operation = request.operation,
                eventSink = { event -> sendEventTo(replyTo, event) },
                resultSink = { result -> sendResultTo(replyTo, result) },
                beforeTerminalPublish = {
                    runs.finish(request.runId, session)?.releaseIncoming()
                    AgentExecutionService.release("run:${request.runId}")
                    mainHandler.post {
                        if (!destroyed) {
                            publishExecutionState()
                            updateKeepScreenOn()
                            if (runs.all().isEmpty() && !guiControl.state.value.userPaused) {
                                // 会话一结束就现读停留时长计时/立即关，不等完成小球、
                                // 结果卡或拆窗路径（此前计时被那些路径推迟甚至吞掉，
                                // 设定看起来没生效）。有展示任务时由终态浮窗接力保留舞台。
                                VirtualDisplayController.onSessionEnded(this@AgentRuntimeService)
                                if (displayedRun == null &&
                                    !VirtualDisplayController.hasPendingRetention()
                                ) {
                                    stopSelf()
                                } else if (displayedRun == null) {
                                    dismissAndStop()
                                }
                            }
                        }
                    }
                },
            )
            RuntimeRunRegistry.Run(request, session, incoming) {
                sendRequestIngestedTo(replyTo, request.runId)
            }
        }
        val run = when (admission) {
            is RuntimeRunRegistry.Admission.Accepted -> admission.run
            is RuntimeRunRegistry.Admission.Duplicate -> {
                incoming?.close()
                sendRequestIngestedTo(replyTo, request.runId)
                if (replyTo != null) {
                    val attached = admission.run.session.attach(
                        eventSink = { event -> sendEventTo(replyTo, event) },
                        resultSink = { result -> sendResultTo(replyTo, result) },
                    )
                    if (!attached) sendResultTo(
                        replyTo,
                        AgentRuntimeWire.RunResult(
                            request.runId,
                            false,
                            "",
                            AppStrings.get(
                                R.string.runtime_err_finished_recover,
                                "任务已结束，请恢复完整结果",
                            ),
                            contextSnapshotRef = request.runId,
                            operation = request.operation,
                        ),
                    )
                }
                return null
            }
            is RuntimeRunRegistry.Admission.Rejected -> {
                incoming?.close()
                sendRequestIngestedTo(replyTo, request.runId)
                AndroidAgentLogger.debug { "Agent runtime request rejected: code=${admission.code}" }
                sendResultTo(replyTo, AgentRuntimeWire.RunResult(
                    request.runId, false, "", admission.message,
                    operation = request.operation, rewriteTargetMessageId = request.rewriteTargetMessageId,
                ))
                return null
            }
        }
        // Root 入口保留原有绑定服务生命周期；新增 FGS 不能成为厂商后台入口的新前置权限。
        // 定时任务显式关闭运行进度通知且设备具备后台豁免时，同样跳过 FGS，做到运行时 0 通知。
        val silentScheduledRun = isSilentScheduledRun(request)
        val skipForegroundLease = silentScheduledRun &&
            ScheduledTaskRunner.canRunSilentlyWithoutForegroundService(this)
        if (!skipForegroundLease) {
            val allowBoundFallback = RootAccess.isGranted
            val executionHeld = AgentExecutionService.acquire(
                this, "run:${request.runId}", allowBoundFallback = allowBoundFallback,
            ) { mainHandler.post { cancelRun(request.runId) } }
            if (!executionHeld && !allowBoundFallback) {
                failBeforeExecution(
                    run,
                    AppStrings.get(
                        R.string.runtime_err_fgs_start_failed,
                        "无法启动后台执行服务，请返回 Eta 后重试",
                    ),
                )
                return null
            }
        }
        admission.replacedRuns.forEach { cancelRun(it.runId) }
        runCatching {
            startService(Intent(this, AgentRuntimeService::class.java).setAction(ACTION_KEEP_ALIVE))
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_keep_alive_start_failed") {
                "Agent runtime keep-alive start failed: type=${throwable.safeLogType()}"
            }
        }
        // 新任务开始取消完成小球的消失计时，由 sync 接力展示新任务胶囊
        // （新任务不走胶囊渠道时直接收尾完成小球，不让它悬停在新任务之上）。
        val preemptedCompletionBall = completionBallPending
        if (preemptedCompletionBall) {
            pendingFinalTransition = null
            completionBallPending = false
            mainHandler.removeCallbacksAndMessages(hideToken)
        }
        // 任务一开始就按设置决定展示渠道：胶囊模式立即显示胶囊（先挂胶囊
        // 再发通知状态，流体云全程不出现），流体云模式则只发提升通知。
        syncCapsuleVisibility(preemptedCompletionBall)
        publishExecutionState()
        updateKeepScreenOn()
        // 新会话接入：取消上一会话结束的虚拟屏保留计时，虚拟屏转归本会话，
        // 本会话结束时再按保留时长设置重新计时，不在中途被旧计时关掉。
        retainedStageVisible = false
        VirtualDisplayController.cancelPendingRetention()
        return run
    }

    private fun failBeforeExecution(run: RuntimeRunRegistry.Run, message: String) {
        run.releaseIncoming()
        val result = AgentRuntimeWire.RunResult(
            run.runId, false, "", message,
            operation = run.request.operation, rewriteTargetMessageId = run.request.rewriteTargetMessageId,
        )
        dispatchResultIo {
            run.session.complete(result) {
                runCatching { persistRunArtifacts(run.snapshotRequest(), result, emptyList()) }
                    .onFailure { throwable ->
                        AndroidAgentLogger.error("Agent runtime preparation result persistence failed: type=${throwable.safeLogType()}")
                    }
            }
        }
    }

    private fun executePreparedRun(run: RuntimeRunRegistry.Run) {
        if (!runs.contains(run)) return
        val screenOnBinding = run.session.controller.register { mainHandler.post(::updateKeepScreenOn) }
        thread(name = "agent-runtime") {
            try {
                executeRun(run)
            } finally {
                screenOnBinding.close()
            }
        }
    }

    private fun executeRun(run: RuntimeRunRegistry.Run) {
        val outcome = AgentRuntimeRunExecutor(
            context = this,
            guiControl = guiControl,
            currentPermissions = ::currentRuntimePermissions,
            snapshotRequest = run::snapshotRequest,
            onAcceptedEvent = { event, _ ->
                handleAcceptedRunEvent(run, event)
            },
            onFinalizing = { run.markFinalizing() },
            persistArtifacts = ::persistRunArtifacts,
        ).execute(run.session, run.request)
        if (!outcome.shouldUpdateHost) return
        postTerminalOverlay(
            run = run,
            result = outcome.result,
            completedContext = outcome.response?.let { completedResponse ->
                outcome.completedRequest?.let { completedRequest ->
                    RuntimeRunRegistry.CompletedContext(
                        request = completedRequest,
                        response = completedResponse,
                    )
                }
            },
        )
    }

    private fun handleAcceptedRunEvent(
        run: RuntimeRunRegistry.Run,
        event: AgentEvent,
    ) {
        if (event is AgentEvent.GuiControlChanged) {
            run.guiStatus = event.status
            if (event.status == GuiControlStatus.Acquired) lastGuiOwnerRunId = run.runId
        }
        mainHandler.post {
            if (destroyed) return@post
            val guiState = guiControl.state.value
            val ownsGui = guiState.ownerRunId == run.runId
            // StateFlow 可以合并短暂的获得与释放；终态归属仍以顺序事件记录的最后所有者为准。
            if (event is AgentEvent.GuiControlChanged && event.status == GuiControlStatus.Acquired &&
                !guiState.userPaused && lastGuiOwnerRunId == run.runId && (ownsGui || guiState.ownerRunId == null)) {
                bindDisplayedRun(run)
            }
            if (AgentOverlayVisibilityPolicy.shouldRecordForegroundExecution(event, true, run.hasUsedGuiOverlay)) {
                run.hasExecutedForegroundTool = true
                run.hasUsedGuiOverlay = true
            }
            runCatching {
                run.overlayState = run.overlayState.applyEvent(event)
                // 胶囊模式下后台任务也展示胶囊：已展示的 run 无论是否持有 GUI
                // 控制权都实时更新胶囊状态（状态文案变化不重置闲置收缩计时）。
                if (displayedRun === run && !guiState.userPaused && !run.session.isTerminal) {
                    overlayHost.overlayState = run.overlayState
                }
                if (!run.session.isTerminal) syncCapsuleVisibility()
                publishExecutionState()
            }.onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_overlay_event_failed") {
                    "Agent runtime overlay event failed: type=${throwable.safeLogType()}"
                }
            }
        }
    }

    private fun persistRunArtifacts(
        request: AgentRuntimeWire.RunRequest,
        result: AgentRuntimeWire.RunResult,
        events: List<AgentEvent>,
    ) {
        // outbox 是终态与在途 checkpoint 之间的提交点；失败时保留 checkpoint 供下次恢复。
        persistCompletedRun(request, result)
        runCatching { persistArchivedRun(request, result, events) }
            .onFailure { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime archive persistence failed: type=${throwable.safeLogType()}"
                )
            }
    }

    private fun postTerminalOverlay(
        run: RuntimeRunRegistry.Run,
        result: AgentRuntimeWire.RunResult,
        completedContext: RuntimeRunRegistry.CompletedContext? = null,
    ) {
        mainHandler.post {
            if (destroyed) return@post
            run.completedContext = completedContext
            val guiState = guiControl.state.value
            // 胶囊模式下后台任务也展示胶囊，其完成同样走停留+淡出收尾；
            // 流体云模式/语音面板等未展示胶囊的 run 不强行弹出完成态。
            if ((lastGuiOwnerRunId != run.runId && displayedRun !== run) || guiState.userPaused ||
                (guiState.ownerRunId != null && guiState.ownerRunId != run.runId)) return@post
            bindDisplayedRun(run)
            updateKeepScreenOn()
            runCatching {
                if (result.ok) {
                    enterFinalState(
                        overlayHost.overlayState.copy(
                            phase = AgentOverlayPhase.FINISHED,
                            status = AgentOverlayStatus.ResultReady,
                            detailText = result.content.trim().ifBlank { overlayHost.overlayState.detailText },
                        ),
                    )
                } else {
                    val stopped = run.session.controller.isCancelled || isStoppedError(result.error)
                    enterFinalState(
                        AgentOverlayState(
                            phase = AgentOverlayPhase.FAILED,
                            status = if (stopped) {
                                AgentOverlayStatus.Stopped
                            } else {
                                AgentOverlayStatus.RunFailed
                            },
                            detailText = if (stopped) {
                                AppStrings.get(R.string.runtime_err_stopped, LEGACY_STOPPED_ERROR)
                            } else {
                                result.error.orEmpty()
                            },
                        ),
                    )
                }
            }.onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_terminal_overlay_failed") {
                    "Agent runtime terminal overlay failed: type=${throwable.safeLogType()}"
                }
            }
        }
    }

    private fun sendEventTo(
        target: Messenger?,
        event: AgentEvent,
    ) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_EVENT)
            msg.data = AgentRuntimeWire.eventToBundle(event)
            target?.send(msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_event_delivery_failed") {
                "Agent runtime event delivery failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun dispatchResultIo(block: () -> Unit) {
        try {
            resultIo.execute {
                try { block() } catch (failure: Exception) {
                    AndroidAgentLogger.warnThrottled("runtime_result_io_failed") {
                        "Agent runtime result I/O failed: type=${failure.safeLogType()}"
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            AndroidAgentLogger.info("Agent runtime result delivery deferred after service stop")
        }
    }

    private fun sendResultTo(target: Messenger?, result: AgentRuntimeWire.RunResult) {
        dispatchResultIo { sendResultNow(target, result) }
    }

    private fun sendResultNow(
        target: Messenger?,
        result: AgentRuntimeWire.RunResult,
    ) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_RESULT)
            msg.data = AgentRuntimeWire.toBundle(result, cacheDir)
            AgentWireText.send(target, msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_result_delivery_failed") {
                "Agent runtime result delivery failed: type=${throwable.safeLogType()}"
            }
            // 不把传输失败伪装成已交付终态；引用使新客户端保留 outbox，等待完整恢复。
            val fallback = AgentRuntimeWire.RunResult(
                result.runId,
                false,
                "",
                AppStrings.get(
                    R.string.runtime_err_result_transfer_failed,
                    "完整结果传输失败，已保存的历史未删除。请重新打开会话恢复。",
                ),
                contextSnapshotRef = result.runId,
                operation = result.operation,
            )
            try {
                target?.send(Message.obtain(null, AgentRuntimeWire.MSG_RESULT).apply {
                    data = AgentRuntimeWire.toBundle(fallback)
                })
            } catch (deliveryFailure: Exception) {
                AndroidAgentLogger.warnThrottled("runtime_result_failure_notice_undelivered") {
                    "Agent runtime result notice undelivered: type=${deliveryFailure.safeLogType()}"
                }
            }
        }
    }

    private fun sendRequestIngestedTo(
        target: Messenger?,
        runId: String,
    ) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_REQUEST_INGESTED)
            msg.data = AgentRuntimeWire.ackBundle(runId)
            target?.send(msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_ingest_ack_failed") {
                "Agent runtime ingest acknowledgement failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun sendDrainedResults(replyTo: Messenger?, referencesOnly: Boolean) {
        dispatchResultIo { sendDrainedResultsNow(replyTo, referencesOnly) }
    }

    private fun sendDrainedResultsNow(replyTo: Messenger?, referencesOnly: Boolean) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_DRAIN_RESULTS_RESPONSE)
            msg.data = AgentRuntimeWire.completedRunsToBundle(
                if (referencesOnly) AgentRuntimeResultStore.pendingPage(this) else AgentRuntimeResultStore.list(this).take(8)
            )
            replyTo?.send(msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_drain_results_failed") {
                "Agent runtime drain results failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun sendActiveRun(replyTo: Messenger?) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_QUERY_ACTIVE_RUN_RESPONSE)
            val snapshots = runs.snapshots()
            val runId = snapshots.firstOrNull { it.runId == guiControl.state.value.ownerRunId }?.runId
                ?: snapshots.firstOrNull()?.runId.orEmpty()
            msg.data = AgentRuntimeWire.ackBundle(runId)
            replyTo?.send(msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_active_run_delivery_failed") {
                "Agent runtime active run delivery failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun sendActiveRuns(replyTo: Messenger?) {
        runCatching {
            replyTo?.send(Message.obtain(null, AgentRuntimeWire.MSG_QUERY_ACTIVE_RUNS_RESPONSE).apply {
                data = AgentRuntimeWire.activeRunsToBundle(runs.snapshots())
            })
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_active_runs_delivery_failed") {
                "Agent runtime active runs delivery failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun attachRun(runId: String, replyTo: Messenger?) {
        val session = runs.get(runId)?.session
        val attached = replyTo != null &&
            runId.isNotBlank() &&
            session?.runId == runId &&
            session.attach(
                eventSink = { event -> sendEventTo(replyTo, event) },
                resultSink = { result -> sendResultTo(replyTo, result) },
                onReplayComplete = { sendAttachRunResponse(runId, replyTo, attached = true) },
            )
        if (!attached) sendAttachRunResponse(runId, replyTo, attached = false)
    }

    private fun sendAttachRunResponse(runId: String, replyTo: Messenger?, attached: Boolean) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_ATTACH_RUN_RESPONSE)
            msg.data = AgentRuntimeWire.attachRunResponseBundle(runId, attached)
            replyTo?.send(msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_attach_run_delivery_failed") {
                "Agent runtime attach response failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun persistCompletedRun(
        request: AgentRuntimeWire.RunRequest,
        result: AgentRuntimeWire.RunResult
    ) {
        val handoff = request.handoff ?: return
        AgentRuntimeResultStore.add(
            this,
            AgentRuntimeWire.CompletedRun(
                handoff = handoff,
                result = result,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    private fun persistArchivedRun(
        request: AgentRuntimeWire.RunRequest,
        result: AgentRuntimeWire.RunResult,
        events: List<AgentEvent>
    ) {
        val handoff = request.handoff ?: return
        AgentExternalArchivePayload.from(handoff.payload) ?: return
        val userImagePreviews = if (
            handoff.source == AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE
        ) {
            request.images
                .asSequence()
                .take(MAX_ARCHIVED_USER_IMAGE_PREVIEWS)
                .mapNotNull { image ->
                    AgentImageCodec.previewFromReference(this, image)?.reference
                }
                .toList()
        } else {
            emptyList()
        }
        AgentRunArchiveStore.add(
            this,
            AgentRunArchiveStore.ArchivedRun(
                handoff = handoff,
                events = events,
                result = result,
                createdAt = System.currentTimeMillis(),
                userImagePreviews = userImagePreviews,
            )
        )
    }

    private fun finishWithFailure(
        message: String,
        replyTo: Messenger? = null,
    ) {
        sendResultTo(
            replyTo,
            AgentRuntimeWire.RunResult(runId = "", ok = false, content = "", error = message),
        )
    }

    private fun requestStop(runId: String?) {
        if (retainedStageVisible && runs.all().isEmpty()) {
            // 保留期舞台上点停止 = 用户手动关闭虚拟屏，不等停留时长到期。
            retainedStageVisible = false
            VirtualDisplayController.release(this)
            dismissAndStop()
            return
        }
        if (runId == null || runs.get(runId) == null) {
            if (!guiControl.state.value.userPaused && displayedRun?.runId == runId &&
                guiControl.state.value.ownerRunId == null) dismissAndStop()
            return
        }
        cancelRun(runId)
    }

    private fun cancelRun(runId: String) {
        if (runId.isBlank()) return
        val run = runs.get(runId) ?: return
        if (run.preparing) {
            run.session.controller.cancel()
            failBeforeExecution(
                run,
                AppStrings.get(R.string.runtime_err_stopped, LEGACY_STOPPED_ERROR),
            )
            return
        }
        val session = run.session
        if (!session.isTerminal) {
            session.controller.cancel()
            run.overlayState = run.overlayState.copy(status = AgentOverlayStatus.Stopping)
            if (displayedRun === run && !guiControl.state.value.userPaused) overlayHost.overlayState = run.overlayState
            updateKeepScreenOn()
            publishExecutionState()
        }
    }

    private val steeringMutex = Mutex()

    private fun steerRun(data: Bundle?, replyTo: Messenger?) {
        if (data == null) {
            sendSteerResponse("", replyTo, accepted = false)
            return
        }
        val incoming = runCatching { AgentRuntimeWire.incomingSteerRequestFromBundle(data) }
            .getOrElse {
                AndroidAgentLogger.warnThrottled("runtime_invalid_steer_request") {
                    "Agent runtime rejected invalid steer request: type=${it.safeLogType()}"
                }
                sendSteerResponse("", replyTo, accepted = false)
                return
            }
        // 多条在途串行物化+注入，保证注入顺序=提交顺序（图片物化不乱序）。
        serviceScope.launch {
            steeringMutex.withLock {
                val run = incoming.runId.takeIf(String::isNotBlank)?.let(runs::get)
                if (run == null) {
                    incoming.close()
                    sendSteerResponse(incoming.runId, replyTo, accepted = false)
                    return@withLock
                }
                val request = runCatching {
                    withContext(Dispatchers.IO) {
                        AgentRuntimeImageTransfer.materializeSteer(incoming, run.request.config.providerType)
                    }
                }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("runtime_steer_image_transfer") {
                        "Agent runtime could not materialize steering input: type=${throwable.safeLogType()}"
                    }
                    sendSteerResponse(run.runId, replyTo, accepted = false)
                    return@withLock
                }
                val event = if (request.text.isNotBlank() || request.images.isNotEmpty()) {
                    run.supplement(request)
                } else {
                    null
                }
                if (event == null) {
                    sendSteerResponse(request.runId, replyTo, accepted = false)
                    return@withLock
                }
                AndroidAgentLogger.info(
                    "Agent runtime supplement received: index=${event.index}, chars=${event.text.length}, images=${request.images.size}"
                )
                run.overlayState = run.overlayState.applyEvent(event)
                if (displayedRun === run && !guiControl.state.value.userPaused) {
                    overlayHost.overlayState = run.overlayState
                }
                sendSteerResponse(request.runId, replyTo, accepted = true, supplementIndex = event.index)
            }
        }
    }

    private fun sendSteerResponse(
        runId: String,
        replyTo: Messenger?,
        accepted: Boolean,
        supplementIndex: Int = 0,
    ) {
        runCatching {
            val msg = Message.obtain(null, AgentRuntimeWire.MSG_STEER_RESPONSE)
            msg.data = AgentRuntimeWire.steerResponseBundle(runId, accepted, supplementIndex)
            replyTo?.send(msg)
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_steer_response_delivery_failed") {
                "Agent runtime steer response failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun requestPause(runId: String?) {
        if (runId != null) guiControl.pauseForUser(runId)
    }

    private fun requestResume() {
        guiControl.resumeForUser()
    }

    private fun requestSupplement(runId: String?, text: String) {
        val supplementText = text.trim()
        if (supplementText.isBlank()) return
        val run = displayedRun?.takeIf { it.runId == runId } ?: return
        if (guiControl.state.value.userPaused && guiControl.state.value.ownerRunId == null) return
        overlayHost.setCapsuleInputMode(focusable = false)
        runs.get(run.runId)?.let { active ->
            val event = active.supplement(supplementText)
            if (event == null) {
                if (!active.session.isTerminal) {
                    overlayHost.overlayState = overlayHost.overlayState.copy(
                        status = AgentOverlayStatus.Finishing,
                    )
                    return
                }
            } else {
                AndroidAgentLogger.info(
                    "Agent runtime supplement received: index=${event.index}, chars=${event.text.length}"
                )
                active.overlayState = active.overlayState.applyEvent(event)
                overlayHost.overlayState = active.overlayState
                return
            }
        }

        val completed = run.completedContext ?: return
        if (completed.request.operation != AgentRuntimeWire.OP_CHAT ||
            completed.request.handoff?.source != AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE) {
            overlayHost.overlayState = overlayHost.overlayState.copy(status = AgentOverlayStatus.ContinuationUnavailable)
            return
        }
        val continuationRequest = AgentContinuationBuilder.build(
            request = completed.request,
            response = completed.response,
            supplement = supplementText,
        )
        startRun(continuationRequest)
    }

    /**
     * 胶囊展示的统一同步点（任务开始、事件、GUI 控制权变化、Eta 前后台切换、
     * 虚拟屏开关、设置切换、结果收尾后都经这里）：
     * - 候选优先级：GUI 所有者 > 用户暂停保留的展示 run > 最早的合格后台 run；
     * - 是否合格由 [AgentOverlayVisibilityPolicy.shouldShowCapsuleForRun] 按
     *   设置（胶囊默认 / 流体云 opt-in）、任务类型与前台状态决定；
     * - 无候选时撤下胶囊；完成停留/淡出与结果卡期间不打扰，由收尾路径接力。
     * 与 publishExecutionState 的流体云抑制配合，保证两者永不同时出现。
     */
    private fun syncCapsuleVisibility(preemptedCompletionBall: Boolean = false) {
        if (destroyed || pendingFinalTransition != null) return
        if (overlayHost.isResultCardVisible) return
        val guiState = guiControl.state.value
        val useLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate
        fun eligible(run: RuntimeRunRegistry.Run, guiActive: Boolean): Boolean =
            AgentOverlayVisibilityPolicy.shouldShowCapsuleForRun(
                useLiveUpdate = useLiveUpdate,
                operation = run.request.operation,
                silentScheduledRun = isSilentScheduledRun(run.request),
                handoffSource = run.request.handoff?.source,
                hasUsedGuiOverlay = run.hasUsedGuiOverlay,
                hasActiveGuiOwnerOrPaused = guiActive,
                etaUiInForeground = MainActivity.isInForeground,
                virtualDisplayActive = overlayHost.virtualDisplayActive,
                resultCardVisible = false,
            )
        val owner = guiState.ownerRunId?.let(runs::get)?.takeUnless { it.session.isTerminal }
        val candidate = when {
            owner != null && eligible(owner, guiActive = true) -> owner
            // 用户暂停时保留暂停胶囊（含其 run 已结束的保留态），不被后台任务抢占。
            guiState.userPaused -> displayedRun?.takeIf { eligible(it, guiActive = true) }
            else -> runs.all()
                .filterNot { it.session.isTerminal }
                .firstOrNull { eligible(it, guiActive = false) }
        }
        if (candidate == null) {
            // 完成小球被新任务抢占但新任务不展示胶囊：收尾拆窗并清显示任务。
            if (preemptedCompletionBall) dismissAndStop() else removeAmbientWindows()
            return
        }
        if (displayedRun !== candidate) {
            // 完成小球接力新任务时保留窗口，小球平滑展开回胶囊不闪烁；
            // 已进入淡出则按原路径拆窗重挂。
            bindDisplayedRun(
                candidate,
                preserveOverlayWindows = CapsuleCompletionPolicy.shouldPreemptCompletionBall(
                    completionBallPending = preemptedCompletionBall,
                    hasEligibleNewRun = displayedRun !== candidate,
                ) && overlayHost.isCapsuleVisible && !overlayHost.isCapsuleDismissing,
            )
        }
        if (!guiState.userPaused) overlayHost.overlayState = candidate.overlayState
        overlayHost.showAmbient()
    }

    private fun handleEtaUiVisibilityChanged() {
        if (destroyed) return
        val run = displayedRun
        if (overlayHost.isResultCardVisible) {
            val suppress = run != null && AgentOverlayVisibilityPolicy.shouldSuppressOverlayInEtaUi(
                handoffSource = run.request.handoff?.source,
                etaUiInForeground = MainActivity.isInForeground,
                virtualDisplayActive = overlayHost.virtualDisplayActive,
            )
            if (suppress) dismissResult(run)
            return
        }
        // 离开 Eta 时后台任务胶囊出现，回到 Eta 时收起（流体云仍不提升）；
        // 不再只限 GUI 任务，纯后台任务同样适用。
        syncCapsuleVisibility()
        publishExecutionState()
    }

    private fun updateKeepScreenOn() {
        val enabled = !destroyed &&
            // 锁屏继续跑：不常亮，允许锁屏，任务后台继续、完成发通知。
            !Prefs.isEnabled(Prefs.Keys.VD_LOCKSCREEN_CONTINUE) &&
            Prefs.isEnabled(Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED) &&
            runs.all().any { run ->
                !run.session.isTerminal &&
                    !run.session.controller.isCancelled &&
                    !run.session.controller.isPaused
            }
        setKeepScreenOn(enabled)
    }

    private fun applyGuiControlState(guiState: GuiControlCoordinator.State) {
        if (destroyed) return
        val owner = guiState.ownerRunId?.let(runs::get)
        if (owner != null) {
            owner.hasUsedGuiOverlay = true
            if (displayedRun !== owner) {
                bindDisplayedRun(owner)
                AgentHapticFeedback.perform(this, AgentHapticFeedback.Type.RUN_STARTED)
            }
        }
        when {
            guiState.userPaused -> {
                overlayHost.overlayState = (owner?.overlayState ?: AgentOverlayState.Initial).copy(
                    phase = AgentOverlayPhase.PAUSED,
                    status = AgentOverlayStatus.Paused,
                    detailText = AppStrings.get(R.string.runtime_detail_gui_paused, "手机操作已暂停"),
                )
                owner?.overlayState = overlayHost.overlayState
                syncCapsuleVisibility()
            }
            owner != null -> {
                if (owner.overlayState.phase == AgentOverlayPhase.PAUSED) {
                    owner.overlayState = owner.overlayState.copy(
                        phase = AgentOverlayPhase.RUNNING,
                        status = AgentOverlayStatus.Continuing,
                        detailText = "",
                    )
                }
                overlayHost.overlayState = owner.overlayState
                syncCapsuleVisibility()
            }
            // GUI 控制权释放后不再无条件撤胶囊：胶囊模式下任务仍在后台运行，
            // 胶囊保留（闲置计时继续）；流体云模式才撤下并改走状态栏提升。
            else -> syncCapsuleVisibility()
        }
        updateKeepScreenOn()
        publishExecutionState()
    }

    private fun bindDisplayedRun(
        run: RuntimeRunRegistry.Run,
        preserveOverlayWindows: Boolean = false,
    ) {
        if (displayedRun === run) return
        pendingFinalTransition = null
        completionBallPending = false
        if (preserveOverlayWindows) {
            mainHandler.removeCallbacksAndMessages(hideToken)
            overlayHost.exitCompletionBallForNewRun()
        } else {
            removeOverlayWindows()
        }
        displayedRun?.completedContext = null
        displayedRun = run
        // 新任务绑定：上个任务进垃圾桶关掉的舞台恢复显示。
        overlayHost.clearTrashHidden()
        // 多任务隔离=独立：新任务不共用上一任务的虚拟屏，先关旧屏再新建。
        if (Prefs.vdTaskIsolated() && overlayHost.virtualDisplayActive) {
            VirtualDisplayController.release(this)
        }
        overlayHost.resetExpansion()
        overlayHost.setTaskTiming(run.startedAtEpochMs, null)
    }

    private fun publishExecutionState() {
        val guiState = guiControl.state.value
        val activeRuns = runs.all().filterNot { it.session.isTerminal }
        val visibleRuns = activeRuns.filterNot { isSilentScheduledRun(it.request) }
        val owner = activeRuns.firstOrNull { it.runId == guiState.ownerRunId }
        val promotableBackgroundRun = visibleRuns.firstOrNull { !it.hasUsedGuiOverlay && !it.isEnding }
        val targetRun = owner ?: promotableBackgroundRun ?: visibleRuns.firstOrNull() ?: activeRuns.firstOrNull()
        val allActiveRunsSilent = activeRuns.isNotEmpty() && visibleRuns.isEmpty() && owner == null
        val status = if (owner != null && guiState.userPaused) {
            AgentOverlayStatus.Paused
        } else {
            targetRun?.overlayState?.status
        }
        val handoff = targetRun?.request?.handoff
        val conversationId = handoff
            ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
            ?.let { AgentUiHandoffPayload.from(it.payload).conversationId }
            .orEmpty()
        val archive = handoff
            ?.takeIf { it.source != AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
            ?.let { item -> AgentExternalArchivePayload.from(item.payload)?.conversationKey?.let { item.source to it } }
        val suppressLiveUpdate = AgentOverlayVisibilityPolicy.shouldSuppressLiveUpdate(
            capsuleVisible = overlayHost.isCapsuleVisible,
            resultCardVisible = overlayHost.isResultCardVisible,
            virtualDisplayActive = overlayHost.virtualDisplayActive,
            hasActiveGuiOwner = owner != null && !owner.session.isTerminal,
            allActiveRunsSilent = allActiveRunsSilent,
            targetRunUsedGuiOverlay = targetRun?.hasUsedGuiOverlay == true,
            targetRunFinalizing = targetRun?.isEnding == true,
            // 默认胶囊模式下恒抑制流体云；仅用户显式 opt-in 后后台阶段才提升。
            useLiveUpdate = OverlaySettingsStore.current(this).useLiveUpdate,
        )
        AgentExecutionService.updateRunStatus(
            this,
            if (allActiveRunsSilent) null else status,
            activeRunCount = if (allActiveRunsSilent) 0 else visibleRuns.size.coerceAtLeast(if (owner != null) 1 else 0),
            conversationId = conversationId,
            archivedSource = archive?.first.orEmpty(),
            archivedKey = archive?.second.orEmpty(),
            startedAtEpochMs = targetRun?.startedAtEpochMs ?: 0L,
            taskTitle = targetRun?.request?.let(::executionTaskTitle).orEmpty(),
            suppressLiveUpdate = suppressLiveUpdate,
        )
    }

    /** 定时任务用任务名；普通对话用本轮提问摘要；压缩与重写等内部操作没有用户任务可展示。 */
    private fun executionTaskTitle(request: AgentRuntimeWire.RunRequest): String {
        scheduledRunContext(request)?.let { return executionTaskSummary(it.taskName) }
        if (request.operation != AgentRuntimeWire.OP_CHAT) return ""
        return executionTaskSummary(request.prompt)
    }

    private fun isSilentScheduledRun(request: AgentRuntimeWire.RunRequest): Boolean =
        scheduledRunContext(request)?.showRunningNotification == false

    private fun scheduledRunContext(request: AgentRuntimeWire.RunRequest): ScheduledTaskRunContext? {
        val handoff = request.handoff ?: return null
        if (handoff.source != AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE) return null
        return AgentExternalArchivePayload.from(handoff.payload)
            ?.adapterPayload
            ?.let(ScheduledTaskRunContext::fromAdapterPayload)
    }

    private fun setKeepScreenOn(enabled: Boolean) {
        keepScreenOnState.value = enabled
        overlayHost.setKeepScreenOn(enabled)
        if (enabled) {
            val wakeLock = screenWakeLock ?: runCatching {
                @Suppress("DEPRECATION")
                getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, WAKE_LOCK_TAG)
                    ?.apply { setReferenceCounted(false) }
            }.getOrNull()?.also { screenWakeLock = it }
            if (wakeLock != null && !wakeLock.isHeld) {
                // 有界获取：任务状态异常卡住时也不会无限常亮；正常结束由 updateKeepScreenOn 释放。
                runCatching { wakeLock.acquire(KEEP_SCREEN_ON_MAX_MS) }
            }
        } else {
            screenWakeLock?.let { wakeLock ->
                if (wakeLock.isHeld) runCatching { wakeLock.release() }
            }
        }
    }

    /** 任务对应的可打开对话：本机对话 id，或外部入口归档对话的来源+键。 */
    private data class ResultConversationTarget(
        val conversationId: String? = null,
        val archiveSource: String? = null,
        val archiveKey: String? = null,
    ) {
        val hasTarget: Boolean get() = conversationId != null || archiveKey != null
    }

    private fun resultConversationTarget(run: RuntimeRunRegistry.Run?): ResultConversationTarget {
        val handoff = run?.request?.handoff
        val conversationId = handoff
            ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
            ?.let { AgentUiHandoffPayload.from(it.payload).conversationId }
            ?.takeIf(String::isNotBlank)
        val archive = handoff
            ?.takeIf { it.source != AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
            ?.let { item -> AgentExternalArchivePayload.from(item.payload)?.conversationKey?.let { item.source to it } }
        return ResultConversationTarget(conversationId, archive?.first, archive?.second)
    }

    private fun openConversationIntent(target: ResultConversationTarget): Intent =
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply {
                when {
                    target.conversationId != null -> {
                        action = MainActivity.ACTION_OPEN_CONVERSATION_ID
                        putExtra(MainActivity.EXTRA_CONVERSATION_ID, target.conversationId)
                    }
                    target.archiveSource != null && target.archiveKey != null -> {
                        action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
                        putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, target.archiveSource)
                        putExtra(MainActivity.EXTRA_CONVERSATION_KEY, target.archiveKey)
                    }
                }
            }

    private fun openEtaFromResult(run: RuntimeRunRegistry.Run?) {
        val intent = openConversationIntent(resultConversationTarget(run))
        val options = ActivityOptions.makeBasic().apply {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                pendingIntentBackgroundActivityStartMode = conversationHandoffStartMode()
            }
        }
        val launched = runCatching {
            PendingIntent.getActivity(
                this, RESULT_OPEN_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).send(this, 0, null, null, null, null, options.toBundle())
        }
        if (launched.isFailure) {
            AndroidAgentLogger.warn("Agent runtime result open failed: type=${launched.exceptionOrNull()?.safeLogType()}")
            return
        }
        dismissResult(run)
    }

    /**
     * 胶囊/舞台「回到对话」：复用结果卡的打开对话路由（本机对话 id 或外部
     * 归档来源+键定位当前会话；无目标时打开 Next 主页），任务继续运行，
     * 不走 dismissResult 收尾。
     */
    private fun returnToConversationFromCapsule(run: RuntimeRunRegistry.Run?) {
        val intent = openConversationIntent(resultConversationTarget(run))
        val options = ActivityOptions.makeBasic().apply {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                pendingIntentBackgroundActivityStartMode = conversationHandoffStartMode()
            }
        }
        val launched = runCatching {
            PendingIntent.getActivity(
                this, RESULT_OPEN_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).send(this, 0, null, null, null, null, options.toBundle())
        }
        if (launched.isFailure) {
            AndroidAgentLogger.warn("Agent runtime return to conversation failed: type=${launched.exceptionOrNull()?.safeLogType()}")
        }
    }

    /**
     * 「完成后回到 Next」的完成通知：与打开对话同时发出，点按同样打开对应
     * 对话。任务标题可能含隐私，锁屏只显示脱敏的公开版本；通知权限未授予
     * 时系统静默不展示，不在此索要权限。
     */
    private fun postCompletionNotification(run: RuntimeRunRegistry.Run) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    COMPLETION_CHANNEL,
                    getString(R.string.execution_completion_channel),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
            val target = resultConversationTarget(run)
            val open = PendingIntent.getActivity(
                this,
                RESULT_OPEN_REQUEST_CODE,
                openConversationIntent(target),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = executionTaskTitle(run.request)
                .ifBlank { getString(R.string.execution_completion_title) }
            val text = getString(R.string.execution_completion_text)
            val publicVersion = NotificationCompat.Builder(this, COMPLETION_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.execution_completion_title))
                .setContentText(text)
                .build()
            val notification = NotificationCompat.Builder(this, COMPLETION_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .build()
            manager.notify(
                COMPLETION_NOTIFICATION_ID_BASE + (run.runId.hashCode() and 0x3FFF),
                notification,
            )
        }.onFailure { throwable ->
            AndroidAgentLogger.warn("Agent runtime completion notification failed: type=${throwable.safeLogType()}")
        }
    }

    private fun dismissResult(run: RuntimeRunRegistry.Run?) {
        if (run != null && displayedRun === run && lastGuiOwnerRunId == run.runId &&
            guiControl.state.value.ownerRunId == null && !guiControl.state.value.userPaused) dismissAndStop()
    }

    private fun enterFinalState(finalState: AgentOverlayState) {
        overlayHost.overlayState = finalState
        val run = displayedRun
        if (run != null && Prefs.isEnabled(Prefs.Keys.VD_LOCKSCREEN_CONTINUE)) {
            postCompletionNotification(run)
        }
        // 停留时长 >0/常驻且虚拟屏还在：不收完成小球、不挂结果卡拆窗，
        // 舞台按设定停留，到期自动关（手动停止可提前关）。
        if (runs.all().isEmpty() && !guiControl.state.value.userPaused &&
            overlayHost.virtualDisplayActive &&
            Prefs.virtualDisplayKeepMinutes() != 0
        ) {
            if (!VirtualDisplayController.hasPendingRetention()) {
                VirtualDisplayController.onSessionEnded(this)
            }
            dismissAndStop()
            return
        }
        overlayHost.setTaskTiming(run?.startedAtEpochMs, System.currentTimeMillis())

        // 成功完成且胶囊在场（胶囊/虚拟屏舞台/贴边耳/闲置小球）：收成右上角
        // 完成小球，绿勾徽标、停呼吸；点按回对话并消失，10 秒无操作淡出消失，
        // 不再自动跳回对话或挂结果卡。胶囊不在场时走下方原收尾（回对话/结果卡）。
        if (CapsuleCompletionPolicy.shouldEnterCompletionBall(
                phase = finalState.phase,
                capsuleVisible = overlayHost.isCapsuleVisible,
            )
        ) {
            val finishTransition = {
                pendingFinalTransition = null
                completionBallPending = false
                if (!destroyed) dismissAndStop()
            }
            // 停留 0 秒：完成后立即消失，不进完成小球、不闪一下。
            if (OverlaySettingsStore.current(this).completionBallDwellSeconds == 0) {
                pendingFinalTransition = finishTransition
                finishTransition()
                return
            }
            pendingFinalTransition = finishTransition
            completionBallPending = true
            overlayHost.enterCompletionBall()
            scheduleCompletionBallDismissal()
            return
        }

        val showResultCard = AgentOverlayVisibilityPolicy.shouldShowResultCard(
            hasExecutedForegroundTool = run?.hasExecutedForegroundTool == true,
            handoffSource = run?.request?.handoff?.source,
            etaUiInForeground = MainActivity.isInForeground,
        )
        // 「完成后回到 Next」：成功结束且不在 Next 前台时，停留/淡出后打开
        // 对应对话并发完成通知，代替结果卡；关闭该设置或失败/停止时走原路径。
        val returnToConversation = run != null &&
            AgentOverlayVisibilityPolicy.shouldReturnToConversationWhenDone(
                returnWhenDone = OverlaySettingsStore.current(this).returnWhenDone,
                finishedSuccessfully = finalState.phase == AgentOverlayPhase.FINISHED,
                etaUiInForeground = MainActivity.isInForeground,
                hasConversationTarget = resultConversationTarget(run).hasTarget,
                scheduledRun = scheduledRunContext(run.request) != null,
            )
        val finishTransition = {
            pendingFinalTransition = null
            if (destroyed) {
                Unit
            } else if (returnToConversation && run != null) {
                overlayHost.resetExpansion()
                removeAmbientWindows()
                postCompletionNotification(run)
                openEtaFromResult(run)
                // 打开失败时通知仍可点按进入；无论成败都收尾，不留完成胶囊。
                if (displayedRun === run) dismissAndStop()
            } else if (showResultCard) {
                overlayHost.resetExpansion()
                removeAmbientWindows()
                if (overlayHost.showResultCard()) {
                    publishExecutionState()
                } else {
                    dismissAndStop()
                }
            } else {
                dismissAndStop()
            }
        }

        if (!overlayHost.isCapsuleVisible) {
            // 胶囊本就未显示（如在 Eta 前台被抑制）时不强行弹出完成态，保持原收尾路径。
            finishTransition()
            return
        }
        // 失败态先停留约 1.8 秒（计时停表、胶囊展开收起为失败胶囊），
        // 再 750ms 淡出+轻微缩放/上移，最后才挂结果卡或拆窗，不再瞬间消失。
        overlayHost.resetExpansion()
        pendingFinalTransition = finishTransition
        mainHandler.postDelayed(
            {
                if (pendingFinalTransition !== finishTransition) return@postDelayed
                overlayHost.beginCapsuleFadeOut()
                mainHandler.postDelayed(
                    {
                        if (pendingFinalTransition === finishTransition) finishTransition()
                    },
                    hideToken,
                    CapsuleTimingPolicy.COMPLETION_FADE_MS,
                )
            },
            hideToken,
            CapsuleTimingPolicy.COMPLETION_DWELL_MS,
        )
    }

    /**
     * 完成小球消失计时：停留 10 秒后 750ms 淡出再收尾；拖动/长按操作后
     * 重新调用即从该时刻重新计 10 秒，点按/新任务则取消全部计时回调。
     */
    private fun scheduleCompletionBallDismissal() {
        val transition = pendingFinalTransition ?: return
        mainHandler.removeCallbacksAndMessages(hideToken)
        // 运行时读设置停留秒数；0 秒立即消失（拖动重置时改成 0 同样生效）。
        val dwellSeconds = OverlaySettingsStore.current(this).completionBallDwellSeconds
        if (dwellSeconds == 0) {
            transition()
            return
        }
        mainHandler.postDelayed(
            {
                if (pendingFinalTransition !== transition) return@postDelayed
                overlayHost.beginCapsuleFadeOut()
                mainHandler.postDelayed(
                    {
                        if (pendingFinalTransition === transition) transition()
                    },
                    hideToken,
                    CapsuleTimingPolicy.COMPLETION_FADE_MS,
                )
            },
            hideToken,
            CapsuleCompletionPolicy.dwellMs(AgentOverlayPhase.FINISHED, dwellSeconds),
        )
    }

    private fun removeAmbientWindows() {
        overlayHost.removeAmbientWindows()
    }

    /** 保留期间改停留时长：无任务时立即按新值重排/关闭/恢复保留舞台。 */
    private fun applyRetentionSettingChange() {
        if (destroyed || runs.all().isNotEmpty() || guiControl.state.value.userPaused) return
        if (!overlayHost.virtualDisplayActive) return
        if (VirtualDisplayController.hasPendingRetention()) {
            VirtualDisplayController.applyKeepMinutesSetting(this)
        } else {
            VirtualDisplayController.onSessionEnded(this)
        }
        if (VirtualDisplayController.hasPendingRetention()) {
            if (!retainedStageVisible && displayedRun == null) dismissAndStop()
        } else if (retainedStageVisible) {
            retainedStageVisible = false
            dismissAndStop()
        }
    }

    private fun dismissAndStop() {
        pendingFinalTransition = null
        completionBallPending = false
        // stopSelf 不会销毁仍被客户端绑定的服务；窗口关闭后不再保留完整请求与结果历史。
        displayedRun?.completedContext = null
        displayedRun = null
        if (runs.all().isEmpty() && !guiControl.state.value.userPaused) {
            if (!VirtualDisplayController.hasPendingRetention() &&
                overlayHost.virtualDisplayActive
            ) {
                VirtualDisplayController.onSessionEnded(this)
            }
            if (VirtualDisplayController.hasPendingRetention() &&
                overlayHost.virtualDisplayActive
            ) {
                // 停留期内舞台保持可见（此前只保留后台虚拟屏、窗口照常拆掉，
                // 用户看不到停留效果）；到期快照变非活跃时再拆窗停服务。
                retainedStageVisible = true
                overlayHost.showRetainedStage()
                publishExecutionState()
                return
            }
            retainedStageVisible = false
            removeOverlayWindows()
            stopSelf()
        } else {
            removeOverlayWindows()
            // 完成淡出/结果卡关闭后，还有并发任务在跑则接力展示其胶囊
            // （胶囊模式），不留空窗也不回弹流体云。
            syncCapsuleVisibility()
            publishExecutionState()
        }
    }

    private fun removeOverlayWindows() {
        mainHandler.removeCallbacksAndMessages(hideToken)
        overlayHost.removeAllWindows()
    }

    private fun isMessageSenderAllowed(msg: Message): Boolean =
        msg.sendingUid == Process.myUid()

    private fun isNightMode(): Boolean {
        val mode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isStoppedError(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        return error == LEGACY_STOPPED_ERROR ||
            error == SYNTHETIC_STOPPED_ERROR ||
            error == "Stopped" ||
            error == AppStrings.get(R.string.runtime_err_stopped, LEGACY_STOPPED_ERROR)
    }

    private fun currentRuntimePermissions(): AgentRuntimePolicy.Permissions =
        AgentRuntimePolicy.permissions(
            Prefs.localAgentPreferences()
        )

    companion object {
        @Volatile
        private var activeInstance: AgentRuntimeService? = null

        // 有活跃任务且开启常亮开关时为 true；同步投影到 App 前台窗口、悬浮窗并持有屏幕唤醒锁。
        private val keepScreenOnState = MutableStateFlow(false)
        val keepScreenOn = keepScreenOnState.asStateFlow()

        internal fun onEtaUiVisibilityChanged() {
            val instance = activeInstance ?: return
            instance.mainHandler.post { instance.handleEtaUiVisibilityChanged() }
        }

        private const val ACTION_KEEP_ALIVE = "io.github.mangi.eta.agent.runtime.KEEP_ALIVE"
        private const val WAKE_LOCK_TAG = "Eta:AgentRun"
        private const val KEEP_SCREEN_ON_MAX_MS = 2L * 60L * 60L * 1_000L
        private const val LEGACY_STOPPED_ERROR = "已停止"
        private const val SYNTHETIC_STOPPED_ERROR = "eta_status:stopped"
        private const val HIDE_DELAY_MS = 2_500L
        private const val RESULT_REVIEW_DELAY_MS = 120_000L
        private const val RESULT_OPEN_REQUEST_CODE = 1108
        private const val COMPLETION_CHANNEL = "eta_task_completion"
        private const val COMPLETION_NOTIFICATION_ID_BASE = 12000
        private const val MAX_ARCHIVED_USER_IMAGE_PREVIEWS = 4
    }

    private class RuntimeConfigUnavailableException : IllegalStateException()
}
