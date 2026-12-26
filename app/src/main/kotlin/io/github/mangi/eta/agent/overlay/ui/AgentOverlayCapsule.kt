package io.github.mangi.eta.agent.overlay.ui

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.CapsuleAppIconPolicy
import io.github.mangi.eta.agent.overlay.CapsuleCompletionPolicy
import io.github.mangi.eta.agent.overlay.CapsuleMorphPolicy
import io.github.mangi.eta.agent.overlay.SuckInPolicy
import io.github.mangi.eta.agent.overlay.CapsuleTimingPolicy
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.overlay.OverlayStageGeometry
import io.github.mangi.eta.agent.overlay.OverlayTopCorner
import io.github.mangi.eta.agent.overlay.localizedText
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplaySnapshot
import io.github.mangi.eta.ui.animation.MotionTokens
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlin.math.hypot
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets

/**
 * 顶部状态胶囊：收起时只显示一句当前步骤（后台虚拟屏激活时右侧镶嵌 18×32.dp 实时微缩镜），
 * 点击展开补充、暂停、停止及画廊装裱式虚拟屏交互视窗。
 * 位置固定在状态栏下方居中，不随 Agent 的点击位置移动，避免和目标控件重叠。
 * 状态文字只在语义变化时以上滑淡入切换，流式正文不进入胶囊。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun AgentOverlayCapsule(
    state: AgentOverlayState,
    expanded: Boolean,
    yielded: Boolean,
    onToggleExpanded: () -> Unit,
    onCollapsedSettled: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    /** 回到 Next 对话页并定位当前会话（任务继续运行，不暂停不停止）。 */
    onReturnToConversation: () -> Unit = {},
    onSupplementModeChange: (Boolean) -> Unit,
    onSupplement: (String) -> Unit,
    virtualDisplay: VirtualDisplaySnapshot = VirtualDisplaySnapshot.Inactive,
    /**
     * 虚拟屏舞台形态（宿主状态机 STAGE/STAGE_ENLARGED）：与胶囊展开
     * 控制行 [expanded] 相互独立——舞台上无按键，胶囊点按只展开控制行，
     * 进舞台靠任务初始或把小球/胶囊拖离角落。
     */
    stageActive: Boolean = false,
    /** 主屏前台应用包名（宿主已过滤自包名/桌面）；虚拟屏未激活时小球/贴边耳徽标取它。 */
    foregroundPackageName: String? = null,
    idleOpacity: Float = 1f,
    onTapStageShrinkToMin: () -> Unit = {},
    onToggleStageMute: () -> Unit = {},
    /** 长按舞台/控制行按键切换用户接管（true）/交还 Agent（false）。 */
    onTakeoverChange: (Boolean) -> Unit = {},
    /** 接管中舞台点按/滑动的归一化坐标，宿主注入虚拟屏。 */
    onUserTap: (Float, Float) -> Unit = { _, _ -> },
    onUserSwipe: (Float, Float, Float, Float, Int) -> Unit = { _, _, _, _, _ -> },
    dockEdge: OverlayDockEdge = OverlayDockEdge.NONE,
    /** 当前任务开始时刻（epoch ms）；null 时不显示计时。 */
    taskStartedAtEpochMs: Long? = null,
    /** 任务完成时刻；非 null 时停表显示最终用时。 */
    taskFinishedAtEpochMs: Long? = null,
    /** 闲置超时缩成的小球形态（与贴边停靠耳区分）。 */
    autoCollapsedBall: Boolean = false,
    /**
     * morph 锚点在窗口宽度中的相对位置（0 = 贴左，1 = 贴右，0.5 = 居中），
     * 宿主按胶囊/小球当前行程分数传入；morph 全程该锚点在屏幕上不动。
     */
    morphAnchorFraction: Float = 0.5f,
    /** 本次 morph 完整行程时长（形变 560ms，完成收球移动 800ms），与宿主窗口动画同步。 */
    morphFullDurationMs: Int = CapsuleMorphPolicy.MORPH_DURATION_MS,
    /** 宿主强制落定/取消 morph 时递增；胶囊内进度同步落定到目标形态。 */
    morphSnapGeneration: Int = 0,
    /** 收起胶囊的窗口宽度（dp），morph 时胶囊层按此固定尺寸测量不被窗口裁切挤压。 */
    collapsedWindowWidthDp: Int = 272,
    /** 完成停留结束后的淡出阶段：窗口由宿主在动画结束后移除。 */
    dismissing: Boolean = false,
    expandUpward: Boolean = false,
    onDragStart: () -> Unit = {},
    onDragTotal: (Float, Float) -> Unit = { _, _ -> },
    onDragEnd: () -> Unit = {},
    /** 舞台双指捏合打断拖动：宿主清磁吸停留原地，不走松手吸入。 */
    onStageDragCancel: () -> Unit = {},
    onUndock: () -> Unit = {},
    onResetPosition: () -> Unit = {},
    /** 虚拟屏画面缩放倍率（画面宽 / 基准宽），宿主负责钳位与持久化。 */
    stageScale: Float = 1f,
    onStageScaleChange: (Float, Boolean, Boolean) -> Unit = { _, _, _ -> },
    /** 舞台拖动磁吸中的角落与强度（0–1）；null = 不在磁吸区。 */
    magneticCorner: OverlayTopCorner? = null,
    magneticStrength: Float = 0f,
    /**
     * 舞台松手被吸入的锚点：非 null 时本次 morph 是吸入动画——舞台朝
     * 该锚点拉伸/扭曲/收缩淡入；左右角随后小球弹性弹出吸附，顶部
     * 中心则变胶囊吸附（[suckToCapsule]）。
     */
    suckInCorner: OverlayTopCorner? = null,
    /** 舞台吸入顶部中心变胶囊进行中：吸入进度独立动画，宿主同步缩窗。 */
    suckToCapsule: Boolean = false,
    /** 每次吸入变胶囊递增，吸入进度据此从 0 重播。 */
    suckGeneration: Int = 0,
    /**
     * 虚拟屏任务初始进舞台的 snap 代次：宿主在虚拟屏激活初始进入
     * 舞台时递增，本层据此把舞台形变值直接落定（不播胶囊→舞台
     * morph），任务开始直接是虚拟屏、无胶囊过渡闪现。用户拖动
     * 进舞台不递增，仍播 560ms 形变。
     */
    stageSnapGeneration: Int = 0,
) {
    // 初始即舞台（虚拟屏已激活时挂载）：直接显示，不播入场滑动/淡入；
    // 胶囊初始仍走入场动画。
    var visible by remember {
        mutableStateOf(stageActive && virtualDisplay.active)
    }
    LaunchedEffect(Unit) { visible = true }
    var supplementMode by remember { mutableStateOf(false) }
    val supplementText = remember { TextFieldState() }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    fun setSupplementMode(enabled: Boolean) {
        onSupplementModeChange(enabled)
        supplementMode = enabled
        if (!enabled) supplementText.clearText()
    }

    // 收起键盘后再切换窗口焦点，避免输入法在窗口失焦瞬间闪退或残留。
    fun leaveSupplementMode(then: () -> Unit = {}) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        scope.launch {
            delay(80)
            setSupplementMode(false)
            then()
        }
    }

    LaunchedEffect(expanded) {
        if (!expanded && supplementMode) leaveSupplementMode()
    }

    // 舞台形态：宿主舞台标记 + 虚拟屏激活 + 非补充面板。此时窗口就是
    // 虚拟屏画面加一圈阴影边距（无胶囊表面/表头/内边距、无任何按键）；
    // 补充面板是胶囊子态，关闭后回胶囊控制行。形态转换表见
    // OverlayFormStateMachine。
    val stageForm = stageActive && virtualDisplay.active && !supplementMode
    // 接管只在舞台形态存续：变小球/胶囊/补充面板即自动交还 Agent，
    // 不留看不见的接管把 Agent 一直暂停。控制行按键进接管时宿主先
    // 切舞台再置接管标记，不会被本效应误交还。
    LaunchedEffect(stageForm, virtualDisplay.userControlling) {
        if (!stageForm && virtualDisplay.userControlling) {
            onTakeoverChange(false)
        }
    }
    val stageWidthDp = OverlayStageGeometry.stageWindowWidthDp(stageScale)
    val stageHeightDp = OverlayStageGeometry.stageWindowHeightDp(
        stageScale, virtualDisplay.aspectRatio,
    )
    // 初始进舞台 snap 判定：代次变化的那一帧形变值直接落定，
    // 表头/画面区也不播展开收起动画；代次记忆在副作用里更新，
    // 之后的用户形变（拖动进出舞台）恢复 560ms morph。
    var lastStageSnapGeneration by remember { mutableStateOf(stageSnapGeneration) }
    val snapStageTransition = stageSnapGeneration != lastStageSnapGeneration
    LaunchedEffect(stageSnapGeneration) {
        lastStageSnapGeneration = stageSnapGeneration
    }
    // 胶囊表面 → 舞台画面的 morph 进度：表面/边框/阴影/内边距随之淡出收拢，
    // 表头同步收起，画面铺满窗口；反向（补充面板/虚拟屏结束）同曲线恢复。
    // Animatable 只在绘制/布局阶段读取，形变帧不重组整胶囊。
    val stageProgress = remember { Animatable(if (stageForm) 1f else 0f) }
    LaunchedEffect(stageForm, stageSnapGeneration) {
        val target = if (stageForm) 1f else 0f
        if (snapStageTransition && stageForm) {
            stageProgress.snapTo(target)
        } else if (stageProgress.value != target) {
            stageProgress.animateTo(target, overlayMorphSpec())
        }
    }
    // 舞台吸入顶部中心变胶囊的吸入进度（0 = 舞台，1 = 已吸入）：与宿主
    // 窗口 bounds 动画同为 SuckInPolicy.SUCK_DURATION_MS 同曲线；吸入
    // 后段宿主切回胶囊形态，表头交叉淡入接管。
    val suckProgress = remember { Animatable(0f) }
    LaunchedEffect(suckGeneration, suckToCapsule) {
        if (!suckToCapsule) {
            suckProgress.snapTo(0f)
            return@LaunchedEffect
        }
        suckProgress.snapTo(0f)
        suckProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = SuckInPolicy.SUCK_DURATION_MS,
                easing = MotionTokens.Easing,
            ),
        )
    }

    // 胶囊 ↔ 小球 morph 进度（0 = 胶囊，1 = 小球）：形变档 560ms 缓出，
    // 与宿主窗口 bounds 动画同曲线同时长；中途反向按剩余距离等比缩短。
    // 进度只在 graphicsLayer（绘制阶段）被读取，不触发整胶囊重组；
    // morphAnimating / morphSettledBall 只在动画两端各变化一次；morphing 同步派生，
    // 目标形态一变就进入双层 morph 渲染，不等副作用启动，避免首帧锚点漂移。
    // 舞台 → 小球（磁吸/完成）morph 期间 stageActive 保持 true，
    // 源层就是舞台画面本身，与小球层交叉淡入；落定后宿主再收 expanded。
    val morphTargetBall = autoCollapsedBall
    val morphProgress = remember { Animatable(if (morphTargetBall) 1f else 0f) }
    var morphSettledBall by remember { mutableStateOf(morphTargetBall) }
    var morphAnimating by remember { mutableStateOf(false) }
    // 初始进舞台 snap 帧不进双层 morph（小球/胶囊源层不闪现），
    // morph 进度由宿主 snap 代次同步落定。
    val morphing = dockEdge == OverlayDockEdge.NONE && !snapStageTransition &&
        (morphAnimating || morphSettledBall != morphTargetBall)
    // 时长纳入 key：闲置收缩中途任务完成改道 800ms 时，内容动画与窗口同步重启续播。
    LaunchedEffect(morphTargetBall, dockEdge, morphFullDurationMs) {
        if (dockEdge != OverlayDockEdge.NONE) {
            // 贴边停靠不走 morph：直接落定胶囊态，避免停靠内容被 morph 层裁切。
            morphProgress.snapTo(0f)
            morphSettledBall = false
            morphAnimating = false
            return@LaunchedEffect
        }
        val target = if (morphTargetBall) 1f else 0f
        if (morphProgress.value == target) {
            morphSettledBall = morphTargetBall
            morphAnimating = false
            return@LaunchedEffect
        }
        morphAnimating = true
        morphProgress.animateTo(
            targetValue = target,
            animationSpec = tween(
                durationMillis = CapsuleMorphPolicy.scaledDurationMs(
                    fullDurationMs = morphFullDurationMs,
                    fromProgress = morphProgress.value,
                    toProgress = target,
                ).toInt(),
                easing = MotionTokens.Easing,
            ),
        )
        morphSettledBall = morphTargetBall
        morphAnimating = false
    }
    var lastMorphSnapGeneration by remember { mutableStateOf(morphSnapGeneration) }
    LaunchedEffect(morphSnapGeneration) {
        if (morphSnapGeneration == lastMorphSnapGeneration) return@LaunchedEffect
        lastMorphSnapGeneration = morphSnapGeneration
        // 拖动抓取/复位等宿主落定：内容进度与窗口 bounds 一起落定，不残留交叉淡化。
        morphProgress.snapTo(if (morphTargetBall) 1f else 0f)
        morphSettledBall = morphTargetBall
        morphAnimating = false
    }

    // 为 Agent 手势让路：使用平滑减速曲线，不用弹簧回弹。
    val clearance by animateFloatAsState(
        targetValue = if (yielded) 1f else 0f,
        animationSpec = if (yielded) {
            MotionTokens.fast()
        } else {
            MotionTokens.exit()
        },
        label = "capsule_clearance",
    )
    val accent by animateColorAsState(overlayPhaseAccent(state.phase), MotionTokens.fast(), label = "capsule_accent")
    // 徽标应用图标包名：虚拟屏激活取虚拟屏内应用，否则取主屏前台应用；胶囊本体固定枫叶不取它。
    val iconPackageName = CapsuleAppIconPolicy.resolveIconPackage(
        virtualDisplayActive = virtualDisplay.active,
        virtualDisplayPackage = virtualDisplay.packageName,
        foregroundPackage = foregroundPackageName,
    )
    val statusText = state.status.localizedText()
    val expandDescription = stringResource(R.string.overlay_capsule_toggle, statusText)
    // 完成小球点按回对话而非展开，语义文案同步切换。
    val returnDescription = stringResource(R.string.overlay_return_to_conversation)
    val ballDescription = if (
        CapsuleCompletionPolicy.ballTapAction(state.phase) ==
        CapsuleCompletionPolicy.BallTapAction.RETURN_TO_CONVERSATION
    ) {
        "$statusText. $returnDescription"
    } else {
        expandDescription
    }
    // 展开进度只驱动绘制层的透明度与位移，不参与测量；控制区用 AnimatedVisibility 只在两端各测一次。
    val expansion by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = overlayMorphSpec(),
        label = "capsule_expansion",
        finishedListener = { value -> if (value == 0f) onCollapsedSettled() },
    )

    // 胶囊宽/圆角同样用 Animatable（dp 数值）：宽在布局阶段读取、
    // 圆角在 graphicsLayer/drawBehind 读取，形变帧只 relayout/redraw。
    val targetCapsuleWidthDp = when {
        stageForm -> stageWidthDp
        virtualDisplay.active -> MicroLensCapsuleWidth.value
        else -> DefaultCapsuleWidth.value
    }
    val capsuleWidthAnim = remember { Animatable(targetCapsuleWidthDp) }
    LaunchedEffect(targetCapsuleWidthDp, stageSnapGeneration) {
        // 舞台形态宽不参与布局（画面铺满窗口），直接同步落定，
        // 拉手缩放/单击缩到最小时不追赶动画；退出舞台时再 morph 回胶囊宽。
        if (stageForm || snapStageTransition) {
            if (kotlin.math.abs(capsuleWidthAnim.value - targetCapsuleWidthDp) > 0.5f) {
                capsuleWidthAnim.snapTo(targetCapsuleWidthDp)
            }
        } else if (capsuleWidthAnim.value != targetCapsuleWidthDp) {
            capsuleWidthAnim.animateTo(targetCapsuleWidthDp, overlayMorphSpec())
        }
    }
    // morph 收缩时圆角同步过渡到小球半径（28dp），展开时反向回到胶囊圆角。
    val targetCapsuleCornerDp = when {
        morphTargetBall -> BallCorner.value
        stageForm -> StageOuterCorner.value
        else -> CapsuleCorner.value
    }
    val capsuleCornerAnim = remember { Animatable(targetCapsuleCornerDp) }
    LaunchedEffect(targetCapsuleCornerDp, stageSnapGeneration) {
        if (snapStageTransition && stageForm) {
            capsuleCornerAnim.snapTo(targetCapsuleCornerDp)
        } else if (capsuleCornerAnim.value != targetCapsuleCornerDp) {
            capsuleCornerAnim.animateTo(targetCapsuleCornerDp, overlayMorphSpec())
        }
    }

    AnimatedVisibility(
        visible = visible && !virtualDisplay.materializingToMain && !dismissing,
        enter = slideInVertically(MotionTokens.standard()) { -it } +
            fadeIn(MotionTokens.standard()),
        // 破壁移交隐藏走退出档；任务完成淡出为例外：750ms 淡出+轻微缩放/上移。
        exit = if (dismissing) {
            slideOutVertically(
                tween(
                    durationMillis = CapsuleTimingPolicy.COMPLETION_FADE_MS.toInt(),
                    easing = MotionTokens.Easing,
                ),
            ) { -it / 3 } +
                scaleOut(
                    tween(
                        durationMillis = CapsuleTimingPolicy.COMPLETION_FADE_MS.toInt(),
                        easing = MotionTokens.Easing,
                    ),
                    targetScale = 0.92f,
                    transformOrigin = TransformOrigin(0.5f, 0f),
                ) +
                fadeOut(
                    tween(
                        durationMillis = CapsuleTimingPolicy.COMPLETION_FADE_MS.toInt(),
                        easing = MotionTokens.Easing,
                    ),
                )
        } else {
            slideOutVertically(MotionTokens.exit()) { -it } +
                fadeOut(MotionTokens.exit())
        },
    ) {
        val surfaceStyle = rememberAgentOverlaySurfaceStyle()
        val ballLayer: @Composable (Modifier) -> Unit = { layerModifier ->
            CapsuleIdleBall(
                modifier = layerModifier,
                morphProgress = { morphProgress.value },
                state = state,
                accent = accent,
                iconPackageName = iconPackageName,
                idleOpacity = idleOpacity,
                clearance = { clearance },
                taskStartedAtEpochMs = taskStartedAtEpochMs,
                taskFinishedAtEpochMs = taskFinishedAtEpochMs,
                surfaceStyle = surfaceStyle,
                dismissing = dismissing,
                suckInCorner = suckInCorner,
                contentDescription = ballDescription,
                onTap = onUndock,
                onLongPress = onResetPosition,
                onDragStart = onDragStart,
                onDragTotal = onDragTotal,
                onDragEnd = onDragEnd,
            )
        }
        // 舞台形态不透明且无表面：画面贴边铺满，不吃闲置半隐 alpha，
        // 胶囊表面/光泽/边框/阴影随 stageProgress 淡出，不留白色外框。
        val stageOpaque = stageForm
        val anchorBottom = expandUpward && expanded && !stageForm
        // 内边距 Animatable（dp 数值）在布局阶段读取，形变帧只 relayout。
        val capsulePaddingHAnim = remember {
            Animatable(if (stageForm) 0f else 12f)
        }
        val capsulePaddingVAnim = remember {
            Animatable(if (stageForm) 0f else 6f)
        }
        LaunchedEffect(stageForm, stageSnapGeneration) {
            val targetH = if (stageForm) 0f else 12f
            val targetV = if (stageForm) 0f else 6f
            if (snapStageTransition && stageForm) {
                capsulePaddingHAnim.snapTo(targetH)
                capsulePaddingVAnim.snapTo(targetV)
            } else {
                // 横纵内边距并行形变，与表面/表头同为 560ms。
                coroutineScope {
                    launch {
                        if (capsulePaddingHAnim.value != targetH) {
                            capsulePaddingHAnim.animateTo(targetH, overlayMorphSpec())
                        }
                    }
                    launch {
                        if (capsulePaddingVAnim.value != targetV) {
                            capsulePaddingVAnim.animateTo(targetV, overlayMorphSpec())
                        }
                    }
                }
            }
        }
        val capsuleLayer: @Composable (Modifier) -> Unit = { layerModifier ->
            Box(
                modifier = layerModifier,
                contentAlignment = if (anchorBottom) Alignment.BottomCenter else Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .animatedPadding(capsulePaddingHAnim, capsulePaddingVAnim)
                        .then(
                            if (stageForm) Modifier.fillMaxSize()
                            else Modifier.animatedWidth(capsuleWidthAnim),
                        )
                        .graphicsLayer {
                            // morph 进度只在绘制阶段读取：表面 alpha/缩放随进度过渡，
                            // 不重组胶囊内容；锚点为变换原点，贴边侧不动。
                            val morph = morphProgress.value
                            val suckCorner = suckInCorner
                            if (suckCorner != null && stageForm &&
                                (morphTargetBall || suckToCapsule)
                            ) {
                                // 吸入黑洞：舞台朝锚点拉长、纵向挤压、扭转，
                                // 收缩淡入锚点（变换原点在锚点侧顶角/顶部
                                // 中心）。变小球进度走 morph，变胶囊走独立
                                // 吸入进度，两者同为 1000ms。
                                val suck = if (morphTargetBall) morph else suckProgress.value
                                scaleX = SuckInPolicy.stageScaleX(suck)
                                scaleY = SuckInPolicy.stageScaleY(suck)
                                rotationZ = (when (suckCorner) {
                                    OverlayTopCorner.LEFT -> -1f
                                    OverlayTopCorner.RIGHT -> 1f
                                    // 顶部中心对称吸入，不扭转。
                                    OverlayTopCorner.CENTER -> 0f
                                }) * SuckInPolicy.stageRotationDegrees(suck)
                                alpha = SuckInPolicy.stageAlpha(suck)
                                transformOrigin = TransformOrigin(
                                    pivotFractionX = when (suckCorner) {
                                        OverlayTopCorner.LEFT -> 0f
                                        OverlayTopCorner.RIGHT -> 1f
                                        OverlayTopCorner.CENTER -> 0.5f
                                    },
                                    pivotFractionY = 0f,
                                )
                            } else {
                                val shrink = (1f - 0.08f * clearance) * (1f - 0.06f * morph)
                                scaleX = shrink
                                scaleY = shrink
                                translationY = (if (anchorBottom) {
                                    12.dp.toPx()
                                } else {
                                    -12.dp.toPx()
                                }) * clearance
                                alpha = (1f - clearance) *
                                    (if (stageOpaque) 1f else idleOpacity) *
                                    CapsuleMorphPolicy.capsuleSurfaceAlpha(morph)
                                transformOrigin = if (morphing) {
                                    TransformOrigin(morphAnchorFraction, 0.5f)
                                } else {
                                    TransformOrigin(0.5f, if (anchorBottom) 1f else 0f)
                                }
                            }
                            outsets = balanceCapsuleShadowOutsets()
                            // 圆角裁剪在图层阶段随形变值更新，不重组。
                            shape = RoundedCornerShape(capsuleCornerAnim.value.dp)
                            clip = true
                        }
                        // 阴影统一（2.1.8）：余额胶囊同款同参数，绘制阶段读形变值，
                        // 随进舞台淡出（舞台自带整圈阴影）。
                        .balanceCapsuleDropShadow(
                            cornerRadius = { capsuleCornerAnim.value.dp },
                            elevationDp = { 6f * (1f - stageProgress.value) },
                        )
                        .drawBehind {
                            // 胶囊表面底色/光泽/边框在绘制阶段随
                            // stageProgress 淡出，进舞台不留白色外框。
                            val progress = stageProgress.value
                            if (progress < 1f) {
                                val cornerPx = capsuleCornerAnim.value.dp.toPx()
                                val corner = CornerRadius(cornerPx, cornerPx)
                                drawRoundRect(
                                    color = surfaceStyle.capsuleFill.copy(
                                        alpha = surfaceStyle.capsuleFill.alpha *
                                            (1f - progress),
                                    ),
                                    cornerRadius = corner,
                                )
                                if (!stageOpaque) {
                                    surfaceStyle.capsuleSheenBrush?.let { brush ->
                                        drawRoundRect(
                                            brush = brush,
                                            cornerRadius = corner,
                                        )
                                    }
                                }
                                val borderPx = surfaceStyle.capsuleBorderWidth
                                    .toPx() * (1f - progress)
                                if (borderPx > 0f) {
                                    val half = borderPx / 2f
                                    drawRoundRect(
                                        brush = surfaceStyle.capsuleBorderBrush,
                                        topLeft = Offset(half, half),
                                        size = Size(
                                            size.width - borderPx,
                                            size.height - borderPx,
                                        ),
                                        cornerRadius = CornerRadius(
                                            (cornerPx - half).coerceAtLeast(0f),
                                            (cornerPx - half).coerceAtLeast(0f),
                                        ),
                                        style = Stroke(width = borderPx),
                                    )
                                }
                            }
                        },
                ) {
                    val headerRow: @Composable () -> Unit = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .capsuleRawTouchHandler(
                                    enabled = !supplementMode,
                                    onTap = onToggleExpanded,
                                    onLongPress = onResetPosition,
                                    onDragStart = onDragStart,
                                    onDragTotal = onDragTotal,
                                    onDragEnd = onDragEnd,
                                )
                                .semantics { contentDescription = expandDescription }
                                .padding(
                                    start = 13.dp,
                                    end = 13.dp,
                                    top = 9.5.dp,
                                    bottom = 9.5.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 胶囊图标固定为 Next 自身枫叶（与小球/贴边耳同一标记），
                            // 不再跟随目标应用；执行中呼吸、完成停呼吸换绿勾徽标，
                            // 目标应用信息由小球徽标与虚拟屏信息片承载。
                            MapleLeafMark(
                                phase = state.phase,
                                dismissing = dismissing,
                                leafSize = 24.dp,
                                showCompletionCheck = CapsuleCompletionPolicy
                                    .shouldShowCheckBadge(state.phase),
                                badgePackageName = null,
                                badgeSize = 12.dp,
                                badgeOffsetX = 2.dp,
                                badgeOffsetY = 2.dp,
                                badgeBorderColor = surfaceStyle.capsuleFill,
                                accent = accent,
                                amplitude = 0.7f,
                            )
                            Spacer(Modifier.width(9.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                AnimatedContent(
                                    targetState = statusText,
                                    transitionSpec = {
                                        (slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220))) togetherWith
                                            (slideOutVertically(MotionTokens.exit()) { -it / 2 } + fadeOut(MotionTokens.exit())) using
                                            SizeTransform(clip = true) { _, _ -> MotionTokens.SpatialSize }
                                    },
                                    label = "capsule_status",
                                ) { text ->
                                    Text(
                                        text = text,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                ThoughtLine(thought = state.thought.takeIf { state.phase == AgentOverlayPhase.RUNNING }.orEmpty())
                            }
                            if (taskStartedAtEpochMs != null) {
                                Spacer(Modifier.width(8.dp))
                                CapsuleElapsedTimeText(
                                    startedAtEpochMs = taskStartedAtEpochMs,
                                    finishedAtEpochMs = taskFinishedAtEpochMs,
                                )
                            }
                            AnimatedVisibility(
                                visible = virtualDisplay.active && !expanded,
                                enter = scaleIn(MotionTokens.standard(), initialScale = 0.8f) +
                                    fadeIn(MotionTokens.standard()),
                                exit = scaleOut(MotionTokens.exit(), targetScale = 0.8f) +
                                    fadeOut(MotionTokens.exit()),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Spacer(Modifier.width(8.dp))
                                    VirtualDisplayMicroLens(
                                        snapshot = virtualDisplay,
                                        accent = accent,
                                    )
                                }
                            }
                        }
                        }
                    }

                    val expandedSection: @Composable ColumnScope.() -> Unit = {
                        AnimatedVisibility(
                            visible = expanded || stageForm,
                            modifier = if (stageForm) {
                                Modifier.weight(1f).fillMaxWidth()
                            } else {
                                Modifier
                            },
                            // 初始进舞台直接落定画面区，不播展开动画。
                            enter = if (snapStageTransition && stageForm) {
                                androidx.compose.animation.EnterTransition.None
                            } else {
                                expandVertically(
                                    overlayMorphSpec(),
                                    expandFrom = if (anchorBottom) {
                                        Alignment.Bottom
                                    } else {
                                        Alignment.Top
                                    },
                                    clip = true,
                                ) + fadeIn(overlayMorphSpec())
                            },
                            exit = shrinkVertically(
                                overlayMorphSpec(),
                                shrinkTowards = if (anchorBottom) Alignment.Bottom else Alignment.Top,
                                clip = true,
                            ) + fadeOut(overlayMorphSpec()),
                        ) {
                            Column(
                                modifier = Modifier
                                    .then(if (stageForm) Modifier.fillMaxSize() else Modifier)
                                    .padding(
                                        start = if (stageForm) 0.dp else 12.dp,
                                        end = if (stageForm) 0.dp else 12.dp,
                                        top = if (stageForm) 0.dp else if (anchorBottom) 12.dp else 0.dp,
                                        bottom = if (stageForm) 0.dp else if (anchorBottom) 4.dp else 12.dp,
                                    )
                                    .graphicsLayer {
                                        // 舞台形态不吃展开位移（expanded 与舞台独立）。
                                        translationY = if (stageForm) {
                                            0f
                                        } else {
                                            (1f - expansion) *
                                                (if (anchorBottom) 6.dp.toPx() else -6.dp.toPx())
                                        }
                                    },
                            ) {
                                if (stageForm) {
                                    // 整个舞台就是画面（加阴影边距），无任何按键；
                                    // 控制按键只在胶囊形态的控制行里。
                                    VirtualDisplayStageSection(
                                        snapshot = virtualDisplay,
                                        accent = accent,
                                        isPaused = state.phase == AgentOverlayPhase.PAUSED,
                                        onTapStageShrinkToMin = onTapStageShrinkToMin,
                                        onToggleMute = onToggleStageMute,
                                        onTakeoverChange = onTakeoverChange,
                                        onUserTap = onUserTap,
                                        onUserSwipe = onUserSwipe,
                                        modifier = Modifier.fillMaxSize(),
                                        stageScale = stageScale,
                                        onStageScaleChange = onStageScaleChange,
                                        onDragStart = onDragStart,
                                        onDragTotal = onDragTotal,
                                        onDragEnd = onDragEnd,
                                        onDragCancel = onStageDragCancel,
                                        magneticCorner = magneticCorner,
                                        magneticStrength = magneticStrength,
                                    )
                                } else if (supplementMode) {
                                    OverlaySupplementInput(
                                        state = supplementText,
                                        onCancel = { leaveSupplementMode() },
                                        onSend = {
                                            val text = supplementText.text.toString().trim()
                                            if (text.isNotBlank()) leaveSupplementMode { onSupplement(text) }
                                        },
                                    )
                                } else {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CapsuleAction(
                                            icon = Icons.Rounded.Edit,
                                            label = stringResource(R.string.overlay_supplement),
                                            tint = MiuixTheme.colorScheme.onSurface,
                                            surfaceStyle = surfaceStyle,
                                            onClick = { setSupplementMode(true) },
                                        )
                                        if (virtualDisplay.active) {
                                            // 接管键：进舞台并把触控交给用户；
                                            // 接管中变「继续」交还 Agent（与
                                            // 长按舞台同一通道）。
                                            CapsuleAction(
                                                icon = Icons.Rounded.TouchApp,
                                                label = stringResource(
                                                    if (virtualDisplay.userControlling) {
                                                        R.string.overlay_virtual_continue
                                                    } else {
                                                        R.string.overlay_virtual_takeover
                                                    },
                                                ),
                                                tint = if (virtualDisplay.userControlling) {
                                                    MiuixTheme.colorScheme.primary
                                                } else {
                                                    MiuixTheme.colorScheme.onSurface
                                                },
                                                surfaceStyle = surfaceStyle,
                                                onClick = {
                                                    onTakeoverChange(
                                                        !virtualDisplay.userControlling,
                                                    )
                                                },
                                            )
                                        }
                                        if (state.phase == AgentOverlayPhase.RUNNING) {
                                            CapsuleAction(
                                                icon = Icons.Rounded.Pause,
                                                label = stringResource(R.string.overlay_pause),
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                surfaceStyle = surfaceStyle,
                                                onClick = onPause,
                                            )
                                        } else if (state.phase == AgentOverlayPhase.PAUSED) {
                                            CapsuleAction(
                                                icon = Icons.Rounded.PlayArrow,
                                                label = stringResource(R.string.overlay_resume),
                                                tint = MiuixTheme.colorScheme.primary,
                                                surfaceStyle = surfaceStyle,
                                                onClick = onResume,
                                            )
                                        }
                                        CapsuleAction(
                                            icon = Icons.Rounded.Stop,
                                            label = stringResource(R.string.action_stop),
                                            tint = MiuixTheme.colorScheme.error,
                                            surfaceStyle = surfaceStyle,
                                            onClick = onStop,
                                        )
                                        OverlayReturnToConversationAction(
                                            surfaceStyle = surfaceStyle,
                                            onClick = onReturnToConversation,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 内容（图标/计时/文字/按钮）比表面先淡出，展开时反向淡入；
                    // alpha 只在绘制阶段随 morph 进度变化。
                    Column(
                        modifier = Modifier
                            .then(if (stageForm) Modifier.fillMaxSize() else Modifier)
                            .graphicsLayer {
                                alpha = CapsuleMorphPolicy.capsuleContentAlpha(morphProgress.value)
                            },
                    ) {
                        // 舞台形态表头收起淡出，画面随窗口 morph 铺满；
                        // 回胶囊/补充面板时表头同曲线展开回来。
                        val headerSection: @Composable () -> Unit = {
                            AnimatedVisibility(
                                visible = !stageForm,
                                enter = expandVertically(overlayMorphSpec()) +
                                    fadeIn(overlayMorphSpec()),
                                // 初始进舞台表头直接消失，不播收起动画闪胶囊。
                                exit = if (snapStageTransition && stageForm) {
                                    androidx.compose.animation.ExitTransition.None
                                } else {
                                    shrinkVertically(overlayMorphSpec()) +
                                        fadeOut(overlayMorphSpec())
                                },
                            ) {
                                headerRow()
                            }
                        }
                        if (anchorBottom) {
                            expandedSection()
                            headerSection()
                        } else {
                            headerSection()
                            expandedSection()
                        }
                    }
                }
            }
        }
        if (morphing) {
            // morph 中双层同框交叉过渡：两层都按固定尺寸测量（不被收缩中的窗口
            // 挤压重排），以锚点分数对齐——窗口 bounds 由宿主同步插值，锚点在
            // 屏幕上全程不动。目标层在上接收触摸，淡出层清掉无障碍语义。
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = BiasAlignment(
                    horizontalBias = morphAnchorFraction * 2f - 1f,
                    verticalBias = 0f,
                ),
            ) {
                if (morphTargetBall) {
                    capsuleLayer(
                        Modifier
                            .requiredSize(
                                width = if (stageForm) {
                                    stageWidthDp.dp
                                } else {
                                    collapsedWindowWidthDp.dp
                                },
                                height = if (stageForm) {
                                    stageHeightDp.dp
                                } else {
                                    CapsuleWindowHeight
                                },
                            )
                            .clearAndSetSemantics {},
                    )
                    ballLayer(Modifier.requiredSize(BallWindowSize))
                } else {
                    ballLayer(
                        Modifier
                            .requiredSize(BallWindowSize)
                            .clearAndSetSemantics {},
                    )
                    capsuleLayer(
                        Modifier.requiredSize(
                            // 小球拖离角落变舞台时目标层是舞台尺寸，不是胶囊。
                            width = if (stageForm) {
                                stageWidthDp.dp
                            } else {
                                collapsedWindowWidthDp.dp
                            },
                            height = if (stageForm) {
                                stageHeightDp.dp
                            } else {
                                CapsuleWindowHeight
                            },
                        ),
                    )
                }
            }
            return@AnimatedVisibility
        }
        if (morphSettledBall && !snapStageTransition) {
            ballLayer(Modifier.fillMaxSize())
            return@AnimatedVisibility
        }
        if (dockEdge != OverlayDockEdge.NONE && !expanded) {
            val dockShape = if (dockEdge == OverlayDockEdge.LEFT) {
                RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
            } else {
                RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
            }
            val align = if (dockEdge == OverlayDockEdge.LEFT) Alignment.CenterStart else Alignment.CenterEnd
            var dockShown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { dockShown = true }
            val dockEntrance by animateFloatAsState(
                targetValue = if (dockShown) 1f else 0f,
                animationSpec = MotionTokens.standard(),
                label = "capsule_dock_entrance",
            )
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = align) {
                Column(
                    modifier = Modifier
                        .size(width = 28.dp, height = 66.dp)
                        .graphicsLayer {
                            outsets = balanceCapsuleShadowOutsets()
                            val shrink = (1f - 0.08f * clearance) * (0.85f + 0.15f * dockEntrance)
                            scaleX = shrink
                            scaleY = shrink
                            alpha = (1f - clearance) * idleOpacity * dockEntrance
                        }
                        // 阴影统一（2.1.8）：余额胶囊同款同参数原样。
                        .balanceCapsuleDropShadow(cornerRadius = 14.dp, elevationDp = 6f)
                        .clip(dockShape)
                        .background(surfaceStyle.capsuleFill, dockShape)
                        .border(surfaceStyle.capsuleBorderWidth, surfaceStyle.capsuleBorderBrush, dockShape)
                        .capsuleRawTouchHandler(
                            enabled = true,
                            onTap = onUndock,
                            onLongPress = onResetPosition,
                            onDragStart = onDragStart,
                            onDragTotal = onDragTotal,
                            onDragEnd = onDragEnd,
                        )
                        .semantics { contentDescription = ballDescription },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // 贴边耳与小球同一套枫叶标记：呼吸减弱，应用图标为右下角小徽标。
                    MapleLeafMark(
                        phase = state.phase,
                        dismissing = dismissing,
                        leafSize = 20.dp,
                        showCompletionCheck = CapsuleCompletionPolicy.shouldShowCheckBadge(state.phase),
                        badgePackageName = iconPackageName,
                        badgeSize = 12.dp,
                        badgeOffsetX = 3.dp,
                        badgeOffsetY = 3.dp,
                        badgeBorderColor = surfaceStyle.capsuleFill,
                        accent = accent,
                        amplitude = 0.45f,
                    )
                    Spacer(Modifier.height(6.dp))
                    Icon(
                        imageVector = if (dockEdge == OverlayDockEdge.LEFT) {
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight
                        } else {
                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft
                        },
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            return@AnimatedVisibility
        }
        capsuleLayer(Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.capsuleRawTouchHandler(
    enabled: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: () -> Unit,
    onDragTotal: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
): Modifier = composed {
    if (!enabled) return@composed this
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val touchSlop = remember(context) { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }
    val longPressTimeoutMs = remember { ViewConfiguration.getLongPressTimeout().toLong() }
    val handler = remember { Handler(Looper.getMainLooper()) }

    val latestTap by rememberUpdatedState(onTap)
    val latestLongPress by rememberUpdatedState(onLongPress)
    val latestDragStart by rememberUpdatedState(onDragStart)
    val latestDragTotal by rememberUpdatedState(onDragTotal)
    val latestDragEnd by rememberUpdatedState(onDragEnd)

    val touchState = remember { CapsuleRawTouchState() }
    val longPressRunnable = remember {
        Runnable {
            if (touchState.active && !touchState.dragging && !touchState.longPressTriggered) {
                touchState.longPressTriggered = true
                touchState.active = false
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                latestLongPress()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { handler.removeCallbacks(longPressRunnable) }
    }

    this.pointerInteropFilter { event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(longPressRunnable)
                touchState.active = true
                touchState.dragging = false
                touchState.longPressTriggered = false
                touchState.downRawX = event.rawX
                touchState.downRawY = event.rawY
                handler.postDelayed(longPressRunnable, longPressTimeoutMs)
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touchState.active || touchState.longPressTriggered) return@pointerInteropFilter true
                val totalDx = event.rawX - touchState.downRawX
                val totalDy = event.rawY - touchState.downRawY
                if (!touchState.dragging && hypot(totalDx.toDouble(), totalDy.toDouble()) > touchSlop) {
                    handler.removeCallbacks(longPressRunnable)
                    touchState.dragging = true
                    latestDragStart()
                }
                if (touchState.dragging) {
                    latestDragTotal(totalDx, totalDy)
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                val wasDragging = touchState.dragging
                val wasActive = touchState.active
                val didLongPress = touchState.longPressTriggered
                touchState.reset()
                if (!didLongPress && wasActive) {
                    if (wasDragging) {
                        latestDragEnd()
                    } else {
                        latestTap()
                    }
                }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                val wasDragging = touchState.dragging
                touchState.reset()
                if (wasDragging) {
                    latestDragEnd()
                }
                true
            }
            else -> false
        }
    }
}

private class CapsuleRawTouchState {
    var active = false
    var dragging = false
    var longPressTriggered = false
    var downRawX = 0f
    var downRawY = 0f

    fun reset() {
        active = false
        dragging = false
        longPressTriggered = false
        downRawX = 0f
        downRawY = 0f
    }
}

/**
 * 思考尾句：单行、从左侧裁掉旧内容，让最新的字始终可见。
 * 流式增量只改文字，不做逐字动画；行的出现与消失用高度不变的淡入淡出，避免胶囊上下跳动。
 */
@Composable
private fun ThoughtLine(thought: String) {
    val shown = thought.isNotBlank()
    val alpha by animateFloatAsState(if (shown) 1f else 0f, MotionTokens.exit(), label = "thought_alpha")
    var lastThought by remember { mutableStateOf("") }
    if (shown) lastThought = thought
    Text(
        text = lastThought,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        maxLines = 1,
        // 起始端省略：保留尾部最新的推理，像滚动字幕一样向前推进。
        overflow = TextOverflow.StartEllipsis,
        modifier = Modifier
            .padding(top = 1.dp)
            .graphicsLayer { this.alpha = alpha },
    )
}

@Composable
private fun CapsuleAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    surfaceStyle: AgentOverlaySurfaceStyle,
    onClick: () -> Unit,
) {
    val actionShape = RoundedCornerShape(17.dp)
    Box(
        modifier = Modifier
            .size(width = 44.dp, height = 44.dp)
            .clip(actionShape)
            .background(surfaceStyle.controlFill, actionShape)
            .border(0.6.dp, surfaceStyle.controlBorderColor, actionShape)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(17.dp),
            tint = tint,
        )
    }
}

/**
 * 回对话键：与补充/暂停/停止同为 44dp 热区、17dp 圆角、control 底衬与描边，
 * 排在胶囊控制行最右；图标为自绘线条「对话气泡 + 回转箭头」（气泡尾指向左下，
 * 箭头在气泡内回转指向左），primary 色与「继续」键呼应，表示导航而非任务控制。
 */
@Composable
internal fun OverlayReturnToConversationAction(
    surfaceStyle: AgentOverlaySurfaceStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.overlay_return_to_conversation)
    val tint = MiuixTheme.colorScheme.primary
    val actionShape = RoundedCornerShape(17.dp)
    val bubblePath = remember { Path() }
    val arrowPath = remember { Path() }
    Box(
        modifier = modifier
            .size(width = 44.dp, height = 44.dp)
            .semantics { contentDescription = label }
            .clickable(
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 44.dp, height = 44.dp)
                .clip(actionShape)
                .background(surfaceStyle.controlFill, actionShape)
                .border(0.6.dp, surfaceStyle.controlBorderColor, actionShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(19.dp)) {
                // 24 单位设计坐标等比缩放；路径与描边复用 remember 实例，绘制期零分配。
                val unit = size.minDimension / 24f
                val glyphStroke = Stroke(width = 1.9f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
                bubblePath.rewind()
                bubblePath.apply {
                    moveTo(7.5f * unit, 4f * unit)
                    lineTo(16.5f * unit, 4f * unit)
                    quadraticTo(20.5f * unit, 4f * unit, 20.5f * unit, 8f * unit)
                    lineTo(20.5f * unit, 12.5f * unit)
                    quadraticTo(20.5f * unit, 16.5f * unit, 16.5f * unit, 16.5f * unit)
                    lineTo(11.8f * unit, 16.5f * unit)
                    lineTo(7.4f * unit, 20.1f * unit)
                    lineTo(7.4f * unit, 16.5f * unit)
                    quadraticTo(3.5f * unit, 16.5f * unit, 3.5f * unit, 12.5f * unit)
                    lineTo(3.5f * unit, 8f * unit)
                    quadraticTo(3.5f * unit, 4f * unit, 7.5f * unit, 4f * unit)
                    close()
                }
                arrowPath.rewind()
                arrowPath.apply {
                    moveTo(16.3f * unit, 13.4f * unit)
                    cubicTo(
                        16.3f * unit, 11f * unit,
                        14.7f * unit, 9.3f * unit,
                        12.2f * unit, 9.3f * unit,
                    )
                    lineTo(9.7f * unit, 9.3f * unit)
                    moveTo(11.9f * unit, 6.9f * unit)
                    lineTo(9.5f * unit, 9.3f * unit)
                    lineTo(11.9f * unit, 11.7f * unit)
                }
                drawPath(bubblePath, tint, style = glyphStroke)
                drawPath(arrowPath, tint, style = glyphStroke)
            }
        }
    }
}

/**
 * 任务已用时：独立子组合每秒只重组这一行文本，不带动整胶囊重绘。
 * 完成（finishedAt 非 null）后停表。
 */
@Composable
internal fun CapsuleElapsedTimeText(
    startedAtEpochMs: Long,
    finishedAtEpochMs: Long?,
    fontSizeSp: Float = 12f,
) {
    var nowEpochMs by remember(startedAtEpochMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtEpochMs, finishedAtEpochMs) {
        if (finishedAtEpochMs != null) return@LaunchedEffect
        while (true) {
            nowEpochMs = System.currentTimeMillis()
            val elapsedMs = (nowEpochMs - startedAtEpochMs).coerceAtLeast(0L)
            delay(1_000L - (elapsedMs % 1_000L))
        }
    }
    val endEpochMs = finishedAtEpochMs ?: nowEpochMs
    Text(
        text = CapsuleTimingPolicy.formatElapsed(endEpochMs - startedAtEpochMs),
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        fontSize = fontSizeSp.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
    )
}

/**
 * 闲置收缩/完成小球：中心 Next 枫叶（执行中呼吸）+ 右下角徽标 + 已用时；
 * 执行中徽标为目标应用图标、点按展开回胶囊；完成后停呼吸、徽标换绿勾、
 * 点按直接回对话。拖动移位，长按复位（完成态长按只重置消失计时）。
 * morph 进度由调用方传入并只在绘制阶段读取：表面与内容按
 * [CapsuleMorphPolicy] 的分段 alpha 交叉淡入淡出，缩放同步收拢/展开；
 * 窗口尺寸由宿主同曲线插值，这里不持有独立入场动画。
 */
@Composable
private fun CapsuleIdleBall(
    modifier: Modifier = Modifier,
    morphProgress: () -> Float = { 1f },
    state: AgentOverlayState,
    accent: Color,
    iconPackageName: String?,
    idleOpacity: Float,
    /** 让路进度提供者：只在绘制阶段读取，让路动画不重组小球。 */
    clearance: () -> Float,
    taskStartedAtEpochMs: Long?,
    taskFinishedAtEpochMs: Long?,
    surfaceStyle: AgentOverlaySurfaceStyle,
    /** 完成淡出阶段：枫叶呼吸落定停跳，随整球一起淡出。 */
    dismissing: Boolean = false,
    /** 舞台被吸入的角落：非 null 时小球在吸入后段从角落弹性弹出。 */
    suckInCorner: OverlayTopCorner? = null,
    contentDescription: String,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: () -> Unit,
    onDragTotal: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val ballShape = RoundedCornerShape(50)
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .size(width = 56.dp, height = 56.dp)
                .graphicsLayer {
                    outsets = balanceCapsuleShadowOutsets()
                    val morph = morphProgress()
                    val clearanceValue = clearance()
                    if (suckInCorner != null) {
                        // 吸入后段：小球从角落弹性弹出（easeOutBack 过冲回弹）。
                        val popScale = SuckInPolicy.ballPopScale(morph)
                        scaleX = popScale
                        scaleY = popScale
                        alpha = (1f - clearanceValue) * idleOpacity *
                            SuckInPolicy.ballPopAlpha(morph)
                    } else {
                        val surfaceAlpha = CapsuleMorphPolicy.ballSurfaceAlpha(morph)
                        val shrink = (1f - 0.08f * clearanceValue) *
                            (0.82f + 0.18f * surfaceAlpha)
                        scaleX = shrink
                        scaleY = shrink
                        alpha = (1f - clearanceValue) * idleOpacity * surfaceAlpha
                    }
                }
                // 阴影统一（2.1.8）：余额胶囊同款同参数原样（56dp 球半径 28dp）。
                .balanceCapsuleDropShadow(cornerRadius = 28.dp, elevationDp = 6f)
                .clip(ballShape)
                .background(surfaceStyle.capsuleFill, ballShape)
                .border(surfaceStyle.capsuleBorderWidth, surfaceStyle.capsuleBorderBrush, ballShape)
                .capsuleRawTouchHandler(
                    enabled = true,
                    onTap = onTap,
                    onLongPress = onLongPress,
                    onDragStart = onDragStart,
                    onDragTotal = onDragTotal,
                    onDragEnd = onDragEnd,
                )
                .semantics { this.contentDescription = contentDescription },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 图标 + 计时比表面更早淡入，收缩落定前即可辨识；展开时反向淡出。
            Column(
                modifier = Modifier.graphicsLayer {
                    alpha = CapsuleMorphPolicy.ballContentAlpha(morphProgress())
                },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 中心枫叶呼吸，目标应用图标退为右下角圆形徽标（无应用时只有叶子）；
                // 半隐（idleOpacity 低）时呼吸幅度同步减弱，不抢眼也不显死。
                MapleLeafMark(
                    phase = state.phase,
                    dismissing = dismissing,
                    leafSize = if (taskStartedAtEpochMs != null) 29.dp else 34.dp,
                    showCompletionCheck = CapsuleCompletionPolicy.shouldShowCheckBadge(state.phase),
                    badgePackageName = iconPackageName,
                    badgeSize = if (taskStartedAtEpochMs != null) 17.dp else 18.dp,
                    badgeOffsetX = if (taskStartedAtEpochMs != null) 6.dp else 5.dp,
                    badgeOffsetY = 4.dp,
                    badgeBorderColor = surfaceStyle.capsuleFill,
                    accent = accent,
                    amplitude = 0.35f + 0.65f * idleOpacity.coerceIn(0f, 1f),
                )
                if (taskStartedAtEpochMs != null) {
                    Spacer(Modifier.height(3.dp))
                    CapsuleElapsedTimeText(
                        startedAtEpochMs = taskStartedAtEpochMs,
                        finishedAtEpochMs = taskFinishedAtEpochMs,
                        fontSizeSp = 10f,
                    )
                }
            }
        }
    }
}

