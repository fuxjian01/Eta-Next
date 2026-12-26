package io.github.mangi.eta.ui.screens.memory

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.memory.MemoryMapGraph
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 节点马卡龙色系（每色四档：浅晕/亮面/实心/深缘），实心发光亮点而非空心圈。
 * 对话走冷色（天蓝、淡紫、薄荷、蓝紫），记忆走暖色（粉、蜜桃、奶黄、珊瑚），
 * 图例与详情卡仍可按冷/暖区分两类节点；深色下同样成立。
 *
 * 浅色背景下旧色板最浅两档接近纯白（与白底对比度约 1.1~1.3），核心渐变又
 * 大面积落在浅档上，节点实心部分被洗没、只剩描边环。故浅档也保留足够饱和度、
 * 实心档加深到与白底对比度约 2.6 以上，奶黄档改走琥珀色保对比度。
 */
private val ConversationMacaron = listOf(
    listOf(Color(0xFFA8DCFF), Color(0xFF62BDF7), Color(0xFF1F93E6), Color(0xFF1473C4)),
    listOf(Color(0xFFD3C2FF), Color(0xFFA98BEE), Color(0xFF8461DC), Color(0xFF6A45C4)),
    listOf(Color(0xFF93E8C8), Color(0xFF4BD0A0), Color(0xFF0FA873), Color(0xFF0B8A5E)),
    listOf(Color(0xFFB9C8FF), Color(0xFF86A2F5), Color(0xFF5578E8), Color(0xFF3B5BD0)),
)
private val MemoryMacaron = listOf(
    listOf(Color(0xFFFFB9D2), Color(0xFFFF87B0), Color(0xFFF4538F), Color(0xFFD93672)),
    listOf(Color(0xFFFFCCA8), Color(0xFFFFA26E), Color(0xFFE86A24), Color(0xFFCC5514)),
    listOf(Color(0xFFFFD76E), Color(0xFFF7B733), Color(0xFFE8930C), Color(0xFFC77400)),
    listOf(Color(0xFFFFB3A7), Color(0xFFFF8577), Color(0xFFF25445), Color(0xFFD93B2E)),
)
private val ConversationDot = Color(0xFF1F93E6)
private val MemoryDot = Color(0xFFF4538F)

