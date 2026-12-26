package io.github.mangi.eta.agent.virtualdisplay

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.device.GuiCoordinatePolicy
import io.github.mangi.eta.agent.device.DeviceToolContract
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.device.RootForegroundKeepAlive
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * 虚拟屏会话与生命周期中枢。
 *
 * 画面通过常驻 [ImageReader] 接收，节流发生在全尺寸解码之前（见 [VirtualDisplayFramePolicy]）：
 * - 收起态（仅胶囊微缩取景器可见）按 ~6fps 解码，兼顾真实动感与低功耗；
 * - 展开态（画廊装裱视窗 / 用户手动接管）提升至 ~30fps 解码；
 * - Agent 调用 observe_screen(include_screenshot=true) 时直接提取最新原尺寸 Bitmap，无需等待无障碍截图冷却。
 */
internal object VirtualDisplayController {

    private val lock = Any()
    private val creationLock = Any()
    private val sessionState = VirtualDisplaySessionState()
    private val mutableSnapshots = MutableStateFlow(VirtualDisplaySnapshot.Inactive)
    val snapshots: StateFlow<VirtualDisplaySnapshot> = mutableSnapshots.asStateFlow()

    private val frameSequenceGenerator = AtomicLong(0L)
    private val touchSequenceGenerator = AtomicLong(0L)

    /** 画廊视窗是否展开；高频预览由它与接管/破壁状态共同派生，避免各路径手动开关不一致。 */
    @Volatile
    private var stageExpanded: Boolean = false

    private val highFrequencyPreview: Boolean
        get() {
            val snapshot = mutableSnapshots.value
            return stageExpanded || snapshot.userControlling || snapshot.materializingToMain
        }

    /** 最近一次创建失败原因码；成功创建后清除，供工具结果把回退主屏的原因说清楚。 */
    @Volatile
    var lastCreationFailureCode: String? = null
        private set

    private var displayResources: VirtualDisplaySessionResources? = null
    private var latestFullBitmap: Bitmap? = null

    /**
     * 会话结束后保留虚拟屏的自动关闭计时。计时挂在本单例的主线程 Handler 上，
     * 不随 AgentRuntimeService 销毁而取消（服务 stopSelf 后虚拟屏仍按设定保留，
     * 到时由这里关闭）；新会话接入或复用虚拟屏时取消，改由新会话结束时重新计时。
     * 以下字段只在 [lock] 内读写。
     */
    private val retentionHandler = Handler(Looper.getMainLooper())
    private var retentionToken: VirtualDisplaySessionState.Token? = null
    private var retentionEndedAtElapsedMs: Long = 0L
    private var retentionContext: Context? = null
    private var retentionRootAvailable: () -> Boolean = { RootAccess.isGranted }
    private var retentionCallback: Runnable? = null
    // 代次号：取消/重挂计时时递增，已排队的旧回调即使没被 Handler 摘掉也会自查失效；
    // 与复用路径同在 lock 内判定，避免到期释放与新会话复用同一块屏互相踩踏。
    private var retentionGeneration: Long = 0L
    @Volatile private var lastRetentionDiagnostic: String = ""

    /** 停留时长诊断落盘（自助排障页可查）：每次决策/到期/改选都记一行。 */
    private fun recordRetentionDiagnostic(context: Context?, action: String, keepMinutes: Int, extra: String = "") {
        val line = "time=${System.currentTimeMillis()} action=$action keepMinutes=$keepMinutes " +
            "displayId=${mutableSnapshots.value.displayId} active=${mutableSnapshots.value.active} $extra".trim()
        lastRetentionDiagnostic = line
        AndroidAgentLogger.info("Virtual display retention: $line")
        val ctx = context?.applicationContext ?: retentionContext
        if (ctx != null) {
            Prefs.initLocal(ctx)
            Prefs.localAgentPreferences()?.edit()
                ?.putString(Prefs.Keys.VIRTUAL_DISPLAY_RETENTION_DIAGNOSTIC, line)?.apply()
        }
    }

    /** 自助排障页读：当前设定、是否保留中、剩余秒数与最近一次决策。 */
    fun retentionDiagnosticText(context: Context): String {
        Prefs.initLocal(context.applicationContext)
        val keep = Prefs.virtualDisplayKeepMinutes()
        val (pending, endedAt) = synchronized(lock) { (retentionToken != null) to retentionEndedAtElapsedMs }
        val remainingSec = if (!pending) -1L else if (keep < 0) Long.MAX_VALUE else
            VirtualDisplayRetentionPolicy.remainingMs(endedAt, SystemClock.elapsedRealtime(), keep) / 1000L
        val last = lastRetentionDiagnostic.ifBlank {
            Prefs.localAgentPreferences()
                ?.getString(Prefs.Keys.VIRTUAL_DISPLAY_RETENTION_DIAGNOSTIC, "").orEmpty()
        }
        return "虚拟屏停留时长设定：${when { keep < 0 -> "常驻不自动关闭"; keep == 0 -> "立即关闭"; else -> "$keep 分钟" }}\n" +
            "当前虚拟屏：${if (mutableSnapshots.value.active) "活跃 displayId=${mutableSnapshots.value.displayId}" else "未活跃"}\n" +
            "保留计时：${if (!pending) "未在保留期" else if (remainingSec == Long.MAX_VALUE) "常驻中" else "剩余约 $remainingSec 秒"}\n" +
            "最近决策：${last.ifBlank { "暂无（本版尚未触发会话结束收尾）" }}"
    }

    private fun retentionRunnable(generation: Long) = Runnable {
        val detached = synchronized(lock) {
            val token = retentionToken ?: return@Runnable
            if (generation != retentionGeneration || !sessionState.isCurrent(token)) {
                return@Runnable
            }
            // 锁内先摘除会话再释放资源：并发的复用要么在此之前取消计时，
            // 要么在此之后看到无活跃会话而新建，不会拿到正被关闭的屏。
            val context = retentionContext
            val rootAvailable = retentionRootAvailable
            Triple(detachSessionLocked(), context, rootAvailable)
        }
        recordRetentionDiagnostic(detached.second, "expired_release", Prefs.virtualDisplayKeepMinutes())
        finishRelease(detached.second, detached.third, detached.first)
    }

    @Volatile
    private var latestFrameAtElapsedMs: Long = 0L

    @Volatile
    private var lastDecodeAtElapsedMs: Long = 0L

    /** 节流期间跳过过更新帧：截图时需强制解码下一帧，避免拿到旧画面。 */
    private val skippedNewerFrame = AtomicBoolean(false)
    private val forceNextFrameDecode = AtomicBoolean(false)
    private val mutedPackages = linkedSetOf<String>()
    /** 本会话在虚拟屏出现过的应用包名（关屏是否清后台用）。 */
    private val observedPackages = linkedSetOf<String>()
    private val userMutedPackages = linkedSetOf<String>()