/** 枫叶呼吸缓入缓出曲线（近正弦），吸气呼气都慢起慢收，不弹跳。 */
private val MapleBreathEasing = CubicBezierEasing(0.37f, 0f, 0.63f, 1f)

/** 枫叶暖光色，取自应用图标枫叶的橙，与叶子同色系不抢阶段色。 */
private val MapleGlowColor = Color(0xFFFF8A3D)

/**
 * 枫叶呼吸进度（0 = 呼尽，1 = 吸满），只以 lambda 暴露并在绘制阶段读取，
 * 不触发重组。执行中周期 1.8s、等待/暂停 2.8s；完成/失败/淡出时
 * 平滑落定到中位 0.5 停跳。阶段切换时从当前值续走，不跳变。
 */
@Composable
private fun rememberMapleBreath(phase: AgentOverlayPhase, dismissing: Boolean): () -> Float {
    val breath = remember { Animatable(0.5f) }
    LaunchedEffect(phase, dismissing) {
        if (!CapsuleCompletionPolicy.shouldBreathe(phase, dismissing)) {
            breath.animateTo(0.5f, tween(durationMillis = 650, easing = MapleBreathEasing))
            return@LaunchedEffect
        }
        val halfPeriodMs = if (phase == AgentOverlayPhase.RUNNING) 900 else 1400
        while (true) {
            breath.animateTo(1f, tween(durationMillis = halfPeriodMs, easing = MapleBreathEasing))
            breath.animateTo(0f, tween(durationMillis = halfPeriodMs, easing = MapleBreathEasing))
        }
    }
    return { breath.value }
}