/**
 * 记忆地图画布：节点分布在球面上，整球原地滚动（不是画面平移）。
 *
 * 拖动让球体自转——绕 Y/X 轴均可无限制旋转滚动（角度只归一化防漂移，
 * 见 [MemoryMapGraph.normalizeAngle]）；节点是马卡龙色实心发光亮点（外光晕+
 * 白芯高光，无空心描边环），连线淡、两端连接处同色发光点；
 * 松手后惯性自转缓慢衰减，无操作且未选中时
 * 极缓慢自转。节点随球面转动，前后层次由投影深度决定缩放+透明度：
 * 背面节点更小更淡、不显示标签，背面连线不画、一端在背面的连线极淡，
 * 且图谱层只连强关联（共享词达门槛），画面不乱。
 * 双指缩放保留；点正面节点从节点位置弹出详情卡（内容/话题/时间），
 * 对话节点可跳回原对话；点空白处收起详情。
 * 绘制期零分配：投影结果写入 remember 的 FloatArray 复用，深度排序用
 * 预分配 IntArray 原地插入排序，刷子/描边全部 remember。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryMapCanvas(
    graph: MemoryMapGraph.Graph,
    onOpenConversation: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current
    val scaleState = remember(graph) { mutableFloatStateOf(1f) }
    // 球体自转角：yaw/pitch 均无限制滚动。只在绘制/手势/
    // 详情卡布局阶段读，逐帧变化不触发重组。
    val yawState = remember(graph) { mutableFloatStateOf(0f) }
    val pitchState = remember(graph) { mutableFloatStateOf(INITIAL_PITCH) }
    val canvasSizeState = remember { mutableStateOf(IntSize.Zero) }
    val selectedIdState = remember(graph) { mutableStateOf<String?>(null) }
    // 详情卡展示的节点：收起动画播完才清空，避免卡片瞬间消失。
    var displayedId by remember(graph) { mutableStateOf<String?>(null) }
    val selectedId = selectedIdState.value
    val displayed = graph.nodes.firstOrNull { it.id == displayedId }

    // ---- 动画状态（只在绘制/graphicsLayer 阶段读，不触发重组）----
    val entrance = remember(graph) { Animatable(0f) }
    LaunchedEffect(graph) {
        entrance.animateTo(1f, tween(durationMillis = 1400, easing = FastOutSlowInEasing))
    }
    val breathTransition = rememberInfiniteTransition(label = "memory_map_breath")
    val breath = breathTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "memory_map_breath_phase",
    )
    val selection = remember(graph) { Animatable(0f) }
    LaunchedEffect(selectedId) {
        if (selectedId == null) {
            selection.animateTo(0f, tween(durationMillis = 260, easing = FastOutSlowInEasing))
            displayedId = null
        } else {
            displayedId = selectedId
            // 换选另一个节点时从半程重新弹出，卡片像从新节点里长出来。
            if (selection.value > 0.9f) selection.snapTo(0.45f)
            selection.animateTo(
                1f,
                spring(dampingRatio = 0.82f, stiffness = 260f),
            )
        }
    }

    // ---- 惯性自转：松手后角速度指数衰减；闲置未选中时极缓慢自转 ----
    val draggingState = remember { mutableStateOf(false) }
    val angularVelocity = remember { FloatArray(2) } // [yaw, pitch] rad/s
    LaunchedEffect(graph) {
        var lastFrameNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos > 0L && !draggingState.value) {
                    val dt = ((frameNanos - lastFrameNanos) / 1_000_000_000f)
                        .coerceIn(0f, 0.05f)
                    if (dt > 0f) {
                        if (angularVelocity[0] != 0f || angularVelocity[1] != 0f) {
                            yawState.floatValue = MemoryMapGraph.normalizeAngle(
                                yawState.floatValue + angularVelocity[0] * dt,
                            )
                            // 俯仰无限制滚动：惯性可带着球体整圈翻滚，只归一化防漂移。
                            pitchState.floatValue = MemoryMapGraph.normalizeAngle(
                                pitchState.floatValue + angularVelocity[1] * dt,
                            )
                            // 指数衰减（时间常数约 0.59s）：松手滑行自然收尾，
                            // 低于阈值直接停，避免长时间微爬后突然切闲置自转。
                            val decay = exp(-INERTIA_DECAY_PER_SECOND * dt)
                            angularVelocity[0] *= decay
                            angularVelocity[1] *= decay
                            if (abs(angularVelocity[0]) < INERTIA_STOP_SPEED) {
                                angularVelocity[0] = 0f
                            }
                            if (abs(angularVelocity[1]) < INERTIA_STOP_SPEED) {
                                angularVelocity[1] = 0f
                            }
                        } else if (selectedIdState.value == null) {
                            yawState.floatValue = MemoryMapGraph.normalizeAngle(
                                yawState.floatValue + IDLE_YAW_SPEED * dt,
                            )
                        }
                    }
                }
                lastFrameNanos = frameNanos
            }
        }
    }

    // ---- 闲置呼吸：自动滚动（惯性滑行/闲置自转）时呼吸感增强，拖动或选中时
    // 平滑退回克制档，避免效果开关跳变。只在绘制阶段读，不逐帧重组。----
    val isDragging by draggingState
    val idleBreath = remember(graph) { Animatable(0f) }
    LaunchedEffect(isDragging, selectedId) {
        idleBreath.animateTo(
            targetValue = if (!isDragging && selectedId == null) 1f else 0f,
            animationSpec = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
        )
    }

    // ---- 预计算（remember 复用，绘制期零分配）----
    val indexById = remember(graph) {
        graph.nodes.withIndex().associate { it.value.id to it.index }
    }
    val edgeEnds = remember(graph, indexById) {
        graph.edges.mapNotNull { edge ->
            val from = indexById[edge.fromId] ?: return@mapNotNull null
            val to = indexById[edge.toId] ?: return@mapNotNull null
            intArrayOf(from, to, edge.weight)
        }
    }
    // 每节点 5 个投影槽位（x/y/depth/scale/alpha），整帧复用同一数组。
    val projected = remember(graph) {
        FloatArray(graph.nodes.size * MemoryMapGraph.PROJECTED_SIZE)
    }
    val drawOrder = remember(graph) { IntArray(graph.nodes.size) { it } }
    val phases = remember(graph) {
        FloatArray(graph.nodes.size) { it * GOLDEN_ANGLE_F }
    }
    val baseRadiiPx = remember(graph, density) {
        FloatArray(graph.nodes.size) { index ->
            with(density) { tierRadiusDp(graph.nodes[index].weight).dp.toPx() }
        }
    }
    val neighborIds = remember(graph, selectedId) {
        if (selectedId == null) {
            emptySet()
        } else {
            buildSet {
                add(selectedId)
                graph.edges.forEach { edge ->
                    if (edge.fromId == selectedId) add(edge.toId)
                    if (edge.toId == selectedId) add(edge.fromId)
                }
            }
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val labels = remember(graph, colors.onSurface) {
        graph.nodes.map { node ->
            val tier = tierOf(node.weight)
            textMeasurer.measure(
                node.title.take(MAX_LABEL_CHARS[tier]),
                TextStyle(
                    color = colors.onSurface,
                    fontSize = LABEL_SP[tier].sp,
                    fontWeight = if (tier >= 2) FontWeight.Medium else FontWeight.Normal,
                ),
                maxLines = 1,
            )
        }
    }
    // 节点取色序号：按 id 哈希稳定分配，同类节点颜色错开、重组不跳色。
    val nodeColorIndices = remember(graph) {
        IntArray(graph.nodes.size) { index ->
            val paletteSize = if (
                graph.nodes[index].kind == MemoryMapGraph.NodeKind.CONVERSATION
            ) {
                ConversationMacaron.size
            } else {
                MemoryMacaron.size
            }
            (graph.nodes[index].id.hashCode() and Int.MAX_VALUE) % paletteSize
        }
    }
    // 最近新增节点：对话按更新时间（7 天内、最多 4 个）；记忆要点在图谱层
    // 无时间戳（updatedAtMillis=0），按 MEMORY.md 行序取最后写入的 3 条
    // 作为最近新增的近似。绘制期只查 BooleanArray。
    val newNodeFlags = remember(graph) {
        val flags = BooleanArray(graph.nodes.size)
        val now = System.currentTimeMillis()
        graph.nodes.withIndex()
            .filter { (_, node) ->
                node.kind == MemoryMapGraph.NodeKind.CONVERSATION &&
                    node.updatedAtMillis > 0L &&
                    now - node.updatedAtMillis in 0..NEW_NODE_WINDOW_MILLIS
            }
            .sortedByDescending { it.value.updatedAtMillis }
            .take(MAX_NEW_CONVERSATION_NODES)
            .forEach { flags[it.index] = true }
        graph.nodes.withIndex()
            .filter { it.value.kind == MemoryMapGraph.NodeKind.MEMORY }
            .sortedByDescending {
                it.value.id.removePrefix("memory:").toIntOrNull() ?: -1
            }
            .take(MAX_NEW_MEMORY_NODES)
            .forEach { flags[it.index] = true }
        flags
    }
    // 「新」徽标字形只量一次，绘制期复用同一 TextLayoutResult。
    val newBadgeLabel = remember(textMeasurer) {
        textMeasurer.measure(
            "新",
            TextStyle(
                color = Color.White,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
    }
    val newBadgeRadiusPx = remember(density) { with(density) { 6.dp.toPx() } }
    // 单位圆径向渐变：中心偏左上，transform 缩放到任意半径都是同一颗亮点的光影。
    // 顺序与色板一致：前段对话冷色、后段记忆暖色，绘制期只查表不新建。
    val nodeCoreBrushes = remember {
        (ConversationMacaron + MemoryMacaron).map { shades -> sphereBrush(shades) }
    }
    // 节点外发光晕：实心色向外柔和消散，缩放贴合任意半径。只用实心档
    // 低透明度做小光晕，不用浅档铺大面积淡色盘（旧版光晕摊太开、像空心圈）。
    val nodeGlowBrushes = remember {
        (ConversationMacaron + MemoryMacaron).map { shades ->
            Brush.radialGradient(
                0f to shades[2].copy(alpha = 0.32f),
                0.45f to shades[2].copy(alpha = 0.14f),
                1f to shades[2].copy(alpha = 0f),
                center = Offset.Zero,
                radius = 1f,
            )
        }
    }
    // 整颗记忆球的球面底色：极淡的径向渐变，高光偏左上、边缘收暗。
    val globeBrush = remember(colors.primary, colors.onSurface) {
        Brush.radialGradient(
            0f to colors.primary.copy(alpha = 0.055f),
            0.72f to colors.primary.copy(alpha = 0.028f),
            1f to colors.onSurface.copy(alpha = 0.045f),
            center = Offset(-0.35f, -0.40f),
            radius = 1.5f,
        )
    }
    val shadowBrush = remember {
        Brush.radialGradient(
            0f to Color.Black.copy(alpha = 0.16f),
            0.6f to Color.Black.copy(alpha = 0.06f),
            1f to Color.Transparent,
            center = Offset.Zero,
            radius = 1f,
        )
    }
    val highlightBrush = remember {
        Brush.radialGradient(
            0f to Color.White.copy(alpha = 0.95f),
            0.55f to Color.White.copy(alpha = 0.35f),
            1f to Color.Transparent,
            center = Offset.Zero,
            radius = 1f,
        )
    }
    val glowBrush = remember(colors.primary) {
        Brush.radialGradient(
            0f to colors.primary.copy(alpha = 0.07f),
            1f to Color.Transparent,
            center = Offset.Zero,
            radius = 1f,
        )
    }
    // 连接处发光点刷子：与节点同色（白芯→亮面→实心光晕→透明），逐色 remember 复用，
    // 顺序同 nodeCoreBrushes，按节点种类+取色序号查表。
    val macaronGlowBrushes = remember {
        (ConversationMacaron + MemoryMacaron).map { shades ->
            Brush.radialGradient(
                // 白芯只占一小点，其余是实心档：连接处也是看得清的实心亮点，
                // 不是白芯+浅色晕（浅色背景下会消失）。
                0f to Color.White,
                0.14f to shades[1],
                0.38f to shades[2],
                0.72f to shades[2].copy(alpha = 0.35f),
                1f to shades[2].copy(alpha = 0f),
                center = Offset.Zero,
                radius = 1f,
            )
        }
    }
    val glowDotBasePx = remember(density) { with(density) { 5.dp.toPx() } }
    // 发光点两端坐标/深度复用数组，绘制期零分配。
    val glowEndsXY = remember { FloatArray(4) }
    val glowEndDepths = remember { FloatArray(2) }
    val rimStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    val labelPillCorner = remember(density) {
        val r = with(density) { 8.dp.toPx() }
        CornerRadius(r, r)
    }
    val labelGapPx = remember(density) { with(density) { 5.dp.toPx() } }
    val tapSlopPx = remember(density) { with(density) { 14.dp.toPx() } }
    val edgeWidthPx = remember(density) { with(density) { 1.dp.toPx() } }
    val linkedEdgeWidthPx = remember(density) { with(density) { 1.8.dp.toPx() } }
    // 手势角速度估计的时间戳（EMA 直接写 angularVelocity，松手即惯性初速）。
    val lastPanNanos = remember { LongArray(1) }

    fun sphereRadiusPx(width: Int, height: Int): Float =
        minOf(width, height) * 0.42f * scaleState.floatValue

    /**
     * 手指位移→转角，球心正面点 1:1 跟随手指：
     * 纵向按球面弧长（位移/半径）；横向正面点实际位移还要乘 cos(pitch)
     * （俯仰后 yaw 轴倾斜），故 yaw 增量除以 cos(pitch) 补偿，翻到背面时
     * cos 为负、方向自动反转仍跟手；|cos| 太小时钳制增益防奇点暴冲。
     * 同时以时间加权 EMA 估计角速度，刷新率不同估计也不漂。
     */
    fun applyDragPan(panX: Float, panY: Float) {
        if (panX == 0f && panY == 0f) return
        val size = canvasSizeState.value
        val radius = sphereRadiusPx(size.width, size.height).coerceAtLeast(1f)
        val cosPitch = cos(pitchState.floatValue)
        val yawGain = when {
            cosPitch > MAX_YAW_GAIN_COS -> 1f / cosPitch
            cosPitch < -MAX_YAW_GAIN_COS -> 1f / cosPitch
            cosPitch >= 0f -> 1f / MAX_YAW_GAIN_COS
            else -> -1f / MAX_YAW_GAIN_COS
        }
        val dYaw = panX / radius * yawGain
        val dPitch = panY / radius
        yawState.floatValue = MemoryMapGraph.normalizeAngle(yawState.floatValue + dYaw)
        pitchState.floatValue =
            MemoryMapGraph.normalizeAngle(pitchState.floatValue + dPitch)
        val now = System.nanoTime()
        if (lastPanNanos[0] > 0L) {
            val dt = (now - lastPanNanos[0]) / 1_000_000_000f
            if (dt in 0.001f..0.1f) {
                val alpha = 1f - exp(-dt / VELOCITY_EMA_SECONDS)
                angularVelocity[0] += (dYaw / dt - angularVelocity[0]) * alpha
                angularVelocity[1] += (dPitch / dt - angularVelocity[1]) * alpha
            }
        }
        lastPanNanos[0] = now
    }

    /** 入场时球体带着一段自转滚入落定，之后只由拖动/惯性/闲置自转驱动。 */
    fun effectiveYaw(): Float = yawState.floatValue + (1f - entrance.value) * ENTRANCE_YAW

    /** 把全部节点按当前自转角投影进复用数组（零分配）。 */
    fun projectAll() {
        val yaw = effectiveYaw()
        val pitch = MemoryMapGraph.normalizeAngle(pitchState.floatValue)
        val cosYaw = cos(yaw)
        val sinYaw = sin(yaw)
        val cosPitch = cos(pitch)
        val sinPitch = sin(pitch)
        for (index in graph.nodes.indices) {
            val node = graph.nodes[index]
            MemoryMapGraph.projectInto(
                node.sx, node.sy, node.sz,
                cosYaw, sinYaw, cosPitch, sinPitch,
                projected, index * MemoryMapGraph.PROJECTED_SIZE,
            )
        }
    }

    Box(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSizeState.value = it }
                .pointerInput(graph) {
                    // 手写变换手势：单指拖动转球、双指缩放、松手惯性自转。
                    // （detectTransformGestures 无手势起止回调，拿不到松手时机。）
                    awaitPointerEventScope {
                        while (true) {
                            awaitFirstDown(requireUnconsumed = false)
                            draggingState.value = true
                            angularVelocity[0] = 0f
                            angularVelocity[1] = 0f
                            lastPanNanos[0] = 0L
                            var pastTouchSlop = false
                            var panAccum = Offset.Zero
                            var zoomAccum = 1f
                            while (true) {
                                val event = awaitPointerEvent()
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (!pastTouchSlop) {
                                    panAccum += panChange
                                    zoomAccum *= zoomChange
                                    val centroidSize = event.calculateCentroidSize()
                                    val zoomMotion =
                                        abs(1f - zoomAccum) * centroidSize
                                    val panCrossed = panAccum.getDistance() >
                                        viewConfiguration.touchSlop
                                    if (panCrossed ||
                                        zoomMotion > viewConfiguration.touchSlop
                                    ) {
                                        pastTouchSlop = true
                                        // 越过触摸阈值的瞬间把累计位移/缩放一次补上：
                                        // 此前累计量被丢弃，球体整段拖动都落后手指
                                        // 一个 touchSlop，是「不跟手」的主因。
                                        // 缩放触发时质心位移不转球，避免捏合带偏。
                                        if (zoomAccum != 1f) {
                                            scaleState.floatValue =
                                                (scaleState.floatValue * zoomAccum)
                                                    .coerceIn(MIN_SCALE, MAX_SCALE)
                                        }
                                        if (panCrossed) {
                                            applyDragPan(panAccum.x, panAccum.y)
                                        }
                                        event.changes.forEach { change ->
                                            if (change.positionChanged()) {
                                                change.consume()
                                            }
                                        }
                                    }
                                } else {
                                    if (zoomChange != 1f) {
                                        scaleState.floatValue =
                                            (scaleState.floatValue * zoomChange)
                                                .coerceIn(MIN_SCALE, MAX_SCALE)
                                    }
                                    // 双指缩放时质心移动不转动球体，避免缩放带偏方向。
                                    // 状态只在绘制阶段被读，逐事件写入由 Compose
                                    // 按帧合并重绘，不额外节流也不丢位移。
                                    if (abs(zoomChange - 1f) < 0.002f) {
                                        applyDragPan(panChange.x, panChange.y)
                                    }
                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                                if (event.changes.none { it.pressed }) break
                            }
                            draggingState.value = false
                            // 松手惯性：角速度 EMA 已是惯性初速（含俯仰补偿，
                            // 方向/快慢与手指一致）；按住不动再松手不产生惯性。
                            val stale = lastPanNanos[0] == 0L ||
                                System.nanoTime() - lastPanNanos[0] > 90_000_000L
                            if (!pastTouchSlop || stale) {
                                angularVelocity[0] = 0f
                                angularVelocity[1] = 0f
                            } else {
                                angularVelocity[0] = angularVelocity[0].coerceIn(
                                    -MAX_ANGULAR_VELOCITY,
                                    MAX_ANGULAR_VELOCITY,
                                )
                                angularVelocity[1] = angularVelocity[1].coerceIn(
                                    -MAX_ANGULAR_VELOCITY,
                                    MAX_ANGULAR_VELOCITY,
                                )
                            }
                        }
                    }
                }
                .pointerInput(graph) {
                    detectTapGestures { tap ->
                        val size = canvasSizeState.value
                        if (size.width <= 0 || size.height <= 0) return@detectTapGestures
                        projectAll()
                        val radius = sphereRadiusPx(size.width, size.height)
                        val centerX = size.width / 2f
                        val centerY = size.height / 2f
                        val zoomFactor = zoomFactor(scaleState.floatValue)
                        var bestIndex = -1
                        var bestDistance = Float.MAX_VALUE
                        for (index in graph.nodes.indices) {
                            val offset = index * MemoryMapGraph.PROJECTED_SIZE
                            // 背面节点不响应点击，转到正面再点。
                            if (projected[offset + 2] <= -0.05f) continue
                            val nodeX = centerX + projected[offset] * radius
                            val nodeY = centerY + projected[offset + 1] * radius
                            val distance = hypot(tap.x - nodeX, tap.y - nodeY)
                            val hitRadius = baseRadiiPx[index] * zoomFactor *
                                depthScaleFactor(projected[offset + 2]) + tapSlopPx
                            if (distance <= hitRadius && distance < bestDistance) {
                                bestDistance = distance
                                bestIndex = index
                            }
                        }
                        selectedIdState.value =
                            if (bestIndex >= 0) graph.nodes[bestIndex].id else null
                    }
                },
        ) {
            val width = size.width.roundToInt()
            val height = size.height.roundToInt()
            if (width <= 0 || height <= 0 || graph.nodes.isEmpty()) return@Canvas
            val centerX = width / 2f
            val centerY = height / 2f
            val breathPhase = breath.value
            val entranceValue = entrance.value
            val idleBreathValue = idleBreath.value
            // 呼吸：整球半径极缓慢胀缩（9s 周期），不破坏球面分布；自动滚动时
            // 幅度由 0.8% 平滑增强到约 2.2%，克制不抢眼，拖动/选中退回。
            val breathAmplitude = 0.008f + 0.014f * idleBreathValue
            val baseRadius = sphereRadiusPx(width, height) *
                (1f + breathAmplitude * sin(breathPhase)) *
                (0.92f + 0.08f * entranceValue)
            val zoomFactor = zoomFactor(scaleState.floatValue)
            val selectionValue = selection.value.coerceIn(0f, 1.15f)
            val hasSelection = selectedId != null

            projectAll()
            // 深度排序：背面先画、正面后画，原地插入排序零分配（节点 ≤60）。
            for (i in drawOrder.indices) drawOrder[i] = i
            for (i in 1 until drawOrder.size) {
                val key = drawOrder[i]
                val keyDepth = projected[key * MemoryMapGraph.PROJECTED_SIZE + 2]
                var j = i - 1
                while (j >= 0 &&
                    projected[drawOrder[j] * MemoryMapGraph.PROJECTED_SIZE + 2] > keyDepth
                ) {
                    drawOrder[j + 1] = drawOrder[j]
                    j--
                }
                drawOrder[j + 1] = key
            }

            // 中心微光 + 球底投影，球体悬在纸面上。
            withTransform({
                translate(centerX, centerY)
                scale(baseRadius * 1.35f, baseRadius * 1.35f, Offset.Zero)
            }) {
                // 中心微光随呼吸脉动，自动滚动时脉动更明显。
                drawCircle(
                    brush = glowBrush,
                    radius = 1f,
                    alpha = entranceValue *
                        (0.8f + idleBreathValue * 0.35f * (0.5f + 0.5f * sin(breathPhase))),
                )
            }
            withTransform({
                translate(centerX, centerY + baseRadius * 1.03f)
                scale(baseRadius * 0.82f, baseRadius * 0.10f, Offset.Zero)
            }) {
                drawCircle(brush = shadowBrush, radius = 1f, alpha = entranceValue)
            }
            // 球面底色：只留极淡径向填充托住节点群，不画球缘/经纬弧线，
            // 画面里只有节点与节点间连接线。
            withTransform({
                translate(centerX, centerY)
                scale(baseRadius, baseRadius, Offset.Zero)
            }) {
                drawCircle(brush = globeBrush, radius = 1f, alpha = entranceValue)
            }

            // 连线：只连强关联（图谱层已过滤）；背面连线不画，一端在背面极淡；
            // 选中时只亮起与该节点相连的线，其余退后。入场逐条生长。
            for (edgeIndex in edgeEnds.indices) {
                val ends = edgeEnds[edgeIndex]
                val grow = (entranceValue * 1.15f - edgeIndex * 0.008f).coerceIn(0f, 1f)
                if (grow <= 0f) continue
                val fromOffset = ends[0] * MemoryMapGraph.PROJECTED_SIZE
                val toOffset = ends[1] * MemoryMapGraph.PROJECTED_SIZE
                val depthFactor = MemoryMapGraph.edgeAlphaFactor(
                    projected[fromOffset + 2],
                    projected[toOffset + 2],
                )
                if (depthFactor <= 0f) continue
                val fromNode = graph.nodes[ends[0]]
                val toNode = graph.nodes[ends[1]]
                val linked = hasSelection &&
                    (fromNode.id == selectedId || toNode.id == selectedId)
                val fromX = centerX + projected[fromOffset] * baseRadius
                val fromY = centerY + projected[fromOffset + 1] * baseRadius
                val toX = centerX + projected[toOffset] * baseRadius
                val toY = centerY + projected[toOffset + 1] * baseRadius
                // 连线保持淡：取起点节点的马卡龙实心色低透明度，不再灰线抢画面；
                // 选中相连的线才明显亮起。
                // 近深远浅同样作用于连线：以较近一端深度再压一层衰减。
                val nearerDepth01 = ((maxOf(
                    projected[fromOffset + 2],
                    projected[toOffset + 2],
                ) + 1f) * 0.5f).coerceIn(0f, 1f)
                val alpha = when {
                    linked -> 0.55f
                    hasSelection -> 0.03f
                    else -> 0.10f + 0.05f * ends[2]
                } * grow * depthFactor * (0.30f + 0.70f * nearerDepth01)
                val fromShades = if (
                    fromNode.kind == MemoryMapGraph.NodeKind.CONVERSATION
                ) {
                    ConversationMacaron[nodeColorIndices[ends[0]]]
                } else {
                    MemoryMacaron[nodeColorIndices[ends[0]]]
                }
                drawLine(
                    color = fromShades[2].copy(alpha = alpha.coerceAtMost(0.9f)),
                    start = Offset(fromX, fromY),
                    end = Offset(
                        fromX + (toX - fromX) * grow,
                        fromY + (toY - fromY) * grow,
                    ),
                    strokeWidth = if (linked) linkedEdgeWidthPx else edgeWidthPx,
                )
                // 连接处发光亮点：连线两端各一颗马卡龙色光点，亮芯+光晕，
                // 随深度缩放/淡出、随呼吸轻微脉动；选中时相连的点更亮更大。
                val pulse = 1f + 0.16f * sin(breathPhase * 1.6f + edgeIndex * 1.37f)
                val glowAlpha = (if (linked) 0.95f else if (hasSelection) 0.18f else 0.85f) *
                    grow * depthFactor
                if (glowAlpha > 0.01f) {
                    glowEndsXY[0] = fromX; glowEndsXY[1] = fromY
                    glowEndsXY[2] = toX; glowEndsXY[3] = toY
                    glowEndDepths[0] = projected[fromOffset + 2]
                    glowEndDepths[1] = projected[toOffset + 2]
                    for (end in 0..1) {
                        // 端点发光近大远小：背面 0.40、正面 1.05。
                        val depthScale = 0.40f + 0.65f * ((glowEndDepths[end] + 1f) / 2f)
                        val glowRadius = glowDotBasePx * depthScale * pulse *
                            (if (linked) 1.35f else 1f) * zoomFactor
                        // 端点发光与该端节点同色：对话段在前、记忆段在后。
                        val endNodeIndex = ends[end]
                        val brushIndex = nodeColorIndices[endNodeIndex] +
                            if (
                                graph.nodes[endNodeIndex].kind ==
                                MemoryMapGraph.NodeKind.CONVERSATION
                            ) {
                                0
                            } else {
                                ConversationMacaron.size
                            }
                        withTransform({
                            translate(glowEndsXY[end * 2], glowEndsXY[end * 2 + 1])
                            scale(glowRadius, glowRadius, Offset.Zero)
                        }) {
                            drawCircle(
                                brush = macaronGlowBrushes[brushIndex],
                                radius = 1f,
                                alpha = glowAlpha.coerceAtMost(1f),
                            )
                        }
                    }
                }
            }

            fun DrawScope.drawNode(index: Int) {
                val node = graph.nodes[index]
                val isSelected = node.id == selectedId
                val appear = ((entranceValue - index * 0.010f) / 0.6f).coerceIn(0f, 1f)
                if (appear <= 0f) return
                val offset = index * MemoryMapGraph.PROJECTED_SIZE
                val depth = projected[offset + 2]
                val center = Offset(
                    centerX + projected[offset] * baseRadius,
                    centerY + projected[offset + 1] * baseRadius +
                        (1f - appear) * labelGapPx * 3f,
                )
                val dimmed = hasSelection && node.id !in neighborIds
                // 近深远浅：透明度按深度幂曲线拉开（正面 1、标签门槛处约
                // 0.69、背面 0.38），背面仍是实心亮点只是明显退后；旧曲线
                // 球缘只剩约 0.48，叠上浅色渐变在浅色背景下直接看不见。
                // 选中时无关节点再退一层。
                val depth01 = ((depth + 1f) * 0.5f).coerceIn(0f, 1f)
                val nodeAlpha = appear * (0.38f + 0.62f * depth01.pow(1.2f)) *
                    if (dimmed) 0.45f else 1f
                // 节点各自相位呼吸；自动滚动时幅度增强，与整球呼吸同频错相。
                val breathScale = 1f + (0.018f + 0.022f * idleBreathValue) *
                    sin(breathPhase + phases[index] * 1.7f)
                val selectScale = if (isSelected) 1f + 0.16f * selectionValue else 1f
                // 近大远小：深度缩放曲线见 depthScaleFactor。
                val radius = baseRadiiPx[index] * zoomFactor * depthScaleFactor(depth) *
                    breathScale * selectScale * easeOutBack(appear).coerceAtLeast(0.01f)
                val isConversation = node.kind == MemoryMapGraph.NodeKind.CONVERSATION
                val brushIndex = nodeColorIndices[index] +
                    if (isConversation) 0 else ConversationMacaron.size
                val accent = if (isConversation) {
                    ConversationMacaron[nodeColorIndices[index]][2]
                } else {
                    MemoryMacaron[nodeColorIndices[index]][2]
                }

                // 新节点/选中高亮：本体后一层贴身的实心柔光（填充、非描边），
                // 不再画大空心圈——旧描边环是画面里最饱和的元素，反而成了
                // 用户看到的「只有大空心圈」。新节点柔光随呼吸脉动。
                if (newNodeFlags[index]) {
                    val newPulse = 0.5f + 0.5f *
                        sin(breathPhase * 1.6f + phases[index] * 1.7f)
                    drawCircle(
                        color = accent.copy(
                            alpha = nodeAlpha * (0.20f + 0.14f * newPulse),
                        ),
                        radius = radius * (1.24f + 0.10f * newPulse),
                        center = center,
                    )
                }
                if (isSelected && selectionValue > 0.01f) {
                    drawCircle(
                        color = accent.copy(
                            alpha = nodeAlpha * 0.26f *
                                selectionValue.coerceAtMost(1f),
                        ),
                        radius = radius * 1.30f,
                        center = center,
                    )
                }
                // 外发光晕：贴身小光晕向外柔和消散（旧版 1.9 倍摊太开），
                // 选中时光晕更盛；自动滚动时随呼吸轻微脉动。
                val glowPulse = 1f + idleBreathValue * 0.10f *
                    sin(breathPhase + phases[index] * 1.7f)
                val glowRadius = radius *
                    (if (isSelected) 2.6f else 2.2f) * glowPulse
                withTransform({
                    translate(center.x, center.y)
                    scale(glowRadius, glowRadius, Offset.Zero)
                }) {
                    drawCircle(
                        brush = nodeGlowBrushes[brushIndex],
                        radius = 1f,
                        alpha = ((nodeAlpha * if (isSelected) 1f else 0.85f) *
                            (1f + idleBreathValue * 0.15f *
                                sin(breathPhase + phases[index] * 1.7f)))
                            .coerceAtMost(1f),
                    )
                }
                // 实心马卡龙本体：先铺一层实心档纯色底盘保证整颗填满看得清，
                // 再叠单位径向渐变做光影（渐变主体也是实心档，见 sphereBrush），
                // 无描边环。
                drawCircle(
                    color = accent.copy(alpha = nodeAlpha),
                    radius = radius,
                    center = center,
                )
                withTransform({
                    translate(center.x, center.y)
                    scale(radius, radius, Offset.Zero)
                }) {
                    drawCircle(
                        brush = nodeCoreBrushes[brushIndex],
                        radius = 1f,
                        alpha = nodeAlpha,
                    )
                }
                // 远浅：越靠背面越向背景色褪淡（明暗层次），正面几乎不叠；
                // 系数压低，避免把背面节点洗没（近深远浅主要靠 alpha 曲线）。
                val farFade = (1f - depth01) * (1f - depth01)
                if (farFade > 0.01f) {
                    drawCircle(
                        color = colors.surface.copy(
                            alpha = nodeAlpha * farFade * 0.30f,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
                // 白芯高光：只是一小点反光（旧版 0.46 倍半径、近乎全白，
                // 把本体上半颗洗成白色），背面随深度一起淡。
                withTransform({
                    translate(center.x - radius * 0.16f, center.y - radius * 0.20f)
                    scale(radius * 0.30f, radius * 0.30f, Offset.Zero)
                }) {
                    drawCircle(brush = highlightBrush, radius = 1f, alpha = nodeAlpha * 0.55f)
                }
                drawCircle(
                    color = Color.White.copy(alpha = nodeAlpha * 0.85f),
                    radius = radius * 0.11f,
                    center = Offset(
                        center.x - radius * 0.16f,
                        center.y - radius * 0.20f,
                    ),
                )
                // 最近新增标注：右上「新」徽标（脉动柔光已在本体后画），
                // 正面才显示徽标免得背面乱。
                if (newNodeFlags[index]) {
                    if (depth > 0f) {
                        val badgeCenter = Offset(
                            center.x + radius * 0.82f,
                            center.y - radius * 0.82f,
                        )
                        drawCircle(
                            color = accent.copy(alpha = nodeAlpha),
                            radius = newBadgeRadiusPx,
                            center = badgeCenter,
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = nodeAlpha * 0.9f),
                            radius = newBadgeRadiusPx,
                            center = badgeCenter,
                            style = rimStroke,
                        )
                        drawText(
                            textLayoutResult = newBadgeLabel,
                            topLeft = Offset(
                                badgeCenter.x - newBadgeLabel.size.width / 2f,
                                badgeCenter.y - newBadgeLabel.size.height / 2f,
                            ),
                            alpha = nodeAlpha.coerceIn(0f, 1f),
                        )
                    }
                }
                // 标签只在正面显示，靠近球缘时渐隐，背面不显示免得乱。
                if (!isSelected && depth <= LABEL_MIN_DEPTH) return
                val label = labels[index]
                val tier = tierOf(node.weight)
                val limbFade = ((depth - LABEL_MIN_DEPTH) / 0.55f).coerceIn(0f, 1f)
                val labelAlpha = nodeAlpha * limbFade * when {
                    isSelected -> 1f
                    tier >= 2 -> 0.95f
                    tier == 1 -> 0.85f
                    else -> 0.75f
                }
                if (labelAlpha <= 0.01f) return
                val labelTopLeft = Offset(
                    center.x - label.size.width / 2f,
                    center.y + radius + labelGapPx,
                )
                if (isSelected) {
                    val padX = labelGapPx * 1.4f
                    val padY = labelGapPx * 0.6f
                    drawRoundRect(
                        color = colors.surface.copy(alpha = 0.88f * selectionValue.coerceAtMost(1f)),
                        topLeft = Offset(labelTopLeft.x - padX, labelTopLeft.y - padY),
                        size = Size(
                            label.size.width + padX * 2f,
                            label.size.height + padY * 2f,
                        ),
                        cornerRadius = labelPillCorner,
                    )
                }
                drawText(
                    textLayoutResult = label,
                    topLeft = labelTopLeft,
                    alpha = labelAlpha.coerceIn(0f, 1f),
                )
            }

            for (orderIndex in drawOrder.indices) {
                val index = drawOrder[orderIndex]
                if (graph.nodes[index].id != selectedId) drawNode(index)
            }
            // 选中球永远在最上层。
            selectedId?.let { id -> indexById[id]?.let { drawNode(it) } }
        }

        if (graph.nodes.isEmpty()) {
            Text(
                text = stringResource(R.string.memory_map_empty),
                style = MiuixTheme.textStyles.body2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Text(
            text = stringResource(R.string.memory_map_hint),
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp),
        )

        // 图例：底部居中悬浮胶囊（半透明底+细描边），冷色=对话、暖色=记忆要点，
        // 与节点马卡龙冷/暖色系对应；居中不挡左下角，也不与详情卡抢位置。
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
                // 阴影统一：余额胶囊同款同参数原样。
                .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                .balanceCapsuleDropShadow(cornerRadius = 999.dp, elevationDp = 6f)
                .background(
                    colors.surface.copy(alpha = 0.82f),
                    RoundedCornerShape(999.dp),
                )
                .border(0.5.dp, colors.dividerLine, RoundedCornerShape(999.dp))
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LegendDot(ConversationDot, stringResource(R.string.memory_map_conversation_node))
            Box(
                modifier = Modifier
                    .size(width = 1.dp, height = 12.dp)
                    .background(colors.dividerLine),
            )
            LegendDot(MemoryDot, stringResource(R.string.memory_map_memory_node))
        }

        if (displayed != null) {
            val displayedIndex = indexById[displayed.id] ?: 0
            MemoryDetailCard(
                node = displayed,
                // 锚点在布局阶段按当前自转角现算：拖动转球时卡片跟随节点，
                // 且逐帧变化不触发重组。
                anchorProvider = {
                    val size = canvasSizeState.value
                    projectAll()
                    val offset = displayedIndex * MemoryMapGraph.PROJECTED_SIZE
                    val radius = sphereRadiusPx(size.width, size.height)
                    Offset(
                        size.width / 2f + projected[offset] * radius,
                        size.height / 2f + projected[offset + 1] * radius,
                    )
                },
                anchorRadiusProvider = {
                    val size = canvasSizeState.value
                    projectAll()
                    val offset = displayedIndex * MemoryMapGraph.PROJECTED_SIZE
                    baseRadiiPx.getOrElse(displayedIndex) { 0f } *
                        zoomFactor(scaleState.floatValue) *
                        depthScaleFactor(projected[offset + 2])
                },
                canvasSize = canvasSizeState.value,
                progress = { selection.value },
                isNew = newNodeFlags.getOrElse(displayedIndex) { false },
                onClose = { selectedIdState.value = null },
                onOpenConversation = onOpenConversation,
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .background(color.copy(alpha = 0.22f), CircleShape),
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, CircleShape),
            )
            Box(
                modifier = Modifier
                    .size(3.dp)
                    .background(Color.White.copy(alpha = 0.9f), CircleShape),
            )
        }
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/**
 * 详情卡：定位在节点旁（优先上方、放不下翻到下方，横向钳制在画布内），
 * 以节点所在点为变换原点缩放展开，像从那颗球里跳出来。
 * 锚点由 [anchorProvider] 在布局/绘制阶段现算，转球时卡片跟随节点。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryDetailCard(
    node: MemoryMapGraph.Node,
    anchorProvider: () -> Offset,
    anchorRadiusProvider: () -> Float,
    canvasSize: IntSize,
    progress: () -> Float,
    isNew: Boolean,
    onClose: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current
    var cardSize by remember(node.id) { mutableStateOf(IntSize.Zero) }
    val marginPx = with(density) { 12.dp.toPx() }
    val gapPx = with(density) { 14.dp.toPx() }
    val cardWidthPx = minOf(
        with(density) { 300.dp.toPx() },
        (canvasSize.width - marginPx * 2f).coerceAtLeast(0f),
    )
    val estimatedHeightPx = if (cardSize.height > 0) {
        cardSize.height.toFloat()
    } else {
        with(density) { 160.dp.toPx() }
    }
    // [cardX, cardY, originX, originY]，布局与绘制阶段共用同一份现算结果。
    val placement = remember { FloatArray(4) }
    fun computePlacement() {
        val anchor = anchorProvider()
        val anchorRadiusPx = anchorRadiusProvider()
        val cardX = (anchor.x - cardWidthPx / 2f)
            .coerceIn(marginPx, (canvasSize.width - cardWidthPx - marginPx).coerceAtLeast(marginPx))
        val aboveY = anchor.y - anchorRadiusPx - gapPx - estimatedHeightPx
        val cardY = if (aboveY >= marginPx) {
            aboveY
        } else {
            (anchor.y + anchorRadiusPx + gapPx)
                .coerceAtMost(
                    (canvasSize.height - estimatedHeightPx - marginPx).coerceAtLeast(marginPx),
                )
        }
        placement[0] = cardX
        placement[1] = cardY
        placement[2] = if (cardWidthPx > 0f) {
            ((anchor.x - cardX) / cardWidthPx).coerceIn(0f, 1f)
        } else {
            0.5f
        }
        placement[3] = if (estimatedHeightPx > 0f) {
            ((anchor.y - cardY) / estimatedHeightPx).coerceIn(0f, 1f)
        } else {
            0.5f
        }
    }
    val isConversation = node.kind == MemoryMapGraph.NodeKind.CONVERSATION
    val accent = if (isConversation) ConversationDot else MemoryDot
    val timeText = remember(node.id, node.updatedAtMillis) {
        if (node.updatedAtMillis > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(node.updatedAtMillis))
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .offset {
                computePlacement()
                IntOffset(placement[0].roundToInt(), placement[1].roundToInt())
            }
            .width(with(density) { cardWidthPx.toDp() })
            .onSizeChanged { cardSize = it }
            .graphicsLayer {
                outsets = balanceCapsuleShadowOutsets()
                computePlacement()
                val p = progress()
                val clamped = p.coerceIn(0f, 1f)
                alpha = clamped
                val cardScale = 0.55f + 0.45f * p
                scaleX = cardScale
                scaleY = cardScale
                transformOrigin = TransformOrigin(placement[2], placement[3])
            }
            // 阴影统一：余额胶囊同款同参数原样。
            .balanceCapsuleDropShadow(cornerRadius = 20.dp, elevationDp = 6f)
            .background(colors.surface, RoundedCornerShape(20.dp))
            .border(0.5.dp, colors.dividerLine, RoundedCornerShape(20.dp))
            .clickable(interactionSource = null, indication = null) {}
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .background(accent, CircleShape),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = stringResource(
                    if (isConversation) {
                        R.string.memory_map_conversation_node
                    } else {
                        R.string.memory_map_memory_node
                    },
                ),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            if (isNew) {
                Text(
                    text = "最近新增",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = accent,
                    modifier = Modifier
                        .background(
                            accent.copy(alpha = 0.14f),
                            RoundedCornerShape(999.dp),
                        )
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = stringResource(R.string.action_close),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier
                    .clickable { onClose() }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = node.title,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            maxLines = 3,
        )
        if (node.detail.isNotBlank() && node.detail != node.title) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = node.detail,
                style = MiuixTheme.textStyles.body2,
                color = colors.onSurfaceVariantSummary,
                maxLines = 5,
            )
        }
        if (node.keywords.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                node.keywords.forEach { keyword ->
                    Text(
                        text = keyword,
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurface,
                        modifier = Modifier
                            .background(colors.surfaceContainerHigh, RoundedCornerShape(999.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
        }
        if (timeText != null || isConversation) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = timeText.orEmpty(),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                if (isConversation) {
                    Text(
                        text = stringResource(R.string.memory_map_open_conversation),
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        modifier = Modifier
                            .clickable { onOpenConversation(node.id) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * 节点本体渐变：主体是实心档 shades[2]，亮面只在左上一小片、深缘只在右下
 * 边缘。旧版中心落在近白的 shades[0]、半径 1.55 让大半颗盘面停在浅档，
 * 浅色背景下整颗被洗没。
 */
private fun sphereBrush(shades: List<Color>): Brush = Brush.radialGradient(
    0f to shades[1],
    0.42f to shades[2],
    0.82f to shades[2],
    1f to shades[3],
    center = Offset(-0.30f, -0.34f),
    radius = 1.35f,
)

/** 连接权重分四档：越重要/连接越多亮点越大，档间拉开差距形成层次。 */
private fun tierOf(weight: Float): Int = when {
    weight >= 0.80f -> 3
    weight >= 0.62f -> 2
    weight >= 0.48f -> 1
    else -> 0
}

/** 节点是发光小点不是大球：核心半径 3.5–7dp，靠光晕显形（用户 1.4.1 定版）。 */
private fun tierRadiusDp(weight: Float): Float = when (tierOf(weight)) {
    3 -> 7f
    2 -> 5.5f
    1 -> 4.5f
    else -> 3.5f
}

/** 放大时发光点与光晕同比例放大（与球体同一缩放比，用户 1.4.1 定版）。 */
private fun zoomFactor(scale: Float): Float = scale

/**
 * 近大远小：深度 -1（背面）→0.50、0（球缘）→约 0.86、1（正面）→1.35，
 * 前后比约 2.7 倍，比投影层自带缩放层次更分明。绘制/点击/详情锚点共用。
 */
private fun depthScaleFactor(depth: Float): Float {
    val depth01 = ((depth + 1f) * 0.5f).coerceIn(0f, 1f)
    return 0.50f + 0.85f * depth01.pow(1.25f)
}

/** 入场轻微过冲后落定，与 Next 缓慢平滑的动画习惯一致。 */
private fun easeOutBack(t: Float): Float {
    val c1 = 1.70158f
    val c3 = c1 + 1f
    val u = t - 1f
    return 1f + c3 * u * u * u + c1 * u * u
}

private const val MIN_SCALE = 0.5f
private const val MAX_SCALE = 4f
private const val GOLDEN_ANGLE_F = 2.399963f
/** 初始俯仰：略俯视，节点群立体感更强。 */
private const val INITIAL_PITCH = 0.32f
/** 入场自转幅度（弧度）：球体滚入落定。 */
private const val ENTRANCE_YAW = -1.0f
/** 闲置自转角速度（弧度/秒）：极缓慢，选中或拖动时停。 */
private const val IDLE_YAW_SPEED = 0.018f
/** 惯性角速度上限（弧度/秒），防止甩太快。 */
private const val MAX_ANGULAR_VELOCITY = 3.5f
/** 横向跟手补偿的 cos(pitch) 下限：增益最高约 2.2 倍，防俯仰奇点暴冲。 */
private const val MAX_YAW_GAIN_COS = 0.45f
/** 角速度 EMA 时间常数（秒）：约 45ms 记忆，跟得上甩动又不抖。 */
private const val VELOCITY_EMA_SECONDS = 0.045f
/** 惯性指数衰减率（/秒）：约 1.5s 滑行收尾，与缓慢平滑动画习惯一致。 */
private const val INERTIA_DECAY_PER_SECOND = 1.7f
/** 惯性停止阈值（弧度/秒）。 */
private const val INERTIA_STOP_SPEED = 0.008f
/** 对话节点判「最近新增」的时间窗：7 天。 */
private const val NEW_NODE_WINDOW_MILLIS = 7L * 24 * 60 * 60 * 1000
/** 新标注上限：对话最多 4 个、记忆要点最多 3 条，免得满屏徽标。 */
private const val MAX_NEW_CONVERSATION_NODES = 4
private const val MAX_NEW_MEMORY_NODES = 3
/** 标签显示的最小深度：背面与球缘附近不显示。 */
private const val LABEL_MIN_DEPTH = 0.12f
private val MAX_LABEL_CHARS = intArrayOf(7, 8, 9, 11)
private val LABEL_SP = floatArrayOf(10.5f, 11f, 11.5f, 12f)
