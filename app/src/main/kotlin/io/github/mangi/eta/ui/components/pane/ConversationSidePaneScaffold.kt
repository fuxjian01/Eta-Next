package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.mangi.eta.ui.components.coui.couiCanvasColor
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastRoundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.app.LocalTopLayer
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.pow
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.TopLayerHost
import io.github.mangi.eta.ui.components.TopLayerState

private object ConversationPaneMetrics {
    val PaneMaxWidth = 340.dp
    val PaneWidthFraction = 0.84f
    // 侧栏开合动画（1.0.10）：主内容同步右移并略缩小、圆角渐显成卡片，
    // 侧栏自身从 0.96 缩放/0.55 透明度渐入；弹簧刚度 200、临界阻尼，
    // 整程约 320-400ms 无回弹。手势拖动时全部效果跟手，松手按位置/速度
    // 吸附。动画只驱动 placeWithLayer 的 offset/scale/alpha，不重组列表。
    // 主内容不再叠全屏遮罩（scrim），点击关闭只保留透明点击层。
    const val SettleDampingRatio = 1f
    const val SettleStiffness = 200f
    const val PageScaleShrink = 0.035f
    const val PanelScaleShrink = 0.04f
    const val PanelAlphaFloor = 0.55f
    const val PageCornerMaxDp = 28f
    // 侧栏物理右侧圆角：与扁平外壳 26dp 卡片圆角语汇一致，左侧贴边直角。
    val PanelCornerRadius = 26.dp
    // 侧栏右缘外侧淡晕影：只在侧栏结束边缘外向右晕开 14dp，贴边处
    // alpha 0.14、向外渐隐到 0；不是主内容遮罩、不是内缘/左侧一圈、
    // 不用图层投影（shadowElevation）。沿右缘边界（含上下 26dp 圆弧）
    // 分 28 层描边叠出径向渐隐，圆角处自然收；图层 alpha 随开合进度。
    val PanelEdgeShadowWidth = 14.dp
    const val PanelEdgeShadowAlpha = 0.14f
    const val PanelEdgeShadowSteps = 28
    const val SettleVisibilityThresholdPx = 0.5f
    const val SettlePositionThresholdFraction = 0.5f
}