    /** 用户画布输入串行有界队列：快速连点不再无界 spawn 线程，积压超 4 个丢最旧。 */
    private val userInputExecutor = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(4),
        { runnable -> Thread(runnable, "eta-vd-user-input").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    fun isBackendAvailable(rootAvailable: Boolean, lsposedAvailable: Boolean): Boolean =
        rootAvailable || lsposedAvailable

    fun setStageExpanded(expanded: Boolean) {
        stageExpanded = expanded
    }

    fun setUserControlling(controlling: Boolean) {
        synchronized(lock) {
            val current = mutableSnapshots.value
            if (!current.active || current.userControlling == controlling) return
            // 破壁移交主屏进行中不进接管：画面马上离开虚拟屏，触控无处可达。
            if (controlling && current.materializingToMain) return
            mutableSnapshots.value = current.copy(userControlling = controlling)
        }
        // 1.6.9：接管时虚拟屏 IME 策略切 LOCAL，用户自己的输入法
        // 跟随焦点在虚拟屏显示；交还恢复 HIDE 隔离。系统只有一个
        // IME 实例、不能给虚拟屏单独配另一个输入法（AOSP 多屏 IME
        // 策略），能做的是让当前输入法显示到虚拟屏。
        val imeOn = controlling ||
            OverlaySettingsStore.settings.value.virtualDisplayIme
        synchronized(lock) { displayResources?.bridge }
            ?.sendCommand(if (imeOn) "ime_local" else "ime_hide")
    }

    /** 设置开关即时生效：开切 LOCAL、关（非接管中）恢复 HIDE。 */
    fun applyImeSetting(enabled: Boolean) {
        val controlling = mutableSnapshots.value.userControlling
        synchronized(lock) { displayResources?.bridge }
            ?.sendCommand(if (enabled || controlling) "ime_local" else "ime_hide")
    }

    fun currentDisplayId(): Int = synchronized(lock) {
        sessionState.active?.displayId ?: Display.DEFAULT_DISPLAY
    }

    /**
     * 确保受信任虚拟屏已就绪并返回其 displayId；不可用时返回 null，由调用方平滑回退至物理主屏。
     * 快速失败（IME 策略/标志位就绪竞态等）自动重试一次；失败原因码记入 [lastCreationFailureCode]。
     */
    fun ensureVirtualDisplay(
        context: Context,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ): Int? {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(DisplayManager::class.java)
        if (manager == null) {
            lastCreationFailureCode = VirtualDisplayFailureCodes.NO_DISPLAY_MANAGER
            return null
        }
        synchronized(creationLock) {
            // 新任务不复用上次虚拟屏：保留期的旧屏先关，新建一块。
            Prefs.initLocal(appContext)
            if (!Prefs.isEnabled(Prefs.Keys.VD_REUSE_LAST_DISPLAY) && hasPendingRetention()) {
                releaseSession(appContext, rootAvailable)
            }
            val existing = synchronized(lock) { sessionState.active }
            if (existing != null) {
                val bridge = synchronized(lock) { displayResources?.bridge }
                if ((bridge == null || bridge.isAlive) && isDisplayUsable(manager, existing.displayId)) {
                    synchronized(lock) {
                        if (sessionState.isCurrent(existing.token)) {
                            // 复用会话结束保留的虚拟屏：锁内取消自动关闭计时，
                            // 与到期释放互斥，不会复用后又被旧计时关掉。
                            clearRetentionLocked()?.let {
                                retentionHandler.removeCallbacks(it)
                            }
                            lastCreationFailureCode = null
                            return existing.displayId
                        }
                    }
                }
                releaseSession(appContext, rootAvailable, existing.token)
            }
            var attempt = 0
            while (true) {
                attempt++
                val attemptStartedAtMs = SystemClock.elapsedRealtime()
                val createdId = attemptCreateVirtualDisplay(appContext, manager, rootAvailable)
                if (createdId != null) {
                    lastCreationFailureCode = null
                    return createdId
                }
                val elapsedMs = SystemClock.elapsedRealtime() - attemptStartedAtMs
                if (!VirtualDisplayFramePolicy.shouldRetryCreation(attempt, elapsedMs, lastCreationFailureCode)) {
                    return null
                }
                AndroidAgentLogger.warn(
                    "Virtual display creation retry: attempt=$attempt code=$lastCreationFailureCode elapsedMs=$elapsedMs",
                )
                try {
                    Thread.sleep(VirtualDisplayFramePolicy.CREATION_RETRY_DELAY_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
    }

    /** 单次创建尝试；失败时写入 [lastCreationFailureCode] 并完整回收本次资源。 */
    private fun attemptCreateVirtualDisplay(
        appContext: Context,
        manager: DisplayManager,
        rootAvailable: () -> Boolean,
    ): Int? {
        val token = synchronized(lock) { sessionState.begin() }
        val frameWorker = HandlerThread("eta-virtual-display-frame")
        var reader: ImageReader? = null
        var inProcessDisplay: VirtualDisplay? = null
        var rootBridge: RootVirtualDisplayBridge? = null
        var listener: DisplayManager.DisplayListener? = null
        var accepted = false
        try {
            val (fullWidth, fullHeight, densityDpi) = resolvePhysicalDisplayMetrics(appContext)
            // 画质档位：流畅=720 宽等比缩小建屏（下次建屏生效），清晰=原分辨率。
            Prefs.initLocal(appContext)
            val (width, height) = if (Prefs.vdQualitySmooth() && fullWidth > 720) {
                720 to (fullHeight * 720 / fullWidth).coerceAtLeast(720)
            } else {
                fullWidth to fullHeight
            }
            frameWorker.start()
            // maxImages=2：acquireLatestImage 只取最新帧，多余缓冲只占 gralloc 内存。
            val frames = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            reader = frames
            val handler = Handler(frameWorker.looper)
            frames.setOnImageAvailableListener(::onFrameAvailable, handler)
            var rootBridgeFailed = false
            if (rootAvailable()) {
                rootBridge = RootVirtualDisplayBridge.create(
                    appContext, frames.surface, width, height, densityDpi, rootAvailable,
                ) { process ->
                    val ownsSession = synchronized(lock) {
                        sessionState.isCurrent(token) && displayResources?.bridge?.process === process
                    }
                    if (ownsSession) releaseSession(appContext, rootAvailable, token)
                }
                if (rootBridge == null) {
                    rootBridgeFailed = true
                    lastCreationFailureCode = VirtualDisplayFailureCodes.ROOT_BRIDGE_FAILED
                }
            }
            val id = rootBridge?.displayId ?: run {
                if (EtaApp.serviceInstance == null) {
                    if (!rootBridgeFailed) {
                        lastCreationFailureCode = VirtualDisplayFailureCodes.IN_PROCESS_UNAVAILABLE
                    }
                    AndroidAgentLogger.warn(
                        "Virtual display unavailable: code=$lastCreationFailureCode inProcessService=missing",
                    )
                    return null
                }
                inProcessDisplay = tryCreateInProcessVirtualDisplay(
                    appContext, frames.surface, width, height, densityDpi,
                )
                val inProcessId = inProcessDisplay?.display?.displayId
                if (inProcessId == null) {
                    lastCreationFailureCode = VirtualDisplayFailureCodes.IN_PROCESS_UNAVAILABLE
                    return null
                }
                inProcessId
            }
            listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) {
                    // 2.2.0 保活：Changed 多为旋转/flags 瞬时变化，不销毁会话；
                    // 真移除走 onDisplayRemoved，桥进程死走断开回调。
                }
                override fun onDisplayRemoved(displayId: Int) {
                    if (displayId == id) releaseSession(appContext, rootAvailable, token)
                }
            }
            manager.registerDisplayListener(listener, handler)
            if (!isDisplayUsable(manager, id)) {
                val display = runCatching { manager.getDisplay(id) }.getOrNull()
                val flags = display?.flags ?: 0
                lastCreationFailureCode = VirtualDisplayFailureCodes.DISPLAY_NOT_USABLE
                AndroidAgentLogger.warn(
                    "Virtual display rejected: displayId=$id reason=DISPLAY_NOT_USABLE " +
                        "present=${display != null} valid=${display?.isValid == true} " +
                        "flags=0x${Integer.toHexString(flags)} " +
                        "missing=${CanvasRoutingPolicy.missingDisplayFlagsDescription(flags)}",
                )
                return null
            }
            synchronized(lock) {
                if (rootBridge?.isAlive == false || !sessionState.activate(token, id)) {
                    lastCreationFailureCode = VirtualDisplayFailureCodes.SESSION_INVALIDATED
                    return null
                }
                displayResources = VirtualDisplaySessionResources(
                    frames, frameWorker, inProcessDisplay, rootBridge, manager, listener,
                )
                latestFrameAtElapsedMs = 0L
                lastDecodeAtElapsedMs = 0L
                skippedNewerFrame.set(false)
                forceNextFrameDecode.set(false)
                mutableSnapshots.value = VirtualDisplaySnapshot(
                    active = true, displayId = id, width = width, height = height,
                )
                accepted = true
            }
            if (OverlaySettingsStore.settings.value.virtualDisplayIme) {
                synchronized(lock) { displayResources?.bridge }?.sendCommand("ime_local")
            }
            AndroidAgentLogger.info("Virtual display ready: displayId=$id size=${width}x$height")
            return id
        } catch (exception: Exception) {
            lastCreationFailureCode = VirtualDisplayFailureCodes.CREATE_EXCEPTION
            AndroidAgentLogger.warn("Virtual display creation failed: type=${exception.safeLogType()}")
            return null
        } finally {
            if (!accepted) {
                synchronized(lock) { sessionState.invalidate(token) }
                VirtualDisplaySessionResources(
                    reader, frameWorker, inProcessDisplay, rootBridge, manager, listener,
                ).close()
            }
        }
    }

    private fun isDisplayUsable(manager: DisplayManager, displayId: Int): Boolean = try {
        val display = manager.getDisplay(displayId)
        display != null && display.isValid && CanvasRoutingPolicy.hasRequiredDisplayFlags(display.flags)
    } catch (exception: Exception) {
        AndroidAgentLogger.warnThrottled("virtual_display_validation_failed") {
            "Virtual display validation failed: type=${exception.safeLogType()}"
        }
        false
    }

    /**
     * 在虚拟屏上启动指定应用，并对其施加后台音频焦点静默保护。
     */
    fun launchAppOnVirtualDisplay(
        context: Context,
        packageName: String,
        appName: String,
        launchIntent: Intent,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
        checkCancellation: () -> Unit = {},
    ): Int? {
        checkCancellation()
        val sessionPreExisted = mutableSnapshots.value.active
        val displayId = ensureVirtualDisplay(context, rootAvailable) ?: return null
        checkCancellation()
        val appContext = context.applicationContext
        // 复用现有任务（2.0.3 酷安反馈）：目标已在该虚拟屏前台/后台任务中时
        // 直接调取现有页面，禁止重新拉起回首页、禁止 force-stop。
        val existingPkg = io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
            .current()?.currentPackageName(displayId)
        if (existingPkg == packageName ||
            (mutableSnapshots.value.active && mutableSnapshots.value.packageName == packageName)
        ) {
            return displayId
        }
        mutePackageAudioFocusIfPossible(appContext, packageName, rootAvailable)

        var launchedByRoot = false
        if (rootAvailable()) {
            val userId = DeviceToolContract.appUserId(appContext)
            val component = launchIntent.component?.flattenToShortString()
            if (!component.isNullOrBlank()) {
                val cmd = "am start --user $userId --display $displayId -f 0x00020000 -n ${DeviceToolContract.quote(component)}"
                val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
                try {
                    val result = exec.execute(cmd, timeoutMillis = 6_000L)
                    launchedByRoot = result.exitCode == 0
                    if (!launchedByRoot) {
                        AndroidAgentLogger.warn(
                            "Virtual display root launch failed: exit=${result.exitCode} " +
                                "timeout=${result.timedOut} code=${result.errorCode}",
                        )
                    }
                } finally {
                    exec.close()
                }
            }
        }

        if (!launchedByRoot) {
            checkCancellation()
            val startedInProcess = runCatching {
                val intent = Intent(launchIntent).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
                appContext.startActivity(intent, options.toBundle())
                true
            }.getOrElse { throwable ->
                AndroidAgentLogger.debug {
                    "Virtual display startActivity in-process fallback: type=${throwable.safeLogType()}"
                }
                false
            }
            if (!startedInProcess) {
                if (!sessionPreExisted) release(appContext, rootAvailable)
                return null
            }
        }

        synchronized(lock) {
            val current = mutableSnapshots.value
            if (current.active && current.displayId == displayId) {
                mutableSnapshots.value = current.copy(
                    appName = appName,
                    packageName = packageName,
                    materializingToMain = false,
                    noticeCode = null,
                )
            }
        }
        return displayId
    }

    /**
     * 在虚拟屏上打开外部 URI。
     */
    fun openUriOnVirtualDisplay(
        context: Context,
        intent: Intent,
        targetLabel: String,
        packageName: String = "",
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
        checkCancellation: () -> Unit = {},
    ): Int? {
        checkCancellation()
        val sessionPreExisted = mutableSnapshots.value.active
        val displayId = ensureVirtualDisplay(context, rootAvailable) ?: return null
        checkCancellation()
        val appContext = context.applicationContext
        val normalizedPackage = packageName.trim()
        if (normalizedPackage.isNotEmpty()) {
            mutePackageAudioFocusIfPossible(appContext, normalizedPackage, rootAvailable)
        }
        val started = runCatching {
            val launch = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            appContext.startActivity(launch, options.toBundle())
            true
        }.getOrDefault(false)

        if (!started && rootAvailable()) {
            checkCancellation()
            val uriString = intent.dataString ?: run {
                if (!sessionPreExisted) release(appContext, rootAvailable)
                return null
            }
            val userId = DeviceToolContract.appUserId(appContext)
            val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
            val ok = try {
                exec.execute(
                    "am start --user $userId --display $displayId -a android.intent.action.VIEW -d ${DeviceToolContract.quote(uriString)}",
                    timeoutMillis = 6_000L,
                ).exitCode == 0
            } finally {
                exec.close()
            }
            if (!ok) {
                AndroidAgentLogger.warn("Virtual display root open-uri failed: displayId=$displayId")
                if (!sessionPreExisted) release(appContext, rootAvailable)
                return null
            }
        } else if (!started) {
            if (!sessionPreExisted) release(appContext, rootAvailable)
            return null
        }

        synchronized(lock) {
            val current = mutableSnapshots.value
            if (current.active && current.displayId == displayId) {
                mutableSnapshots.value = current.copy(
                    appName = targetLabel.ifBlank { current.appName },
                    packageName = normalizedPackage.ifBlank { current.packageName },
                    materializingToMain = false,
                    noticeCode = null,
                )
            }
        }
        return displayId
    }

    /**
     * 将虚拟屏中正在运行的应用无缝破壁移交到物理主屏（DEFAULT_DISPLAY）。
     * 先触发 UI 层的 340ms 全屏放大贴合过渡
     * 移交失败时保留虚拟屏会话并回退状态（不销毁任务），用户可在胶囊里重试。，同时在底层原位迁移 RootTask。
     */
    fun handoffToMainDisplay(
        context: Context,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ): Boolean {
        val snapshot = synchronized(lock) {
            val current = mutableSnapshots.value
            if (!current.active || current.materializingToMain || !CanvasRoutingPolicy.isVirtualDisplay(current.displayId)) {
                return false
            }
            mutableSnapshots.value = current.copy(
                userControlling = false,
                materializingToMain = true,
                noticeCode = null,
            )
            current
        }

        val handoffStartedAtMs = SystemClock.elapsedRealtime()
        val appContext = context.applicationContext
        restoreMutedPackages(appContext, rootAvailable)

        val outcome = moveVirtualTaskToMainDisplay(
            context = appContext,
            displayId = snapshot.displayId,
            packageName = snapshot.packageName,
            rootAvailable = rootAvailable,
        )

        if (outcome.moved) {
            AndroidAgentLogger.info(
                "Virtual display handoff succeeded: displayId=${snapshot.displayId} " +
                    "method=${outcome.method} detail=${outcome.detail}",
            )
            val settleDelayMs = if (outcome.method == HANDOFF_METHOD_LAUNCH_FALLBACK) {
                // 兜底 startActivity 为异步任务迁移：无论前面路径耗时多久，都留出落定窗口后再销毁虚拟屏。
                HANDOFF_FALLBACK_SETTLE_MS
            } else {
                // moveRootTaskToDisplay 同步完成，只需补齐 340ms 放大贴合动画的剩余时间。
                val elapsed = SystemClock.elapsedRealtime() - handoffStartedAtMs
                (HANDOFF_ANIMATION_MS - elapsed).coerceAtLeast(0L)
            }
            if (settleDelayMs > 0L) {
                try {
                    Thread.sleep(settleDelayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        } else {
            AndroidAgentLogger.warn(
                "Virtual display handoff failed: displayId=${snapshot.displayId} " +
                    "method=${outcome.method} detail=${outcome.detail}",
            )
            synchronized(lock) {
                val current = mutableSnapshots.value
                if (current.active && current.displayId == snapshot.displayId) {
                    mutableSnapshots.value = current.copy(
                        userControlling = snapshot.userControlling,
                        materializingToMain = false,
                        noticeCode = VirtualDisplayFailureCodes.HANDOFF_FAILED,
                    )
                }
            }
            if (snapshot.packageName.isNotBlank()) {
                mutePackageAudioFocusIfPossible(appContext, snapshot.packageName, rootAvailable)
            }
            return false
        }

        release(appContext, rootAvailable)
        return true
    }

    /**
     * 当虚拟屏内部发生跨应用跳转（如从应用 A 跳往应用 B 或拉起授权页）时，同步更新当前虚拟屏承载的包名与应用名。
     */
    fun onTopPackageObserved(
        context: Context,
        observedPackage: String,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) {
        val pkg = observedPackage.trim()
        if (pkg.isBlank() || pkg == "android" || pkg == "com.android.systemui" || pkg == context.packageName) return
        val current = synchronized(lock) { mutableSnapshots.value }
        // 2.2.0：首个应用也要记入 observedPackages，否则关屏清/保留后台名单为空、开关不生效。
        synchronized(lock) { observedPackages += pkg }
        if (!current.active || current.packageName == pkg) return
        val appContext = context.applicationContext
        val resolvedName = runCatching {
            val pm = appContext.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().trim().takeIf { it.isNotBlank() }
        }.getOrNull() ?: pkg
        synchronized(lock) { observedPackages += pkg }
        mutePackageAudioFocusIfPossible(appContext, pkg, rootAvailable)
        // 点击组合第4级保活：跨应用跳转后的新前台应用同样防误杀/速冻。
        RootForegroundKeepAlive.ensure(appContext, pkg, rootAvailable)
        synchronized(lock) {
            val latest = mutableSnapshots.value
            if (latest.active && latest.packageName != pkg) {
                mutableSnapshots.value = latest.copy(
                    packageName = pkg,
                    appName = resolvedName,
                )
            }
        }
    }
    /**
     * 取最新全尺寸帧。节流期间跳过过更新帧时先强制解码下一帧，避免旧画面；
     * 等不到（静态画面）回退已有帧。拷贝在状态锁外进行。
     */
    fun captureScreenshotBitmap(waitUpToMs: Long = 450L): Bitmap? {
        val requestStartedAtMs = SystemClock.elapsedRealtime()
        val deadline = requestStartedAtMs + waitUpToMs.coerceAtLeast(0L)
        if (skippedNewerFrame.get()) forceNextFrameDecode.set(true)
        while (true) {
            val candidate = synchronized(lock) {
                if (sessionState.active == null) return null
                latestFullBitmap?.takeIf { !it.isRecycled }
            }
            val frameFreshEnough = latestFrameAtElapsedMs >= requestStartedAtMs || !skippedNewerFrame.get()
            if (candidate != null && (frameFreshEnough || SystemClock.elapsedRealtime() >= deadline)) {
                val copy = runCatching { candidate.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                if (copy != null) return copy
                if (SystemClock.elapsedRealtime() >= deadline) return null
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                return candidate?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
            }
            try {
                Thread.sleep(30L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
    }

    fun emitTapEffect(x: Int, y: Int, longPress: Boolean = false) {
        synchronized(lock) {
            val current = mutableSnapshots.value
            if (!current.active || current.width <= 0 || current.height <= 0) return
            val nx = (x.toFloat() / current.width).coerceIn(0f, 1f)
            val ny = (y.toFloat() / current.height).coerceIn(0f, 1f)
            val effect = VirtualTouchEffect.Tap(
                sequence = touchSequenceGenerator.incrementAndGet(),
                createdAtMs = SystemClock.uptimeMillis(),
                normalizedX = nx,
                normalizedY = ny,
                longPress = longPress,
            )
            mutableSnapshots.value = current.copy(touchEffect = effect)
        }
    }

    fun emitSwipeEffect(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 420) {
        synchronized(lock) {
            val current = mutableSnapshots.value
            if (!current.active || current.width <= 0 || current.height <= 0) return
            val effect = VirtualTouchEffect.Swipe(
                sequence = touchSequenceGenerator.incrementAndGet(),
                createdAtMs = SystemClock.uptimeMillis(),
                startX = (x1.toFloat() / current.width).coerceIn(0f, 1f),
                startY = (y1.toFloat() / current.height).coerceIn(0f, 1f),
                endX = (x2.toFloat() / current.width).coerceIn(0f, 1f),
                endY = (y2.toFloat() / current.height).coerceIn(0f, 1f),
                durationMs = durationMs.coerceIn(160, 1_500),
            )
            mutableSnapshots.value = current.copy(touchEffect = effect)
        }
    }

    /**
     * 用户接管舞台时在画面上点按，将归一化坐标注入虚拟屏（无障碍手势
     * 优先，失败回退 root `input -d`）。非接管状态一律不注入：舞台平时
     * 不可触控，注入只发生在用户明确长按/按键接管之后。
     */
    fun dispatchUserTapOnCanvas(
        normalizedX: Float,
        normalizedY: Float,
        longPress: Boolean = false,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) {
        val snapshot = mutableSnapshots.value
        if (!snapshot.active || !snapshot.userControlling ||
            !CanvasRoutingPolicy.isVirtualDisplay(snapshot.displayId)
        ) {
            return
        }
        val (x, y) = VirtualDisplayTakeoverPolicy.toVirtualPixels(
            VirtualDisplayTakeoverPolicy.NormalizedPoint(normalizedX, normalizedY),
            snapshot.width,
            snapshot.height,
        )
        emitTapEffect(x, y, longPress = longPress)
        userInputExecutor.execute {
            if (!isSessionStillOnDisplay(snapshot.displayId)) return@execute
            val duration = if (longPress) 650L else GuiCoordinatePolicy.TAP_GESTURE_DURATION_MS
            val dispatched = AgentAccessibilityService.current()
                ?.gestureTap(x.toFloat(), y.toFloat(), durationMs = duration, displayId = snapshot.displayId)
                ?.ok == true
            if (!dispatched && rootAvailable()) {
                val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
                try {
                    val cmd = if (longPress) {
                        "input -d ${snapshot.displayId} swipe $x $y $x $y 650"
                    } else {
                        "input -d ${snapshot.displayId} tap $x $y"
                    }
                    exec.execute(cmd, timeoutMillis = 5_000L)
                } finally {
                    exec.close()
                }
            }
        }
    }

    fun dispatchUserSwipeOnCanvas(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Int = 320,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) {
        val snapshot = mutableSnapshots.value
        if (!snapshot.active || !snapshot.userControlling ||
            !CanvasRoutingPolicy.isVirtualDisplay(snapshot.displayId)
        ) {
            return
        }
        val (x1, y1) = VirtualDisplayTakeoverPolicy.toVirtualPixels(
            VirtualDisplayTakeoverPolicy.NormalizedPoint(startX, startY),
            snapshot.width,
            snapshot.height,
        )
        val (x2, y2) = VirtualDisplayTakeoverPolicy.toVirtualPixels(
            VirtualDisplayTakeoverPolicy.NormalizedPoint(endX, endY),
            snapshot.width,
            snapshot.height,
        )
        val safeDuration = durationMs.coerceIn(140, 1_000)
        emitSwipeEffect(x1, y1, x2, y2, safeDuration)
        userInputExecutor.execute {
            if (!isSessionStillOnDisplay(snapshot.displayId)) return@execute
            val dispatched = AgentAccessibilityService.current()
                ?.gestureSwipe(
                    x1.toFloat(),
                    y1.toFloat(),
                    x2.toFloat(),
                    y2.toFloat(),
                    durationMs = safeDuration.toLong(),
                    displayId = snapshot.displayId,
                )?.ok == true
            if (!dispatched && rootAvailable()) {
                val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
                try {
                    exec.execute(
                        "input -d ${snapshot.displayId} swipe $x1 $y1 $x2 $y2 $safeDuration",
                        timeoutMillis = 5_000L,
                    )
                } finally {
                    exec.close()
                }
            }
        }
    }

    private fun isSessionStillOnDisplay(displayId: Int): Boolean {
        val current = mutableSnapshots.value
        return current.active && current.displayId == displayId && !current.materializingToMain
    }

    fun release(
        context: Context? = null,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) = releaseSession(context, rootAvailable)

    /**
     * 会话/任务结束时的虚拟屏收尾（替代结束路径直接 [release]）：
     * 现读「会话结束后虚拟屏保留时长」设置，0 立即关闭，常驻（-1）保留不自动关，
     * 其余分钟数保留并挂超时自动关闭计时；保留期间新会话经 [ensureVirtualDisplay]
     * 直接复用同一块屏。无活跃虚拟屏时等同普通释放（恢复静默集合等）。
     */
    fun onSessionEnded(
        context: Context,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ) {
        val appContext = context.applicationContext
        Prefs.initLocal(appContext)
        val keepMinutes = Prefs.virtualDisplayKeepMinutes()
        val token = synchronized(lock) { sessionState.active?.token }
        if (token == null) {
            recordRetentionDiagnostic(appContext, "session_end_no_display", keepMinutes)
            releaseSession(appContext, rootAvailable)
            return
        }
        if (keepMinutes == 0) {
            recordRetentionDiagnostic(appContext, "session_end_immediate_close", keepMinutes)
            releaseSession(appContext, rootAvailable)
            return
        }
        val alreadyPending = synchronized(lock) {
            if (!sessionState.isCurrent(token)) return
            val pending = retentionToken === token
            if (!pending) {
                retentionToken = token
                retentionEndedAtElapsedMs = SystemClock.elapsedRealtime()
            }
            retentionContext = appContext
            retentionRootAvailable = rootAvailable
            pending
        }
        // 重复收尾（终态/拆窗/改选多路径）不重置已开始的计时，只按现读设定重排。
        scheduleRetentionRelease(keepMinutes)
        recordRetentionDiagnostic(
            appContext,
            if (keepMinutes < 0) "session_end_permanent" else "session_end_retained",
            keepMinutes,
            "alreadyPending=$alreadyPending",
        )
    }

    /** 是否正处于会话结束后的保留期（服务销毁时据此不提前释放虚拟屏）。 */
    fun hasPendingRetention(): Boolean = synchronized(lock) { retentionToken != null }

    /**
     * 新会话接入或复用未关的虚拟屏时取消保留计时：虚拟屏转归新会话，
     * 由新会话结束时按设定重新决定保留时长，不会在新会话中途被旧计时关掉。
     */
    fun cancelPendingRetention() {
        val wasPending = synchronized(lock) { retentionToken != null }
        val callback = synchronized(lock) { clearRetentionLocked() }
        if (callback != null) retentionHandler.removeCallbacks(callback)
        if (wasPending) {
            recordRetentionDiagnostic(null, "cancelled_by_new_session", Prefs.virtualDisplayKeepMinutes())
        }
    }

    /** 锁内清除保留计时并返回待摘除的回调；代次递增使已排队回调自查失效。 */
    private fun clearRetentionLocked(): Runnable? {
        val callback = retentionCallback
        retentionCallback = null
        retentionToken = null
        retentionContext = null
        retentionGeneration++
        return callback
    }

    /**
     * 保留期间用户改动保留时长设置时即时生效：按原会话结束时刻重算剩余时长，
     * 改为 0（或改小到已超时）立即关闭，改大顺延，改常驻取消自动关闭；
     * 不在保留期则什么都不做，新值由下一次会话结束时现读。
     */
    fun applyKeepMinutesSetting(context: Context) {
        val appContext = context.applicationContext
        Prefs.initLocal(appContext)
        val pending = synchronized(lock) { retentionToken != null }
        val keepMinutes = Prefs.virtualDisplayKeepMinutes()
        if (!pending) {
            recordRetentionDiagnostic(appContext, "setting_changed_no_pending_retention", keepMinutes)
            return
        }
        scheduleRetentionRelease(keepMinutes)
        recordRetentionDiagnostic(appContext, "setting_changed_rescheduled", keepMinutes)
    }

    private fun scheduleRetentionRelease(keepMinutes: Int) {
        val (callback, previousCallback, remainingMs) = synchronized(lock) {
            if (retentionToken == null) return
            val previous = retentionCallback
            retentionGeneration++
            if (keepMinutes < 0) {
                // 常驻：保留状态保留（服务销毁不释放、新会话可复用），但不挂自动关闭。
                retentionCallback = null
                Triple(null, previous, Long.MAX_VALUE)
            } else {
                // 常驻（无自动关闭回调）改回定时：从改选时刻起算，
                // 不按几小时前的会话结束时刻瞬间超时关屏。
                if (previous == null && keepMinutes > 0) {
                    retentionEndedAtElapsedMs = SystemClock.elapsedRealtime()
                }
                val remaining = VirtualDisplayRetentionPolicy.remainingMs(
                    sessionEndedAtElapsedMs = retentionEndedAtElapsedMs,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    keepMinutes = keepMinutes,
                )
                val next = retentionRunnable(retentionGeneration)
                retentionCallback = next
                Triple(next, previous, remaining)
            }
        }
        if (previousCallback != null) retentionHandler.removeCallbacks(previousCallback)
        if (callback == null) return
        if (remainingMs <= 0L) {
            callback.run()
        } else {
            retentionHandler.postDelayed(callback, remainingMs)
        }
    }

    private fun releaseSession(
        context: Context?,
        rootAvailable: () -> Boolean,
        expected: VirtualDisplaySessionState.Token? = null,
    ) {
        val detached = synchronized(lock) {
            if (expected != null && !sessionState.isCurrent(expected)) return
            detachSessionLocked()
        }
        finishRelease(context, rootAvailable, detached)
    }

    /**
     * 锁内摘除当前虚拟屏会话（失效 token、清快照/帧缓存、取消保留计时），
     * 返回待在锁外关闭的资源与待摘除的保留回调。调用方须持有 [lock]。
     */
    private fun detachSessionLocked(): Pair<VirtualDisplaySessionResources?, Runnable?> {
        sessionState.invalidate()
        stageExpanded = false
        mutableSnapshots.value = VirtualDisplaySnapshot.Inactive
        val callback = clearRetentionLocked()
        val detached = displayResources
        displayResources = null
        latestFullBitmap?.let { if (!it.isRecycled) it.recycle() }
        latestFullBitmap = null
        latestFrameAtElapsedMs = 0L
        lastDecodeAtElapsedMs = 0L
        skippedNewerFrame.set(false)
        forceNextFrameDecode.set(false)
        return detached to callback
    }

    /** 锁外收尾：摘除保留回调、恢复静默集合、异步关闭虚拟屏资源。 */
    private fun finishRelease(
        context: Context?,
        rootAvailable: () -> Boolean,
        detached: Pair<VirtualDisplaySessionResources?, Runnable?>,
    ) {
        detached.second?.let { retentionHandler.removeCallbacks(it) }
        // 无 Context 时保留静默集合，等下一次带 Context 的释放统一恢复，不永久静默应用。
        if (context != null) {
            restoreMutedPackages(context.applicationContext, rootAvailable)
        }
        val resources = detached.first
        // 关虚拟屏是否保留里面软件后台：关=关屏同时 force-stop 本会话应用。
        val pkgs = synchronized(lock) { observedPackages.toList().also { observedPackages.clear() } }
        if (context != null) {
            Prefs.initLocal(context.applicationContext)
            // 2.2.0 运行时真读开关：保留后台=关屏前先把任务移到主屏再释放
            // （直接释放虚拟屏系统会清掉屏上任务，后台留不住）；不保留=force-stop。
            val displayId = resources?.bridge?.displayId ?: -1
            if (Prefs.isEnabled(Prefs.Keys.VD_KEEP_APP_BACKGROUND_ON_CLOSE) &&
                pkgs.isNotEmpty() && displayId > 0
            ) {
                thread(name = "eta-vd-keep-background", isDaemon = true) {
                    pkgs.forEach { pkg ->
                        runCatching {
                            moveVirtualTaskToMainDisplay(
                                context.applicationContext, displayId, pkg, rootAvailable,
                            )
                        }
                    }
                    resources?.close()
                }
                return
            }
            if (!Prefs.isEnabled(Prefs.Keys.VD_KEEP_APP_BACKGROUND_ON_CLOSE) && pkgs.isNotEmpty()) {
                thread(name = "eta-vd-force-stop", isDaemon = true) {
                    val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
                    pkgs.filter { it.matches(Regex("[A-Za-z0-9_.]+")) }.forEach { pkg ->
                        runCatching { exec.execute("am force-stop $pkg", timeoutMillis = 6_000L) }
                    }
                }
            }
        }
        if (resources != null) {
            thread(name = "eta-vd-cleanup", isDaemon = true) { resources.close() }
        }
    }

    private fun onFrameAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return
        try {
            val ownsReader = synchronized(lock) {
                sessionState.active != null && displayResources?.reader === reader
            }
            if (!ownsReader) return
            val now = SystemClock.elapsedRealtime()
            val highFrequency = highFrequencyPreview
            val shouldDecode = VirtualDisplayFramePolicy.shouldDecode(
                nowElapsedMs = now,
                lastDecodeAtElapsedMs = lastDecodeAtElapsedMs,
                highFrequency = highFrequency,
                hasDecodedFrame = latestFrameAtElapsedMs > 0L,
                forceNextFrame = forceNextFrameDecode.get(),
            )
            if (!shouldDecode) {
                skippedNewerFrame.set(true)
                return
            }
            forceNextFrameDecode.set(false)
            lastDecodeAtElapsedMs = now
            val bitmap = decodeImageToBitmap(image) ?: return
            val previewBitmap = runCatching { createUiPreviewBitmap(bitmap, highFrequency) }.getOrNull()
            var oldBitmap: Bitmap? = null
            synchronized(lock) {
                if (sessionState.active == null || displayResources?.reader !== reader) {
                    bitmap.recycle()
                    previewBitmap?.recycle()
                    return
                }
                oldBitmap = latestFullBitmap
                latestFullBitmap = bitmap
                latestFrameAtElapsedMs = now
                skippedNewerFrame.set(false)
                val current = mutableSnapshots.value
                if (current.active && previewBitmap != null) {
                    mutableSnapshots.value = current.copy(
                        frame = previewBitmap.asImageBitmap(),
                        frameSequence = frameSequenceGenerator.incrementAndGet(),
                    )
                    RealtimeObservation.signal("virtual_display_frame")
                }
            }
            oldBitmap?.let { old -> if (!old.isRecycled) old.recycle() }
        } catch (_: Throwable) {
            // 单帧解码异常不影响后续帧流
        } finally {
            runCatching { image.close() }
        }
    }

    private fun decodeImageToBitmap(image: Image): Bitmap? {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        // 优先直接通过 HardwareBuffer 映射，避免不同 ROM Gralloc 行尾 padding 差异导致的 BufferUnderflowException
        runCatching {
            image.hardwareBuffer?.use { hb ->
                val wrapped = Bitmap.wrapHardwareBuffer(hb, ColorSpace.get(ColorSpace.Named.SRGB))
                if (wrapped != null) {
                    try {
                        return wrapped.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        if (!wrapped.isRecycled) wrapped.recycle()
                    }
                }
            }
        }

        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        buffer.rewind()
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return null
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        if (paddedWidth < width) return null

        val requiredBytes = paddedWidth * height * 4
        val safeHeight = if (buffer.remaining() >= requiredBytes) {
            height
        } else {
            (buffer.remaining() / (paddedWidth * 4)).coerceAtMost(height)
        }
        if (safeHeight <= 0) return null

        val rawBitmap = Bitmap.createBitmap(paddedWidth, safeHeight, Bitmap.Config.ARGB_8888)
        rawBitmap.copyPixelsFromBuffer(buffer)
        return if (paddedWidth == width && safeHeight == height) {
            rawBitmap
        } else {
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, width, safeHeight)
            rawBitmap.recycle()
            cropped
        }
    }

    private fun createUiPreviewBitmap(source: Bitmap, highFrequency: Boolean): Bitmap {
        val maxTargetHeight = VirtualDisplayFramePolicy.previewHeightPx(highFrequency)
        if (source.height <= maxTargetHeight) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }
        val ratio = maxTargetHeight.toFloat() / source.height.toFloat()
        val targetW = (source.width * ratio).roundToInt().coerceAtLeast(1)
        val targetH = maxTargetHeight
        return source.scale(targetW, targetH)
    }

    @android.annotation.SuppressLint("WrongConstant")
    private fun tryCreateInProcessVirtualDisplay(
        appContext: Context,
        surface: android.view.Surface,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): VirtualDisplay? = runCatching {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/hardware/display/") }
        val dm = appContext.getSystemService(DisplayManager::class.java) ?: return@runCatching null
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // VirtualDisplayConfig 为 API 34 引入；Android 13 用旧签名创建。
            return@runCatching dm.createVirtualDisplay(
                CanvasRoutingPolicy.VIRTUAL_DISPLAY_NAME,
                width,
                height,
                densityDpi,
                surface,
                CanvasRoutingPolicy.TRUSTED_INTERACTIVE_FLAGS,
            )
        }
        val config = VirtualDisplayConfig.Builder(
            CanvasRoutingPolicy.VIRTUAL_DISPLAY_NAME,
            width,
            height,
            densityDpi,
        )
            .setSurface(surface)
            .setFlags(CanvasRoutingPolicy.TRUSTED_INTERACTIVE_FLAGS)
            .build()
        dm.createVirtualDisplay(config)
    }.getOrNull()

    private data class HandoffMoveOutcome(
        val moved: Boolean,
        val method: String,
        val detail: String,
    )

    private fun moveVirtualTaskToMainDisplay(
        context: Context,
        displayId: Int,
        packageName: String,
        rootAvailable: () -> Boolean,
    ): HandoffMoveOutcome {
        val diagnostics = mutableListOf<String>()

        // 1. 尝试进程内通过 system_server Hook 放行的 getAllRootTaskInfosOnDisplay + moveRootTaskToDisplay 迁移
        try {
            HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/os/",
                "Landroid/app/ActivityTaskManager",
                "Landroid/app/IActivityTaskManager",
                "Landroid/app/TaskInfo",
            )
        } catch (_: Exception) {
            // 豁免失败不阻断，后续反射调用会返回结构化错误并平滑回退 Root 桥。
        }
        val inProcessResult = VirtualDisplayTaskMover.moveVirtualTaskToMainDisplay(
            atmService = VirtualDisplayTaskMover.resolveActivityTaskManager(),
            virtualDisplayId = displayId,
            expectedPackage = packageName,
            focusAfterMove = false,
        )
        if (inProcessResult.ok) {
            return HandoffMoveOutcome(
                moved = true,
                method = HANDOFF_METHOD_IN_PROCESS,
                detail = "source=${inProcessResult.source} taskId=${inProcessResult.taskId}",
            )
        }
        diagnostics += "in_process=${formatMoveFailure(inProcessResult)}"

        // 2. Root 特权桥：必须走有界执行器。旧实现先 readText() 再 waitFor(4s)，
        // 桥进程挂死时读取永不返回，移交线程与 materializingToMain 会永久卡住。
        if (rootAvailable()) {
            val apkPath = context.applicationInfo.sourceDir
            val cmd = "CLASSPATH=${DeviceToolContract.quote(apkPath)} app_process /system/bin " +
                "io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayCommandMain"
            val req = JSONObject()
                .put("action", "move_to_main")
                .put("display_id", displayId)
                .put("package_name", packageName)
                .toString() + "\n"
            val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
            val bridgeResult = try {
                val result = exec.execute(
                    cmd,
                    timeoutMillis = HANDOFF_BRIDGE_TIMEOUT_MS,
                    input = req.toByteArray(Charsets.UTF_8),
                )
                when {
                    result.timedOut -> VirtualDisplayTaskMover.MoveResult(ok = false, code = "BRIDGE_TIMEOUT")
                    else -> VirtualDisplayTaskMover.parseBridgeResult(result.stdout)
                        ?: VirtualDisplayTaskMover.MoveResult(
                            ok = false,
                            code = if (result.errorCode.isNotBlank()) result.errorCode else "BRIDGE_NO_RESULT",
                        )
                }
            } catch (throwable: Exception) {
                VirtualDisplayTaskMover.MoveResult(
                    ok = false, code = "BRIDGE_IO_ERROR", errorType = throwable.safeLogType(),
                )
            } finally {
                exec.close()
            }
            if (bridgeResult.ok) {
                return HandoffMoveOutcome(
                    moved = true,
                    method = HANDOFF_METHOD_ROOT_BRIDGE,
                    detail = "source=${bridgeResult.source} taskId=${bridgeResult.taskId}",
                )
            }
            diagnostics += "root_bridge=${formatMoveFailure(bridgeResult)}"
        }

        // 3. 兜底：以 SINGLE_TOP + NEW_TASK 在 DEFAULT_DISPLAY 唤起该应用
        if (packageName.isNotBlank()) {
            val fallbackError = runCatching {
                val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    ?: return@runCatching "NO_LAUNCH_INTENT"
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                context.startActivity(intent, options.toBundle())
                null
            }.getOrElse { throwable -> throwable.safeLogType() }
            if (fallbackError == null) {
                return HandoffMoveOutcome(
                    moved = true,
                    method = HANDOFF_METHOD_LAUNCH_FALLBACK,
                    detail = diagnostics.joinToString(";"),
                )
            }
            diagnostics += "fallback=$fallbackError"
        } else {
            diagnostics += "fallback=EMPTY_PACKAGE"
        }
        return HandoffMoveOutcome(
            moved = false,
            method = HANDOFF_METHOD_FAILED,
            detail = diagnostics.joinToString(";"),
        )
    }

    private fun formatMoveFailure(result: VirtualDisplayTaskMover.MoveResult): String =
        if (result.errorType.isNotBlank()) "${result.code}(${result.errorType})" else result.code

    private const val HANDOFF_BRIDGE_TIMEOUT_MS = 4_000L
    private const val HANDOFF_ANIMATION_MS = 340L
    private const val HANDOFF_FALLBACK_SETTLE_MS = 340L
    private const val HANDOFF_METHOD_IN_PROCESS = "in_process"
    private const val HANDOFF_METHOD_ROOT_BRIDGE = "root_bridge"
    private const val HANDOFF_METHOD_LAUNCH_FALLBACK = "launch_fallback"
    private const val HANDOFF_METHOD_FAILED = "failed"

    /**
     * 双击舞台静音开关：对虚拟屏当前应用 PLAY_AUDIO appops ignore/allow。
     * 返回切换后是否静音；无当前应用或无 root 时返回当前状态不变。
     */
    fun toggleUserMute(
        context: Context,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
    ): Boolean {
        val snapshot = mutableSnapshots.value
        val pkg = snapshot.packageName.trim()
        if (!snapshot.active || pkg.isBlank() || !DeviceToolContract.validPackageName(pkg)) {
            return snapshot.muted
        }
        val nowMuted = synchronized(lock) {
            if (userMutedPackages.contains(pkg)) {
                userMutedPackages.remove(pkg); false
            } else {
                userMutedPackages.add(pkg); true
            }
        }
        synchronized(lock) {
            val current = mutableSnapshots.value
            if (current.active && current.packageName == pkg) {
                mutableSnapshots.value = current.copy(muted = nowMuted)
            }
        }
        if (rootAvailable()) {
            val userId = DeviceToolContract.appUserId(context)
            val mode = if (nowMuted) "ignore" else "allow"
            thread(name = "eta-vd-user-mute", isDaemon = true) {
                val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
                try {
                    exec.execute(
                        "cmd appops set --user $userId ${DeviceToolContract.quote(pkg)} PLAY_AUDIO $mode",
                        timeoutMillis = 3_000L,
                    )
                } catch (_: Throwable) {
                } finally {
                    exec.close()
                }
            }
        }
        return nowMuted
    }

    private fun mutePackageAudioFocusIfPossible(
        context: Context,
        packageName: String,
        rootAvailable: () -> Boolean,
    ) {
        if (!rootAvailable() || !DeviceToolContract.validPackageName(packageName)) return
        val added = synchronized(lock) { mutedPackages.add(packageName) }
        if (!added) return
        val userId = DeviceToolContract.appUserId(context)
        thread(name = "eta-vd-audio-shield", isDaemon = true) {
            val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
            try {
                exec.execute(
                    "cmd appops set --user $userId ${DeviceToolContract.quote(packageName)} TAKE_AUDIO_FOCUS ignore",
                    timeoutMillis = 3_000L,
                )
            } catch (_: Throwable) {
                // 忽略部分 ROM appops 差异
            } finally {
                exec.close()
            }
        }
    }

    private fun restoreMutedPackages(
        context: Context,
        rootAvailable: () -> Boolean,
    ) {
        val toRestore = synchronized(lock) {
            val copy = (mutedPackages + userMutedPackages).distinct()
            mutedPackages.clear()
            userMutedPackages.clear()
            copy
        }
        if (toRestore.isEmpty() || !rootAvailable()) return
        val userId = DeviceToolContract.appUserId(context)
        thread(name = "eta-vd-audio-restore", isDaemon = true) {
            val exec = BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = rootAvailable)
            try {
                for (pkg in toRestore) {
                    if (!DeviceToolContract.validPackageName(pkg)) continue
                    exec.execute(
                        "cmd appops set --user $userId ${DeviceToolContract.quote(pkg)} TAKE_AUDIO_FOCUS allow",
                        timeoutMillis = 3_000L,
                    )
                    exec.execute(
                        "cmd appops set --user $userId ${DeviceToolContract.quote(pkg)} PLAY_AUDIO allow",
                        timeoutMillis = 3_000L,
                    )
                }
            } catch (_: Throwable) {
            } finally {
                exec.close()
            }
        }
    }

    private fun resolvePhysicalDisplayMetrics(context: Context): Triple<Int, Int, Int> {
        val dm = context.resources.displayMetrics
        var width = dm.widthPixels.coerceAtLeast(720)
        var height = dm.heightPixels.coerceAtLeast(1280)
        val density = dm.densityDpi.coerceIn(160, 640)
        runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val point = Point()
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.getRealSize(point)
            if (point.x > 0 && point.y > 0) {
                width = point.x
                height = point.y
            }
        }
        return Triple(width, height, density)
    }
}
