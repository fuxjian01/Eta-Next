package io.github.mangi.eta.agent.runtime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import io.github.mangi.eta.agent.overlay.OverlayCapsuleLayoutPolicy
import io.github.mangi.eta.agent.overlay.OverlayCapsulePosition
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.overlay.OverlayNormalizedPosition
import kotlin.math.roundToInt

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.agent.overlay.AgentOverlayClearance
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.CapsuleAppIconPolicy
import io.github.mangi.eta.agent.overlay.CapsuleCompletionPolicy
import io.github.mangi.eta.agent.overlay.AgentHapticFeedback
import io.github.mangi.eta.agent.overlay.CapsuleMorphPolicy
import io.github.mangi.eta.agent.overlay.SuckInPolicy
import io.github.mangi.eta.agent.overlay.OverlayForm
import io.github.mangi.eta.agent.overlay.OverlayFormEffect
import io.github.mangi.eta.agent.overlay.OverlayFormEvent
import io.github.mangi.eta.agent.overlay.OverlayFormStateMachine
import io.github.mangi.eta.agent.overlay.OverlayCutoutAnchor
import io.github.mangi.eta.agent.overlay.OverlayCutoutPolicy
import io.github.mangi.eta.agent.overlay.OverlayCutoutRect
import io.github.mangi.eta.agent.overlay.OverlayStageGeometry
import io.github.mangi.eta.agent.overlay.OverlayTopCorner
import io.github.mangi.eta.agent.overlay.CapsuleTimingPolicy
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.OverlayDockSide
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.agent.overlay.ui.AgentOverlayCapsule
import io.github.mangi.eta.agent.overlay.ui.AgentOverlayGlow
import io.github.mangi.eta.agent.overlay.ui.MagneticCornerParticles
import io.github.mangi.eta.agent.overlay.ui.AgentResultCard
import io.github.mangi.eta.agent.overlay.ui.ScreenCornerRadii
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplaySnapshot
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.repository.AppearanceSettingsRepository
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.app.AgentAppTheme
import kotlin.concurrent.thread
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled

/**
 * 托管 Agent Runtime 运行期的系统浮窗（边缘氛围光、顶部状态胶囊与底部结果卡片），
 * 统一封装 WindowManager 窗口生命周期、分档尺寸伸缩、手势让路穿透及系统返回拦截。
 */