@Composable
fun ConversationSidePaneScaffold(
    state: ConversationPaneUiState,
    visible: Boolean,
    backHandlerEnabled: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onOpenBrowser: () -> Unit = {},
    onConversationSelected: (String) -> Unit,
    onConversationTogglePin: (ConversationSummaryUi) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onConversationsBatchDelete: (List<String>) -> Unit = {},
    onCreateProject: () -> Unit = {},
    onProjectNewConversation: (String) -> Unit = {},
    onProjectEdit: (String) -> Unit = {},
    onProjectDelete: (String) -> Unit = {},
    onConversationMoveToProject: (ConversationSummaryUi) -> Unit = {},
    onConversationRemoveFromProject: (ConversationSummaryUi) -> Unit = {},
    onConversationsMoveToProject: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenQuickCard: (String) -> Unit = {},
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier,
    activeModelLabel: String? = null,
    hasPermissionAttention: Boolean = false,
    hasUpdateAttention: Boolean = false,
    content: @Composable () -> Unit,
) {
    // 直接观察当前场景生命周期状态本身，需在进入 CREATED/STOPPED 时仍能收到变更，故不使用 collectAsStateWithLifecycle。
    val sceneLifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val navigationEventState = rememberNavigationEventState(NavigationEventInfo.None)
    val existingTopLayer = LocalTopLayer.current
    val fallbackTopLayer = if (existingTopLayer == null) remember { TopLayerState() } else null
    val activeTopLayer = existingTopLayer ?: fallbackTopLayer!!

    CompositionLocalProvider(LocalTopLayer provides activeTopLayer) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val paneWidth = minOf(maxWidth * ConversationPaneMetrics.PaneWidthFraction, ConversationPaneMetrics.PaneMaxWidth)
        val paneWidthPx = with(density) { paneWidth.toPx() }
        val anchors = remember(paneWidthPx) {
            DraggableAnchors {
                ConversationPaneAnchor.Closed at 0f
                ConversationPaneAnchor.Open at paneWidthPx
            }
        }
        val paneDragState = remember {
            AnchoredDraggableState(
                initialValue = if (visible) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed,
                anchors = anchors,
            )
        }
        // 在目标状态切换的瞬间震动（动画起步时），不等侧栏完全打开/关闭。
        val paneHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
        val lastPaneTargetState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(paneDragState.targetValue) }
        androidx.compose.runtime.LaunchedEffect(paneDragState.targetValue) {
            if (paneDragState.targetValue != lastPaneTargetState.value) {
                lastPaneTargetState.value = paneDragState.targetValue
                paneHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            }
        }
        val settleAnimation = remember {
            spring<Float>(
                dampingRatio = ConversationPaneMetrics.SettleDampingRatio,
                stiffness = ConversationPaneMetrics.SettleStiffness,
                visibilityThreshold = ConversationPaneMetrics.SettleVisibilityThresholdPx,
            )
        }
        // 主内容圆角随进度渐显：预创建 0..28dp 阶梯形状，动画期只查表不分配。
        val pageCornerShapes = remember {
            (0..14).map { step ->
                RoundedCornerShape((ConversationPaneMetrics.PageCornerMaxDp * step / 14f).dp)
            }
        }
        val panelShape = remember {
            AbsoluteRoundedCornerShape(
                topRight = ConversationPaneMetrics.PanelCornerRadius,
                bottomRight = ConversationPaneMetrics.PanelCornerRadius,
            )
        }
        // 右缘晕影的描边层：每层描边以右缘边界为中心、向外伸出不同距离，
        // 内侧一半被侧栏内侧裁剪掉；各层 alpha 按累计曲线
        // A(d) = 0.14 * (1 - d/14dp)^1.6 反解，叠加后贴边 0.14、14dp 处为 0。
        // Stroke 预创建复用，绘制期不分配。
        val panelEdgeShadowStrokes = remember(density) {
            val widthDp = ConversationPaneMetrics.PanelEdgeShadowWidth.value
            val steps = ConversationPaneMetrics.PanelEdgeShadowSteps
            var outerCumulativeAlpha = 0f
            buildList {
                for (step in steps downTo 1) {
                    val innerDistanceDp = widthDp * (step - 1) / steps
                    val cumulativeAlpha = ConversationPaneMetrics.PanelEdgeShadowAlpha *
                        (1f - innerDistanceDp / widthDp).pow(1.6f)
                    val layerAlpha = 1f - (1f - cumulativeAlpha) / (1f - outerCumulativeAlpha)
                    val strokeWidthPx = with(density) { (2f * widthDp * step / steps).dp.toPx() }
                    add(Stroke(width = strokeWidthPx) to layerAlpha)
                    outerCumulativeAlpha = cumulativeAlpha
                }
            }
        }
        // 晕影边界/内侧裁剪路径复用，仅高度变化时重建。
        val panelEdgeShadowPaths = remember { PanelEdgeShadowPaths() }
        val flingBehavior = AnchoredDraggableDefaults.flingBehavior(
            state = paneDragState,
            positionalThreshold = { distance ->
                distance * ConversationPaneMetrics.SettlePositionThresholdFraction
            },
            animationSpec = settleAnimation,
        )
        val currentVisible by rememberUpdatedState(visible)
        val currentOnOpen by rememberUpdatedState(onOpen)
        val currentOnDismiss by rememberUpdatedState(onDismiss)
        val dragInteractions = remember { MutableInteractionSource() }
        val isDragging by dragInteractions.collectIsDraggedAsState()
        val isRevealed by remember(paneDragState) {
            derivedStateOf {
                val offset = paneDragState.offset
                !offset.isNaN() && offset > 0.5f
            }
        }
        val panelListState = rememberLazyListState()
        var quickCardDragging by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val closePane: () -> Unit = {
            focusManager.clearFocus()
            keyboard?.hide()
            if (currentVisible) {
                currentOnDismiss()
            } else {
                scope.launch { paneDragState.animateTo(ConversationPaneAnchor.Closed, settleAnimation) }
            }
        }
        LaunchedEffect(isRevealed) {
            if (isRevealed) {
                focusManager.clearFocus()
                keyboard?.hide()
            }
        }

        SideEffect {
            paneDragState.updateAnchors(anchors)
        }

        LaunchedEffect(visible, paneWidthPx) {
            if (!visible && isRevealed) {
                focusManager.clearFocus()
                keyboard?.hide()
            }
            val target = if (visible) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed
            if (paneDragState.targetValue != target || paneDragState.settledValue != target) {
                paneDragState.animateTo(target, settleAnimation)
            }
        }

        LaunchedEffect(paneDragState) {
            conversationPaneSettledValues(paneDragState) { isDragging }.collectLatest { settledValue ->
                val settledOpen = settledValue == ConversationPaneAnchor.Open
                if (settledOpen != currentVisible) {
                    if (settledOpen) {
                        currentOnOpen()
                    } else {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        currentOnDismiss()
                    }
                }
            }
        }

        // NavDisplay 的退出条目在转场期间仍会保留组合；仅允许已稳定显示的首页
        // 处理侧栏返回，避免它抢先消费二级页面的第一次返回事件。
        NavigationBackHandler(
            state = navigationEventState,
            isBackEnabled = isRevealed &&
                backHandlerEnabled &&
                sceneLifecycleState == Lifecycle.State.RESUMED,
            onBackCompleted = closePane,
        )

        Box(
            modifier = Modifier.fillMaxSize()
                .clipToBounds()
                .background(couiCanvasColor())
                // 右滑拉出侧栏、左滑收起，由共同容器统一接管横向手势。
                .anchoredDraggable(
                    state = paneDragState,
                    reverseDirection = false,
                    orientation = Orientation.Horizontal,
                    // 1.5.5：长按拖卡片时锁侧栏横向手势，侧栏不跟着移动。
                    enabled = backHandlerEnabled && !quickCardDragging && sceneLifecycleState == Lifecycle.State.RESUMED,
                    flingBehavior = flingBehavior,
                    interactionSource = dragInteractions,
                ),
            contentAlignment = AbsoluteAlignment.TopLeft,
        ) {
            // 两个槽位并排测量和放置，由同一位移推移；不在聊天内容下面叠放侧栏。
            // 侧栏保留组合，避免每次起手重新创建列表和搜索框。
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    ConversationPanePanel(
                        state = state,
                        width = paneWidth,
                        listState = panelListState,
                        isRevealed = isRevealed,
                        activeModelLabel = activeModelLabel,
                        hasPermissionAttention = hasPermissionAttention,
                        hasUpdateAttention = hasUpdateAttention,
                        onSearchChange = onSearchChange,
                        onNewConversation = onNewConversation,
                        onOpenTerminal = onOpenTerminal,
                        onOpenBrowser = onOpenBrowser,
                        onConversationSelected = onConversationSelected,
                        onConversationTogglePin = onConversationTogglePin,
                        onConversationRename = onConversationRename,
                        onConversationExport = onConversationExport,
                        onConversationDelete = onConversationDelete,
                        onConversationsBatchDelete = onConversationsBatchDelete,
                        onCreateProject = onCreateProject,
                        onProjectNewConversation = onProjectNewConversation,
                        onProjectEdit = onProjectEdit,
                        onProjectDelete = onProjectDelete,
                        onConversationMoveToProject = onConversationMoveToProject,
                        onConversationRemoveFromProject = onConversationRemoveFromProject,
                        onConversationsMoveToProject = onConversationsMoveToProject,
                        onOpenSettings = onOpenSettings,
                        onOpenModelProviders = onOpenModelProviders,
                        onOpenQuickCard = onOpenQuickCard,
                        onOpenTools = onOpenTools,
                        onOpenSkills = onOpenSkills,
                        onOpenScheduledTasks = onOpenScheduledTasks,
                        onOpenCharacters = onOpenCharacters,
                        onOpenPermissions = onOpenPermissions,
                        onQuickCardDraggingChange = { quickCardDragging = it },
                        modifier = Modifier
                            .focusProperties { onEnter = { if (!isRevealed) cancelFocusChange() } }
                            .focusGroup()
                            .then(if (!isRevealed) Modifier.clearAndSetSemantics {} else Modifier),
                    )
                    // 主内容不叠遮罩：打开侧栏后右侧对话页保持原亮度，
                    // 层次只靠侧栏右缘外侧的淡晕影（下方第三个槽位）。
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .background(MiuixTheme.colorScheme.background),
                    ) {
                        Box(
                            modifier = Modifier
                                .focusProperties {
                                    onEnter = { if (isRevealed) cancelFocusChange() }
                                }
                                .focusGroup()
                                .then(if (isRevealed) Modifier.clearAndSetSemantics {} else Modifier),
                        ) {
                            content()
                        }
                        // 透明点击层：只负责点按关闭，不画任何暗色。
                        if (isRevealed) {
                            Box(
                                modifier = Modifier.fillMaxSize().clickable(
                                    interactionSource = null,
                                    indication = null,
                                    onClickLabel = stringResource(R.string.action_close),
                                    onClick = closePane,
                                ),
                            )
                        }
                    }
                    // 侧栏右缘外侧晕影层：宽 26dp 圆角区 + 14dp 外晕，
                    // 本地 x=26dp 为侧栏右缘、x=0 为上下圆弧圆心所在竖线。
                    // 纯绘制、无指针输入，点击穿透到下方透明点击层。
                    Box(
                        modifier = Modifier
                            .width(
                                ConversationPaneMetrics.PanelCornerRadius +
                                    ConversationPaneMetrics.PanelEdgeShadowWidth,
                            )
                            .fillMaxHeight()
                            .clearAndSetSemantics {}
                            .drawBehind {
                                val radiusPx = ConversationPaneMetrics.PanelCornerRadius.toPx()
                                panelEdgeShadowPaths.update(radiusPx, size.height)
                                // 裁掉侧栏内侧，描边只剩右缘外侧一半，
                                // 晕影不压进侧栏、也不铺满主内容。
                                clipPath(panelEdgeShadowPaths.interior, ClipOp.Difference) {
                                    for ((stroke, layerAlpha) in panelEdgeShadowStrokes) {
                                        drawPath(
                                            path = panelEdgeShadowPaths.boundary,
                                            color = Color.Black,
                                            alpha = layerAlpha,
                                            style = stroke,
                                        )
                                    }
                                }
                            },
                    )
                },
            ) { measurables, constraints ->
                val panel = measurables[0].measure(
                    Constraints.fixed(paneWidthPx.fastRoundToInt(), constraints.maxHeight),
                )
                val page = measurables[1].measure(
                    Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                )
                val panelEdgeShadow = measurables[2].measure(
                    Constraints.fixed(
                        with(density) {
                            (ConversationPaneMetrics.PanelCornerRadius +
                                ConversationPaneMetrics.PanelEdgeShadowWidth).roundToPx()
                        },
                        constraints.maxHeight,
                    ),
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    // 物理左侧是会话区；不随 RTL 改变槽位的关系。
                    val motion = conversationPaneMotion(paneDragState.offset, paneWidthPx)
                    val offset = motion.foregroundOffset.fastRoundToInt()
                    val progress = motion.progress
                    val panelScale = 1f - ConversationPaneMetrics.PanelScaleShrink * (1f - progress)
                    // 侧栏滑入时轻微放大并淡入，锚点在左缘，营造层次感。
                    panel.placeWithLayer(offset - panel.width, 0) {
                        scaleX = panelScale
                        scaleY = panelScale
                        alpha = ConversationPaneMetrics.PanelAlphaFloor +
                            (1f - ConversationPaneMetrics.PanelAlphaFloor) * progress
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        // 右上/右下 26dp 圆角裁剪（左侧贴边直角），无图层投影。
                        shape = panelShape
                        clip = true
                    }
                    // 主内容右移的同时略缩小、圆角渐显，像一张被推开的卡片；
                    // 关闭时反向恢复。仅图层变换，不触发内容重组。
                    page.placeWithLayer(offset, 0) {
                        val pageScale = 1f - ConversationPaneMetrics.PageScaleShrink * progress
                        scaleX = pageScale
                        scaleY = pageScale
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                        shape = pageCornerShapes[(progress * 14f).fastRoundToInt().coerceIn(0, 14)]
                        clip = progress > 0f
                    }
                    // 右缘晕影压在主内容左缘之上、只占侧栏右缘外 14dp：
                    // 与侧栏同缩放/同锚点，本地 x=26dp 恒对齐缩放后的
                    // 侧栏右缘、上下圆弧恒对齐 26dp 圆角；alpha 随进度
                    // 渐入渐出。完全打开时右缘在 paneWidthPx 处。
                    val panelRightEdgePx = offset - panel.width * (1f - panelScale)
                    val panelCornerRadiusPx = with(density) {
                        ConversationPaneMetrics.PanelCornerRadius.toPx()
                    }
                    panelEdgeShadow.placeWithLayer(
                        (panelRightEdgePx - panelCornerRadiusPx * panelScale).fastRoundToInt(),
                        0,
                    ) {
                        scaleX = panelScale
                        scaleY = panelScale
                        alpha = progress
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                }
            }
        }
        if (fallbackTopLayer != null) {
            TopLayerHost(fallbackTopLayer)
        }
    }
    }
}

