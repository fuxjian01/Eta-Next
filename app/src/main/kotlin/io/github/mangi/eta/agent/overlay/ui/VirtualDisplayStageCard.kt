package io.github.mangi.eta.agent.overlay.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.OverlayStageGeometry
import io.github.mangi.eta.agent.overlay.OverlayTopCorner
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplaySnapshot
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTakeoverPolicy
import io.github.mangi.eta.agent.virtualdisplay.VirtualTouchEffect
import io.github.mangi.eta.ui.animation.MotionTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 镶嵌在收起态顶部胶囊右侧的 18×32.dp 实时微缩取景器（Micro-Lens）。
 *
 * 平时安静展示虚拟屏缩略画面；当虚拟屏内发生点击或滑动时，外圈泛起柔和的呼吸微光。
 */
@Composable
internal fun VirtualDisplayMicroLens(
    snapshot: VirtualDisplaySnapshot,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(snapshot.touchEffect?.sequence) {
        if (snapshot.touchEffect != null) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, MotionTokens.emphasized())
        }
    }

    val surfaceStyle = rememberAgentOverlaySurfaceStyle()
    val borderColor = androidx.compose.ui.graphics.lerp(
        surfaceStyle.stageFrameBorder,
        accent.copy(alpha = 0.78f),
        pulse.value,
    )
    val lensShape = RoundedCornerShape(6.dp)

    Box(
        modifier = modifier
            .size(width = 18.dp, height = 32.dp)
            .graphicsLayer {
                val scale = 1f + 0.06f * pulse.value
                scaleX = scale
                scaleY = scale
            }
            .clip(lensShape)
            .background(surfaceStyle.stageFrameFill)
            .border(width = 0.85.dp, color = borderColor, shape = lensShape),
        contentAlignment = Alignment.Center,
    ) {
        val frame = snapshot.frame
        if (frame != null) {
            Image(
                bitmap = frame,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent.copy(alpha = 0.55f)),
            )
        }
        val effect = snapshot.touchEffect
        if (effect != null && pulse.value > 0.02f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val (nx, ny) = when (effect) {
                    is VirtualTouchEffect.Tap -> effect.normalizedX to effect.normalizedY
                    is VirtualTouchEffect.Swipe -> effect.endX to effect.endY
                }
                val center = Offset(nx * size.width, ny * size.height)
                drawCircle(
                    color = accent.copy(alpha = 0.85f * pulse.value),
                    radius = 2.2.dp.toPx(),
                    center = center,
                )
            }
        }
    }
}

/**
 * 虚拟屏舞台：画面无外围白框、无内边距、无描边，贴边铺满画面区，
 * 只保留圆角裁剪；窗口四周只留 6dp 紧凑透明边距承载整圈柔和阴影
 * （1.0.18 删掉 20dp 透明框/触摸死区，阴影同步收紧）。舞台上没有
 * 任何按键：应用信息片与左右下角白色弯角缩放拉手悬浮在画面上，
 * 拉手弧线紧贴画面底角，拉手是画布的兄弟节点，拉手拖动不进入舞台
 * 手势。平时预览不可触控、不向虚拟屏注入；长按舞台进入用户接管
 * （判定与坐标映射见 [VirtualDisplayTakeoverPolicy]）：接管中画面
 * 描边亮起、信息片显示「手动接管中」，单指点按/滑动坐标映射到
 * 虚拟屏分辨率注入内应用，单击缩到最小/双击静音/拖动移窗停用，
 * 再长按或胶囊控制行「继续」键交还 Agent。磁吸黑雾（黑洞吸入效果）
 * 画在全屏光效窗口的屏幕左上/右上/顶部中心，不在本窗口内。
 *
 * 手势（判定见 [StageGesturePolicy.classify]）：双指捏合缩放舞台
 * （捏合期间不触发拖动/单击/双击，第二指落下先取消进行中的拖动
 * 且不触发磁吸吸入；接管中捏合仍缩放舞台、不注入应用）、拖动移窗（画面边缘
 * 紧贴左上/右上角间隙 ≤14dp 才磁吸，松手变小球吸附角落；画面顶边
 * 紧贴顶部安全线且顶部中心对齐前置摄像头挖孔才磁吸，松手吸入变
 * 胶囊吸附顶部中心并与挖孔对齐）、单击任意大小缩到最小
 * （1.6.4，不再切换放大）、双击静音/恢复声音、长按接管/交还；
 * 接管中单击仍注入应用不缩窗，拖动/捏合/拉手缩放不变。
 */