internal class AgentRuntimeOverlayHost(
    private val serviceContext: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val savedStateRegistryOwner: SavedStateRegistryOwner,
    private val mainHandler: Handler,
    private val currentDisplayedRun: () -> RuntimeRunRegistry.Run?,
    private val isKeepScreenOn: () -> Boolean,
    private val onPause: (String?) -> Unit,
    private val onResume: () -> Unit,
    private val onStop: (String?) -> Unit,
    private val onSupplement: (String?, String) -> Unit,
    private val onDismissResult: (RuntimeRunRegistry.Run?) -> Unit,
    private val onOpenEtaFromResult: (RuntimeRunRegistry.Run?) -> Unit,
    private val onReturnToConversation: (RuntimeRunRegistry.Run?) -> Unit,
) {
    /** 胶囊被用户点按/拖动时回调；失败停留期间服务用它跳过等待直接收尾。 */
    var onCapsuleInteraction: (() -> Unit)? = null

    /**
     * 完成小球被拖动/长按时回调（参数为是否正在拖动）：服务据此暂停或
     * 重置 10 秒消失计时；完成小球点按不走这里，直接回对话并收尾。
     */
    var onCompletionBallActivity: ((Boolean) -> Unit)? = null

    private var windowManager: WindowManager? = null
    private var glowView: ComposeView? = null
    internal var capsuleView: ComposeView? = null
    internal var resultCardView: ComposeView? = null
    private var glowParams: WindowManager.LayoutParams? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    private var resultCardParams: WindowManager.LayoutParams? = null
    private var resultCardBack: Pair<OnBackInvokedDispatcher, OnBackInvokedCallback>? = null

    /** 窗口只投影当前手机控制者；各运行的状态保留在自己的记录中。 */
    private val state = mutableStateOf(AgentOverlayState.Initial)
    private val virtualDisplayState = mutableStateOf(VirtualDisplaySnapshot.Inactive)
    /** 主屏前台应用包名（已过滤自包名/桌面/系统壳层）；虚拟屏未激活时胶囊图标取它。 */
    private val foregroundPackageName = mutableStateOf<String?>(null)
    private var windowForegroundCleanup: (() -> Unit)? = null
    private var homePackageName: String? = null
    private var homePackageResolved = false
    @Volatile
    private var lastObservedVirtualPackage: String? = null
    private val capsuleExpanded = mutableStateOf(false)
    private val capsuleSupplementFocusable = mutableStateOf(false)
    /** Agent 手势穿过胶囊时为 true：窗口不可触摸，胶囊淡出让路。 */
    private val capsuleYielded = mutableStateOf(false)
    private val restoreCapsule = Runnable { setCapsuleYielded(false) }

    private val clearanceHost = object : AgentOverlayClearance.Host {
        override fun capsuleTouchBounds(): Rect? {
            val view = capsuleView?.takeIf { it.isAttachedToWindow } ?: return null
            val location = IntArray(2).also(view::getLocationOnScreen)
            val slop = dpToPx(CAPSULE_CLEARANCE_SLOP_DP)
            return Rect(
                location[0] - slop,
                location[1] - slop,
                location[0] + view.width + slop,
                location[1] + view.height + slop,
            )
        }

        override fun yieldCapsule() = setCapsuleYielded(true)

        override fun scheduleCapsuleRestore(delayMs: Long) {
            mainHandler.removeCallbacks(restoreCapsule)
            mainHandler.postDelayed(restoreCapsule, delayMs)
        }

        override fun cancelRestore() = mainHandler.removeCallbacks(restoreCapsule)
    }

    var overlayState: AgentOverlayState
        get() = state.value
        set(value) {
            val previousPhase = state.value.phase
            state.value = value
            if (previousPhase != value.phase) {
                // 阶段变化时小球展开回胶囊；普通状态文案变化不打扰小球，
                // 否则任务频繁报步骤会让闲置收缩永远无法保持。
                // 例外是成功完成：不展开回胶囊，服务随后把胶囊/舞台/贴边耳
                // 统一收成右上角完成小球（见 enterCompletionBall）。
                if (value.phase != AgentOverlayPhase.FINISHED) completionBall.value = false
                when (value.phase) {
                    AgentOverlayPhase.FINISHED -> cancelIdleCollapse()
                    AgentOverlayPhase.FAILED -> {
                        // 失败收回胶囊展示，不停留在舞台。
                        stageActive.value = false
                        capsuleExpanded.value = false
                        VirtualDisplayController.setStageExpanded(false)
                        if (autoCollapsedBall.value) expandFromBall()
                        cancelIdleCollapse()
                    }
                    else -> {
                        // 虚拟屏小球是用户拖进角落吸附的，阶段变化不抢展开；
                        // 非虚拟屏闲置小球仍按原行为展开回胶囊。
                        if (autoCollapsedBall.value &&
                            !virtualDisplayState.value.active
                        ) {
                            expandFromBall()
                        }
                        scheduleIdleCollapse()
                    }
                }
            }
        }

    private val taskStartedAtEpochMs = mutableStateOf<Long?>(null)
    private val taskFinishedAtEpochMs = mutableStateOf<Long?>(null)
    private val autoCollapsedBall = mutableStateOf(false)
    // 1.7.5：虚拟屏缩成小球自动静音，恢复时恢复原音量。
    private var mutedMusicVolume: Int? = null
    private fun setBallMuted(muted: Boolean) {
        runCatching {
            val audio = serviceContext.getSystemService(Context.AUDIO_SERVICE)
                as android.media.AudioManager
            if (muted) {
                if (mutedMusicVolume == null) {
                    mutedMusicVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
                }
            } else {
                mutedMusicVolume?.let {
                    audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, it, 0)
                }
                mutedMusicVolume = null
            }
        }
    }

    /** 完成小球形态：点按回对话、拖动重置消失计时，不展开胶囊。 */
    private val completionBall = mutableStateOf(false)
    private val capsuleDismissing = mutableStateOf(false)
    private val stageScale = mutableStateOf(1f)
    private var stageScaleLoaded = false

    /**
     * 虚拟屏舞台形态标记（状态机 STAGE/STAGE_ENLARGED），与胶囊展开
     * 控制行 [capsuleExpanded] 独立：舞台无按键，胶囊点按只展开控制行。
     */
    private val stageActive = mutableStateOf(false)

    /** 舞台单击放大态标记（画面宽屏宽约 45%）；再单击缩回最小。 */
    private val stageEnlarged = mutableStateOf(false)

    /** 单击缩最小前记住的大小/放大标记，最小状态单击恢复（1.6.5）。 */
    private var preShrinkStageScale: Float? = null
    private var preShrinkStageEnlarged = false

    /**
     * 本次接管是否由接管入口暂停了 Agent：交还时只恢复自己暂停的，
     * 用户接管前已手动暂停的，交还后保持暂停不擅自恢复。
     */
    private var takeoverPausedAgent = false

    /** 舞台松手被吸入的锚点（吸入 morph 期间非 null，驱动拉伸/弹出动画）。 */
    private val suckInCorner = mutableStateOf<OverlayTopCorner?>(null)

    /** 舞台吸入顶部中心变胶囊进行中（与变小球的 morph 通道区分）。 */
    private val suckToCapsule = mutableStateOf(false)

    // 拖入垃圾桶关闭虚拟屏舞台：舞台与胶囊都不显示，任务与虚拟屏会话
    // 继续后台跑；trashHidden 期间 showAmbient 不得把胶囊重新拉回来，
    // 新任务绑定（clearTrashHidden）或显式恢复时才重新显示。
    private var trashView: ComposeView? = null
    private val trashOpen = mutableStateOf(false)
    private var trashHidden = false

    /** 进桶关闭后恢复显示入口：清隐藏标记并重新挂舞台。 */
    fun clearTrashHidden() { trashHidden = false }
    private val suckGeneration = mutableStateOf(0)

    /** 拖动磁吸状态（角落 + 强度），驱动屏幕角落黑洞粒子与舞台收拢形变。 */
    private val stageMagneticCorner = mutableStateOf<OverlayTopCorner?>(null)
    private val stageMagneticStrength = mutableStateOf(0f)

    /**
     * 虚拟屏任务初始进舞台的 snap 代次：递增时胶囊层形变值直接
     * 落定舞台，窗口 bounds 同步瞬时落位，不播胶囊→舞台 morph，
     * 任务开始直接虚拟屏、无胶囊过渡闪现。
     */
    private val stageSnapGeneration = mutableStateOf(0)

    /** 前置摄像头挖孔锚点（系统 DisplayCutout 实际中心/直径，读不到为估算）。 */
    private val cutoutAnchor = mutableStateOf<OverlayCutoutAnchor?>(null)
    private var cutoutCacheScreenWidthPx = -1
    private var cutoutCacheScreenHeightPx = -1
    private var settingsListenerCleanup: (() -> Unit)? = null
    private val idleCollapseRunnable = Runnable { collapseToBall() }
    private val vdIdleCollapseRunnable = Runnable { collapseToBall(forceVirtualDisplay = true) }

    /** 虚拟屏闲置自动收起（设置时长，0=不收起保持定版）：到时舞台收成小球。 */
    private fun scheduleVdIdleCollapse() {
        mainHandler.removeCallbacks(vdIdleCollapseRunnable)
        Prefs.initLocal(serviceContext)
        val minutes = Prefs.vdIdleCollapseMinutes()
        if (minutes <= 0 || !virtualDisplayState.value.active) return
        mainHandler.postDelayed(vdIdleCollapseRunnable, minutes * 60_000L)
    }

    /** 最近一次用户操作（或胶囊出现/阶段变化）的时刻；闲置收缩按它严格计时。 */
    private var lastCapsuleInteractionAtMs = 0L

    /** 上次已知的闲置秒数，用于只在该项变化时重排计时，无关设置不重置。 */
    private var lastKnownAutoCollapseSeconds: Int? = null

    /** 上次已知的停靠位置，用于只在该项变化时把胶囊移到新停靠位。 */
    private var lastKnownDock: OverlayDockSide? = null

    fun setTaskTiming(startedAtEpochMs: Long?, finishedAtEpochMs: Long?) {
        taskStartedAtEpochMs.value = startedAtEpochMs
        taskFinishedAtEpochMs.value = finishedAtEpochMs
    }

    /**
     * 终态停留结束：开始 750ms 淡出且不再接收触摸，窗口由服务在动画后移除。
     * 失败时小球先展开回胶囊再淡出（原行为）；完成小球保持球形直接淡出消失。
     */
    fun beginCapsuleFadeOut() {
        cancelIdleCollapse()
        if (state.value.phase != AgentOverlayPhase.FINISHED) {
            stageActive.value = false
            VirtualDisplayController.setStageExpanded(false)
        }
        if (autoCollapsedBall.value && state.value.phase != AgentOverlayPhase.FINISHED) {
            expandFromBall()
        }
        capsuleDismissing.value = true
        setCapsuleTouchable(false)
    }

    val isCompletionBall: Boolean
        get() = completionBall.value

    val isCapsuleDismissing: Boolean
        get() = capsuleDismissing.value

    /**
     * 任务成功完成：无论当前是收起胶囊、展开控制区、虚拟屏舞台、贴边半隐耳
     * 还是闲置小球，都平滑收缩成小球并移动到屏幕右上角（状态栏/挖孔安全
     * 边距内），不瞬移。完成小球位置不写入用户保存的胶囊位置。
     */
    fun enterCompletionBall() {
        val wm = windowManager ?: return
        capsuleView ?: return
        val lp = capsuleParams ?: return
        cancelIdleCollapse()
        settleAnimator?.cancel()
        settleAnimator = null
        cancelWindowBoundsAnimator()
        stageSizeAnimator?.cancel()
        clearStageMagnetic()
        suckInCorner.value = null
        suckToCapsule.value = false
        val wasStage = isStageForm()
        completionBall.value = true
        // 舞台形态 morph 期间保留 expanded，源层是画面本身交叉淡入小球；
        // 落定后由 morph 结束回调收 expanded。非舞台直接收起控制区。
        if (!wasStage) capsuleExpanded.value = false
        capsuleExpandUpward.value = false
        // 舞台 morph 期间保留 stageActive 让源层是画面；落定 settle 清除。
        if (!wasStage) VirtualDisplayController.setStageExpanded(false)
        performMorphHaptic()
        if (capsuleSupplementFocusable.value) setCapsuleInputMode(false)
        capsuleDockEdge.value = OverlayDockEdge.NONE
        val bounds = screenBoundsAndInsets(wm)
        val ballW = dpToPx(CAPSULE_BALL_WINDOW_DP)
        val ballH = dpToPx(CAPSULE_BALL_WINDOW_DP)
        val target = CapsuleCompletionPolicy.topRightBallPosition(
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            ballWidthPx = ballW,
            ballHeightPx = ballH,
            edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
        )
        val ballBounds = CapsuleWindowBounds(target.xPx, target.yPx, ballW, ballH)
        capsuleMorphAnchorFraction.value = 1f
        if (autoCollapsedBall.value && capsuleMorphAnimator == null) {
            // 已是闲置小球：只平滑移动位置到右上角，不重复收缩动画。
            animateCapsuleWindow(
                target.xPx,
                target.yPx,
                durationMs = CapsuleCompletionPolicy.COMPLETION_TRAVEL_MS,
                windowInterpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f),
            )
            return
        }
        // morph 中途完成时反解起点 bounds，使当前进度处插值等于当前窗口，
        // 改道到右上角不跳变；胶囊/舞台/贴边耳进度为 0，起点即当前窗口。
        val fraction = capsuleMorphFraction
        val fromBounds = CapsuleWindowBounds(
            xPx = CapsuleCompletionPolicy.morphOriginPx(lp.x, ballBounds.xPx, fraction),
            yPx = CapsuleCompletionPolicy.morphOriginPx(lp.y, ballBounds.yPx, fraction),
            widthPx = CapsuleCompletionPolicy.morphOriginPx(lp.width, ballBounds.widthPx, fraction),
            heightPx = CapsuleCompletionPolicy.morphOriginPx(lp.height, ballBounds.heightPx, fraction),
        )
        autoCollapsedBall.value = true
        startCapsuleMorph(
            toBall = true,
            capsuleBounds = fromBounds,
            ballBounds = ballBounds,
            fullDurationMs = CapsuleCompletionPolicy.COMPLETION_TRAVEL_MS.toInt(),
        )
    }

    /**
     * 新任务开始接力完成小球：取消完成态并把小球展开回胶囊展示新任务，
     * 不把右上角完成位置写成用户保存的胶囊位置。
     */
    fun exitCompletionBallForNewRun() {
        if (!completionBall.value) return
        completionBall.value = false
        if (!autoCollapsedBall.value) return
        if (virtualDisplayState.value.active) {
            // 新任务是虚拟屏任务：初始直接舞台，不先出胶囊。
            enterStageFromBall(resetScaleToInitial = true, snapInitial = true)
        } else {
            expandFromBall(persistPosition = false)
        }
    }

    /**
     * 完成小球点按：先按当前显示任务定位会话回对话，再通知服务取消
     * 消失计时并收尾拆窗；不展开胶囊。顺序不能反，收尾会清掉显示任务。
     */
    private fun onCompletionBallTap() {
        val run = currentDisplayedRun()
        onReturnToConversation(run)
        onCapsuleInteraction?.invoke()
    }

    val virtualDisplayActive: Boolean
        get() = virtualDisplayState.value.active

    val isCapsuleVisible: Boolean
        get() = capsuleView != null

    val isResultCardVisible: Boolean
        get() = resultCardView != null

    private val capsuleDockEdge = mutableStateOf(OverlayDockEdge.NONE)
    private val capsuleExpandUpward = mutableStateOf(false)
    private var collapsedAnchorPos: OverlayCapsulePosition? = null
    private var dragStartPos: OverlayCapsulePosition? = null
    private var dragLatestWindowPos: OverlayCapsulePosition? = null
    private var settleAnimator: ValueAnimator? = null

    /**
     * 胶囊 ↔ 小球 morph：窗口 bounds 由 [capsuleMorphAnimator] 在胶囊档与小球档之间
     * 插值（[capsuleMorphFraction] 0 = 胶囊，1 = 小球），与胶囊内内容动画同为
     * 形变档 560ms 缓出（CapsuleMorphPolicy.MORPH_DURATION_MS）。中途反向从当前分数续播，不跳变。
     * [capsuleMorphAnchorFraction] 是锚点在窗口宽度中的相对位置，传给胶囊做
     * 内容对齐，保证贴边侧在 morph 全程不动。
     */
    private var capsuleMorphAnimator: ValueAnimator? = null
    private var capsuleMorphFraction = 0f
    private var capsuleMorphCapsuleBounds: CapsuleWindowBounds? = null
    private var capsuleMorphBallBounds: CapsuleWindowBounds? = null
    private val capsuleMorphAnchorFraction = mutableStateOf(0.5f)

    /** 本次 morph 完整行程时长（形变 560ms，完成收球 800ms），与胶囊内内容动画同步。 */
    private val capsuleMorphFullDurationMs =
        mutableStateOf(CapsuleMorphPolicy.MORPH_DURATION_MS)

    /** 宿主强制落定/取消 morph 时递增，胶囊内进度据此同步落定，不残留交叉淡化。 */
    private val capsuleMorphSnapGeneration = mutableStateOf(0)

    fun attach() {
        AgentOverlayClearance.attach(clearanceHost)
        if (windowForegroundCleanup == null) {
            // 前台窗口事件实时驱动胶囊应用图标：虚拟屏内跨应用跳转同步快照包名
            // （此前仅 observe_screen 时更新，跳转后图标/标题会滞后），
            // 主屏调用其他应用时记录前台包名。只用已授予的无障碍事件，不轮询。
            windowForegroundCleanup =
                AgentAccessibilityService.addWindowForegroundListener(::onWindowForeground)
        }
        if (settingsListenerCleanup == null) {
            val initialSettings = OverlaySettingsStore.current(serviceContext)
            lastKnownAutoCollapseSeconds = initialSettings.autoCollapseSeconds
            lastKnownDock = initialSettings.dock
            // 设置里改闲置秒数后立即按新值重新排程，不等下次任务；已闲置时长
            // 计入新周期（改小到已超过则立即收缩）。改停靠位置立即把胶囊移到
            // 新停靠位（胶囊不在场时记为待应用，下次出现时落位）。其他设置
            // （透明度、边缘光、dockY 回写等）变化不重置闲置计时，否则拖
            // 透明度滑块就能无限推迟收缩。
            settingsListenerCleanup = OverlaySettingsStore.addListener {
                mainHandler.post {
                    val settings = OverlaySettingsStore.current(serviceContext)
                    val seconds = settings.autoCollapseSeconds
                    if (seconds != lastKnownAutoCollapseSeconds) {
                        lastKnownAutoCollapseSeconds = seconds
                        if (seconds == CapsuleTimingPolicy.AUTO_COLLAPSE_NEVER_SECONDS &&
                            autoCollapsedBall.value &&
                            !virtualDisplayState.value.active
                        ) {
                            // 改成「永不」立即展开小球，不等下次任务。
                            expandFromBall()
                        } else {
                            scheduleIdleCollapse(resetIdleClock = false)
                        }
                    }
                    if (settings.dock != lastKnownDock) {
                        lastKnownDock = settings.dock
                        applyDockSetting(settings.dock)
                    }
                }
            }
        }
    }

    fun detachAndDestroy() {
        AgentOverlayClearance.detach(clearanceHost)
        windowForegroundCleanup?.invoke()
        windowForegroundCleanup = null
        settingsListenerCleanup?.invoke()
        settingsListenerCleanup = null
        cancelIdleCollapse()
        removeAllWindows()
    }

    private fun onWindowForeground(
        foreground: AgentAccessibilityService.Companion.WindowForeground?,
    ) {
        if (foreground == null) {
            mainHandler.post { foregroundPackageName.value = null }
            return
        }
        val snapshot = virtualDisplayState.value
        when {
            snapshot.active && foreground.displayId == snapshot.displayId -> {
                val pkg = foreground.packageName
                if (pkg == snapshot.packageName || pkg == lastObservedVirtualPackage) return
                lastObservedVirtualPackage = pkg
                // onTopPackageObserved 内含 PackageManager 标签解析，切后台线程；
                // 它自带系统壳层/自包名过滤与同包名去重。
                thread(name = "eta-vd-top-package", isDaemon = true) {
                    VirtualDisplayController.onTopPackageObserved(serviceContext, pkg)
                }
            }
            foreground.displayId == Display.DEFAULT_DISPLAY -> {
                val filtered = foreground.packageName.takeUnless {
                    CapsuleAppIconPolicy.isExcludedPackage(
                        packageName = it,
                        ownPackage = serviceContext.packageName,
                        homePackage = resolveHomePackageName(),
                    )
                }
                mainHandler.post { foregroundPackageName.value = filtered }
            }
            // 其他显示屏或 displayId 未知（-1）：无法归属，不猜测更新图标。
        }
    }

    private fun resolveHomePackageName(): String? {
        if (homePackageResolved) return homePackageName
        homePackageResolved = true
        homePackageName = runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            serviceContext.packageManager
                .resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        }.getOrNull()
        return homePackageName
    }

    private fun screenWidthDp(): Float {
        val density = serviceContext.resources.displayMetrics.density.coerceAtLeast(0.1f)
        val wm = windowManager
        val widthPx = if (wm != null) {
            screenBoundsAndInsets(wm).widthHeightFirst
        } else {
            serviceContext.resources.displayMetrics.widthPixels
        }
        return widthPx / density
    }

    /** 当前形态由既有布尔状态推导，转换一律走 [OverlayFormStateMachine]。 */
    private fun currentForm(): OverlayForm = when {
        completionBall.value ||
            (autoCollapsedBall.value && state.value.phase == AgentOverlayPhase.FINISHED) ->
            OverlayForm.COMPLETION_BALL
        autoCollapsedBall.value -> OverlayForm.BALL
        stageActive.value && virtualDisplayState.value.active &&
            !capsuleSupplementFocusable.value ->
            if (stageEnlarged.value) OverlayForm.STAGE_ENLARGED else OverlayForm.STAGE
        else -> OverlayForm.CAPSULE
    }

    private fun isStageForm(): Boolean = OverlayFormStateMachine.isStage(currentForm())

    /** 每次形变 morph 轻震一下（尊重系统触感开关，见 AgentHapticFeedback）。 */
    private fun performMorphHaptic() {
        AgentHapticFeedback.perform(serviceContext, AgentHapticFeedback.Type.TAP)
    }

    private var windowBoundsAnimator: ValueAnimator? = null

    /**
     * 窗口 bounds morph：位置与尺寸同曲线连续插值（胶囊↔舞台、舞台尺寸、
     * 补充面板往返共用），内容交叉淡入由胶囊层同档动画负责。
     */
    private fun animateWindowBounds(
        target: CapsuleWindowBounds,
        durationMs: Long = CapsuleMorphPolicy.MORPH_DURATION_MS.toLong(),
        onProgress: (Float) -> Unit = {},
        onFinished: () -> Unit = {},
    ) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        settleAnimator?.cancel()
        settleAnimator = null
        windowBoundsAnimator?.cancel()
        val start = CapsuleWindowBounds(lp.x, lp.y, lp.width, lp.height)
        if (start == target) {
            onFinished()
            return
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                fun lerp(from: Int, to: Int): Int = (from + (to - from) * f).roundToInt()
                val nextX = lerp(start.xPx, target.xPx)
                val nextY = lerp(start.yPx, target.yPx)
                val nextW = lerp(start.widthPx, target.widthPx)
                val nextH = lerp(start.heightPx, target.heightPx)
                // bounds 未变（缓出尾段整数取整重复）不重复 updateViewLayout，
                // 减少 WindowManager 重布局，形变尾段不掉帧。
                if (lp.x != nextX || lp.y != nextY ||
                    lp.width != nextW || lp.height != nextH
                ) {
                    lp.x = nextX
                    lp.y = nextY
                    lp.width = nextW
                    lp.height = nextH
                    runCatching { wm.updateViewLayout(capsule, lp) }
                }
                onProgress(f)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (windowBoundsAnimator === animation) windowBoundsAnimator = null
                    if (!cancelled) onFinished()
                }
            })
        }
        windowBoundsAnimator = animator
        animator.start()
    }

    private fun cancelWindowBoundsAnimator() {
        windowBoundsAnimator?.cancel()
        windowBoundsAnimator = null
    }

    private fun clearStageMagnetic() {
        stageMagneticCorner.value = null
        stageMagneticStrength.value = 0f
    }

    /**
     * 写磁吸状态：强度量化到 0.02 步进且仅变化时写，避免拖动每帧
     * 状态写入触发胶囊/粒子层整树重组（粒子强度动画自带平滑）。
     */
    private fun setStageMagnetic(corner: OverlayTopCorner, strength: Float) {
        if (stageMagneticCorner.value != corner) stageMagneticCorner.value = corner
        val quantized = (strength.coerceIn(0f, 1f) * 50f).roundToInt() / 50f
        if (stageMagneticStrength.value != quantized) {
            stageMagneticStrength.value = quantized
        }
    }

    /**
     * 舞台吸入顶部中心变胶囊：窗口 bounds 在 [SuckInPolicy.SUCK_DURATION_MS]
     * 内缩到顶部中心胶囊尺寸，舞台画面同步拉伸/收缩淡入顶部中心（胶囊层
     * 独立吸入进度）；吸入后段（进度过 [SuckInPolicy.SUCK_END]，画面已淡没）
     * 切回胶囊形态，表头交叉淡入接管，胶囊吸附顶部中心。位置写入保存位置
     * （顶部中心即胶囊落点，与点球变胶囊口径一致）。
     */
    private fun suckStageToCapsule() {
        val wm = windowManager ?: return
        capsuleParams ?: return
        val bounds = screenBoundsAndInsets(wm)
        val capsuleW = dpToPx(CAPSULE_STAGE_WINDOW_WIDTH_DP)
        val capsuleH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        val topCenter = OverlayStageGeometry.topCenterPosition(
            screenWidthPx = bounds.widthHeightFirst,
            windowWidthPx = capsuleW,
            topInsetPx = bounds.topInset,
            edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
            centerXPx = bounds.cutout.centerXPx,
        )
        val target = CapsuleWindowBounds(topCenter.xPx, topCenter.yPx, capsuleW, capsuleH)
        collapsedAnchorPos =
            OverlayCapsulePosition(target.xPx, target.yPx, OverlayDockEdge.NONE)
        persistCapsulePosition(collapsedAnchorPos!!, bounds)
        setStageMagnetic(OverlayTopCorner.CENTER, 1f)
        suckInCorner.value = OverlayTopCorner.CENTER
        suckGeneration.value++
        suckToCapsule.value = true
        capsuleExpanded.value = false
        capsuleExpandUpward.value = false
        capsuleDockEdge.value = OverlayDockEdge.NONE
        performMorphHaptic()
        var swappedToCapsule = false
        animateWindowBounds(
            target = target,
            durationMs = SuckInPolicy.SUCK_DURATION_MS.toLong(),
            onProgress = { fraction ->
                if (!swappedToCapsule && fraction >= SuckInPolicy.SUCK_END) {
                    swappedToCapsule = true
                    stageActive.value = false
                    stageEnlarged.value = false
                    VirtualDisplayController.setStageExpanded(false)
                }
            },
            onFinished = {
                if (!swappedToCapsule) {
                    stageActive.value = false
                    stageEnlarged.value = false
                    VirtualDisplayController.setStageExpanded(false)
                }
                suckToCapsule.value = false
                suckInCorner.value = null
                clearStageMagnetic()
            },
        )
        // animateWindowBounds 以当前窗口 bounds 为起点（拖动显示位置含
        // 磁吸拉拽），吸入动画与画面位置连续不跳变。
    }

    /** 吸入变胶囊中途被抓取/打断：立即落定胶囊形态，不残留吸入状态。 */
    private fun settleSuckToCapsule() {
        if (!suckToCapsule.value) return
        suckToCapsule.value = false
        suckInCorner.value = null
        stageActive.value = false
        stageEnlarged.value = false
        VirtualDisplayController.setStageExpanded(false)
        clearStageMagnetic()
    }

    private fun cancelIdleCollapse() {
        mainHandler.removeCallbacks(idleCollapseRunnable)
        mainHandler.removeCallbacks(vdIdleCollapseRunnable)
    }

    /**
     * 闲置收缩排程：非虚拟屏任务胶囊收起/展开时计时，设定秒数到变小球；
     * 虚拟屏任务不闲置收球（舞台/胶囊都不自动变小球），直接不排程。
     * 贴边耳、完成/失败、永不收缩时不排程。
     * 状态文案变化不重置计时，
     * 只有用户交互、胶囊出现、阶段变化才重置闲置时钟；设置秒数变化时以
     * [resetIdleClock] = false 按已闲置时长重算剩余时间，立即生效。
     * 设 5 秒即严格在最后一次操作后 5 秒收缩成小球。
     */
    private fun scheduleIdleCollapse(resetIdleClock: Boolean = true) {
        cancelIdleCollapse()
        val nowMs = SystemClock.uptimeMillis()
        if (resetIdleClock) lastCapsuleInteractionAtMs = nowMs
        val seconds = OverlaySettingsStore.current(serviceContext).autoCollapseSeconds
        lastKnownAutoCollapseSeconds = seconds
        if (capsuleView == null || capsuleSupplementFocusable.value) return
        if (virtualDisplayState.value.active) return
        if (capsuleDockEdge.value != OverlayDockEdge.NONE || autoCollapsedBall.value) return
        if (capsuleDismissing.value) return
        val phase = state.value.phase
        if (phase == AgentOverlayPhase.FINISHED || phase == AgentOverlayPhase.FAILED) return
        val delayMs = CapsuleTimingPolicy.idleCollapseDelayMs(
            autoCollapseSeconds = seconds,
            idleElapsedMs = nowMs - lastCapsuleInteractionAtMs,
        ) ?: return
        mainHandler.postDelayed(idleCollapseRunnable, delayMs)
    }

    private fun collapseToBall(forceVirtualDisplay: Boolean = false) {
        val wm = windowManager ?: return
        capsuleView ?: return
        val lp = capsuleParams ?: return
        if (capsuleSupplementFocusable.value || autoCollapsedBall.value) return
        // 虚拟屏任务默认不闲置收球；用户设了闲置收起时长才 force 收。
        if (virtualDisplayState.value.active && !forceVirtualDisplay) return
        if (capsuleDockEdge.value != OverlayDockEdge.NONE) return
        val phase = state.value.phase
        if (phase == AgentOverlayPhase.FINISHED || phase == AgentOverlayPhase.FAILED) return
        val bounds = screenBoundsAndInsets(wm)
        val ballW = dpToPx(CAPSULE_BALL_WINDOW_DP)
        val ballH = dpToPx(CAPSULE_BALL_WINDOW_DP)
        // 闲置超时（非虚拟屏）：胶囊收成小球并平滑回到右上角。
        val target = CapsuleCompletionPolicy.topRightBallPosition(
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            ballWidthPx = ballW,
            ballHeightPx = ballH,
            edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
        )
        val capsuleBounds = CapsuleWindowBounds(lp.x, lp.y, lp.width, lp.height)
        val ballBounds = CapsuleWindowBounds(target.xPx, target.yPx, ballW, ballH)
        collapsedAnchorPos = OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
        capsuleMorphAnchorFraction.value = 1f
        // 闲置超时：胶囊收成小球回右上角（状态机 IDLE_TIMEOUT）。
        capsuleExpanded.value = false
        stageActive.value = false
        setBallMuted(true)
        VirtualDisplayController.setStageExpanded(false)
        capsuleExpandUpward.value = false
        clearStageMagnetic()
        performMorphHaptic()
        autoCollapsedBall.value = true
        startCapsuleMorph(
            toBall = true,
            capsuleBounds = capsuleBounds,
            ballBounds = ballBounds,
            fullDurationMs = CapsuleCompletionPolicy.COMPLETION_TRAVEL_MS.toInt(),
        )
    }

    /**
     * 小球展开回胶囊。[toTopCenter] = 用户点按小球：平滑移动到顶部中心
     * （状态机 BALL + TAP_BALL）；内部展开（阶段变化等）保持锚点原地展开。
     */
    private fun expandFromBall(persistPosition: Boolean = true, toTopCenter: Boolean = false) {
        if (!autoCollapsedBall.value || completionBall.value) return
        suckInCorner.value = null
        autoCollapsedBall.value = false
        setBallMuted(false)
        val wm = windowManager ?: return
        capsuleView ?: return
        val lp = capsuleParams ?: return
        val bounds = screenBoundsAndInsets(wm)
        val fullW = dpToPx(targetFullWidthDp())
        val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        val ballW = dpToPx(CAPSULE_BALL_WINDOW_DP)
        val ballH = dpToPx(CAPSULE_BALL_WINDOW_DP)
        // 收缩动画中途反向：复用同一组端点 bounds，位置严格连续；
        // 小球已落定（可能被拖过）则以小球当前位置为锚重新推导胶囊位置。
        val reversing = capsuleMorphAnimator != null &&
            capsuleMorphCapsuleBounds != null && capsuleMorphBallBounds != null
        val capsuleBounds: CapsuleWindowBounds
        val ballBounds: CapsuleWindowBounds
        if (toTopCenter) {
            // 点按小球：胶囊落点固定顶部中心，锚点取中心，窗口中心
            // 从小球位置连续移动到顶部中心，内容交叉淡入。
            val topCenter = OverlayStageGeometry.topCenterPosition(
                screenWidthPx = bounds.widthHeightFirst,
                windowWidthPx = fullW,
                topInsetPx = bounds.topInset,
                edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                centerXPx = bounds.cutout.centerXPx,
            )
            capsuleBounds = CapsuleWindowBounds(topCenter.xPx, topCenter.yPx, fullW, collapsedH)
            ballBounds = CapsuleWindowBounds(lp.x, lp.y, ballW, ballH)
            capsuleMorphAnchorFraction.value = 0.5f
            // 中途反向时 morph 进度不在 0/1：以当前窗口反解小球端点，
            // 使当前进度处插值等于当前窗口，改道顶部中心不跳变。
            if (reversing && capsuleMorphFraction > 0.001f && capsuleMorphFraction < 0.999f) {
                val fraction = capsuleMorphFraction
                val origin = CapsuleWindowBounds(
                    xPx = CapsuleCompletionPolicy.morphOriginPx(lp.x, capsuleBounds.xPx, 1f - fraction),
                    yPx = CapsuleCompletionPolicy.morphOriginPx(lp.y, capsuleBounds.yPx, 1f - fraction),
                    widthPx = CapsuleCompletionPolicy.morphOriginPx(lp.width, capsuleBounds.widthPx, 1f - fraction),
                    heightPx = CapsuleCompletionPolicy.morphOriginPx(lp.height, capsuleBounds.heightPx, 1f - fraction),
                )
                collapsedAnchorPos = OverlayCapsulePosition(
                    capsuleBounds.xPx, capsuleBounds.yPx, OverlayDockEdge.NONE,
                )
                if (persistPosition) persistCapsulePosition(collapsedAnchorPos!!, bounds)
                scheduleIdleCollapse()
                performMorphHaptic()
                startCapsuleMorph(
                    toBall = false,
                    capsuleBounds = capsuleBounds,
                    ballBounds = origin,
                    fullDurationMs = CAPSULE_BALL_TO_TOP_CENTER_MS,
                )
                return
            }
        } else if (reversing && capsuleMorphCapsuleBounds!!.widthPx == fullW) {
            capsuleBounds = capsuleMorphCapsuleBounds!!
            ballBounds = capsuleMorphBallBounds!!
        } else if (reversing) {
            // 反向途中虚拟屏开关改变了胶囊窗口宽：以小球端点与原锚点重算胶囊端点。
            ballBounds = capsuleMorphBallBounds!!
            val anchorX = (ballBounds.xPx +
                capsuleMorphAnchorFraction.value * (ballW - fullW)).roundToInt()
                .coerceIn(0, (bounds.widthHeightFirst - fullW).coerceAtLeast(0))
            val anchorY = CapsuleMorphPolicy.targetY(
                yPx = ballBounds.yPx,
                fromHeightPx = ballH,
                toHeightPx = collapsedH,
                minYPx = bounds.topInset,
                maxYPx = (bounds.widthHeightSecond - bounds.bottomInset - collapsedH)
                    .coerceAtLeast(bounds.topInset),
            )
            capsuleBounds = CapsuleWindowBounds(anchorX, anchorY, fullW, collapsedH)
        } else {
            // 以小球行程分数为锚展开：贴左/贴右时贴边侧不动，居中时中心不动。
            val anchorX = CapsuleMorphPolicy.targetX(lp.x, bounds.widthHeightFirst, ballW, fullW)
            val anchorY = CapsuleMorphPolicy.targetY(
                yPx = lp.y,
                fromHeightPx = ballH,
                toHeightPx = collapsedH,
                minYPx = bounds.topInset,
                maxYPx = (bounds.widthHeightSecond - bounds.bottomInset - collapsedH)
                    .coerceAtLeast(bounds.topInset),
            )
            capsuleBounds = CapsuleWindowBounds(anchorX, anchorY, fullW, collapsedH)
            ballBounds = CapsuleWindowBounds(lp.x, lp.y, ballW, ballH)
            capsuleMorphAnchorFraction.value = CapsuleMorphPolicy.anchorFraction(
                xPx = lp.x,
                screenWidthPx = bounds.widthHeightFirst,
                windowWidthPx = ballW,
            )
        }
        collapsedAnchorPos = OverlayCapsulePosition(
            capsuleBounds.xPx,
            capsuleBounds.yPx,
            OverlayDockEdge.NONE,
        )
        if (persistPosition) persistCapsulePosition(collapsedAnchorPos!!, bounds)
        scheduleIdleCollapse()
        if (toTopCenter) performMorphHaptic()
        startCapsuleMorph(
            toBall = false,
            capsuleBounds = capsuleBounds,
            ballBounds = ballBounds,
            fullDurationMs = if (toTopCenter) {
                CAPSULE_BALL_TO_TOP_CENTER_MS
            } else {
                CapsuleMorphPolicy.MORPH_DURATION_MS
            },
        )
    }

    /**
     * 驱动窗口 bounds 在胶囊档与小球档之间 morph。只改窗口 x/y/宽/高，
     * 内容的尺寸/圆角/alpha 过渡由胶囊内同一进度驱动（同为形变档 560ms
     * FastOutSlowIn 缓出，见 CapsuleMorphPolicy.MORPH_DURATION_MS）。
     * 中途反向按剩余距离等比缩短时长，与内容动画同步结束。
     */
    private fun startCapsuleMorph(
        toBall: Boolean,
        capsuleBounds: CapsuleWindowBounds,
        ballBounds: CapsuleWindowBounds,
        fullDurationMs: Int = CapsuleMorphPolicy.MORPH_DURATION_MS,
    ) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        settleAnimator?.cancel()
        settleAnimator = null
        capsuleMorphAnimator?.cancel()
        capsuleMorphAnimator = null
        cancelWindowBoundsAnimator()
        capsuleMorphCapsuleBounds = capsuleBounds
        capsuleMorphBallBounds = ballBounds
        capsuleMorphFullDurationMs.value = fullDurationMs
        val targetFraction = if (toBall) 1f else 0f
        if (kotlin.math.abs(targetFraction - capsuleMorphFraction) < 0.001f) {
            capsuleMorphFraction = targetFraction
            applyCapsuleMorphBounds(wm, capsule, lp, capsuleBounds, ballBounds, targetFraction)
            if (toBall) settleBallMorphEnd()
            return
        }
        val animator = ValueAnimator.ofFloat(capsuleMorphFraction, targetFraction).apply {
            duration = CapsuleMorphPolicy.scaledDurationMs(
                fullDurationMs = fullDurationMs,
                fromProgress = capsuleMorphFraction,
                toProgress = targetFraction,
            )
            // 与 MotionTokens.Easing（FastOutSlowIn）同一条三次贝塞尔缓出曲线。
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { anim ->
                val fraction = anim.animatedValue as Float
                capsuleMorphFraction = fraction
                applyCapsuleMorphBounds(wm, capsule, lp, capsuleBounds, ballBounds, fraction)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (capsuleMorphAnimator === animation) capsuleMorphAnimator = null
                    if (!cancelled) {
                        capsuleMorphFraction = targetFraction
                        applyCapsuleMorphBounds(
                            wm, capsule, lp, capsuleBounds, ballBounds, targetFraction,
                        )
                        if (toBall) settleBallMorphEnd()
                    }
                }
            })
        }
        capsuleMorphAnimator = animator
        animator.start()
    }

    private fun applyCapsuleMorphBounds(
        wm: WindowManager,
        capsule: ComposeView,
        lp: WindowManager.LayoutParams,
        capsuleBounds: CapsuleWindowBounds,
        ballBounds: CapsuleWindowBounds,
        fraction: Float,
    ) {
        fun lerp(from: Int, to: Int): Int =
            (from + (to - from) * fraction).roundToInt()
        val nextX = lerp(capsuleBounds.xPx, ballBounds.xPx)
        val nextY = lerp(capsuleBounds.yPx, ballBounds.yPx)
        val nextW = lerp(capsuleBounds.widthPx, ballBounds.widthPx)
        val nextH = lerp(capsuleBounds.heightPx, ballBounds.heightPx)
        if (lp.x == nextX && lp.y == nextY && lp.width == nextW && lp.height == nextH) {
            return
        }
        lp.x = nextX
        lp.y = nextY
        lp.width = nextW
        lp.height = nextH
        runCatching { wm.updateViewLayout(capsule, lp) }
    }

    /**
     * 立即落定到当前逻辑形态的端点 bounds（拖动/展开控制区前调用），
     * 避免 morph 中途的中间尺寸被后续逻辑当作基准。
     */
    private fun finishCapsuleMorph() {
        val animator = capsuleMorphAnimator ?: return
        capsuleMorphAnimator = null
        animator.cancel()
        capsuleMorphSnapGeneration.value++
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        val capsuleBounds = capsuleMorphCapsuleBounds ?: return
        val ballBounds = capsuleMorphBallBounds ?: return
        capsuleMorphFraction = if (autoCollapsedBall.value) 1f else 0f
        applyCapsuleMorphBounds(
            wm, capsule, lp, capsuleBounds, ballBounds, capsuleMorphFraction,
        )
        if (autoCollapsedBall.value) settleBallMorphEnd()
    }

    /** morph 落定到小球：收起展开/舞台标记，窗口已是小球尺寸不回跳。 */
    private fun settleBallMorphEnd() {
        if (capsuleExpanded.value) capsuleExpanded.value = false
        stageActive.value = false
        suckInCorner.value = null
        capsuleExpandUpward.value = false
        VirtualDisplayController.setStageExpanded(false)
        clearStageMagnetic()
    }

    /** 取消 morph 并把进度复位到胶囊态（窗口移除/复位位置时调用）。 */
    private fun cancelCapsuleMorph() {
        capsuleMorphAnimator?.cancel()
        capsuleMorphAnimator = null
        capsuleMorphSnapGeneration.value++
        capsuleMorphFraction = 0f
        capsuleMorphCapsuleBounds = null
        capsuleMorphBallBounds = null
        capsuleMorphFullDurationMs.value = CapsuleMorphPolicy.MORPH_DURATION_MS
    }

    private data class CapsuleWindowBounds(
        val xPx: Int,
        val yPx: Int,
        val widthPx: Int,
        val heightPx: Int,
    )

    fun updateVirtualDisplay(snapshot: VirtualDisplaySnapshot): Boolean {
        val wasActive = virtualDisplayState.value.active
        val wasStage = isStageForm()
        virtualDisplayState.value = snapshot
        // 接管标记被外部清除（虚拟屏释放/破壁移交）而 Agent 还被接管
        // 入口暂停着：立即恢复，不让 Agent 无限期挂起。自己的交还先
        // 清 takeoverPausedAgent，不会走到这里重复恢复。
        if (takeoverPausedAgent && !snapshot.userControlling) {
            endStageTakeover(resumeAgent = true)
        }
        if (wasActive == snapshot.active) return false
        if (snapshot.active) {
            // 虚拟屏任务初始就是虚拟屏形态（状态机 initialForm），不先出
            // 胶囊：无论当前是胶囊、展开控制行还是小球，都直接进舞台
            // （补充输入面板打开时不打断，关闭后回胶囊控制行）。
            if (!capsuleSupplementFocusable.value && !completionBall.value) {
                if (autoCollapsedBall.value) {
                    enterStageFromBall(resetScaleToInitial = true, snapInitial = true)
                } else if (capsuleView != null) {
                    enterStageFromCapsule(resetScaleToInitial = true, snapInitial = true)
                } else {
                    // 窗口尚未挂载：先记舞台标记，showAmbient 按初始形态落位。
                    stageActive.value = true
                    capsuleExpanded.value = false
                    stageEnlarged.value = false
                    stageScale.value = OverlayStageGeometry.minScale(screenWidthDp())
                    VirtualDisplayController.setStageExpanded(true)
                }
            }
        } else {
            VirtualDisplayController.setStageExpanded(false)
            clearStageMagnetic()
            suckInCorner.value = null
            suckToCapsule.value = false
            if (wasStage) {
                // 虚拟屏结束：舞台 morph 回收起胶囊（非虚拟屏初始形态），
                // 之后按设定秒数闲置变小球。
                stageActive.value = false
                stageEnlarged.value = false
                capsuleExpanded.value = false
                val wm = windowManager
                val lp = capsuleParams
                if (wm != null && lp != null && capsuleView != null) {
                    val bounds = screenBoundsAndInsets(wm)
                    val widthPx = dpToPx(CAPSULE_WINDOW_WIDTH_DP)
                    val heightPx = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
                    val target = CapsuleWindowBounds(
                        xPx = lp.x.coerceIn(
                            0, (bounds.widthHeightFirst - widthPx).coerceAtLeast(0),
                        ),
                        yPx = lp.y.coerceIn(
                            bounds.topInset,
                            (bounds.widthHeightSecond - bounds.bottomInset - heightPx)
                                .coerceAtLeast(bounds.topInset),
                        ),
                        widthPx = widthPx,
                        heightPx = heightPx,
                    )
                    collapsedAnchorPos =
                        OverlayCapsulePosition(target.xPx, target.yPx, OverlayDockEdge.NONE)
                    performMorphHaptic()
                    animateWindowBounds(target)
                } else {
                    updateCapsuleWindowBounds()
                }
            } else if (!autoCollapsedBall.value) {
                updateCapsuleWindowBounds()
            }
            // 小球形态下虚拟屏结束：保持小球，不展开。
        }
        scheduleIdleCollapse()
        return true
    }

    /** 以当前 stageScale 在指定左上角位置的舞台窗口 bounds（窗口即画面）。 */
    private fun stageBoundsAt(position: OverlayCapsulePosition): CapsuleWindowBounds =
        CapsuleWindowBounds(
            xPx = position.xPx,
            yPx = position.yPx,
            widthPx = dpToPx(stageWindowWidthDp()),
            heightPx = dpToPx(stageWindowHeightDp()),
        )

    /** 舞台窗口 bounds 钳位到安全区（不超屏）：位置钳制、尺寸不变。 */
    private fun clampStageBounds(
        bounds: ScreenBoundsInfo,
        xPx: Int,
        yPx: Int,
    ): CapsuleWindowBounds {
        val widthPx = dpToPx(stageWindowWidthDp())
        val heightPx = dpToPx(stageWindowHeightDp())
        return CapsuleWindowBounds(
            xPx = xPx.coerceIn(0, (bounds.widthHeightFirst - widthPx).coerceAtLeast(0)),
            yPx = yPx.coerceIn(
                bounds.topInset,
                (bounds.widthHeightSecond - bounds.bottomInset - heightPx)
                    .coerceAtLeast(bounds.topInset),
            ),
            widthPx = widthPx,
            heightPx = heightPx,
        )
    }

    /**
     * 初始进舞台 snap 落位：取消全部窗口/morph 动画，窗口 bounds
     * 瞬时落到舞台目标，胶囊层凭 [stageSnapGeneration] 同步落定
     * 形变值。虚拟屏激活初始专用——直接是虚拟屏，不先闪胶囊再
     * morph 变舞台；用户拖动进舞台仍走 560ms morph。
     */
    private fun snapToStageBounds(target: CapsuleWindowBounds) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        settleAnimator?.cancel()
        settleAnimator = null
        cancelWindowBoundsAnimator()
        stageSizeAnimator?.cancel()
        stageSizeAnimator = null
        cancelCapsuleMorph()
        stageSnapGeneration.value++
        lp.x = target.xPx
        lp.y = target.yPx
        lp.width = target.widthPx
        lp.height = target.heightPx
        runCatching { wm.updateViewLayout(capsule, lp) }
    }

    /**
     * 从胶囊进入舞台（虚拟屏激活初始 / 胶囊拖离角落松手）：窗口 bounds
     * morph 到舞台尺寸，表面/表头交叉淡出、画面铺满。[target] 为 null 时
     * 落左上角初始位；拖离角落时传松手位置（已钳位）。
     * [snapInitial] = 虚拟屏激活初始：直接 snap 成舞台，无胶囊过渡。
     */
    private fun enterStageFromCapsule(
        resetScaleToInitial: Boolean,
        target: CapsuleWindowBounds? = null,
        snapInitial: Boolean = false,
    ) {
        val wm = windowManager ?: return
        capsuleParams ?: return
        if (resetScaleToInitial) {
            stageScale.value = OverlayStageGeometry.minScale(screenWidthDp())
            stageEnlarged.value = false
            capsulePositionPrefs().edit()
                .putFloat(CAPSULE_STAGE_SCALE_KEY, stageScale.value).apply()
        }
        stageActive.value = true
        capsuleExpanded.value = false
        capsuleExpandUpward.value = false
        capsuleDockEdge.value = OverlayDockEdge.NONE
        VirtualDisplayController.setStageExpanded(true)
        val bounds = screenBoundsAndInsets(wm)
        val stageTarget = target ?: stageBoundsAt(
            OverlayStageGeometry.topLeftStagePosition(
                bounds.topInset, dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
            ),
        )
        collapsedAnchorPos =
            OverlayCapsulePosition(stageTarget.xPx, stageTarget.yPx, OverlayDockEdge.NONE)
        if (snapInitial) {
            snapToStageBounds(stageTarget)
        } else {
            performMorphHaptic()
            animateWindowBounds(stageTarget)
        }
        cancelIdleCollapse()
    }

    /**
     * 从小球进入舞台（虚拟屏激活初始 / 小球拖离角落松手）：复用胶囊↔
     * 小球 morph 通道，目标层是舞台画面，窗口从小球 morph 到舞台尺寸。
     * [target] 为 null 时落左上角初始位；拖离角落时传松手位置（已钳位）。
     * [snapInitial] = 虚拟屏激活初始：直接 snap 成舞台，不经小球/胶囊过渡。
     */
    private fun enterStageFromBall(
        resetScaleToInitial: Boolean,
        target: CapsuleWindowBounds? = null,
        snapInitial: Boolean = false,
    ) {
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        if (!autoCollapsedBall.value) return
        setBallMuted(false)
        if (resetScaleToInitial) {
            stageScale.value = OverlayStageGeometry.minScale(screenWidthDp())
            stageEnlarged.value = false
            capsulePositionPrefs().edit()
                .putFloat(CAPSULE_STAGE_SCALE_KEY, stageScale.value).apply()
        }
        suckInCorner.value = null
        stageActive.value = true
        capsuleExpanded.value = false
        capsuleExpandUpward.value = false
        capsuleDockEdge.value = OverlayDockEdge.NONE
        VirtualDisplayController.setStageExpanded(true)
        val bounds = screenBoundsAndInsets(wm)
        val stageTarget = target ?: stageBoundsAt(
            OverlayStageGeometry.topLeftStagePosition(
                bounds.topInset, dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
            ),
        )
        collapsedAnchorPos =
            OverlayCapsulePosition(stageTarget.xPx, stageTarget.yPx, OverlayDockEdge.NONE)
        val ballW = dpToPx(CAPSULE_BALL_WINDOW_DP)
        val ballH = dpToPx(CAPSULE_BALL_WINDOW_DP)
        capsuleMorphAnchorFraction.value = CapsuleMorphPolicy.anchorFraction(
            xPx = lp.x,
            screenWidthPx = bounds.widthHeightFirst,
            windowWidthPx = ballW,
        )
        autoCollapsedBall.value = false
        if (snapInitial) {
            snapToStageBounds(stageTarget)
        } else {
            performMorphHaptic()
            startCapsuleMorph(
                toBall = false,
                capsuleBounds = stageTarget,
                ballBounds = CapsuleWindowBounds(lp.x, lp.y, ballW, ballH),
            )
        }
        cancelIdleCollapse()
    }

    fun resetExpansion() {
        capsuleExpanded.value = false
    }

    fun setKeepScreenOn(enabled: Boolean) {
        capsuleView?.keepScreenOn = enabled
    }

    fun showAmbient() {
        // 进垃圾桶已关屏：任务继续跑但不显示舞台/胶囊，新任务绑定才恢复。
        if (trashHidden) return
        if (capsuleView != null) return
        // TYPE_ACCESSIBILITY_OVERLAY 免 SYSTEM_ALERT_WINDOW 权限；仅回退态（无障碍未启用）才需检查
        if (AgentAccessibilityService.current() == null && !Settings.canDrawOverlays(serviceContext)) return
        val wm = overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        // 先解析挖孔锚点，粒子层/胶囊落点首帧即对齐挖孔。
        screenBoundsAndInsets(wm)

        // ── 氛围光窗口：全屏触摸穿透，彩虹光圈（后台虚拟屏运行时隐藏流光，仅承载全屏破壁动画） ─
        val glow = createOverlayComposeView {
            val overlaySettings by OverlaySettingsStore.settings.collectAsState()
            Box(modifier = Modifier.fillMaxSize()) {
                if (overlaySettings.edgeGlow) {
                    AgentOverlayGlow(
                        state = state.value,
                        corners = screenCornerRadii(),
                        virtualDisplay = virtualDisplayState.value,
                    )
                }
                // 磁吸黑洞粒子：全屏触摸穿透窗口承载，左右角以屏幕角
                // 为中心，顶部中心以**前置摄像头挖孔中心**为漩涡中心
                // （系统 DisplayCutout 实际矩形，读不到顶部中心估算），
                // 不被舞台窗口裁剪；只在紧贴磁吸激活时绘制，离开即停。
                // 吸入形变期间降帧减量。与边缘光开关无关。
                MagneticCornerParticles(
                    corner = stageMagneticCorner.value,
                    strength = stageMagneticStrength.value,
                    cutoutCenterXPx = cutoutAnchor.value?.centerXPx,
                    cutoutCenterYPx = cutoutAnchor.value?.centerYPx,
                    cutoutDiameterPx = cutoutAnchor.value?.diameterPx ?: 0,
                    reducedMotion = suckInCorner.value != null,
                )
            }
        }
        val glowLp = glowLayoutParams()
        runCatching { wm.addView(glow, glowLp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_glow_add_view_failed") {
                "Agent runtime glow addView failed: type=${throwable.safeLogType()}"
            }
        }
        glowView = glow
        glowParams = glowLp

        loadStageScale()
        // 初始形态（状态机 initialForm）：虚拟屏任务直接舞台（左上角
        // 初始尺寸），非虚拟屏任务胶囊默认落在屏幕顶部中心（1.2.5：
        // 每次任务初始胶囊顶部中心，不再沿用上次拖动/停靠保存位置；
        // 任务中仍可拖动，闲置按设定秒数缩成小球等形态规则不变）。
        val initialStage = OverlayFormStateMachine.initialForm(
            virtualDisplayState.value.active,
        ) == OverlayForm.STAGE
        val initialPos = if (initialStage) {
            stageScale.value = OverlayStageGeometry.minScale(screenWidthDp())
            stageEnlarged.value = false
            val bounds = screenBoundsAndInsets(wm)
            OverlayStageGeometry.topLeftStagePosition(
                bounds.topInset, dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
            )
        } else {
            val bounds = screenBoundsAndInsets(wm)
            OverlayStageGeometry.topCenterPosition(
                screenWidthPx = bounds.widthHeightFirst,
                windowWidthPx = dpToPx(CAPSULE_WINDOW_WIDTH_DP),
                topInsetPx = bounds.topInset,
                edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                centerXPx = bounds.cutout.centerXPx,
            )
        }
        collapsedAnchorPos = initialPos
        capsuleDockEdge.value = initialPos.dockEdge
        capsuleExpandUpward.value = false
        cancelCapsuleMorph()
        autoCollapsedBall.value = false
        completionBall.value = false
        capsuleDismissing.value = false
        stageActive.value = initialStage
        capsuleExpanded.value = false
        suckInCorner.value = null
        suckToCapsule.value = false
        VirtualDisplayController.setStageExpanded(initialStage)

        // ── 状态胶囊窗口：支持自由拖动、贴左右边缘半隐停靠与自适应上下展开 ──────────────
        val capsule = createOverlayComposeView {
            val controlRunId = currentDisplayedRun()?.runId
            val overlaySettings by OverlaySettingsStore.settings.collectAsState()
            AgentOverlayCapsule(
                state = state.value,
                expanded = capsuleExpanded.value,
                yielded = capsuleYielded.value,
                onToggleExpanded = ::toggleCapsule,
                onCollapsedSettled = ::onCapsuleCollapsedSettled,
                onPause = {
                    // 手动暂停：结束接管但保持暂停，不走交还恢复。
                    endStageTakeover(resumeAgent = false)
                    onPause(controlRunId)
                },
                onResume = {
                    endStageTakeover(resumeAgent = true)
                    onResume()
                },
                onStop = { onStop(controlRunId) },
                onReturnToConversation = ::returnToConversationFromCapsule,
                onSupplementModeChange = ::setCapsuleInputMode,
                onSupplement = { onSupplement(controlRunId, it) },
                virtualDisplay = virtualDisplayState.value,
                stageActive = stageActive.value,
                foregroundPackageName = foregroundPackageName.value,
                idleOpacity = if (completionBall.value) 1f else overlaySettings.idleOpacity,
                onTapStageShrinkToMin = ::shrinkStageToMin,
                onToggleStageMute = {
                    // 双击舞台静音/恢复（状态机 DOUBLE_TAP_STAGE，形态不变）。
                    VirtualDisplayController.toggleUserMute(serviceContext)
                    performMorphHaptic()
                },
                onTakeoverChange = ::setStageTakeover,
                onUserTap = { normalizedX, normalizedY ->
                    VirtualDisplayController.dispatchUserTapOnCanvas(
                        normalizedX, normalizedY,
                    )
                },
                onUserSwipe = { startX, startY, endX, endY, durationMs ->
                    VirtualDisplayController.dispatchUserSwipeOnCanvas(
                        startX, startY, endX, endY, durationMs,
                    )
                },
                dockEdge = capsuleDockEdge.value,
                taskStartedAtEpochMs = taskStartedAtEpochMs.value,
                taskFinishedAtEpochMs = taskFinishedAtEpochMs.value,
                autoCollapsedBall = autoCollapsedBall.value,
                morphAnchorFraction = capsuleMorphAnchorFraction.value,
                morphFullDurationMs = capsuleMorphFullDurationMs.value,
                morphSnapGeneration = capsuleMorphSnapGeneration.value,
                collapsedWindowWidthDp = if (virtualDisplayState.value.active) {
                    CAPSULE_STAGE_WINDOW_WIDTH_DP
                } else {
                    CAPSULE_WINDOW_WIDTH_DP
                },
                dismissing = capsuleDismissing.value,
                expandUpward = capsuleExpandUpward.value,
                onDragStart = ::onCapsuleDragStart,
                onDragTotal = ::onCapsuleDragTotal,
                onDragEnd = ::onCapsuleDragEnd,
                onStageDragCancel = ::onStageDragCancel,
                onUndock = {
                    // 状态机 TAP_BALL：完成小球点按直接回对话（不被变胶囊抢走）；
                    // 虚拟屏小球单击直接变虚拟屏（舞台在小球位置展开）；
                    // 普通任务小球单击变胶囊并平滑移动到顶部中心；贴边耳点按展开。
                    val transition = OverlayFormStateMachine.transition(
                        form = currentForm(),
                        event = OverlayFormEvent.TAP_BALL,
                        virtualDisplayActive = virtualDisplayState.value.active,
                    )
                    when (transition.effect) {
                        OverlayFormEffect.RETURN_TO_CONVERSATION -> onCompletionBallTap()
                        OverlayFormEffect.ENTER_STAGE -> {
                            onCapsuleInteraction?.invoke()
                            val wm = windowManager
                            val lp = capsuleParams
                            if (wm != null && lp != null) {
                                enterStageFromBall(
                                    resetScaleToInitial = false,
                                    target = clampStageBounds(
                                        screenBoundsAndInsets(wm), lp.x, lp.y,
                                    ),
                                )
                            }
                        }
                        OverlayFormEffect.MOVE_TOP_CENTER -> {
                            onCapsuleInteraction?.invoke()
                            expandFromBall(persistPosition = false, toTopCenter = true)
                        }
                        else -> {
                            onCapsuleInteraction?.invoke()
                            if (autoCollapsedBall.value) {
                                expandFromBall(persistPosition = false, toTopCenter = true)
                            } else {
                                undockCapsule()
                            }
                        }
                    }
                },
                onResetPosition = ::resetCapsulePosition,
                stageScale = stageScale.value,
                onStageScaleChange = ::onStageScaleChange,
                magneticCorner = stageMagneticCorner.value,
                magneticStrength = stageMagneticStrength.value,
                suckInCorner = suckInCorner.value,
                suckToCapsule = suckToCapsule.value,
                suckGeneration = suckGeneration.value,
                stageSnapGeneration = stageSnapGeneration.value,
            )
        }
        val capsuleLp = capsuleLayoutParams(initialPos)
        capsule.keepScreenOn = isKeepScreenOn()
        val capsuleAdded = runCatching { wm.addView(capsule, capsuleLp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_capsule_add_view_failed") {
                "Agent runtime capsule addView failed: type=${throwable.safeLogType()}"
            }
        }.isSuccess
        if (!capsuleAdded) {
            // 胶囊挂载失败时一并撤下氛围光，避免下次 showAmbient 重复叠加光圈窗口泄漏。
            glowView?.let { view -> runCatching { wm.removeView(view) } }
            glowView = null
            glowParams = null
            return
        }
        capsuleView = capsule
        capsuleParams = capsuleLp
        scheduleIdleCollapse()
        scheduleVdIdleCollapse()
    }

    fun showResultCard(): Boolean {
        if (windowManager == null && (AgentAccessibilityService.current() != null || Settings.canDrawOverlays(serviceContext))) {
            windowManager = overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        }
        val wm = windowManager ?: return false
        if (resultCardView != null) return true
        val card = createOverlayComposeView {
            val resultRun = currentDisplayedRun()
            AgentResultCard(
                state = state.value,
                onClose = { onDismissResult(resultRun) },
                onOpenEta = { onOpenEtaFromResult(resultRun) },
                hasVirtualDisplayApp = virtualDisplayState.value.active &&
                    virtualDisplayState.value.packageName.isNotBlank(),
                onOpenVirtualApp = {
                    thread(name = "eta-vd-result-handoff", isDaemon = true) {
                        val moved = VirtualDisplayController.handoffToMainDisplay(serviceContext)
                        // 移交失败保留结果卡供重试，虚拟屏会话也已由控制器保留。
                        if (moved) mainHandler.post { onDismissResult(resultRun) }
                    }
                },
            )
        }
        val lp = resultCardLayoutParams()
        val cardAdded = runCatching { wm.addView(card, lp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_result_card_add_view_failed") {
                "Agent runtime result card addView failed: type=${throwable.safeLogType()}"
            }
        }.isSuccess
        if (!cardAdded) return false
        resultCardView = card
        resultCardParams = lp
        registerResultCardBack(card)
        card.requestFocus()
        return true
    }

    fun setCapsuleInputMode(focusable: Boolean) {
        val wasFocusable = capsuleSupplementFocusable.value
        capsuleSupplementFocusable.value = focusable
        if (focusable) cancelIdleCollapse() else scheduleIdleCollapse()
        // 补充面板是胶囊子态（舞台无按键、无补充入口）：进面板移到顶部
        // 中心展开输入，关闭后回胶囊控制行尺寸。虚拟屏激活时胶囊宽为
        // 舞台胶囊宽，面板同宽 morph 不跳变。
        val supplementMorph = wasFocusable != focusable && capsuleExpanded.value &&
            !stageActive.value && !autoCollapsedBall.value &&
            !completionBall.value && capsuleView != null
        if (supplementMorph) {
            val wm = windowManager
            val lp = capsuleParams
            if (wm != null && lp != null) {
                val bounds = screenBoundsAndInsets(wm)
                clearStageMagnetic()
                performMorphHaptic()
                val panelW = dpToPx(targetFullWidthDp())
                if (focusable) {
                    val panelH = dpToPx(CAPSULE_SUPPLEMENT_HEIGHT_DP)
                    val topCenter = OverlayStageGeometry.topCenterPosition(
                        screenWidthPx = bounds.widthHeightFirst,
                        windowWidthPx = panelW,
                        topInsetPx = bounds.topInset,
                        edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                        centerXPx = bounds.cutout.centerXPx,
                    )
                    animateWindowBounds(
                        CapsuleWindowBounds(topCenter.xPx, topCenter.yPx, panelW, panelH),
                    )
                } else {
                    val controlsH = dpToPx(CAPSULE_CONTROLS_HEIGHT_DP)
                    animateWindowBounds(
                        CapsuleWindowBounds(
                            xPx = lp.x.coerceIn(
                                0, (bounds.widthHeightFirst - panelW).coerceAtLeast(0),
                            ),
                            yPx = lp.y.coerceIn(
                                bounds.topInset,
                                (bounds.widthHeightSecond - bounds.bottomInset - controlsH)
                                    .coerceAtLeast(bounds.topInset),
                            ),
                            widthPx = panelW,
                            heightPx = controlsH,
                        ),
                    )
                }
            } else if (capsuleExpanded.value) {
                updateCapsuleWindowBounds(expanding = true)
            }
        } else if (capsuleExpanded.value && !stageActive.value) {
            updateCapsuleWindowBounds(expanding = true)
        }
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        val nextFlags = if (focusable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (lp.flags == nextFlags) return
        lp.flags = nextFlags
        runCatching { wm.updateViewLayout(capsule, lp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_capsule_focus_update_failed") {
                "Agent runtime capsule focus update failed: type=${throwable.safeLogType()}"
            }
        }
    }

    /** 会话结束保留期：舞台保持/恢复可见，不收小球不拆窗。 */
    fun showRetainedStage() {
        if (!virtualDisplayState.value.active) return
        trashHidden = false
        cancelIdleCollapse()
        completionBall.value = false
        capsuleDismissing.value = false
        when {
            capsuleView == null -> showAmbient()
            stageActive.value -> Unit
            autoCollapsedBall.value -> enterStageFromBall(resetScaleToInitial = false)
            else -> enterStageFromCapsule(resetScaleToInitial = false)
        }
    }

    fun removeAmbientWindows() {
        settleAnimator?.cancel()
        settleAnimator = null
        cancelWindowBoundsAnimator()
        stageSizeAnimator?.cancel()
        clearStageMagnetic()
        cancelCapsuleMorph()
        cancelIdleCollapse()
        mainHandler.removeCallbacks(restoreCapsule)
        capsuleYielded.value = false
        capsuleExpandUpward.value = false
        autoCollapsedBall.value = false
        completionBall.value = false
        capsuleDismissing.value = false
        stageActive.value = false
        stageEnlarged.value = false
        suckInCorner.value = null
        capsuleExpanded.value = false
        hideTrashBin()
        capsuleView?.keepScreenOn = false
        capsuleView?.let { view -> runCatching { windowManager?.removeView(view) } }
        glowView?.let { view -> runCatching { windowManager?.removeView(view) } }
        capsuleView = null
        glowView = null
        capsuleParams = null
        glowParams = null
    }

    fun removeAllWindows() {
        settleAnimator?.cancel()
        settleAnimator = null
        cancelWindowBoundsAnimator()
        stageSizeAnimator?.cancel()
        clearStageMagnetic()
        cancelCapsuleMorph()
        cancelIdleCollapse()
        mainHandler.removeCallbacks(restoreCapsule)
        capsuleYielded.value = false
        capsuleExpandUpward.value = false
        autoCollapsedBall.value = false
        completionBall.value = false
        capsuleDismissing.value = false
        stageActive.value = false
        stageEnlarged.value = false
        suckInCorner.value = null
        capsuleExpanded.value = false
        hideTrashBin()
        trashHidden = false
        capsuleView?.keepScreenOn = false
        unregisterResultCardBack()
        resultCardView?.let { view -> runCatching { windowManager?.removeView(view) } }
        capsuleView?.let { view -> runCatching { windowManager?.removeView(view) } }
        glowView?.let { view -> runCatching { windowManager?.removeView(view) } }
        resultCardView = null
        capsuleView = null
        glowView = null
        resultCardParams = null
        capsuleParams = null
        glowParams = null
        windowManager = null
    }

    /**
     * 让路时同步切换触摸穿透：标志位立刻生效保证手势不被截走，视觉过渡交给胶囊内的动画。
     * 恢复时先淡入再收回触摸，两者顺序无关紧要，因为恢复发生在手势结束之后。
     */
    private fun setCapsuleYielded(yielded: Boolean) {
        if (!yielded) mainHandler.removeCallbacks(restoreCapsule)
        capsuleYielded.value = yielded
        setCapsuleTouchable(!yielded)
    }

    private fun setCapsuleTouchable(touchable: Boolean) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        val nextFlags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (lp.flags == nextFlags) return
        lp.flags = nextFlags
        runCatching { wm.updateViewLayout(capsule, lp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_capsule_clearance_failed") {
                "Agent runtime capsule clearance update failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun toggleCapsule() {
        // 完成收球 morph 期间胶囊层残余触摸不展开、不触发收尾。
        if (completionBall.value) return
        // 舞台形态表头不存在；防御性忽略，不把舞台误收成胶囊。
        if (stageActive.value) return
        onCapsuleInteraction?.invoke()
        cancelIdleCollapse()
        // morph 中途点按：收缩途中点按是取消收缩回胶囊；展开途中点按先落定再展开控制区。
        if (capsuleMorphAnimator != null && autoCollapsedBall.value) {
            // 收缩途中点按取消收缩，同样回顶部中心胶囊。
            expandFromBall(persistPosition = false, toTopCenter = true)
            return
        }
        finishCapsuleMorph()
        settleAnimator?.cancel()
        settleAnimator = null
        cancelWindowBoundsAnimator()
        if (capsuleDockEdge.value != OverlayDockEdge.NONE) {
            undockCapsule(animate = false)
        }
        // 状态机 CAPSULE + TAP_CAPSULE → TOGGLE_CONTROLS：胶囊点按只
        // 展开/收起控制按键行（虚拟屏/非虚拟屏一致）；进舞台靠任务初始
        // 或把小球/胶囊拖离左右上角区域。
        val tapTransition = OverlayFormStateMachine.transition(
            form = currentForm(),
            event = OverlayFormEvent.TAP_CAPSULE,
            virtualDisplayActive = virtualDisplayState.value.active,
        )
        if (tapTransition.effect != OverlayFormEffect.TOGGLE_CONTROLS) return
        val expand = !capsuleExpanded.value
        VirtualDisplayController.setStageExpanded(false)
        // 先把窗口扩到展开档再开始动画；收起由胶囊在动画结束后回调 onCollapsedSettled 缩窗。
        if (expand) {
            val wm = windowManager
            val lp = capsuleParams
            if (wm != null && lp != null) {
                val anchor = collapsedAnchorPos ?: OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
                collapsedAnchorPos = anchor
                val bounds = screenBoundsAndInsets(wm)
                val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
                val expandedH = dpToPx(targetExpandedHeightDp())
                val expandedW = dpToPx(targetFullWidthDp())
                val upward = OverlayCapsuleLayoutPolicy.shouldExpandUpward(
                    anchorYPx = anchor.yPx,
                    collapsedHeightPx = collapsedH,
                    expandedHeightPx = expandedH,
                    screenHeightPx = bounds.widthHeightSecond,
                    bottomInsetPx = bounds.bottomInset,
                )
                capsuleExpandUpward.value = upward
                lp.x = anchor.xPx.coerceIn(0, (bounds.widthHeightFirst - expandedW).coerceAtLeast(0))
                lp.y = OverlayCapsuleLayoutPolicy.expandedWindowTopY(
                    anchorYPx = anchor.yPx,
                    collapsedHeightPx = collapsedH,
                    expandedHeightPx = expandedH,
                    screenHeightPx = bounds.widthHeightSecond,
                    topInsetPx = bounds.topInset,
                    bottomInsetPx = bounds.bottomInset,
                    expandUpward = upward,
                )
            }
            updateCapsuleWindowBounds(expanding = true)
        }
        capsuleExpanded.value = expand
        scheduleIdleCollapse()
    }

    private fun onCapsuleCollapsedSettled() {
        // 小球/完成小球/舞台形态窗口由 morph 独占，展开动画收尾回调不缩窗、不移位。
        if (autoCollapsedBall.value || completionBall.value || stageActive.value) return
        if (!capsuleExpanded.value) {
            VirtualDisplayController.setStageExpanded(false)
            capsuleExpandUpward.value = false
            val lp = capsuleParams
            val anchor = collapsedAnchorPos
            if (lp != null && anchor != null && capsuleDockEdge.value == OverlayDockEdge.NONE) {
                lp.x = anchor.xPx
                lp.y = anchor.yPx
            }
            updateCapsuleWindowBounds(expanding = false)
            scheduleIdleCollapse()
        }
    }

    private fun updateCapsuleWindowBounds(expanding: Boolean = capsuleExpanded.value) {
        // morph 进行中窗口 bounds 由 morph 动画独占，外部改尺寸会打断插值并破坏锚点；
        // 逻辑终点已由 morph 端点保证，落定后下一次调用自然对齐。
        if (capsuleMorphAnimator != null) return
        if (capsuleDockEdge.value != OverlayDockEdge.NONE && !expanding) {
            setCapsuleWindowSize(CAPSULE_DOCKED_WIDTH_DP, CAPSULE_DOCKED_HEIGHT_DP)
            return
        }
        if (autoCollapsedBall.value && !expanding) {
            setCapsuleWindowSize(CAPSULE_BALL_WINDOW_DP, CAPSULE_BALL_WINDOW_DP)
            return
        }
        val vdActive = virtualDisplayState.value.active
        val focusable = capsuleSupplementFocusable.value
        // 舞台尺寸与胶囊展开标记独立：stageActive 决定舞台窗口尺寸。
        val stageForm = stageActive.value && vdActive && !focusable
        val widthDp = when {
            stageForm -> stageWindowWidthDp()
            vdActive -> CAPSULE_STAGE_WINDOW_WIDTH_DP
            else -> CAPSULE_WINDOW_WIDTH_DP
        }
        val heightDp = when {
            focusable && expanding -> CAPSULE_SUPPLEMENT_HEIGHT_DP
            stageForm -> stageWindowHeightDp()
            expanding -> CAPSULE_CONTROLS_HEIGHT_DP
            else -> CAPSULE_COLLAPSED_HEIGHT_DP
        }
        val wm = windowManager
        val lp = capsuleParams
        if (wm != null && lp != null) {
            val bounds = screenBoundsAndInsets(wm)
            val targetW = dpToPx(widthDp)
            val targetH = dpToPx(heightDp)
            lp.x = lp.x.coerceIn(0, (bounds.widthHeightFirst - targetW).coerceAtLeast(0))
            lp.y = lp.y.coerceIn(
                bounds.topInset,
                (bounds.widthHeightSecond - bounds.bottomInset - targetH).coerceAtLeast(bounds.topInset),
            )
            if (!expanding && !stageForm && capsuleDockEdge.value == OverlayDockEdge.NONE &&
                !autoCollapsedBall.value
            ) {
                collapsedAnchorPos = OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
            }
        }
        setCapsuleWindowSize(widthDp, heightDp)
    }

    private fun setCapsuleWindowSize(widthDp: Int, heightDp: Int) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        val width = dpToPx(widthDp)
        val height = dpToPx(heightDp)
        val sizeSame = lp.width == width && lp.height == height
        lp.width = width
        lp.height = height
        runCatching {
            if (!sizeSame || capsuleView != null) {
                wm.updateViewLayout(capsule, lp)
            }
        }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_capsule_resize_failed") {
                "Agent runtime capsule resize failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun onCapsuleDragStart() {
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        // 完成小球拖动是操作：暂停消失计时，松手后重新计 10 秒，不触发收尾。
        if (completionBall.value) {
            onCompletionBallActivity?.invoke(true)
        } else {
            onCapsuleInteraction?.invoke()
        }
        cancelIdleCollapse()
        clearStageMagnetic()
        cancelWindowBoundsAnimator()
        stageSizeAnimator?.cancel()
        // 吸入变胶囊中途抓取：先落定胶囊形态再拖。
        settleSuckToCapsule()
        // morph 中途抓取：先落定到逻辑形态端点，拖动基准与窗口尺寸保持一致。
        finishCapsuleMorph()
        settleAnimator?.cancel()
        settleAnimator = null
        if (capsuleDockEdge.value != OverlayDockEdge.NONE) {
            val bounds = screenBoundsAndInsets(wm)
            val fullW = dpToPx(targetFullWidthDp())
            val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
            val startX = if (capsuleDockEdge.value == OverlayDockEdge.LEFT) {
                0
            } else {
                (bounds.widthHeightFirst - fullW).coerceAtLeast(0)
            }
            val startY = lp.y.coerceIn(
                bounds.topInset,
                (bounds.widthHeightSecond - bounds.bottomInset - collapsedH).coerceAtLeast(bounds.topInset),
            )
            capsuleDockEdge.value = OverlayDockEdge.NONE
            lp.x = startX
            lp.y = startY
            lp.width = fullW
            lp.height = collapsedH
            capsuleView?.let { runCatching { wm.updateViewLayout(it, lp) } }
            val startPos = OverlayCapsulePosition(startX, startY, OverlayDockEdge.NONE)
            dragStartPos = startPos
            dragLatestWindowPos = startPos
        } else {
            // 打断 morph 抓取时先把窗口尺寸落定到当前形态逻辑尺寸，
            // 避免拖动松手后停在 morph 中间尺寸、画面宽高比被拉歪。
            val logicalW = dpToPx(
                if (autoCollapsedBall.value) CAPSULE_BALL_WINDOW_DP else targetFullWidthDp(),
            )
            val logicalH = when {
                autoCollapsedBall.value -> dpToPx(CAPSULE_BALL_WINDOW_DP)
                stageActive.value || capsuleExpanded.value ->
                    dpToPx(targetExpandedHeightDp())
                else -> dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
            }
            if (lp.width != logicalW || lp.height != logicalH) {
                lp.width = logicalW
                lp.height = logicalH
                capsuleView?.let { view -> runCatching { wm.updateViewLayout(view, lp) } }
            }
            val startPos = OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
            dragStartPos = startPos
            dragLatestWindowPos = startPos
        }
    }

    /**
     * 舞台紧贴磁吸判定（拖动/松手共用）：画面边缘间隙 ≤14dp 才触发
     * （左/右上角两侧间隙、顶部中心顶边间隙 + 与挖孔横向对齐 ≤16dp），
     * 不隔空吸；已在磁吸中（[wasMagnetic]）放宽到保持区 24dp 防抖，
     * 松手在保持区内同样吸入。量的是画面坐标（窗口内缩阴影边距后）。
     */
    private fun stageMagneticAt(
        windowXPx: Int,
        windowYPx: Int,
        bounds: ScreenBoundsInfo,
        wasMagnetic: Boolean,
    ): OverlayStageGeometry.Magnetic? {
        val marginPx = dpToPx(OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP)
        val pictureX = windowXPx + marginPx
        val pictureY = windowYPx + marginPx
        val pictureW = dpToPx(
            OverlayStageGeometry.stageWidthDp(stageScale.value).roundToInt(),
        )
        val triggerPx = dpToPx(OverlayStageGeometry.MAGNETIC_THRESHOLD_DP)
        val gatePx = if (wasMagnetic) {
            dpToPx(OverlayStageGeometry.MAGNETIC_RELEASE_THRESHOLD_DP)
        } else {
            triggerPx
        }
        val centerTriggerPx = dpToPx(OverlayStageGeometry.MAGNETIC_CENTER_TOLERANCE_DP)
        val centerGatePx = if (wasMagnetic) {
            centerTriggerPx + (gatePx - triggerPx)
        } else {
            centerTriggerPx
        }
        return OverlayStageGeometry.nearestMagnetic(
            OverlayStageGeometry.magneticCorner(
                windowXPx = pictureX,
                windowYPx = pictureY,
                windowWidthPx = pictureW,
                screenWidthPx = bounds.widthHeightFirst,
                topInsetPx = bounds.topInset,
                thresholdPx = gatePx,
                triggerThresholdPx = triggerPx,
                minGapPx = marginPx,
            ),
            OverlayStageGeometry.magneticTopCenter(
                windowXPx = pictureX,
                windowYPx = pictureY,
                windowWidthPx = pictureW,
                anchorCenterXPx = bounds.cutout.centerXPx,
                topInsetPx = bounds.topInset,
                thresholdPx = gatePx,
                centerTolerancePx = centerGatePx,
                triggerThresholdPx = triggerPx,
                triggerCenterTolerancePx = centerTriggerPx,
                minGapPx = marginPx,
            ),
        )
    }

    private fun onCapsuleDragTotal(totalDx: Float, totalDy: Float) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        val start = dragStartPos ?: return
        val bounds = screenBoundsAndInsets(wm)
        val winW = dpToPx(if (autoCollapsedBall.value) CAPSULE_BALL_WINDOW_DP else targetFullWidthDp())
        val winH = when {
            autoCollapsedBall.value -> dpToPx(CAPSULE_BALL_WINDOW_DP)
            stageActive.value || capsuleExpanded.value ->
                dpToPx(targetExpandedHeightDp())
            else -> dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        }
        val overshoot = if (
            capsuleExpanded.value || autoCollapsedBall.value || stageActive.value
        ) {
            0
        } else {
            dpToPx(CAPSULE_DOCK_TRIGGER_DP + 24)
        }
        val clamped = OverlayCapsuleLayoutPolicy.clampDragPosition(
            rawXPx = start.xPx + totalDx.roundToInt(),
            rawYPx = start.yPx + totalDy.roundToInt(),
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            windowWidthPx = winW,
            windowHeightPx = winH,
            allowEdgeOvershootPx = overshoot,
        )
        dragLatestWindowPos = clamped
        var displayX = clamped.xPx
        var displayY = clamped.yPx
        if (isStageForm()) {
            // 紧贴判定：画面边缘间隙 ≤14dp 才进磁吸（保持区 24dp 防抖），
            // 对应锚点黑洞粒子由 magnetic 状态驱动，窗口同时被朝紧贴
            // 方向拉一段（强度² 曲线）；角落与顶部中心同时命中取更近者。
            val marginPx = dpToPx(OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP)
            val pictureX = clamped.xPx + marginPx
            val pictureY = clamped.yPx + marginPx
            val pictureW = dpToPx(
                OverlayStageGeometry.stageWidthDp(stageScale.value).roundToInt(),
            )
            val magnetic = stageMagneticAt(
                windowXPx = clamped.xPx,
                windowYPx = clamped.yPx,
                bounds = bounds,
                wasMagnetic = stageMagneticCorner.value != null,
            )
            if (magnetic != null) {
                if (stageMagneticCorner.value == null) performMorphHaptic()
                setStageMagnetic(magnetic.corner, magnetic.strength)
                val (pullX, pullY) = OverlayStageGeometry.magneticPullOffsetPx(
                    magnetic = magnetic,
                    windowXPx = pictureX,
                    windowYPx = pictureY,
                    windowWidthPx = pictureW,
                    screenWidthPx = bounds.widthHeightFirst,
                    topInsetPx = bounds.topInset,
                    anchorCenterXPx = bounds.cutout.centerXPx,
                    minGapPx = marginPx,
                )
                displayX += pullX
                displayY += pullY
            } else {
                clearStageMagnetic()
            }
        } else if (
            virtualDisplayState.value.active && !completionBall.value &&
            !capsuleSupplementFocusable.value
        ) {
            // 小球/胶囊拖动粒子：只在真正贴角/贴顶部中心（中心距
            // ≤72dp）时显形，不再 96dp 隔空出粒子；松手保留判定
            // 仍用 96dp（见 onCapsuleDragEnd），拖离粒子消失、
            // 松手变舞台。胶囊另认顶部中心（挖孔对齐位）粒子。
            val particleGatePx =
                dpToPx(OverlayStageGeometry.CORNER_PARTICLE_THRESHOLD_DP).toFloat()
            val cornerMagnetic = OverlayStageGeometry.nearTopCorner(
                centerXPx = clamped.xPx + winW / 2f,
                centerYPx = clamped.yPx + winH / 2f,
                screenWidthPx = bounds.widthHeightFirst,
                topInsetPx = bounds.topInset,
                edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                thresholdPx = dpToPx(OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP),
            )?.takeIf { it.distancePx <= particleGatePx }
            val centerMagnetic = if (autoCollapsedBall.value) {
                null
            } else {
                val home = OverlayStageGeometry.topCenterPosition(
                    screenWidthPx = bounds.widthHeightFirst,
                    windowWidthPx = winW,
                    topInsetPx = bounds.topInset,
                    edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                    centerXPx = bounds.cutout.centerXPx,
                )
                OverlayStageGeometry.nearTopCenter(
                    centerXPx = clamped.xPx + winW / 2f,
                    centerYPx = clamped.yPx + winH / 2f,
                    screenWidthPx = bounds.widthHeightFirst,
                    anchorCenterYPx = home.yPx + winH / 2f,
                    thresholdPx = dpToPx(
                        OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP,
                    ),
                    anchorCenterXPx = bounds.cutout.centerXPx.toFloat(),
                )?.takeIf { it.distancePx <= particleGatePx }
            }
            val magnetic = OverlayStageGeometry.nearestMagnetic(
                cornerMagnetic, centerMagnetic,
            )
            if (magnetic != null) {
                if (stageMagneticCorner.value == null) performMorphHaptic()
                setStageMagnetic(magnetic.corner, magnetic.strength)
            } else {
                clearStageMagnetic()
            }
        }
        updateTrashBin(clamped.xPx + winW / 2, clamped.yPx + winH / 2, bounds)
        if (lp.x != displayX || lp.y != displayY) {
            lp.x = displayX
            lp.y = displayY
            runCatching { wm.updateViewLayout(capsule, lp) }
        }
    }

    private fun updateTrashBin(centerXPx: Int, centerYPx: Int, bounds: ScreenBoundsInfo) {
        val eligible = virtualDisplayState.value.active && !completionBall.value &&
            (isStageForm() || autoCollapsedBall.value)
        val bottomZoneTop = bounds.widthHeightSecond - bounds.bottomInset - dpToPx(200)
        if (!eligible || centerYPx < bottomZoneTop) { hideTrashBin(); return }
        showTrashBin(bounds)
        val trashCenterX = bounds.widthHeightFirst / 2
        val trashCenterY = bounds.widthHeightSecond - bounds.bottomInset - dpToPx(60)
        val dx = centerXPx - trashCenterX; val dy = centerYPx - trashCenterY
        val open = dx * dx + dy * dy <= dpToPx(88) * dpToPx(88)
        if (open && !trashOpen.value) performMorphHaptic()
        trashOpen.value = open
    }

    private fun showTrashBin(bounds: ScreenBoundsInfo) {
        if (trashView != null) return
        val wm = windowManager ?: return
        val size = dpToPx(84)
        val view = createOverlayComposeView { TrashBin(open = trashOpen.value) }
        val lp = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (bounds.widthHeightFirst - size) / 2
            y = bounds.widthHeightSecond - bounds.bottomInset - dpToPx(102)
            windowAnimations = 0
        }
        if (runCatching { wm.addView(view, lp) }.isSuccess) trashView = view
    }

    private fun hideTrashBin() {
        trashOpen.value = false
        trashView?.let { view -> runCatching { windowManager?.removeView(view) } }
        trashView = null
    }

    @Composable
    private fun TrashBin(open: Boolean) {
        val lidAngle by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (open) -38f else 0f,
            animationSpec = androidx.compose.animation.core.tween(420),
            label = "trash_lid",
        )
        val scale by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (open) 1.12f else 1f,
            animationSpec = androidx.compose.animation.core.tween(420),
            label = "trash_scale",
        )
        androidx.compose.foundation.Canvas(
            modifier = Modifier.fillMaxSize()
                .graphicsLayer { scaleX = scale; scaleY = scale },
        ) {
            val w = size.width; val h = size.height
            val body = androidx.compose.ui.graphics.Color(0xFF3A3F47)
            val accent = androidx.compose.ui.graphics.Color(0xFF2F7CF6)
            // 桶身
            drawRoundRect(
                color = body,
                topLeft = androidx.compose.ui.geometry.Offset(w * 0.30f, h * 0.42f),
                size = androidx.compose.ui.geometry.Size(w * 0.40f, h * 0.42f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.05f, w * 0.05f),
            )
            // 竖纹
            listOf(0.42f, 0.50f, 0.58f).forEach { fx ->
                drawLine(
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.55f),
                    start = androidx.compose.ui.geometry.Offset(w * fx, h * 0.50f),
                    end = androidx.compose.ui.geometry.Offset(w * fx, h * 0.76f),
                    strokeWidth = w * 0.025f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            // 桶盖（绕左端打开）
            withTransform({
                rotate(lidAngle, pivot = androidx.compose.ui.geometry.Offset(w * 0.26f, h * 0.38f))
            }) {
                drawRoundRect(
                    color = accent,
                    topLeft = androidx.compose.ui.geometry.Offset(w * 0.24f, h * 0.34f),
                    size = androidx.compose.ui.geometry.Size(w * 0.52f, h * 0.07f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.035f, w * 0.035f),
                )
                drawRoundRect(
                    color = accent,
                    topLeft = androidx.compose.ui.geometry.Offset(w * 0.44f, h * 0.27f),
                    size = androidx.compose.ui.geometry.Size(w * 0.12f, h * 0.06f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.03f, w * 0.03f),
                )
            }
        }
    }

    /**
     * 舞台双指捏合打断拖动：清磁吸与拖动状态、窗口停留当前位置并
     * 保存，不走松手判定——磁吸区内捏合缩放不误触发吸入变小球/胶囊。
     * 黑雾随磁吸清除平滑消散（见 MagneticCornerParticles）。
     */
    private fun onStageDragCancel() {
        hideTrashBin()
        dragStartPos = null
        dragLatestWindowPos = null
        clearStageMagnetic()
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        val settled = OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
        collapsedAnchorPos = settled
        persistCapsulePosition(settled, screenBoundsAndInsets(wm))
    }

    private fun onCapsuleDragEnd() {
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        val current = dragLatestWindowPos ?: OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
        val dragStart = dragStartPos
        dragStartPos = null
        dragLatestWindowPos = null

        val bounds = screenBoundsAndInsets(wm)
        val fullW = dpToPx(targetFullWidthDp())
        val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        val dockW = dpToPx(CAPSULE_DOCKED_WIDTH_DP)
        if (trashOpen.value && virtualDisplayState.value.active && !completionBall.value &&
            (isStageForm() || autoCollapsedBall.value)
        ) {
            // 松手进桶：直接关掉虚拟屏舞台，胶囊/小球都不留，任务继续
            // 后台跑、虚拟屏 display 与目标应用不销毁。舞台平滑缩入桶内
            // 后拆窗；trashHidden 阻止任务事件把胶囊重新拉回来，新任务
            // 绑定或保留舞台恢复时重新显示。
            // 拖入垃圾桶动作（设置可选）：close 关虚拟屏(默认)/collapse 收起成胶囊/stop 停止任务。
            Prefs.initLocal(serviceContext)
            when (Prefs.vdTrashAction()) {
                "collapse" -> {
                    hideTrashBin(); clearStageMagnetic(); performMorphHaptic()
                    if (isStageForm()) suckStageToCapsule()
                    else expandFromBall(persistPosition = false, toTopCenter = true)
                    return
                }
                "stop" -> onStop(currentDisplayedRun()?.runId)
            }
            trashHidden = true
            clearStageMagnetic()
            performMorphHaptic()
            val binCenterX = bounds.widthHeightFirst / 2
            val binCenterY = bounds.widthHeightSecond - bounds.bottomInset - dpToPx(60)
            val shrinkSize = dpToPx(36)
            animateWindowBounds(
                target = CapsuleWindowBounds(
                    binCenterX - shrinkSize / 2, binCenterY - shrinkSize / 2,
                    shrinkSize, shrinkSize,
                ),
                durationMs = 420,
                onFinished = {
                    hideTrashBin()
                    removeAmbientWindows()
                },
            )
            return
        }
        hideTrashBin()
        val dockH = dpToPx(CAPSULE_DOCKED_HEIGHT_DP)

        if (autoCollapsedBall.value) {
            if (completionBall.value) {
                // 完成小球松手停留原地，重新计消失计时。
                animateCapsuleWindow(current.xPx, current.yPx, durationMs = 450L)
                onCompletionBallActivity?.invoke(false)
                return
            }
            if (virtualDisplayState.value.active) {
                // 虚拟屏小球：角落区域内松手吸附该角；拖离角落区域松手
                // 变虚拟屏舞台（状态机 DRAG_AWAY_FROM_CORNER）。
                val ballW = dpToPx(CAPSULE_BALL_WINDOW_DP)
                val near = OverlayStageGeometry.nearTopCorner(
                    centerXPx = current.xPx + ballW / 2f,
                    centerYPx = current.yPx + ballW / 2f,
                    screenWidthPx = bounds.widthHeightFirst,
                    topInsetPx = bounds.topInset,
                    edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                    thresholdPx = dpToPx(
                        OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP,
                    ),
                )
                clearStageMagnetic()
                val event = when (near?.corner) {
                    OverlayTopCorner.LEFT ->
                        OverlayFormEvent.DRAG_RELEASE_IN_CORNER_LEFT
                    OverlayTopCorner.RIGHT ->
                        OverlayFormEvent.DRAG_RELEASE_IN_CORNER_RIGHT
                    // nearTopCorner 只返回左右角；null/CENTER 都按拖离处理。
                    else -> OverlayFormEvent.DRAG_AWAY_FROM_CORNER
                }
                val transition = OverlayFormStateMachine.transition(
                    form = currentForm(),
                    event = event,
                    virtualDisplayActive = true,
                )
                if (transition.effect == OverlayFormEffect.ENTER_STAGE) {
                    enterStageFromBall(
                        resetScaleToInitial = false,
                        target = clampStageBounds(bounds, current.xPx, current.yPx),
                    )
                } else if (near != null) {
                    val target = OverlayStageGeometry.cornerBallPosition(
                        corner = near.corner,
                        screenWidthPx = bounds.widthHeightFirst,
                        screenHeightPx = bounds.widthHeightSecond,
                        topInsetPx = bounds.topInset,
                        bottomInsetPx = bounds.bottomInset,
                        ballWidthPx = ballW,
                        ballHeightPx = ballW,
                        edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                    )
                    performMorphHaptic()
                    animateCapsuleWindow(target.xPx, target.yPx, durationMs = 450L)
                }
                return
            }
            // 非虚拟屏小球松手停留原地（已钳位在安全区内），不贴边成耳。
            animateCapsuleWindow(current.xPx, current.yPx, durationMs = 450L)
            scheduleIdleCollapse()
            return
        }
        if (isStageForm()) {
            // 松手判定与拖动同一紧贴口径：间隙 ≤14dp 吸入；拖动中已
            // 进入磁吸的放宽到保持区 24dp（防抖，微抖松手仍吸入）。
            val magnetic = stageMagneticAt(
                windowXPx = current.xPx,
                windowYPx = current.yPx,
                bounds = bounds,
                wasMagnetic = stageMagneticCorner.value != null,
            )
            val event = when (magnetic?.corner) {
                OverlayTopCorner.LEFT -> OverlayFormEvent.DRAG_STAGE_TO_CORNER_LEFT
                OverlayTopCorner.RIGHT -> OverlayFormEvent.DRAG_STAGE_TO_CORNER_RIGHT
                OverlayTopCorner.CENTER -> OverlayFormEvent.DRAG_STAGE_TO_TOP_CENTER
                null -> OverlayFormEvent.DRAG_STAGE_RELEASE_OUTSIDE
            }
            val transition = OverlayFormStateMachine.transition(
                form = currentForm(),
                event = event,
                virtualDisplayActive = true,
            )
            if (magnetic?.corner == OverlayTopCorner.CENTER &&
                transition.effect == OverlayFormEffect.SNAP_CAPSULE_TOP_CENTER
            ) {
                // 松手吸入顶部中心：黑洞粒子满强度，舞台吸入后变胶囊
                // 吸附顶部中心（1000ms，看清整个吸入动画）。
                suckStageToCapsule()
                return
            }
            if (magnetic != null && transition.next == OverlayForm.BALL) {
                // 松手吸入：舞台朝角落拉伸/扭曲/收缩淡入黑洞（粒子保持
                // 满强度），随后小球从角落弹性弹出吸附。位置不写入用户
                // 保存的胶囊位置（同完成小球口径）。
                val ballW = dpToPx(CAPSULE_BALL_WINDOW_DP)
                val ballH = dpToPx(CAPSULE_BALL_WINDOW_DP)
                val target = OverlayStageGeometry.cornerBallPosition(
                    corner = magnetic.corner,
                    screenWidthPx = bounds.widthHeightFirst,
                    screenHeightPx = bounds.widthHeightSecond,
                    topInsetPx = bounds.topInset,
                    bottomInsetPx = bounds.bottomInset,
                    ballWidthPx = ballW,
                    ballHeightPx = ballH,
                    edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                )
                capsuleMorphAnchorFraction.value =
                    if (magnetic.corner == OverlayTopCorner.LEFT) 0f else 1f
                setStageMagnetic(magnetic.corner, 1f)
                suckInCorner.value = magnetic.corner
                performMorphHaptic()
                autoCollapsedBall.value = true
                startCapsuleMorph(
                    toBall = true,
                    capsuleBounds = CapsuleWindowBounds(lp.x, lp.y, lp.width, lp.height),
                    ballBounds = CapsuleWindowBounds(target.xPx, target.yPx, ballW, ballH),
                    fullDurationMs = SuckInPolicy.SUCK_DURATION_MS,
                )
                return
            }
            clearStageMagnetic()
            // 磁吸区外松手：停留原地（钳位安全区），形态不变，不闲置收球。
            val settled = OverlayCapsuleLayoutPolicy.clampDragPosition(
                rawXPx = current.xPx,
                rawYPx = current.yPx,
                screenWidthPx = bounds.widthHeightFirst,
                screenHeightPx = bounds.widthHeightSecond,
                topInsetPx = bounds.topInset,
                bottomInsetPx = bounds.bottomInset,
                windowWidthPx = fullW,
                windowHeightPx = dpToPx(targetExpandedHeightDp()),
                allowEdgeOvershootPx = 0,
            )
            collapsedAnchorPos = settled
            persistCapsulePosition(settled, bounds)
            animateWindowBounds(
                CapsuleWindowBounds(
                    settled.xPx, settled.yPx, fullW, dpToPx(targetExpandedHeightDp()),
                ),
                durationMs = 450L,
            )
            return
        }
        if (virtualDisplayState.value.active && !capsuleSupplementFocusable.value) {
            // 虚拟屏胶囊（收起或展开控制行）松手判定，优先级：
            // 1) 下拉手势（下拉 ≥56dp 且纵向占主导）→ 变虚拟屏舞台；
            // 2) 顶部中心保留区内 → 吸附回顶部中心保持胶囊；
            // 3) 左右上角保留区内 → 停留胶囊（不贴边成耳）；
            // 4) 其余拖离 → 变虚拟屏舞台。
            val winH = lp.height
            val pullDown = dragStart != null &&
                OverlayStageGeometry.isCapsulePullDown(
                    totalDxPx = (current.xPx - dragStart.xPx).toFloat(),
                    totalDyPx = (current.yPx - dragStart.yPx).toFloat(),
                    thresholdPx = dpToPx(
                        OverlayStageGeometry.CAPSULE_PULL_DOWN_THRESHOLD_DP,
                    ),
                )
            val topCenterHome = OverlayStageGeometry.topCenterPosition(
                screenWidthPx = bounds.widthHeightFirst,
                windowWidthPx = fullW,
                topInsetPx = bounds.topInset,
                edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                centerXPx = bounds.cutout.centerXPx,
            )
            val nearCenter = OverlayStageGeometry.nearTopCenter(
                centerXPx = current.xPx + fullW / 2f,
                centerYPx = current.yPx + winH / 2f,
                screenWidthPx = bounds.widthHeightFirst,
                anchorCenterYPx = topCenterHome.yPx + winH / 2f,
                thresholdPx = dpToPx(
                    OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP,
                ),
                anchorCenterXPx = bounds.cutout.centerXPx.toFloat(),
            )
            val near = OverlayStageGeometry.nearTopCorner(
                centerXPx = current.xPx + fullW / 2f,
                centerYPx = current.yPx + winH / 2f,
                screenWidthPx = bounds.widthHeightFirst,
                topInsetPx = bounds.topInset,
                edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
                thresholdPx = dpToPx(
                    OverlayStageGeometry.CORNER_RETENTION_THRESHOLD_DP,
                ),
            )
            clearStageMagnetic()
            val transition = OverlayFormStateMachine.transition(
                form = currentForm(),
                event = when {
                    pullDown -> OverlayFormEvent.DRAG_CAPSULE_PULL_DOWN
                    nearCenter != null -> OverlayFormEvent.DRAG_RELEASE_IN_TOP_CENTER
                    near == null -> OverlayFormEvent.DRAG_AWAY_FROM_CORNER
                    near.corner == OverlayTopCorner.LEFT ->
                        OverlayFormEvent.DRAG_RELEASE_IN_CORNER_LEFT
                    else -> OverlayFormEvent.DRAG_RELEASE_IN_CORNER_RIGHT
                },
                virtualDisplayActive = true,
            )
            if (transition.effect == OverlayFormEffect.ENTER_STAGE) {
                enterStageFromCapsule(
                    resetScaleToInitial = false,
                    target = clampStageBounds(bounds, current.xPx, current.yPx),
                )
                return
            }
            if (transition.effect == OverlayFormEffect.SNAP_CAPSULE_TOP_CENTER) {
                val home = OverlayCapsulePosition(
                    topCenterHome.xPx, topCenterHome.yPx, OverlayDockEdge.NONE,
                )
                collapsedAnchorPos = home
                persistCapsulePosition(home, bounds)
                performMorphHaptic()
                animateCapsuleWindow(home.xPx, home.yPx, durationMs = 450L)
                return
            }
            val settled = OverlayCapsuleLayoutPolicy.clampDragPosition(
                rawXPx = current.xPx,
                rawYPx = current.yPx,
                screenWidthPx = bounds.widthHeightFirst,
                screenHeightPx = bounds.widthHeightSecond,
                topInsetPx = bounds.topInset,
                bottomInsetPx = bounds.bottomInset,
                windowWidthPx = fullW,
                windowHeightPx = winH,
                allowEdgeOvershootPx = 0,
            )
            collapsedAnchorPos = settled
            persistCapsulePosition(settled, bounds)
            animateCapsuleWindow(settled.xPx, settled.yPx, durationMs = 450L)
            return
        }
        if (capsuleExpanded.value) {
            val expandedH = dpToPx(targetExpandedHeightDp())
            val settled = OverlayCapsuleLayoutPolicy.clampDragPosition(
                rawXPx = current.xPx,
                rawYPx = current.yPx,
                screenWidthPx = bounds.widthHeightFirst,
                screenHeightPx = bounds.widthHeightSecond,
                topInsetPx = bounds.topInset,
                bottomInsetPx = bounds.bottomInset,
                windowWidthPx = fullW,
                windowHeightPx = expandedH,
                allowEdgeOvershootPx = 0,
            )
            val anchorY = if (capsuleExpandUpward.value) {
                (settled.yPx + expandedH - collapsedH).coerceIn(
                    bounds.topInset,
                    (bounds.widthHeightSecond - bounds.bottomInset - collapsedH).coerceAtLeast(bounds.topInset),
                )
            } else {
                settled.yPx
            }
            val collapsedAnchor = OverlayCapsulePosition(settled.xPx, anchorY, OverlayDockEdge.NONE)
            collapsedAnchorPos = collapsedAnchor
            persistCapsulePosition(collapsedAnchor, bounds)
            animateCapsuleWindow(settled.xPx, settled.yPx, durationMs = 450L)
            scheduleIdleCollapse()
            return
        }

        val settled = OverlayCapsuleLayoutPolicy.settlePosition(
            rawXPx = current.xPx,
            rawYPx = current.yPx,
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            windowWidthPx = fullW,
            collapsedHeightPx = collapsedH,
            dockWindowWidthPx = dockW,
            dockHeightPx = dockH,
            dockTriggerPx = dpToPx(CAPSULE_DOCK_TRIGGER_DP),
            canDock = true,
        )
        collapsedAnchorPos = settled
        persistCapsulePosition(settled, bounds)
        if (settled.dockEdge != OverlayDockEdge.NONE) {
            val animSlideX = if (settled.dockEdge == OverlayDockEdge.LEFT) {
                -(fullW - dockW)
            } else {
                bounds.widthHeightFirst - dockW
            }
            animateCapsuleWindow(animSlideX, settled.yPx, durationMs = 450L) {
                capsuleDockEdge.value = settled.dockEdge
                val activeLp = capsuleParams ?: return@animateCapsuleWindow
                activeLp.x = settled.xPx
                activeLp.y = settled.yPx
                activeLp.width = dockW
                activeLp.height = dockH
                capsuleView?.let { view -> runCatching { windowManager?.updateViewLayout(view, activeLp) } }
            }
        } else {
            capsuleDockEdge.value = OverlayDockEdge.NONE
            animateCapsuleWindow(settled.xPx, settled.yPx, durationMs = 450L)
            scheduleIdleCollapse()
        }
    }

    private fun undockCapsule(animate: Boolean = true) {
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        if (capsuleDockEdge.value == OverlayDockEdge.NONE) return
        settleAnimator?.cancel()
        settleAnimator = null
        val bounds = screenBoundsAndInsets(wm)
        val fullW = dpToPx(targetFullWidthDp())
        val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        val restored = OverlayCapsuleLayoutPolicy.undockPosition(
            dockedPosition = OverlayCapsulePosition(lp.x, lp.y, capsuleDockEdge.value),
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            windowWidthPx = fullW,
            collapsedHeightPx = collapsedH,
            edgeMarginPx = dpToPx(12),
        )
        val edgeStartX = if (capsuleDockEdge.value == OverlayDockEdge.LEFT) {
            0
        } else {
            (bounds.widthHeightFirst - fullW).coerceAtLeast(0)
        }
        capsuleDockEdge.value = OverlayDockEdge.NONE
        collapsedAnchorPos = restored
        persistCapsulePosition(restored, bounds)
        scheduleIdleCollapse()
        lp.width = fullW
        lp.height = collapsedH
        if (animate) {
            lp.x = edgeStartX
            lp.y = restored.yPx
            capsuleView?.let { view -> runCatching { wm.updateViewLayout(view, lp) } }
            animateCapsuleWindow(restored.xPx, restored.yPx, durationMs = 450L)
        } else {
            lp.x = restored.xPx
            lp.y = restored.yPx
            capsuleView?.let { view -> runCatching { wm.updateViewLayout(view, lp) } }
        }
    }

    /**
     * 设置页改了停靠位置：胶囊在场时移到左/中/右停靠位并记为已应用；
     * 胶囊不在场时只记待应用标记（下次任务初始胶囊仍默认顶部中心，
     * 见 showAmbient，停靠设置在任务中改动时即时生效）；
     * 展开控制区时只更新收起锚点，不打断正在看的内容，收起后落到新位置。
     */
    private fun applyDockSetting(side: OverlayDockSide) {
        // 完成小球/虚拟屏舞台期间改停靠不抢位；下次胶囊出现时按已应用标记落位。
        if (completionBall.value || virtualDisplayState.value.active) return
        val wm = windowManager
        val lp = capsuleParams
        if (wm == null || lp == null || capsuleView == null) {
            // 写哨兵而非删除：与新停靠值必然不同，下次出现必落位；删除会被
            // 当成存量迁移（默认居中+已有拖动位置时不抢位）而漏掉这次修改。
            capsulePositionPrefs().edit().putString(APPLIED_DOCK_KEY, APPLIED_DOCK_PENDING).apply()
            return
        }
        settleAnimator?.cancel()
        settleAnimator = null
        val bounds = screenBoundsAndInsets(wm)
        val fullW = dpToPx(targetFullWidthDp())
        val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        val rest = OverlayCapsuleLayoutPolicy.dockRestPosition(
            side = side,
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            windowWidthPx = fullW,
            collapsedHeightPx = collapsedH,
            edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
            currentYPx = collapsedAnchorPos?.yPx ?: lp.y,
        )
        capsuleDockEdge.value = OverlayDockEdge.NONE
        collapsedAnchorPos = rest
        persistCapsulePosition(rest, bounds)
        capsulePositionPrefs().edit().putString(APPLIED_DOCK_KEY, side.wire).apply()
        if (capsuleExpanded.value) return
        if (autoCollapsedBall.value) {
            autoCollapsedBall.value = false
            cancelCapsuleMorph()
        }
        lp.width = fullW
        lp.height = collapsedH
        capsuleView?.let { view -> runCatching { wm.updateViewLayout(view, lp) } }
        animateCapsuleWindow(rest.xPx, rest.yPx, durationMs = 450L)
        scheduleIdleCollapse()
    }

    private fun resetCapsulePosition() {
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        // 完成小球长按不复位展开，只算一次操作重置消失计时。
        if (completionBall.value) {
            onCompletionBallActivity?.invoke(false)
            return
        }
        onCapsuleInteraction?.invoke()
        autoCollapsedBall.value = false
        suckInCorner.value = null
        suckToCapsule.value = false
        cancelCapsuleMorph()
        settleAnimator?.cancel()
        settleAnimator = null
        capsulePositionPrefs().edit().remove(orientationPrefKey()).apply()
        if (virtualDisplayState.value.active) {
            // 虚拟屏长按复位：回初始舞台（左上角初始尺寸）。
            enterStageFromCapsule(resetScaleToInitial = true)
            return
        }
        stageActive.value = false
        if (capsuleExpanded.value) {
            VirtualDisplayController.setStageExpanded(false)
            capsuleExpanded.value = false
            capsuleExpandUpward.value = false
        }
        val bounds = screenBoundsAndInsets(wm)
        val fullW = dpToPx(targetFullWidthDp())
        val collapsedH = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP)
        // 复位回到设置里的停靠位置与停靠高度，而不是写死的顶部居中。
        val settings = OverlaySettingsStore.current(serviceContext)
        val def = OverlayCapsuleLayoutPolicy.dockRestPosition(
            side = settings.dock,
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            windowWidthPx = fullW,
            collapsedHeightPx = collapsedH,
            edgeMarginPx = dpToPx(CAPSULE_DOCK_EDGE_MARGIN_DP),
            yFraction = settings.dockY,
        )
        capsuleDockEdge.value = OverlayDockEdge.NONE
        collapsedAnchorPos = def
        persistCapsulePosition(def, bounds)
        capsulePositionPrefs().edit().putString(APPLIED_DOCK_KEY, settings.dock.wire).apply()
        clearStageMagnetic()
        // 长按复位同样 morph：尺寸/位置连续过渡回停靠胶囊，不瞬跳。
        performMorphHaptic()
        animateWindowBounds(
            CapsuleWindowBounds(def.xPx, def.yPx, fullW, collapsedH),
            durationMs = 450L,
        )
        scheduleIdleCollapse()
    }

    private fun animateCapsuleWindow(
        targetX: Int,
        targetY: Int,
        durationMs: Long,
        windowInterpolator: Interpolator = PathInterpolator(0.2f, 0f, 0f, 1f),
        onFinished: () -> Unit = {},
    ) {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        val startX = lp.x
        val startY = lp.y
        if (startX == targetX && startY == targetY) {
            onFinished()
            return
        }
        settleAnimator?.cancel()
        cancelWindowBoundsAnimator()
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            // 默认与 MotionTokens.standard 同曲线缓出，不再过冲回弹。
            interpolator = windowInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val nextX = (startX + (targetX - startX) * f).roundToInt()
                val nextY = (startY + (targetY - startY) * f).roundToInt()
                if (lp.x != nextX || lp.y != nextY) {
                    lp.x = nextX
                    lp.y = nextY
                    runCatching { wm.updateViewLayout(capsule, lp) }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (settleAnimator === animation) settleAnimator = null
                    if (!cancelled) onFinished()
                }
            })
        }
        settleAnimator = animator
        animator.start()
    }

    private data class ScreenBoundsInfo(
        val widthHeightFirst: Int,
        val widthHeightSecond: Int,
        val topInset: Int,
        val bottomInset: Int,
        /** 前置摄像头挖孔锚点（系统实际矩形优先，读不到顶部中心估算）。 */
        val cutout: OverlayCutoutAnchor,
    )

    private fun screenBoundsAndInsets(wm: WindowManager): ScreenBoundsInfo {
        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val width = bounds.width().takeIf { it > 0 } ?: serviceContext.resources.displayMetrics.widthPixels
        val height = bounds.height().takeIf { it > 0 } ?: serviceContext.resources.displayMetrics.heightPixels
        val top = metrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            .top
            .takeIf { it > 0 } ?: dpToPx(28)
        val bottom = metrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
            .bottom
            .takeIf { it > 0 } ?: dpToPx(20)
        return ScreenBoundsInfo(width, height, top, bottom, resolveCutoutAnchor(metrics, width, height, top))
    }

    /**
     * 挖孔锚点：优先读系统 DisplayCutout.boundingRects 的实际中心
     * 与直径（一加15 顶部居中单挖孔，公开参数无直径），读不到
     * 回退顶部中心估算（直径取顶部安全线高约六成，钳 18–36dp）。
     * 按屏幕尺寸缓存，拖动高频调用不重复解析矩形列表；旋转/尺寸
     * 变化自动重读。结果同步到 [cutoutAnchor] 供粒子层使用。
     */
    private fun resolveCutoutAnchor(
        metrics: android.view.WindowMetrics,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int,
    ): OverlayCutoutAnchor {
        val cached = cutoutAnchor.value
        if (cached != null &&
            cutoutCacheScreenWidthPx == screenWidthPx &&
            cutoutCacheScreenHeightPx == screenHeightPx
        ) {
            return cached
        }
        val rects = runCatching {
            metrics.windowInsets.displayCutout?.boundingRects.orEmpty().map { rect ->
                OverlayCutoutRect(rect.left, rect.top, rect.right, rect.bottom)
            }
        }.getOrDefault(emptyList())
        val fallbackDiameterPx = (topInsetPx * 0.62f).roundToInt()
            .coerceIn(dpToPx(18), dpToPx(36))
        val anchor = OverlayCutoutPolicy.resolve(
            rects = rects,
            screenWidthPx = screenWidthPx,
            topInsetPx = topInsetPx,
            fallbackDiameterPx = fallbackDiameterPx,
        )
        cutoutCacheScreenWidthPx = screenWidthPx
        cutoutCacheScreenHeightPx = screenHeightPx
        if (cutoutAnchor.value != anchor) cutoutAnchor.value = anchor
        return anchor
    }

    /** 舞台窗口宽 = 画面宽 + 两侧 6dp 紧凑阴影边距，高 = 画面高 + 上下边距。 */
    private fun stageWindowWidthDp(): Int =
        OverlayStageGeometry.stageWindowWidthDp(stageScale.value).roundToInt()

    private fun stageWindowHeightDp(): Int = OverlayStageGeometry.stageWindowHeightDp(
        stageScale.value,
        virtualDisplayState.value.aspectRatio,
    ).roundToInt()

    private fun targetFullWidthDp(): Int = when {
        isStageForm() -> stageWindowWidthDp()
        virtualDisplayState.value.active -> CAPSULE_STAGE_WINDOW_WIDTH_DP
        else -> CAPSULE_WINDOW_WIDTH_DP
    }

    private fun targetExpandedHeightDp(): Int = when {
        isStageForm() -> stageWindowHeightDp()
        capsuleSupplementFocusable.value -> CAPSULE_SUPPLEMENT_HEIGHT_DP
        else -> CAPSULE_CONTROLS_HEIGHT_DP
    }

    private fun loadStageScale() {
        if (stageScaleLoaded) return
        stageScaleLoaded = true
        val stored = capsulePositionPrefs().getFloat(CAPSULE_STAGE_SCALE_KEY, 1f)
        stageScale.value = stored.coerceIn(0.25f, 2.6f)
    }

    /**
     * 用户接管/交还虚拟屏舞台（长按舞台或胶囊控制行按键，状态机见
     * VirtualDisplayTakeoverPolicy）。进接管：先切舞台形态（控制行按键
     * 路径）再置接管标记，Agent 运行中则走既有暂停通道挂起（工具层
     * 另有接管互斥拦截，不与用户抢屏）；交还：清标记并只恢复接管
     * 入口暂停的那次。任务已结束/失败不进接管。
     */
    private fun setStageTakeover(controlling: Boolean) {
        if (!controlling) {
            endStageTakeover(resumeAgent = true)
            return
        }
        val snapshot = virtualDisplayState.value
        if (!snapshot.active || snapshot.userControlling ||
            snapshot.materializingToMain
        ) {
            return
        }
        if (state.value.phase != AgentOverlayPhase.RUNNING &&
            state.value.phase != AgentOverlayPhase.PAUSED
        ) {
            return
        }
        if (!stageActive.value) {
            if (autoCollapsedBall.value) {
                enterStageFromBall(resetScaleToInitial = false)
            } else {
                enterStageFromCapsule(resetScaleToInitial = false)
            }
        }
        // 人工接管时虚拟屏大小不要改变（1.7.7 用户更正，取代 1.7.5 自动全屏）。
        VirtualDisplayController.setUserControlling(true)
        if (state.value.phase == AgentOverlayPhase.RUNNING) {
            val runId = currentDisplayedRun()?.runId
            if (runId != null) {
                takeoverPausedAgent = true
                onPause(runId)
            }
        }
    }

    /**
     * 结束接管：清接管标记；[resumeAgent] 且本次暂停来自接管入口时
     * 恢复 Agent。手动暂停键路径传 false（结束接管但保持暂停）。
     * 顺序：先清 [takeoverPausedAgent] 再清标记，避免快照同步把自己
     * 的交还误判为外部清除而重复恢复。
     */
    private fun endStageTakeover(resumeAgent: Boolean) {
        val shouldResume = resumeAgent && takeoverPausedAgent
        takeoverPausedAgent = false
        VirtualDisplayController.setUserControlling(false)
        // 点「我已完成」大小不变，软件继续操作（1.7.7）。
        if (shouldResume &&
            state.value.phase != AgentOverlayPhase.FINISHED &&
            state.value.phase != AgentOverlayPhase.FAILED
        ) {
            onResume()
        }
    }

    private var stageSizeAnimator: ValueAnimator? = null

    /**
     * 单击舞台切换大小（1.6.4+1.6.5 用户定版）：非最小无论多大
     * （基准/放大/拉手/捏合任意尺寸）单击平滑缩回最小（屏宽 18%，
     * 原地，位置钳制）并记住之前大小；已是最小单击恢复之前大小/
     * 虚拟屏形态（无记录时放大到屏宽约 45%）。缩放与窗口位置/尺寸
     * 同一动画插值（560ms 缓动），内容连续形变不跳动。
     * 接管中单击仍注入应用（舞台手势层分流），不进这里。
     */
    private fun shrinkStageToMin() {
        val wm = windowManager ?: return
        val capsule = capsuleView ?: return
        val lp = capsuleParams ?: return
        if (!isStageForm()) return
        val bounds = screenBoundsAndInsets(wm)
        val density = serviceContext.resources.displayMetrics.density.coerceAtLeast(0.1f)
        val widthDp = bounds.widthHeightFirst / density
        val usableHeightDp =
            (bounds.widthHeightSecond - bounds.topInset - bounds.bottomInset) / density
        val maxScale = OverlayStageGeometry.handleMaxScale(
            screenWidthDp = widthDp,
            usableHeightDp = usableHeightDp,
            aspectRatio = virtualDisplayState.value.aspectRatio,
            edgeMarginDp = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP * 2f + 8f,
        )
        val startScale = stageScale.value
        val minScale = OverlayStageGeometry.minScale(widthDp).coerceIn(
            OverlayStageGeometry.handleMinScale(widthDp),
            maxScale,
        )
        val targetScale: Float
        if (startScale > minScale + 0.001f) {
            // 非最小：记住当前大小后缩到最小。
            preShrinkStageScale = startScale
            preShrinkStageEnlarged = stageEnlarged.value
            targetScale = minScale
            stageEnlarged.value = false
        } else {
            // 最小：恢复之前大小，无记录放大到约 45%。
            targetScale = (preShrinkStageScale?.takeIf { it > minScale + 0.001f }
                ?: OverlayStageGeometry.enlargedScale(startScale, widthDp, maxScale))
                .coerceIn(minScale, maxScale)
            stageEnlarged.value =
                preShrinkStageEnlarged || targetScale > minScale + 0.001f
        }
        if (kotlin.math.abs(startScale - targetScale) <= 0.001f) return
        val startBounds = CapsuleWindowBounds(lp.x, lp.y, lp.width, lp.height)
        val targetWidthPx = dpToPx(
            OverlayStageGeometry.stageWindowWidthDp(targetScale).roundToInt(),
        )
        val targetHeightPx = dpToPx(
            OverlayStageGeometry.stageWindowHeightDp(
                targetScale, virtualDisplayState.value.aspectRatio,
            ).roundToInt(),
        )
        // 原地放大/缩回：左上角尽量不动，超屏时钳制回安全区。
        val targetBounds = CapsuleWindowBounds(
            xPx = lp.x.coerceIn(0, (bounds.widthHeightFirst - targetWidthPx).coerceAtLeast(0)),
            yPx = lp.y.coerceIn(
                bounds.topInset,
                (bounds.widthHeightSecond - bounds.bottomInset - targetHeightPx)
                    .coerceAtLeast(bounds.topInset),
            ),
            widthPx = targetWidthPx,
            heightPx = targetHeightPx,
        )
        cancelWindowBoundsAnimator()
        settleAnimator?.cancel()
        settleAnimator = null
        stageSizeAnimator?.cancel()
        performMorphHaptic()
        stageSizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CapsuleMorphPolicy.MORPH_DURATION_MS.toLong()
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                // stageScale 状态量化写入（0.005 步进）：窗口 bounds
                // 每帧平滑插值，内容层不必每帧因倍率微变重组。
                val nextScale = startScale + (targetScale - startScale) * fraction
                val quantizedScale = (nextScale * 200f).roundToInt() / 200f
                if (stageScale.value != quantizedScale) {
                    stageScale.value = quantizedScale
                }
                fun lerp(from: Int, to: Int): Int =
                    (from + (to - from) * fraction).roundToInt()
                val nextX = lerp(startBounds.xPx, targetBounds.xPx)
                val nextY = lerp(startBounds.yPx, targetBounds.yPx)
                val nextW = lerp(startBounds.widthPx, targetBounds.widthPx)
                val nextH = lerp(startBounds.heightPx, targetBounds.heightPx)
                if (lp.x != nextX || lp.y != nextY ||
                    lp.width != nextW || lp.height != nextH
                ) {
                    lp.x = nextX
                    lp.y = nextY
                    lp.width = nextW
                    lp.height = nextH
                    runCatching { wm.updateViewLayout(capsule, lp) }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (stageSizeAnimator === animation) stageSizeAnimator = null
                    stageScale.value = targetScale
                }
            })
            start()
        }
        capsulePositionPrefs().edit().putFloat(CAPSULE_STAGE_SCALE_KEY, targetScale).apply()
    }

    /**
     * 拉手缩放：画面宽钳位在屏宽 14% 与「宽/高都不超安全区」之间，
     * 保持宽高比由窗口高按 aspectRatio 推导保证。左下角拉手 [anchorRight]
     * 时右边缘不动、左边缘移动；松手（finished）持久化尺寸与位置。
     * 拉手缩放不改变放大标记；非最小单击缩最小、最小单击恢复（1.6.5）。
     */
    private fun onStageScaleChange(requestedScale: Float, finished: Boolean, anchorRight: Boolean) {
        val wm = windowManager ?: return
        val lp = capsuleParams ?: return
        if (!finished) {
            stageSizeAnimator?.cancel()
            cancelWindowBoundsAnimator()
        }
        val bounds = screenBoundsAndInsets(wm)
        val density = serviceContext.resources.displayMetrics.density.coerceAtLeast(0.1f)
        val widthDp = bounds.widthHeightFirst / density
        val usableHeightDp =
            (bounds.widthHeightSecond - bounds.topInset - bounds.bottomInset) / density
        val minScale = OverlayStageGeometry.handleMinScale(widthDp)
        val maxScale = OverlayStageGeometry.handleMaxScale(
            screenWidthDp = widthDp,
            usableHeightDp = usableHeightDp,
            aspectRatio = virtualDisplayState.value.aspectRatio,
            edgeMarginDp = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP * 2f + 8f,
        )
        val oldWindowWidthPx = lp.width
        val rightEdgePx = lp.x + oldWindowWidthPx
        val coercedScale = requestedScale.coerceIn(minScale, maxScale)
        if (stageScale.value != coercedScale) stageScale.value = coercedScale
        if (stageActive.value) {
            updateCapsuleWindowBounds(expanding = true)
            if (anchorRight) {
                // updateCapsuleWindowBounds 已按新宽钳位；再把右边缘对回拖动前位置。
                lp.x = (rightEdgePx - lp.width).coerceIn(
                    0,
                    (bounds.widthHeightFirst - lp.width).coerceAtLeast(0),
                )
                capsuleView?.let { view -> runCatching { wm.updateViewLayout(view, lp) } }
            }
        }
        if (finished) {
            capsulePositionPrefs().edit()
                .putFloat(CAPSULE_STAGE_SCALE_KEY, stageScale.value)
                .apply()
            val anchor = OverlayCapsulePosition(lp.x, lp.y, OverlayDockEdge.NONE)
            collapsedAnchorPos = anchor
            persistCapsulePosition(anchor, bounds)
        }
    }

    private fun capsulePositionPrefs() =
        serviceContext.getSharedPreferences(CAPSULE_PREFS_NAME, Context.MODE_PRIVATE)

    private fun orientationPrefKey(): String =
        if (serviceContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "pos_landscape"
        } else {
            "pos_portrait"
        }

    private fun persistCapsulePosition(
        position: OverlayCapsulePosition,
        bounds: ScreenBoundsInfo,
    ) {
        val normalized = OverlayCapsuleLayoutPolicy.toNormalized(
            position = position,
            screenWidthPx = bounds.widthHeightFirst,
            screenHeightPx = bounds.widthHeightSecond,
            topInsetPx = bounds.topInset,
            bottomInsetPx = bounds.bottomInset,
            windowWidthPx = dpToPx(targetFullWidthDp()),
            collapsedHeightPx = dpToPx(CAPSULE_COLLAPSED_HEIGHT_DP),
        )
        capsulePositionPrefs().edit()
            .putString(orientationPrefKey(), "${normalized.xFraction}|${normalized.yFraction}|${normalized.dockEdge.name}")
            .apply()
        // dockY 同步为最近落位高度：按方向保存的位置被清掉时仍能恢复高度。
        // 监听器只对闲置秒数/停靠位置变化动作，dockY 回写不会引发重排或移位。
        val settings = OverlaySettingsStore.current(serviceContext)
        if (kotlin.math.abs(settings.dockY - normalized.yFraction) > 0.001f) {
            OverlaySettingsStore.update(serviceContext) {
                it.copy(dockY = normalized.yFraction)
            }
        }
    }

    /**
     * 回对话：先收起展开区（窗口由胶囊收起动画结束回调缩回，舞台同步收起），
     * 再由服务打开 Next 并定位当前显示任务的会话；任务本身不暂停、不停止。
     */
    private fun returnToConversationFromCapsule() {
        // 完成态回对话必须先定位会话再收尾，统一走完成小球点按路径。
        if (completionBall.value) {
            onCompletionBallTap()
            return
        }
        onCapsuleInteraction?.invoke()
        capsuleExpanded.value = false
        stageActive.value = false
        VirtualDisplayController.setStageExpanded(false)
        scheduleIdleCollapse()
        onReturnToConversation(currentDisplayedRun())
    }

    /**
     * 结果卡片是任务结束后的停留界面，系统返回应先关闭它，而不是退回底下的应用。
     * 窗口需可获焦才能收到返回；卡片外仍是 FLAG_NOT_TOUCH_MODAL，触摸照常穿透到下层。
     */
    private fun registerResultCardBack(view: View) {
        unregisterResultCardBack()
        val dispatcher = view.findOnBackInvokedDispatcher() ?: run {
            AndroidAgentLogger.warn("Agent runtime result card back dispatcher unavailable")
            return
        }
        val resultRun = currentDisplayedRun()
        val callback = OnBackInvokedCallback { onDismissResult(resultRun) }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        resultCardBack = dispatcher to callback
    }

    private fun unregisterResultCardBack() {
        val (dispatcher, callback) = resultCardBack ?: return
        resultCardBack = null
        runCatching { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun createOverlayComposeView(content: @Composable () -> Unit): ComposeView =
        ComposeView(overlayContext()).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)
            setContent {
                val appearance by AppearanceSettingsRepository.settingsFlow()
                    .collectAsStateWithLifecycle(initialValue = AppearanceSettings())
                AgentAppTheme(
                    appearance = appearance,
                    applyInterfaceScale = false,
                ) {
                    // 部分 ROM 会给 TYPE_ACCESSIBILITY_OVERLAY 分配软件 Canvas；Miuix 的
                    // RuntimeShader 只检查系统版本，因此系统浮层统一使用无 RuntimeShader 的圆角回退。
                    CompositionLocalProvider(
                        LocalSquircleEnabled provides false,
                    ) {
                        content()
                    }
                }
            }
        }

    /**
     * 胶囊窗口使用固定宽度与分档高度，动画只在窗口内进行。
     * WRAP_CONTENT 会让每一帧的尺寸变化都触发 WindowManager 重新布局整个窗口，这是卡顿的来源；
     * 但窗口内透明区域同样会吞掉触摸（包括 Agent 自己注入的点击），所以高度只在需要时扩大。
     */
    private fun capsuleLayoutParams(initialPos: OverlayCapsulePosition): WindowManager.LayoutParams {
        val isDocked = initialPos.dockEdge != OverlayDockEdge.NONE
        val widthDp = if (isDocked) CAPSULE_DOCKED_WIDTH_DP else targetFullWidthDp()
        // 虚拟屏任务初始舞台：窗口高即舞台窗口高（含阴影边距）。
        val heightDp = when {
            isDocked -> CAPSULE_DOCKED_HEIGHT_DP
            isStageForm() -> stageWindowHeightDp()
            else -> CAPSULE_COLLAPSED_HEIGHT_DP
        }
        return WindowManager.LayoutParams(
            dpToPx(widthDp),
            dpToPx(heightDp),
            overlayType(),
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialPos.xPx
            y = initialPos.yPx
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
    }

    private fun statusBarHeightPx(): Int {
        val metrics = (overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?.currentWindowMetrics ?: return dpToPx(28)
        return metrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            .top
            .takeIf { it > 0 } ?: dpToPx(28)
    }

    private fun resultCardLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            resultCardWindowHeightPx(),
            overlayType(),
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // 半屏底部居中，窗口外触摸穿透
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

    private fun overlayType(): Int =
        // 无障碍服务可用时用 TYPE_ACCESSIBILITY_OVERLAY（免 SYSTEM_ALERT_WINDOW 权限，且截图
        // filterValidWindows 可过滤）；需用无障碍服务 context 创建，否则 BadTokenException
        if (AgentAccessibilityService.current() != null) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

    private fun overlayContext(): Context =
        AgentAccessibilityService.current() ?: serviceContext

    @Suppress("DEPRECATION")
    private fun glowLayoutParams(): WindowManager.LayoutParams {
        // 真实屏幕高度（含状态栏 + 导航栏），MATCH_PARENT 在部分设备不含系统栏
        val realHeight = runCatching {
            val point = Point()
            @Suppress("DEPRECATION")
            windowManager?.defaultDisplay?.getRealSize(point)
            point.y
        }.getOrDefault(WindowManager.LayoutParams.MATCH_PARENT)
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            realHeight,
            overlayType(),
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // 全屏覆盖（含状态栏/导航栏），触摸穿透不拦截页面操作；
            // TYPE_ACCESSIBILITY_OVERLAY 让 takeScreenshotOfWindow 过滤掉，对 Agent 透明
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            // 非应用窗口默认按系统栏与挖孔收缩窗口框，光带画出的圆角就会整体下移，和物理屏幕角错位。
            // 显式不避让任何 inset，窗口原点才与屏幕原点重合，Display 上报的圆角半径才对得上。
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    /**
     * 屏幕四角的物理圆角半径。光效窗口覆盖整屏，直接取 Display 上报的值；
     * 部分 ROM 不上报时用 0，兜底按常见大圆角机型估一个保守值，宁可略小也不让光带越出屏幕。
     */
    private fun screenCornerRadii(): ScreenCornerRadii {
        val display = (overlayContext().getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val fallback = dpToPx(FALLBACK_SCREEN_CORNER_DP).toFloat()
        fun radius(position: Int): Float =
            display?.getRoundedCorner(position)?.radius?.takeIf { it > 0 }?.toFloat() ?: fallback
        return ScreenCornerRadii(
            topLeft = radius(RoundedCorner.POSITION_TOP_LEFT),
            topRight = radius(RoundedCorner.POSITION_TOP_RIGHT),
            bottomRight = radius(RoundedCorner.POSITION_BOTTOM_RIGHT),
            bottomLeft = radius(RoundedCorner.POSITION_BOTTOM_LEFT),
        )
    }

    private fun resultCardWindowHeightPx(): Int =
        (serviceContext.resources.displayMetrics.heightPixels * RESULT_CARD_HEIGHT_RATIO).toInt()

    private fun dpToPx(dp: Int): Int =
        (dp * serviceContext.resources.displayMetrics.density).toInt()

    private companion object {
        const val RESULT_CARD_HEIGHT_RATIO = 0.5f
        const val CAPSULE_WINDOW_WIDTH_DP = 272
        const val CAPSULE_STAGE_WINDOW_WIDTH_DP = 324
        const val CAPSULE_COLLAPSED_HEIGHT_DP = 68
        const val CAPSULE_CONTROLS_HEIGHT_DP = 124
        const val CAPSULE_BALL_WINDOW_DP = 64
        /** 小球点按变胶囊移动到顶部中心的 morph 时长（跨屏移动略慢于形变档 560ms）。 */
        const val CAPSULE_BALL_TO_TOP_CENTER_MS = 680
        const val CAPSULE_STAGE_SCALE_KEY = "vd_stage_scale"
        const val CAPSULE_SUPPLEMENT_HEIGHT_DP = 260
        const val CAPSULE_DOCKED_WIDTH_DP = 36
        const val CAPSULE_DOCKED_HEIGHT_DP = 76
        const val CAPSULE_DOCK_TRIGGER_DP = 48
        const val CAPSULE_PREFS_NAME = "eta_overlay_capsule_pos"
        /** 上次已应用到胶囊位置的停靠设置（OverlayDockSide.wire），与当前设置比对决定是否重新落位。 */
        const val APPLIED_DOCK_KEY = "applied_dock"
        const val APPLIED_DOCK_PENDING = "pending"
        const val CAPSULE_DOCK_EDGE_MARGIN_DP = 12
        /** 注入点击只是一个点，目标控件常贴着胶囊边缘，判定范围向外多留一点。 */
        const val CAPSULE_CLEARANCE_SLOP_DP = 8
        const val FALLBACK_SCREEN_CORNER_DP = 28
    }
}