/**
 * 侧栏右缘晕影的复用路径。本地坐标：x=0 为上下圆弧圆心所在竖线，
 * x=[radiusPx] 为侧栏右缘直边，圆弧半径即侧栏 26dp 右侧圆角。
 * [boundary] 是右缘轮廓（上圆弧 + 直边 + 下圆弧），晕影描边沿它展开；
 * [interior] 是轮廓左侧的侧栏内侧区域，绘制时以 Difference 裁掉，
 * 只保留轮廓外侧的晕影。仅高度/半径变化时重建，绘制期不分配。
 */
private class PanelEdgeShadowPaths {
    val boundary: Path = Path()
    val interior: Path = Path()
    private var builtRadiusPx: Float = Float.NaN
    private var builtHeightPx: Float = Float.NaN

    fun update(radiusPx: Float, heightPx: Float) {
        if (radiusPx == builtRadiusPx && heightPx == builtHeightPx) return
        builtRadiusPx = radiusPx
        builtHeightPx = heightPx
        // 高度不足两个圆角时圆弧仍按半径画，直边退化为一点，不产生负长度。
        val straightBottomPx = maxOf(heightPx - radiusPx, radiusPx)
        boundary.reset()
        boundary.moveTo(0f, 0f)
        boundary.arcTo(
            rect = Rect(-radiusPx, 0f, radiusPx, 2f * radiusPx),
            startAngleDegrees = -90f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        boundary.lineTo(radiusPx, straightBottomPx)
        boundary.arcTo(
            rect = Rect(-radiusPx, heightPx - 2f * radiusPx, radiusPx, heightPx),
            startAngleDegrees = 0f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        interior.reset()
        interior.moveTo(0f, 0f)
        interior.arcTo(
            rect = Rect(-radiusPx, 0f, radiusPx, 2f * radiusPx),
            startAngleDegrees = -90f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        interior.lineTo(radiusPx, straightBottomPx)
        interior.arcTo(
            rect = Rect(-radiusPx, heightPx - 2f * radiusPx, radiusPx, heightPx),
            startAngleDegrees = 0f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        // 沿顶/底边向左封闭，覆盖描边伸入侧栏内侧的全部范围。
        interior.lineTo(-radiusPx, heightPx)
        interior.lineTo(-radiusPx, 0f)
        interior.close()
    }
}