/**
 * 胶囊/小球/贴边耳共用标记：Next 枫叶（由应用图标抠出的透明底资源
 * ic_capsule_maple_leaf）+ 身后一圈暖光晕，呼吸只动 scale/alpha 省电；
 * 目标应用图标保留为右下角圆形徽标（描边取球面色），无应用时只有叶子，
 * 不再回退阶段点；完成态同位置换绿勾徽标。无障碍语义由外层容器统一承担。
 */
@Composable
private fun MapleLeafMark(
    phase: AgentOverlayPhase,
    dismissing: Boolean,
    leafSize: androidx.compose.ui.unit.Dp,
    /** 完成态绿勾徽标，优先于同位置的应用图标徽标。 */
    showCompletionCheck: Boolean = false,
    badgePackageName: String?,
    badgeSize: androidx.compose.ui.unit.Dp,
    badgeOffsetX: androidx.compose.ui.unit.Dp,
    badgeOffsetY: androidx.compose.ui.unit.Dp,
    badgeBorderColor: Color,
    accent: Color,
    /** 呼吸幅度系数（1 = 全幅 0.92~1.05；半隐/贴边时传入更小值）。 */
    amplitude: Float,
) {
    val breath = rememberMapleBreath(phase, dismissing)
    // 光晕强弱随阶段：执行最亮，暂停收敛，失败最淡；完成停呼吸保持中位光晕。
    val glowFactor = when (phase) {
        AgentOverlayPhase.RUNNING -> 1f
        AgentOverlayPhase.PAUSED -> 0.55f
        AgentOverlayPhase.FINISHED -> 0.8f
        AgentOverlayPhase.FAILED -> 0.4f
    }
    val glowBrush = remember {
        Brush.radialGradient(
            listOf(MapleGlowColor.copy(alpha = 0.55f), Color.Transparent),
        )
    }
    Box(modifier = Modifier.size(leafSize), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(leafSize * 1.6f)
                .graphicsLayer {
                    val b = breath()
                    val scale = 0.88f + 0.24f * b * amplitude
                    scaleX = scale
                    scaleY = scale
                    alpha = (0.10f + 0.16f * b) * glowFactor * (0.6f + 0.4f * amplitude)
                }
                .background(glowBrush),
        )
        Image(
            painter = painterResource(R.drawable.ic_capsule_maple_leaf),
            contentDescription = null,
            modifier = Modifier
                .size(leafSize)
                .graphicsLayer {
                    val b = breath()
                    // 全幅缩放 0.92~1.05，围绕中位 0.985 按 amplitude 收缩；
                    // 透明度 0.92~1 同步轻呼吸。
                    val scale = 0.985f + ((0.92f + 0.13f * b) - 0.985f) * amplitude
                    scaleX = scale
                    scaleY = scale
                    alpha = 1f - (1f - b) * 0.08f * amplitude
                },
        )
        if (showCompletionCheck) {
            CompletionCheckBadge(
                size = badgeSize,
                borderColor = badgeBorderColor,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = badgeOffsetX, y = badgeOffsetY),
            )
        } else if (!badgePackageName.isNullOrBlank()) {
            CapsuleAppIcon(
                packageName = badgePackageName,
                size = badgeSize,
                phase = phase,
                accent = accent,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = badgeOffsetX, y = badgeOffsetY),
                showPhaseDot = false,
                circularBadge = true,
                badgeBorderColor = badgeBorderColor,
            ) {
                // 图标加载中/缺失时徽标位留空，只剩枫叶，不闪阶段点。
            }
        }
    }
}