@Composable
internal fun VirtualDisplayStageSection(
    snapshot: VirtualDisplaySnapshot,
    accent: Color,
    isPaused: Boolean,
    /** 单击舞台：任意大小平滑缩到最小（宿主 morph；接管中不触发）。 */
    onTapStageShrinkToMin: () -> Unit = {},
    /** 双击舞台：静音/恢复虚拟屏应用声音。 */
    onToggleMute: () -> Unit = {},
    /** 长按舞台切换接管（true）/交还（false）；宿主暂停/恢复 Agent。 */
    onTakeoverChange: (Boolean) -> Unit = {},
    /** 接管中点按画面：归一化坐标（相对画面区），宿主注入虚拟屏。 */
    onUserTap: (Float, Float) -> Unit = { _, _ -> },
    /** 接管中滑动画面：起止归一化坐标 + 手指时长，宿主注入虚拟屏。 */
    onUserSwipe: (Float, Float, Float, Float, Int) -> Unit = { _, _, _, _, _ -> },
    modifier: Modifier = Modifier,
    stageScale: Float = 1f,
    /** 缩放变化；finished=true 时宿主持久化。 */
    onStageScaleChange: (Float, Boolean, Boolean) -> Unit = { _, _, _ -> },
    /** 拖动整窗（与胶囊拖动同一通道，宿主做磁吸判定与松手落位）。 */
    onDragStart: () -> Unit = {},
    onDragTotal: (Float, Float) -> Unit = { _, _ -> },
    onDragEnd: () -> Unit = {},
    /** 双指捏合打断拖动：宿主清磁吸/拖动状态并停留原地，不走松手吸入判定。 */
    onDragCancel: () -> Unit = {},
    /** 磁吸中的角落与强度（0–1）；null = 不在磁吸区。驱动舞台朝角落收拢形变，
     *  角落黑雾由宿主画在全屏光效窗口（见 [MagneticCornerParticles]）。 */
    magneticCorner: OverlayTopCorner? = null,
    magneticStrength: Float = 0f,
) {
    val currentStageScale by rememberUpdatedState(stageScale)
    val currentOnStageScaleChange by rememberUpdatedState(onStageScaleChange)
    val currentOnTakeoverChange by rememberUpdatedState(onTakeoverChange)
    val currentOnUserTap by rememberUpdatedState(onUserTap)
    val currentOnUserSwipe by rememberUpdatedState(onUserSwipe)
    val haptic = LocalHapticFeedback.current
    var waitingForFrame by remember(snapshot.displayId) { mutableStateOf(false) }
    LaunchedEffect(snapshot.displayId, snapshot.frame == null) {
        if (snapshot.frame == null) {
            kotlinx.coroutines.delay(1_500L)
            waitingForFrame = true
        } else {
            waitingForFrame = false
        }
    }
    // 磁吸强度平滑跟随/淡出；角落记住最近一次，淡出时光效不跳到另一侧。
    val magneticAnimated by animateFloatAsState(
        targetValue = if (magneticCorner != null) magneticStrength.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "stage_magnetic_strength",
    )
    // 接管描边平滑亮起/熄灭（320ms 缓出），不闪变。
    val takeoverProgress by animateFloatAsState(
        targetValue = if (snapshot.userControlling) 1f else 0f,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "stage_takeover",
    )
    var lastMagneticCorner by remember { mutableStateOf(OverlayTopCorner.LEFT) }
    // 组合期不写状态（避免额外重组）：角落记忆在副作用里更新。
    LaunchedEffect(magneticCorner) {
        if (magneticCorner != null) lastMagneticCorner = magneticCorner
    }
    val stageWidthDp = OverlayStageGeometry.stageWidthDp(stageScale)
    // 拉手热区至少 48dp，随舞台宽放大到 64dp 封顶。
    val handleSizeDp = StageResizePolicy.handleSizeDp(stageWidthDp)
    val shadowMarginDp = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP.dp

    // 手势挂在外层窗口 Box 上：6dp 阴影/拉手边距窄环也参与拖动/
    // 捏合/点按，不形成吞手势的透明死区；拉手是上层兄弟节点并
    // 消费触摸，拉手拖动不进入这里。
    Box(
        modifier = modifier
            .fillMaxSize()
            // 接管状态进 key：长按切换接管/交还后手势通道重启，切换那根
            // 手指抬起前不受理新手势，抬手不会误注入点按或误缩窗。
            .pointerInput(snapshot.displayId, snapshot.userControlling) {
                val touchSlopPx = viewConfiguration.touchSlop
                val controlling = snapshot.userControlling
                val marginPx = shadowMarginDp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    down.consume()
                    val downAt = SystemClock.uptimeMillis()
                    var total = Offset.Zero
                    var dragging = false
                    var upAt = downAt
                    var longPressFired = false
                    var lastPosition = down.position
                    // 双指捏合状态：第二指落下即进入，之后单指阶段
                    // （一指先抬）也不回退到拖动/点按，直到全部抬起。
                    var pinchActive = false
                    var pinchStartDistancePx = 0f
                    var pinchStartScale = currentStageScale
                    var pinchLastScale = currentStageScale
                    var pinchAnchorRight = false
                    var pinchLastHapticScale = currentStageScale
                    fun applyPinch(distancePx: Float) {
                        val nextScale = StageGesturePolicy.pinchScale(
                            startScale = pinchStartScale,
                            startDistancePx = pinchStartDistancePx,
                            currentDistancePx = distancePx,
                        )
                        if (abs(nextScale - pinchLastScale) < 0.001f) return
                        pinchLastScale = nextScale
                        if (abs(nextScale - pinchLastHapticScale) >= 0.02f) {
                            pinchLastHapticScale = nextScale
                            haptic.performHapticFeedback(
                                HapticFeedbackType.TextHandleMove,
                            )
                        }
                        currentOnStageScaleChange(nextScale, false, pinchAnchorRight)
                    }
                    while (true) {
                        // 原地按住等待长按到时：拖动/捏合开始后不再计时，
                        // 拖着舞台停住不会误进接管，接管中滑着停住不误交还。
                        val longPressRemainingMs =
                            if (!longPressFired && !dragging && !pinchActive) {
                                VirtualDisplayTakeoverPolicy.LONG_PRESS_MS -
                                    (SystemClock.uptimeMillis() - downAt)
                            } else {
                                null
                            }
                        val event = when {
                            longPressRemainingMs == null -> awaitPointerEvent()
                            longPressRemainingMs <= 0L -> null
                            else -> withTimeoutOrNull(longPressRemainingMs) {
                                awaitPointerEvent()
                            }
                        }
                        if (event == null) {
                            // 按住到时即切换接管/交还并震动确认；本次触摸
                            // 剩余行程全部吞掉（宿主拒绝接管时同样吞掉，
                            // 抬手不补发点按/切大小）。
                            longPressFired = true
                            haptic.performHapticFeedback(
                                HapticFeedbackType.LongPress,
                            )
                            currentOnTakeoverChange(!controlling)
                            continue
                        }
                        val pointerEvent = event
                        val pressed = pointerEvent.changes.filter { it.pressed }
                        when {
                            pressed.size >= 2 -> {
                                val first = pressed[0].position
                                val second = pressed[1].position
                                val distancePx = hypot(
                                    second.x - first.x, second.y - first.y,
                                )
                                if (!pinchActive) {
                                    pinchActive = true
                                    // 捏合打断拖动：取消而非松手落位，
                                    // 磁吸区内捏合不误触发吸入。接管中
                                    // 捏合打断的是待注入滑动，同样取消
                                    // 不注入，捏合仍只缩放舞台。
                                    if (dragging) {
                                        dragging = false
                                        if (!controlling) onDragCancel()
                                    }
                                    pinchStartDistancePx = distancePx
                                    pinchStartScale = currentStageScale
                                    pinchLastScale = pinchStartScale
                                    pinchLastHapticScale = pinchStartScale
                                    // 捏合中心在右半边时锚定右边缘，
                                    // 左半边锚定左边缘，缩放不跳边。
                                    pinchAnchorRight =
                                        (first.x + second.x) / 2f > size.width / 2f
                                } else {
                                    applyPinch(distancePx)
                                }
                                pointerEvent.changes.forEach { it.consume() }
                            }
                            pinchActive -> {
                                // 捏合中一指先抬：剩余手指不触发拖动/点按。
                                pointerEvent.changes.forEach { it.consume() }
                            }
                            else -> {
                                val change = pressed.firstOrNull { it.id == down.id }
                                    ?: pressed.firstOrNull()
                                if (change != null) {
                                    val delta =
                                        change.position - change.previousPosition
                                    total += delta
                                    lastPosition = change.position
                                    if (!dragging &&
                                        StageGesturePolicy.isDrag(
                                            total.x, total.y, touchSlopPx,
                                        )
                                    ) {
                                        dragging = true
                                        // 接管中拖动是待注入的应用滑动，
                                        // 不移窗、不进磁吸判定。
                                        if (!controlling) onDragStart()
                                    }
                                    if (dragging && !controlling) {
                                        onDragTotal(total.x, total.y)
                                    }
                                    change.consume()
                                }
                            }
                        }
                        if (pointerEvent.changes.none { it.pressed }) {
                            upAt = SystemClock.uptimeMillis()
                            break
                        }
                    }
                    if (pinchActive) {
                        // 捏合落定持久化；不触发单击/双击/拖动松手，
                        // 接管中也不注入点按/滑动。
                        currentOnStageScaleChange(
                            pinchLastScale, true, pinchAnchorRight,
                        )
                        return@awaitEachGesture
                    }
                    if (longPressFired) {
                        // 长按已在按住到时切换接管/交还，抬手无附加动作。
                        return@awaitEachGesture
                    }
                    if (controlling) {
                        // 接管中触控直达虚拟屏：点按立即注入（不等双击
                        // 窗口，双击就是两次点按）、滑动松手整段注入、
                        // 原地长按交还（实时计时被事件淹没时的兜底）。
                        // 落点在阴影边距环内不注入。
                        when (
                            VirtualDisplayTakeoverPolicy.classifyUserTouch(
                                durationMs = upAt - downAt,
                                totalDxPx = total.x,
                                totalDyPx = total.y,
                                touchSlopPx = touchSlopPx,
                            )
                        ) {
                            VirtualDisplayTakeoverPolicy.UserTouch.TAP -> {
                                VirtualDisplayTakeoverPolicy.normalizeInPicture(
                                    xPx = down.position.x,
                                    yPx = down.position.y,
                                    windowWidthPx = size.width.toFloat(),
                                    windowHeightPx = size.height.toFloat(),
                                    marginPx = marginPx,
                                )?.let { point ->
                                    haptic.performHapticFeedback(
                                        HapticFeedbackType.TextHandleMove,
                                    )
                                    currentOnUserTap(point.x, point.y)
                                }
                            }
                            VirtualDisplayTakeoverPolicy.UserTouch.SWIPE -> {
                                val start =
                                    VirtualDisplayTakeoverPolicy.normalizeInPicture(
                                        xPx = down.position.x,
                                        yPx = down.position.y,
                                        windowWidthPx = size.width.toFloat(),
                                        windowHeightPx = size.height.toFloat(),
                                        marginPx = marginPx,
                                    )
                                val end =
                                    VirtualDisplayTakeoverPolicy
                                        .clampNormalizeInPicture(
                                            xPx = lastPosition.x,
                                            yPx = lastPosition.y,
                                            windowWidthPx = size.width.toFloat(),
                                            windowHeightPx = size.height.toFloat(),
                                            marginPx = marginPx,
                                        )
                                if (start != null && end != null) {
                                    currentOnUserSwipe(
                                        start.x,
                                        start.y,
                                        end.x,
                                        end.y,
                                        VirtualDisplayTakeoverPolicy
                                            .swipeDurationMs(upAt - downAt),
                                    )
                                }
                            }
                            VirtualDisplayTakeoverPolicy.UserTouch
                                .LONG_PRESS_TOGGLE -> {
                                haptic.performHapticFeedback(
                                    HapticFeedbackType.LongPress,
                                )
                                currentOnTakeoverChange(false)
                            }
                        }
                        return@awaitEachGesture
                    }
                    if (dragging) {
                        onDragEnd()
                        return@awaitEachGesture
                    }
                    if (upAt - downAt >= VirtualDisplayTakeoverPolicy.LONG_PRESS_MS) {
                        // 实时长按计时被事件淹没未触发时的抬手兜底。
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentOnTakeoverChange(true)
                        return@awaitEachGesture
                    }
                    if (!StageGesturePolicy.isTap(upAt - downAt)) {
                        return@awaitEachGesture
                    }
                    // 双击窗口内等第二击：有则静音，无则单击缩到最小。
                    val secondDown = withTimeoutOrNull(
                        StageGesturePolicy.DOUBLE_TAP_WINDOW_MS,
                    ) {
                        awaitFirstDown(requireUnconsumed = true)
                    }
                    when (
                        StageGesturePolicy.classify(
                            durationMs = upAt - downAt,
                            totalDxPx = total.x,
                            totalDyPx = total.y,
                            touchSlopPx = touchSlopPx,
                            secondTapWithinWindow = secondDown != null,
                        )
                    ) {
                        StageGesturePolicy.Gesture.SINGLE_TAP -> onTapStageShrinkToMin()
                        StageGesturePolicy.Gesture.DOUBLE_TAP -> {
                            secondDown?.consume()
                            // 第二击期间又落一指是捏合而非双击：转入
                            // 捏合缩放，不静音（双指不触发双击）。
                            var pinchAfterTap = false
                            var tapPinchStartDistancePx = 0f
                            var tapPinchStartScale = currentStageScale
                            var tapPinchLastScale = currentStageScale
                            var tapPinchAnchorRight = false
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.size >= 2) {
                                    val first = pressed[0].position
                                    val second = pressed[1].position
                                    val distancePx = hypot(
                                        second.x - first.x, second.y - first.y,
                                    )
                                    if (!pinchAfterTap) {
                                        pinchAfterTap = true
                                        tapPinchStartDistancePx = distancePx
                                        tapPinchStartScale = currentStageScale
                                        tapPinchLastScale = tapPinchStartScale
                                        tapPinchAnchorRight =
                                            (first.x + second.x) / 2f >
                                                size.width / 2f
                                    } else {
                                        val nextScale =
                                            StageGesturePolicy.pinchScale(
                                                startScale = tapPinchStartScale,
                                                startDistancePx =
                                                    tapPinchStartDistancePx,
                                                currentDistancePx = distancePx,
                                            )
                                        if (abs(nextScale - tapPinchLastScale) >=
                                            0.001f
                                        ) {
                                            tapPinchLastScale = nextScale
                                            currentOnStageScaleChange(
                                                nextScale, false,
                                                tapPinchAnchorRight,
                                            )
                                        }
                                    }
                                }
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            if (pinchAfterTap) {
                                currentOnStageScaleChange(
                                    tapPinchLastScale, true, tapPinchAnchorRight,
                                )
                            } else {
                                onToggleMute()
                            }
                        }
                        // 拖动已在上面落位；长按/捏合忽略。
                        StageGesturePolicy.Gesture.DRAG,
                        StageGesturePolicy.Gesture.PINCH,
                        StageGesturePolicy.Gesture.IGNORE,
                        -> Unit
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // 窗口四周透明边距承载整圈阴影；画面区本身仍贴边铺满。
                .padding(shadowMarginDp)
                .graphicsLayer {
                    // 磁吸形变：舞台朝角落方向轻微收拢，像被磁场往里吸。
                    val strength = magneticAnimated
                    val shrink = 1f - 0.07f * strength
                    scaleX = shrink
                    scaleY = shrink
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(
                        pivotFractionX = when (lastMagneticCorner) {
                            OverlayTopCorner.LEFT -> 0f
                            OverlayTopCorner.RIGHT -> 1f
                            OverlayTopCorner.CENTER -> 0.5f
                        },
                        pivotFractionY = 0f,
                    )
                }
                // 整圈阴影：1.0.18 边距收紧到 6dp 后 elevation 同步降到
                // 9dp，阴影仍整圈柔和扩散（ambient/spot 同色，上下左右
                // 都有，非单边投影），但不再需要 20dp 透明框承载，
                // 画面几乎贴到窗口边缘，无透明死区感。
                .shadow(
                    elevation = StageShadowElevation,
                    shape = RoundedCornerShape(StageCanvasCorner),
                    ambientColor = StageShadowColor,
                    spotColor = StageShadowColor,
                )
                .clip(RoundedCornerShape(StageCanvasCorner))
                // 接管描边：平时透明（不改变既有无框外观），接管中固定橙色
                // 整圈亮起（1.5.3 用户定版：不要随主题橙蓝变），明确告诉
                // 用户触控已直达虚拟屏内应用。
                .border(
                    width = 2.5.dp,
                    color = Color(0xFFF07D1A).copy(alpha = 0.9f * takeoverProgress),
                    shape = RoundedCornerShape(StageCanvasCorner),
                )
                // 无帧时画面区为深色占位（不是外框）；有帧时图片贴边铺满盖住它。
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            val frame = snapshot.frame
            if (frame != null) {
                Image(
                    bitmap = frame,
                    contentDescription = snapshot.appName.ifBlank {
                        stringResource(R.string.overlay_virtual_canvas_auto)
                    },
                    contentScale = ContentScale.FillBounds,
                    // 全分辨率帧 + 高质量滤波，舞台放大时不糊。
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = if (waitingForFrame) {
                        stringResource(R.string.overlay_virtual_waiting_frame)
                    } else {
                        snapshot.appName.ifBlank {
                            stringResource(R.string.overlay_virtual_canvas_auto)
                        }
                    },
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                )
            }

            VirtualTouchEffectOverlay(
                effect = snapshot.touchEffect,
                accent = accent,
            )

            // 浮层信息片：应用图标+名称悬浮画面左上，不占布局；静音时带标记。
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 8.dp, top = 8.dp, end = 8.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    // 接管中信息片换强调色底，与描边一起表明状态。
                    .background(
                        if (snapshot.userControlling) {
                            accent.copy(alpha = 0.88f)
                        } else {
                            Color.Black.copy(alpha = 0.45f)
                        },
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CapsuleAppIcon(
                    packageName = snapshot.packageName.takeIf { it.isNotBlank() },
                    size = 16.dp,
                    phase = if (isPaused) {
                        io.github.mangi.eta.agent.overlay.AgentOverlayPhase.PAUSED
                    } else {
                        io.github.mangi.eta.agent.overlay.AgentOverlayPhase.RUNNING
                    },
                    accent = accent,
                    showPhaseDot = false,
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(percent = 28))
                            .background(accent.copy(alpha = 0.35f)),
                    )
                }
                Spacer(Modifier.width(5.dp))
                Text(
                    text = buildString {
                        append(snapshot.appName.ifBlank {
                            stringResource(R.string.overlay_virtual_canvas_auto)
                        })
                        if (snapshot.userControlling) {
                            append(" · ")
                            append(
                                stringResource(
                                    R.string.overlay_virtual_canvas_takeover,
                                ),
                            )
                        }
                        if (snapshot.muted) {
                            append(" · ")
                            append(stringResource(R.string.overlay_virtual_muted))
                        }
                    },
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (snapshot.noticeCode != null) {
                Text(
                    text = stringResource(R.string.overlay_virtual_handoff_failed),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.error.copy(alpha = 0.85f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        // 左右下角白色弯角拉手：弧线画在画面底角外侧、与画面圆角
        // 同心紧贴角（见 StageResizePolicy.HANDLE_ARC_GAP_DP），
        // 落在 6dp 边距窄环内不被裁剪；热区 ≥48dp 覆盖角落内外，
        // 兄弟节点最上层。左拉手以右上角为锚点，右拉手以左上角
        // 为锚点。
        StageResizeHandle(
            alignment = Alignment.BottomStart,
            anchorRight = true,
            handleSizeDp = handleSizeDp,
            shadowMarginDp = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP.toFloat(),
            accent = accent,
            currentStageScale = { currentStageScale },
            onStageScaleChange = { scale, finished ->
                currentOnStageScaleChange(scale, finished, true)
            },
        )
        StageResizeHandle(
            alignment = Alignment.BottomEnd,
            anchorRight = false,
            handleSizeDp = handleSizeDp,
            shadowMarginDp = OverlayStageGeometry.STAGE_SHADOW_MARGIN_DP.toFloat(),
            accent = accent,
            currentStageScale = { currentStageScale },
            onStageScaleChange = { scale, finished ->
                currentOnStageScaleChange(scale, finished, false)
            },
        )
    }
}

/** 舞台手势判定纯逻辑：位移阈值分拖动/点按，双击窗口分单击/双击。 */
internal object StageGesturePolicy {
    const val DOUBLE_TAP_WINDOW_MS = 220L
    const val TAP_MAX_DURATION_MS = 600L

    fun isDrag(totalDxPx: Float, totalDyPx: Float, touchSlopPx: Float): Boolean =
        hypot(totalDxPx, totalDyPx) > touchSlopPx * 2.5f

    fun isTap(durationMs: Long): Boolean = durationMs <= TAP_MAX_DURATION_MS

    enum class Gesture { DRAG, SINGLE_TAP, DOUBLE_TAP, PINCH, IGNORE }

    /**
     * 一次舞台触摸的最终判定，优先级：位移超阈值必为拖动（哪怕很快抬手、
     * 哪怕紧接着又点一下）；长按不是点按；短按后双击窗口内有第二击为
     * 双击（静音），否则单击（切大小）。拉手是兄弟节点，根本不进这里。
     */
    fun classify(
        durationMs: Long,
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
        secondTapWithinWindow: Boolean,
        pinchActive: Boolean = false,
    ): Gesture = when {
        // 双指捏合优先级最高：不触发拖动/单击/双击。
        pinchActive -> Gesture.PINCH
        isDrag(totalDxPx, totalDyPx, touchSlopPx) -> Gesture.DRAG
        !isTap(durationMs) -> Gesture.IGNORE
        secondTapWithinWindow -> Gesture.DOUBLE_TAP
        else -> Gesture.SINGLE_TAP
    }

    /**
     * 双指捏合缩放倍率：两指距离变化比例直接乘到捏合起始倍率
     * （张开放大、收拢缩小）；起始距离退化（两指同点）时保持原倍率，
     * 钳位仍由宿主 onStageScaleChange 负责。
     */
    fun pinchScale(
        startScale: Float,
        startDistancePx: Float,
        currentDistancePx: Float,
    ): Float {
        if (startDistancePx < 1f || currentDistancePx < 0f) return startScale
        return startScale * (currentDistancePx / startDistancePx)
    }
}

/**
 * 预览缩放拉手的纯逻辑：热区判定与拖动位移→缩放倍率换算，抽出便于单元测试。
 * 倍率钳位（画面宽占屏宽比例）仍由宿主 onStageScaleChange 负责，这里只做方向换算。
 */
internal object StageResizePolicy {
    /** 热区边长上限（dp）。 */
    const val HANDLE_SIZE_DP = 64

    /**
     * 白色弯角弧线与画面边缘的间隙（dp）：弧线画在画面底角**外侧**，
     * 与画面圆角同心（弧半径 = 画面圆角半径 + 本间隙），整条弧落在
     * 窗口 6dp 边距窄环内紧贴角，不进画面、不被窗口裁剪。
     *
     * 历史：1.0.18 弧心对准画面底角朝外画被裁剪看不见；1.0.19 改画
     * 画面内侧虽可见但压画面。现改为与圆角同心的外侧偏移弧：弧最
     * 外点距画面边缘仅间隙 + 半线宽（≤6dp 边距），无需加宽窗口
     * 边距、无透明框感。
     */
    const val HANDLE_ARC_GAP_DP = 2.8f

    /** 外侧弧半径（dp）= 画面圆角半径 + [HANDLE_ARC_GAP_DP]。 */
    fun handleArcRadiusDp(cornerRadiusDp: Float): Float =
        cornerRadiusDp + HANDLE_ARC_GAP_DP

    /**
     * 弧最外点距画面边缘的距离（dp）= 间隙 + 半线宽；必须 ≤ 窗口
     * 边距（6dp）弧才完整落在窗口内不被裁剪。
     */
    fun handleArcOuterExtentDp(strokeWidthDp: Float): Float =
        HANDLE_ARC_GAP_DP + strokeWidthDp / 2f

    /** 拉手热区边长下限（dp）：任何舞台尺寸下热区都充足。 */
    const val HANDLE_MIN_SIZE_DP = 48

    /**
     * 拉手热区边长：舞台宽一半，保底 [HANDLE_MIN_SIZE_DP]、封顶
     * [HANDLE_SIZE_DP]。初始小舞台两拉手热区会在底部中段重叠，
     * 角落本体仍各自可达（后绘制的右拉手赢得重叠区）。
     */
    fun handleSizeDp(stageWidthDp: Float): Float =
        (stageWidthDp / 2f).coerceIn(HANDLE_MIN_SIZE_DP.toFloat(), HANDLE_SIZE_DP.toFloat())

    /**
     * [totalDxPx] 为手指自按下起的屏幕坐标总位移（非本地坐标，见拉手实现）。
     * 左拉手 [anchorRight]=true：向左拖（负位移）放大、向右拖缩小，右边缘不动；
     * 右拉手相反。位移以舞台基准画面宽 [baseWidthPx] 归一：拖动位移与画面宽变化 1:1。
     */
    fun scaleForDrag(
        startScale: Float,
        totalDxPx: Float,
        baseWidthPx: Float,
        anchorRight: Boolean,
    ): Float {
        val delta = totalDxPx / baseWidthPx.coerceAtLeast(1f)
        return if (anchorRight) startScale - delta else startScale + delta
    }

    /** 点 ([xPx], [yPx])（画布本地坐标）是否落在对应下角拉手的方形热区内。 */
    fun isInHotArea(
        xPx: Float,
        yPx: Float,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
        handleSizePx: Float,
        anchorRight: Boolean,
    ): Boolean {
        if (yPx < canvasHeightPx - handleSizePx || yPx > canvasHeightPx) return false
        return if (anchorRight) {
            xPx >= 0f && xPx <= handleSizePx
        } else {
            xPx >= canvasWidthPx - handleSizePx && xPx <= canvasWidthPx
        }
    }
}

/** 拉手单指拖动态；第二指落下即结束本次拖动，避免与画布捏合缩放打架。 */
private class StageResizeDragState {
    var active = false
    var dragging = false
    var downRawX = 0f
    var startScale = 1f
    var lastHapticScale = 1f

    fun begin(rawX: Float, scale: Float) {
        active = true
        dragging = false
        downRawX = rawX
        startScale = scale
        lastHapticScale = scale
    }

    fun reset() {
        active = false
        dragging = false
    }
}

/**
 * 预览缩放拉手：≥48dp 热区 + 画面底角外侧白色弯角弧线，位于画布
 * 兄弟层最上层（zIndex 3），热区贴窗口底角覆盖画面角落。
 * [anchorRight]=true 为左下角拉手，向左拖放大、向右拖缩小，右边缘保持不动。
 *
 * 拖动动画：按下弧线高亮（变粗、向强调色过渡、向角落收紧），拖动
 * 中弧线随缩放量拉伸并朝角落方向偏移跟手（放大越拉越开、缩小收拢），
 * 松手弹性回弹落定。动画值只在 Canvas 绘制阶段读取，不触发重组；
 * 热区/窗口缩放仍由宿主同步，画面本身跟手形变。
 *
 * 用 pointerInteropFilter 的 MotionEvent 屏幕原始坐标（rawX）算总位移，
 * 不用 detectDragGestures 的本地坐标增量：缩放过程中宿主同步移动/缩放
 * 浮窗、画布随之跟随手指，本地坐标位移会被窗口移动大半抵消，拉手
 * 表现为拖不动。原始坐标与胶囊拖动（capsuleRawTouchHandler）同一通道。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun androidx.compose.foundation.layout.BoxScope.StageResizeHandle(
    alignment: Alignment,
    anchorRight: Boolean,
    handleSizeDp: Float,
    /** 画面角落在窗口内的内缩（阴影/拉手边距 dp），外侧弧以画面圆角圆心为基准绘制。 */
    shadowMarginDp: Float,
    accent: Color,
    currentStageScale: () -> Float,
    onStageScaleChange: (Float, Boolean) -> Unit,
) {
    val resizeDescription = stringResource(R.string.overlay_virtual_resize)
    val touchSlopPx = LocalViewConfiguration.current.touchSlop
    val density = LocalDensity.current
    val baseWidthPx = with(density) { StageBaseWidth.toPx() }
    val latestCurrentStageScale by rememberUpdatedState(currentStageScale)
    val latestOnStageScaleChange by rememberUpdatedState(onStageScaleChange)
    val dragState = remember { StageResizeDragState() }
    val haptic = LocalHapticFeedback.current
    // 按下高亮与拖动拉伸的目标值；实际动画值只在绘制阶段读取。
    var pressTarget by remember { mutableStateOf(0f) }
    var stretchTarget by remember { mutableStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val press by animateFloatAsState(
        targetValue = pressTarget,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "stage_handle_press",
    )
    val stretch by animateFloatAsState(
        targetValue = stretchTarget,
        // 拖动中短平滑跟手（弹性滞后感），松手慢回弹落定。
        animationSpec = tween(
            durationMillis = if (dragging) 70 else 340,
            easing = FastOutSlowInEasing,
        ),
        label = "stage_handle_stretch",
    )
    fun endDragAnimation() {
        pressTarget = 0f
        stretchTarget = 0f
        dragging = false
    }
    Box(
        modifier = Modifier
            .align(alignment)
            // 热区贴窗口底角，覆盖画面角落及其外围阴影边距。
            .zIndex(3f)
            .size(handleSizeDp.dp)
            .pointerInteropFilter { event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragState.begin(event.rawX, latestCurrentStageScale())
                        pressTarget = 1f
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (dragState.active) {
                            val totalDx = event.rawX - dragState.downRawX
                            if (!dragState.dragging && abs(totalDx) > touchSlopPx) {
                                dragState.dragging = true
                                dragging = true
                            }
                            if (dragState.dragging) {
                                val nextScale = StageResizePolicy.scaleForDrag(
                                    startScale = dragState.startScale,
                                    totalDxPx = totalDx,
                                    baseWidthPx = baseWidthPx,
                                    anchorRight = anchorRight,
                                )
                                // 弧线拉伸量随本次缩放变化：放大为正（弧张开
                                // 朝角落偏移），缩小为负（弧收拢），钳制防夸张。
                                stretchTarget = ((nextScale - dragState.startScale) * 2f)
                                    .coerceIn(-1f, 1f)
                                // 无极震动：缩放每变化约 0.02 一记细 tick，
                                // 连续拖动即连续细腻反馈，不做粗暴长震。
                                if (abs(nextScale - dragState.lastHapticScale) >= 0.02f) {
                                    dragState.lastHapticScale = nextScale
                                    haptic.performHapticFeedback(
                                        HapticFeedbackType.TextHandleMove,
                                    )
                                }
                                latestOnStageScaleChange(nextScale, false)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        // 第二指落下：落定本次缩放并忽略后续移动，捏合交给画布。
                        if (dragState.dragging) {
                            latestOnStageScaleChange(latestCurrentStageScale(), true)
                        }
                        dragState.reset()
                        endDragAnimation()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragState.dragging) {
                            latestOnStageScaleChange(latestCurrentStageScale(), true)
                        }
                        dragState.reset()
                        endDragAnimation()
                        true
                    }
                    // 其余事件（第二指抬起等）一律消费，不漏给画布注入层。
                    else -> true
                }
            }
            .semantics { contentDescription = resizeDescription },
        contentAlignment = if (anchorRight) Alignment.BottomStart else Alignment.BottomEnd,
    ) {
        // 白色弯角：与画面圆角同心的外侧偏移弧，紧贴画面底角外
        // 边缘、整条落在 6dp 边距窄环内（见 StageResizePolicy）；
        // 先垫半透明黑粗弧，亮背景上白弧也不消失；按下弧收紧贴角
        // 高亮，拖动中随缩放量外张/内收跟手。
        Canvas(modifier = Modifier.fillMaxSize()) {
            val pressValue = press
            val stretchValue = stretch
            val marginPx = shadowMarginDp.dp.toPx()
            val cornerRadiusPx = StageCanvasCorner.toPx()
            // 间隙：按下收紧、放大外张、缩小内收；钳制保证弧最外点
            // （间隙 + 半线宽）不超出 6dp 边距被窗口裁剪。
            val gapDp = (StageResizePolicy.HANDLE_ARC_GAP_DP -
                1.0f * pressValue + 1.0f * stretchValue).coerceIn(1.4f, 3.4f)
            val radiusPx = cornerRadiusPx + gapDp.dp.toPx()
            val pictureBottomPx = size.height - marginPx
            // 弧心 = 画面圆角圆心（距画面侧边/底边各一个圆角半径）。
            val center = if (anchorRight) {
                Offset(
                    x = marginPx + cornerRadiusPx,
                    y = pictureBottomPx - cornerRadiusPx,
                )
            } else {
                Offset(
                    x = size.width - marginPx - cornerRadiusPx,
                    y = pictureBottomPx - cornerRadiusPx,
                )
            }
            // 左下角弯角是西南象限（90°→180°），右下角是东南象限（0°→90°），
            // 整条弧都在画面外侧（与圆角同心、半径更大）。
            val startAngle = if (anchorRight) 90f else 0f
            val arcSize = androidx.compose.ui.geometry.Size(radiusPx * 2, radiusPx * 2)
            val arcTopLeft = Offset(center.x - radiusPx, center.y - radiusPx)
            drawArc(
                color = Color.Black,
                startAngle = startAngle,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(
                    width = (4.6f + 1.2f * pressValue).dp.toPx(),
                    cap = StrokeCap.Round,
                ),
                alpha = 0.28f + 0.25f * pressValue,
            )
            drawArc(
                color = androidx.compose.ui.graphics.lerp(
                    Color.White, accent, pressValue * 0.55f,
                ),
                startAngle = startAngle,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(
                    width = (3.2f + 1.2f * pressValue +
                        0.6f * abs(stretchValue)).dp.toPx(),
                    cap = StrokeCap.Round,
                ),
            )
        }
    }
}

/**
 * 磁吸黑雾的纯逻辑与预分配雾团场（可单测）。
 *
 * 效果：拖近左上/右上角或顶部中心时，锚点附近出现黑雾——大半径、
 * 低 alpha、边缘羽化的雾团沿螺旋轨迹柔和扩散并被吸向中心，越靠
 * 近越密越黑；被吸入的雾团从外围重生，循环不息。顶部中心暗核只
 * 是一个小点（[CENTER_CORE_RADIUS_DP]），不要求与挖孔精确对准，
 * 雾团中心仍在顶部中心（挖孔）附近。范围克制在锚点
 * [MAX_RADIUS_DP] 半径内，不铺满屏幕。
 *
 * 性能：雾团参数全部预分配在 FloatArray 里（[Field]，remember
 * 一次），绘制用一张预渲染径向渐变雾精灵图缩放贴图（见
 * MagneticCornerParticles），绘制期零分配、无逐团渐变 shader；
 * 只在磁吸/消散激活时绘制并跑帧循环，帧率节流约 30fps
 * （[FRAME_MS]），强度弱时按比例只画内圈一部分（[activeCount]）。
 */
internal object MagneticParticlePolicy {
    /** 雾团总数：大半径低 alpha 叠加成雾，远少于旧硬粒子点数量。 */
    const val COUNT = 240

    /** 黑雾影响半径（dp）：克制在锚点（角落/顶部中心）小区域。 */
    const val MAX_RADIUS_DP = 150f

    /** 帧节流间隔（ms）：约 30fps，雾团漂移/吸入感足够且省电。 */
    const val FRAME_MS = 33L

    /** 形变（吸入 morph）期间的帧节流间隔（ms）：降到约 20fps 给形变让路。 */
    const val FRAME_MS_MORPH = 50L

    /** 形变期间雾团减量比例：只画约四成半，避免与窗口形变抢帧。 */
    const val MORPH_COUNT_FRACTION = 0.45f

    /**
     * 顶部中心暗核半径（dp）：直接缩成一个小点，不再按挖孔直径
     * 画大圆心——不需与挖孔对得很准，黑雾中心仍在顶部中心附近。
     */
    const val CENTER_CORE_RADIUS_DP = 3f

    /** 暗核半径随强度微张（dp）：贴死时也只是小点。 */
    fun centerCoreRadiusDp(strength: Float): Float =
        CENTER_CORE_RADIUS_DP * (0.75f + 0.25f * strength.coerceIn(0f, 1f))

    /**
     * 吸入完成/离开磁吸后黑雾消散时长（ms）：雾团平滑淡出收缩
     * 约半秒再消失，不闪没；小球/胶囊弹出与之衔接。
     */
    const val DISSIPATE_MS = 520

    /** 消散进度 [progress]（0–1）对应的 alpha 倍率：缓出淡没，末端为 0。 */
    fun dissipateAlpha(progress: Float): Float {
        val u = progress.coerceIn(0f, 1f)
        return (1f - u) * (1f - u)
    }

    /** 消散进度对应的半径倍率：雾团向中心收缩到约五成半再消失。 */
    fun dissipateRadiusScale(progress: Float): Float =
        1f - 0.45f * progress.coerceIn(0f, 1f)

    /** 预分配雾团场：每雾团 6 个 Float，绘制期只读。 */
    class Field internal constructor(
        /** 起始半径比例（0–1，乘 [MAX_RADIUS_DP]），已按升序排（靠内在前）。 */
        val startRadiusFraction: FloatArray,
        /** 起始角度（弧度，相对角落内侧象限的偏移 0–π/2）。 */
        val startAngle: FloatArray,
        /** 生命周期错峰偏移（0–1）。 */
        val cycleOffset: FloatArray,
        /** 单雾团生命周期（秒）：越靠内吸入越快、周期越短。 */
        val lifeSeconds: FloatArray,
        /** 基础不透明度（0–1，低 alpha），实际再乘靠近程度与磁吸强度。 */
        val baseAlpha: FloatArray,
        /** 雾团半径（dp，大半径柔和扩散）。 */
        val sizeDp: FloatArray,
    ) {
        val count: Int get() = startRadiusFraction.size
    }

    /**
     * 确定性生成雾团场（LCG，同种子同场，单测可断言分布）。
     * 起始半径向内聚集（pow 曲线）：外围稀疏、近锚点密集。
     */
    fun createField(count: Int = COUNT, seed: Long = 0x5DEECE66DL): Field {
        val startRadius = FloatArray(count)
        val startAngle = FloatArray(count)
        val cycleOffset = FloatArray(count)
        val life = FloatArray(count)
        val baseAlpha = FloatArray(count)
        val size = FloatArray(count)
        var state = seed
        fun nextFloat(): Float {
            // 64 位 LCG（Knuth 常数），取高位转 [0,1)。
            state = state * 6364136223846793005L + 1442695040888963407L
            return ((state ushr 40).toFloat() / (1L shl 24).toFloat()).coerceIn(0f, 0.999999f)
        }
        for (i in 0 until count) {
            // 0.12–1.0，向内聚集：pow(u,1.5) 让大半雾团生在内半圈。
            val radiusFraction = 0.12f + 0.88f * nextFloat().pow(1.5f)
            startRadius[i] = radiusFraction
            startAngle[i] = nextFloat() * (PI.toFloat() / 2f)
            cycleOffset[i] = nextFloat()
            // 雾团慢漂吸入：靠内 2.6s、外围 5.8s，柔和不急促。
            life[i] = 2.6f + 3.2f * radiusFraction
            // 低 alpha 叠加成雾，单团不抢眼。
            baseAlpha[i] = 0.16f + 0.30f * nextFloat()
            // 大半径雾团（半径 dp），近中心绘制时再收缩。
            size[i] = 16f + 28f * nextFloat()
        }
        // 按起始半径升序重排全部数组：强度弱时只画前段即靠内雾团，
        // 黑雾先在锚点显形、再随强度向外扩散。
        val order = (0 until count).sortedBy { startRadius[it] }
        fun reorder(source: FloatArray): FloatArray {
            val out = FloatArray(count)
            for ((dst, src) in order.withIndex()) out[dst] = source[src]
            return out
        }
        return Field(
            startRadiusFraction = reorder(startRadius),
            startAngle = reorder(startAngle),
            cycleOffset = reorder(cycleOffset),
            lifeSeconds = reorder(life),
            baseAlpha = reorder(baseAlpha),
            sizeDp = reorder(size),
        )
    }

    /**
     * 当前强度下实际绘制的雾团数：刚进磁吸区只显形内圈，贴紧时全画；
     * 形变期间（[reducedMotion]）再减量到 [MORPH_COUNT_FRACTION]。
     */
    fun activeCount(
        strength: Float,
        total: Int = COUNT,
        reducedMotion: Boolean = false,
    ): Int {
        val base = total * (0.3f + 0.7f * strength.coerceIn(0f, 1f))
        val count = if (reducedMotion) base * MORPH_COUNT_FRACTION else base
        return count.toInt().coerceIn(0, total)
    }

    /**
     * 雾团在生命周期进度 [cycle]（0 = 外围出生，1 = 被吸入中心）时的
     * 半径比例：(1-cycle)^0.55 使半径收缩速度越靠近中心越快（加速吸入），
     * 而非匀速靠近。
     */
    fun radiusFractionAt(startRadiusFraction: Float, cycle: Float): Float =
        startRadiusFraction * (1f - cycle.coerceIn(0f, 1f)).pow(0.55f)

    /**
     * 螺旋转角增量（弧度）：随吸入加速旋转，近中心角速度陡增，
     * 雾团轨迹收成螺旋而非直射线。
     */
    fun spiralAngleAt(cycle: Float): Float {
        val u = cycle.coerceIn(0f, 1f)
        return 1.5f * u * u / (1.2f - u)
    }

    /**
     * 雾团不透明度：越靠近中心越黑（半径比例越小 alpha 越大），
     * 出生/吸入两端淡入淡出避免跳变，整体乘磁吸强度。
     */
    fun alphaAt(
        radiusFraction: Float,
        cycle: Float,
        baseAlpha: Float,
        strength: Float,
    ): Float {
        val closeness = 1f - radiusFraction.coerceIn(0f, 1f)
        val fade = sqrt(sin(PI.toFloat() * cycle.coerceIn(0f, 1f)).coerceAtLeast(0f))
        return (strength.coerceIn(0f, 1f) * baseAlpha * (0.2f + 0.8f * closeness) * fade)
            .coerceIn(0f, 1f)
    }

    /**
     * 生命周期查表（257 档，预分配一次）：半径因子 (1-c)^0.55、
     * 螺旋转角、淡入淡出因子。绘制期查表代替每雾团每帧 pow/sin/sqrt。
     */
    internal class CycleTables internal constructor(
        val radiusFactor: FloatArray,
        val spiralAngle: FloatArray,
        val fade: FloatArray,
    )

    internal val cycleTables: CycleTables by lazy {
        val steps = 256
        val radiusFactor = FloatArray(steps + 1)
        val spiralAngle = FloatArray(steps + 1)
        val fade = FloatArray(steps + 1)
        for (i in 0..steps) {
            val cycle = i.toFloat() / steps
            radiusFactor[i] = (1f - cycle).pow(0.55f)
            spiralAngle[i] = spiralAngleAt(cycle)
            fade[i] = sqrt(sin(PI.toFloat() * cycle).coerceAtLeast(0f))
        }
        CycleTables(radiusFactor, spiralAngle, fade)
    }
}

/**
 * 预渲染黑雾精灵图：128×128 径向渐变（中心浓、边缘羽化到全透明），
 * 绘制时缩放贴图代替逐雾团创建渐变 shader，绘制期零分配。
 */
private fun createMagneticFogSprite(): androidx.compose.ui.graphics.ImageBitmap {
    val sizePx = 128
    val bitmap = android.graphics.Bitmap.createBitmap(
        sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888,
    )
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.RadialGradient(
            sizePx / 2f, sizePx / 2f, sizePx / 2f,
            intArrayOf(
                android.graphics.Color.argb(170, 0, 0, 0),
                android.graphics.Color.argb(96, 0, 0, 0),
                android.graphics.Color.argb(36, 0, 0, 0),
                android.graphics.Color.argb(0, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.42f, 0.75f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, paint)
    return bitmap.asImageBitmap()
}

/**
 * 磁吸黑雾层：画在全屏触摸穿透的光效窗口里。左右角以屏幕角为
 * 中心；顶部中心以**前置摄像头挖孔附近**（[cutoutCenterXPx]/
 * [cutoutCenterYPx]，宿主读系统 DisplayCutout，读不到回退顶部
 * 中心估算）为雾团中心，暗核只是一个小点、不按挖孔直径画大圆，
 * 不需与挖孔精确对准。舞台紧贴锚点时宿主传入 [corner] 与
 * [strength]（0–1，越贴越强）；吸入完成/离开磁吸区（[corner]
 * 变 null）后黑雾用 [MagneticParticlePolicy.DISSIPATE_MS] 平滑
 * 淡出收缩消散再停绘，不闪没，小球/胶囊弹出与之衔接。
 *
 * 性能：强度/消散/帧时钟只在 Canvas 绘制阶段读取（不重组）；
 * 雾团参数预分配、生命周期查表、雾精灵图预渲染缩放贴图；
 * 形变期间（[reducedMotion]，吸入 morph 进行中）降帧到约 20fps
 * 并减量到四成半，给小球/胶囊/舞台形变让帧。
 */
@Composable
internal fun MagneticCornerParticles(
    corner: OverlayTopCorner?,
    strength: Float,
    modifier: Modifier = Modifier,
    /** 挖孔中心（屏幕坐标 px）；null 时顶部中心回退屏宽中点/顶部。 */
    cutoutCenterXPx: Int? = null,
    cutoutCenterYPx: Int? = null,
    /** 挖孔直径（px）；暗核已改小点，仅作雾团内圈半径上限参考。 */
    cutoutDiameterPx: Int = 0,
    /** 形变进行中：黑雾降帧减量。 */
    reducedMotion: Boolean = false,
) {
    val field = remember { MagneticParticlePolicy.createField() }
    val fogSprite = remember { createMagneticFogSprite() }
    val strengthAnim = remember { Animatable(0f) }
    val dissipateAnim = remember { Animatable(0f) }
    var layerVisible by remember { mutableStateOf(false) }
    // 角落记住最近一次，消散时雾团场不跳到另一侧（副作用更新，不写组合期状态）。
    var lastCorner by remember { mutableStateOf(OverlayTopCorner.LEFT) }
    LaunchedEffect(corner) {
        if (corner != null) lastCorner = corner
    }
    LaunchedEffect(corner, strength) {
        if (corner != null) {
            // 重新进入磁吸：取消消散，强度平滑跟随。
            layerVisible = true
            if (dissipateAnim.value != 0f) dissipateAnim.snapTo(0f)
            strengthAnim.animateTo(
                targetValue = strength.coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
            )
        } else if (layerVisible && strengthAnim.value > 0.01f) {
            // 吸入完成/离开磁吸：保持当前强度，雾团淡出收缩消散
            // 约半秒再停绘（旧实现 140ms 冻帧淡出像闪一下消失）。
            dissipateAnim.snapTo(0f)
            dissipateAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = MagneticParticlePolicy.DISSIPATE_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
            layerVisible = false
            strengthAnim.snapTo(0f)
            dissipateAnim.snapTo(0f)
        } else {
            layerVisible = false
        }
    }
    if (!layerVisible) return

    // 帧时钟：磁吸与消散期间都跑并节流，消散时雾团继续螺旋收缩
    // 而非冻帧；完全消散后整层停绘、时钟停止。
    var frameTimeMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(layerVisible, reducedMotion) {
        if (!layerVisible) return@LaunchedEffect
        val frameMs = if (reducedMotion) {
            MagneticParticlePolicy.FRAME_MS_MORPH
        } else {
            MagneticParticlePolicy.FRAME_MS
        }
        var lastEmittedMs = 0L
        while (true) {
            withFrameMillis { frameMillis ->
                if (frameMillis - lastEmittedMs >= frameMs) {
                    lastEmittedMs = frameMillis
                    frameTimeMs = frameMillis
                }
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val dissipate = dissipateAnim.value
        val animatedStrength = strengthAnim.value *
            MagneticParticlePolicy.dissipateAlpha(dissipate)
        if (animatedStrength <= 0.01f) return@Canvas
        val density = this.density
        val maxRadiusPx = MagneticParticlePolicy.MAX_RADIUS_DP * density *
            MagneticParticlePolicy.dissipateRadiusScale(dissipate)
        val centerX = when (lastCorner) {
            OverlayTopCorner.LEFT -> 0f
            OverlayTopCorner.RIGHT -> size.width
            OverlayTopCorner.CENTER -> cutoutCenterXPx?.toFloat() ?: (size.width / 2f)
        }
        val centerY = when (lastCorner) {
            OverlayTopCorner.CENTER -> cutoutCenterYPx?.toFloat() ?: 0f
            else -> 0f
        }
        // 雾团内圈半径：顶部中心只留小点暗核大小，雾团螺旋吸到
        // 中心小点附近，不再停在挖孔边缘画大圆心。
        val holeRadiusPx = if (lastCorner == OverlayTopCorner.CENTER) {
            minOf(
                cutoutDiameterPx / 2f,
                MagneticParticlePolicy.CENTER_CORE_RADIUS_DP * density,
            ).coerceAtLeast(0f)
        } else {
            0f
        }
        // 扇区：左上角朝东南（0–90°），右上角朝西南（90–180°），
        // 顶部中心整圈（起始角按扇区宽缩放 4 倍）；螺旋方向镜像向内卷吸。
        val quadrantStart = when (lastCorner) {
            OverlayTopCorner.LEFT, OverlayTopCorner.CENTER -> 0f
            OverlayTopCorner.RIGHT -> PI.toFloat() / 2f
        }
        val quadrantScale = if (lastCorner == OverlayTopCorner.CENTER) 4f else 1f
        val spinDirection = if (lastCorner == OverlayTopCorner.RIGHT) -1f else 1f
        val timeSeconds = frameTimeMs / 1000f
        val tables = MagneticParticlePolicy.cycleTables
        val drawCount = MagneticParticlePolicy.activeCount(
            strengthAnim.value, field.count, reducedMotion,
        )
        val radiusSpanPx = maxRadiusPx - holeRadiusPx
        val spriteSizePx = fogSprite.width
        // 中心雾晕：大半径低 alpha 羽化雾团垫底，锚点附近雾气最浓。
        val haloRadiusPx = maxRadiusPx * 0.58f
        drawImage(
            image = fogSprite,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(spriteSizePx, spriteSizePx),
            dstOffset = IntOffset(
                (centerX - haloRadiusPx).toInt(),
                (centerY - haloRadiusPx).toInt(),
            ),
            dstSize = IntSize(
                (haloRadiusPx * 2f).toInt().coerceAtLeast(1),
                (haloRadiusPx * 2f).toInt().coerceAtLeast(1),
            ),
            alpha = (0.34f * animatedStrength).coerceIn(0f, 1f),
        )
        for (i in 0 until drawCount) {
            val life = field.lifeSeconds[i]
            val cycle = ((timeSeconds / life + field.cycleOffset[i]) % 1f + 1f) % 1f
            val tableIndex = (cycle * 256f).toInt().coerceIn(0, 256)
            val startRadius = field.startRadiusFraction[i]
            val radiusFraction = startRadius * tables.radiusFactor[tableIndex]
            val angle = quadrantStart + field.startAngle[i] * quadrantScale +
                spinDirection * tables.spiralAngle[tableIndex]
            val radiusPx = holeRadiusPx + radiusFraction * radiusSpanPx
            val x = centerX + cos(angle) * radiusPx
            val y = centerY + sin(angle) * radiusPx
            val closeness = 1f - radiusFraction.coerceIn(0f, 1f)
            val alpha = animatedStrength * field.baseAlpha[i] *
                (0.2f + 0.8f * closeness) * tables.fade[tableIndex]
            if (alpha <= 0.003f) continue
            // 雾团半径大而柔和，越靠近中心越收缩，像被吸入压缩。
            val blobRadiusPx = field.sizeDp[i] * density *
                (0.5f + 0.5f * radiusFraction) *
                MagneticParticlePolicy.dissipateRadiusScale(dissipate)
            val blobDiameterPx = (blobRadiusPx * 2f).toInt().coerceAtLeast(1)
            drawImage(
                image = fogSprite,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(spriteSizePx, spriteSizePx),
                dstOffset = IntOffset(
                    (x - blobRadiusPx).toInt(),
                    (y - blobRadiusPx).toInt(),
                ),
                dstSize = IntSize(blobDiameterPx, blobDiameterPx),
                alpha = alpha.coerceIn(0f, 1f),
            )
        }
        // 顶部中心暗核：一个小点，不按挖孔直径画大圆。
        if (lastCorner == OverlayTopCorner.CENTER) {
            drawCircle(
                color = Color.Black,
                radius = MagneticParticlePolicy.centerCoreRadiusDp(
                    strengthAnim.value,
                ) * density *
                    MagneticParticlePolicy.dissipateRadiusScale(dissipate),
                center = Offset(centerX, centerY),
                alpha = (0.85f * animatedStrength).coerceIn(0f, 1f),
            )
        }
    }
}

/**
 * 画布内生微距触控光效：点击呈现双层阻尼水波纹，滑动呈现流光尾迹。
 */
@Composable
private fun VirtualTouchEffectOverlay(
    effect: VirtualTouchEffect?,
    accent: Color,
) {
    if (effect == null) return
    val progress = remember(effect.sequence) { Animatable(0f) }
    LaunchedEffect(effect.sequence) {
        val duration = when (effect) {
            is VirtualTouchEffect.Tap -> if (effect.longPress) 540 else 380
            is VirtualTouchEffect.Swipe -> effect.durationMs.coerceIn(240, 900)
        }
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = duration,
                easing = if (effect is VirtualTouchEffect.Tap) FastOutSlowInEasing else LinearEasing,
            ),
        )
    }

    val p = progress.value
    if (p >= 0.99f) return

    Canvas(modifier = Modifier.fillMaxSize()) {
        when (effect) {
            is VirtualTouchEffect.Tap -> {
                val cx = effect.normalizedX * size.width
                val cy = effect.normalizedY * size.height
                val center = Offset(cx, cy)
                val maxRadius = (if (effect.longPress) 20.dp else 15.dp).toPx()
                val minRadius = 3.5.dp.toPx()
                val radius = lerp(minRadius, maxRadius, p)
                val fade = (1f - p).coerceIn(0f, 1f)

                drawCircle(
                    color = accent.copy(alpha = 0.18f * fade),
                    radius = radius,
                    center = center,
                )
                drawCircle(
                    color = accent.copy(alpha = 0.88f * fade),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
                drawCircle(
                    color = accent.copy(alpha = 0.92f * (1f - p * 0.7f)),
                    radius = 2.8.dp.toPx(),
                    center = center,
                )
            }

            is VirtualTouchEffect.Swipe -> {
                val sx = effect.startX * size.width
                val sy = effect.startY * size.height
                val ex = effect.endX * size.width
                val ey = effect.endY * size.height
                val curX = lerp(sx, ex, p)
                val curY = lerp(sy, ey, p)
                val fade = if (p < 0.75f) 1f else (1f - (p - 0.75f) / 0.25f).coerceIn(0f, 1f)

                drawLine(
                    color = accent.copy(alpha = 0.55f * fade),
                    start = Offset(sx, sy),
                    end = Offset(curX, curY),
                    strokeWidth = 2.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = accent.copy(alpha = 0.9f * fade),
                    radius = 4.2.dp.toPx(),
                    center = Offset(curX, curY),
                )
                drawCircle(
                    color = accent.copy(alpha = 0.36f * fade),
                    radius = 8.5.dp.toPx(),
                    center = Offset(curX, curY),
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }
        }
    }
}

/**
 * 破壁移交全屏放大过渡层（Seamless Materialize Overlay）。
 *
 * 当虚拟屏画面移交物理主屏时，画面从居中画廊视窗比例以弹簧曲线平滑放大贴合至物理全屏，
 * 圆角同步过渡到手机真实屏幕圆角，消除切屏闪烁与割裂感。
 */
@Composable
internal fun VirtualDisplayMaterializeOverlay(
    snapshot: VirtualDisplaySnapshot,
    corners: ScreenCornerRadii,
) {
    val frame = snapshot.frame ?: return
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { started = true }

    val expandProgress by animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = MotionTokens.standard(),
        label = "vd_materialize_expand",
    )
    val density = LocalDensity.current
    val screenCornerDp = with(density) { corners.radius.toDp() }
    val currentCorner = lerp(StageCanvasCorner, screenCornerDp, expandProgress)
    val scale = lerp(0.68f, 1f, expandProgress)
    val fadeAlpha = if (expandProgress < 0.82f) {
        1f
    } else {
        (1f - (expandProgress - 0.82f) / 0.18f).coerceIn(0f, 1f)
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = frame,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = fadeAlpha
                }
                .clip(RoundedCornerShape(currentCorner)),
        )
    }
}

private val StageCanvasCorner = 18.dp

/** 舞台整圈阴影 elevation：配合 6dp 紧凑边距的柔和扩散，不再撑出透明框。 */
private val StageShadowElevation = 9.dp

/** 舞台整圈阴影颜色：黑，alpha 适配 Compose shadow 与紧凑边距。 */
private val StageShadowColor = Color.Black.copy(alpha = 0.30f)

/** stageScale = 1 时的画面宽，与 OverlayStageGeometry.STAGE_BASE_WIDTH_DP 一致。 */
internal val StageBaseWidth = OverlayStageGeometry.STAGE_BASE_WIDTH_DP.dp
internal val MicroLensCapsuleWidth = 264.dp
internal val DefaultCapsuleWidth = 248.dp