/** 完成绿勾色，与阶段强调色 SuccessColor 一致。 */
private val CompletionCheckGreen = Color(0xFF34C759)

/**
 * 完成徽标：圆形绿底白勾 + 球面色描边，占据小球右下角应用徽标的同一位置；
 * 出现时轻微放大落定，路径与描边复用 remember 实例，绘制期零分配。
 */
@Composable
private fun CompletionCheckBadge(
    size: androidx.compose.ui.unit.Dp,
    borderColor: Color,
    modifier: Modifier = Modifier,
) {
    val pop = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, overlayMorphSpec()) }
    val checkPath = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = pop.value
                scaleY = pop.value
            }
            .clip(CircleShape)
            .background(CompletionCheckGreen, CircleShape)
            .border(1.4.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.62f)) {
            // 24 单位设计坐标等比缩放的勾形。
            val unit = this.size.minDimension / 24f
            val checkStroke = Stroke(width = 3.4f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
            checkPath.rewind()
            checkPath.apply {
                moveTo(4.5f * unit, 12.8f * unit)
                lineTo(9.6f * unit, 17.8f * unit)
                lineTo(19.5f * unit, 6.2f * unit)
            }
            drawPath(checkPath, Color.White, style = checkStroke)
        }
    }
}

/**
 * 悬浮形变动画规格：560ms FastOutSlowIn 平滑缓出（1.0.18 由强调档
 * 420ms 拉长），悬浮层所有形变共用，不改全局 MotionTokens。
 */
private fun <T> overlayMorphSpec() =
    tween<T>(CapsuleMorphPolicy.MORPH_DURATION_MS, easing = MotionTokens.Easing)

private val CapsuleCorner = 22.dp
/** 舞台圆角与画面裁剪一致（18dp），morph 时胶囊圆角过渡到此值。 */
private val StageOuterCorner = 18.dp

/** 小球半径（56dp 球体的一半），morph 时胶囊圆角过渡到此值。 */
private val BallCorner = 28.dp

/** 收起胶囊窗口高度，与宿主 CAPSULE_COLLAPSED_HEIGHT_DP 保持一致。 */
private val CapsuleWindowHeight = 68.dp

/** 小球窗口尺寸，与宿主 CAPSULE_BALL_WINDOW_DP 保持一致。 */
private val BallWindowSize = 64.dp

/**
 * 动画内边距（dp 数值 Animatable）：在布局阶段读取动画值，
 * 形变帧只 relayout 本层，不重组胶囊内容。
 */
private fun Modifier.animatedPadding(
    horizontal: Animatable<Float, *>,
    vertical: Animatable<Float, *>,
): Modifier = layout { measurable, constraints ->
    val horizontalPx = horizontal.value.dp.roundToPx()
    val verticalPx = vertical.value.dp.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(
            minWidth = (constraints.minWidth - horizontalPx * 2).coerceAtLeast(0),
            maxWidth = (constraints.maxWidth - horizontalPx * 2).coerceAtLeast(0),
            minHeight = (constraints.minHeight - verticalPx * 2).coerceAtLeast(0),
            maxHeight = (constraints.maxHeight - verticalPx * 2).coerceAtLeast(0),
        ),
    )
    layout(placeable.width + horizontalPx * 2, placeable.height + verticalPx * 2) {
        placeable.placeRelative(horizontalPx, verticalPx)
    }
}

/**
 * 动画宽度（dp 数值 Animatable）：在布局阶段读取动画值，
 * 形变帧只 relayout 本层，不重组胶囊内容。
 */
private fun Modifier.animatedWidth(width: Animatable<Float, *>): Modifier =
    layout { measurable, constraints ->
        val widthPx = width.value.dp.roundToPx()
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val placeable = measurable.measure(
            constraints.copy(minWidth = widthPx, maxWidth = widthPx),
        )
        layout(widthPx, placeable.height) {
            placeable.placeRelative(0, 0)
        }
    }
