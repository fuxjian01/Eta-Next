package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Toll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.balance.BalanceCurrency
import io.github.mangi.eta.data.balance.BalanceFetchResult
import io.github.mangi.eta.data.balance.BalanceSource
import io.github.mangi.eta.data.balance.ProviderBalance
import io.github.mangi.eta.data.balance.ProviderBalanceClient
import io.github.mangi.eta.data.balance.formatCny
import io.github.mangi.eta.data.balance.formatPoints
import io.github.mangi.eta.data.balance.formatOriginalAmount
import io.github.mangi.eta.data.balance.formatRate
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.BalanceCapsuleSettings
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.CapsuleTokenUsage
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.TokenUsageRepository
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.model.AgentModelOptionUi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.drawGlassShadow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 余额胶囊阴影与 Token 用量面板原样同款：面板走 GlassTransformPopup，
 * 其 GlassPopupDefaults.visuals() 默认阴影即 GlassShadows.Regular
 * （黑 alpha 0.05、offsetY 2、radius 64、dispersion 0.5，源密度 3）。
 * 这里直接用同一 drawGlassShadow + GlassShadows.Regular 渲染，不再另抄
 * 近似参数（此前抄的是无玻璃兜底卡的 radius16/alpha0.12，明显更重更紧）。
 * 设置强度以默认 6 为基准：6 时与面板逐参数一致，调大只加深阴影色 alpha，
 * 0 或开关关闭则无阴影。对话页与设置页预览共用本函数。
 */
internal fun Modifier.balanceCapsuleDropShadow(
    cornerRadius: Dp,
    elevationDp: Float,
): Modifier = balanceCapsuleDropShadow({ cornerRadius }, { elevationDp })

/**
 * 同上，参数在绘制阶段读取：形变/拖动动画逐帧改圆角与强度时不触发重组。
 * 全软件阴影统一走这一套（2026-12-21 用户定版），不抄近似参数。
 */
internal fun Modifier.balanceCapsuleDropShadow(
    cornerRadius: () -> Dp,
    elevationDp: () -> Float,
): Modifier = drawBehind {
    val elevation = elevationDp()
    if (elevation > 0f) {
        val scale = elevation / BalanceCapsuleSettings.DEFAULT_SHADOW_ELEVATION_DP
        val shadow = if (scale == 1f) {
            GlassShadows.Regular
        } else {
            GlassShadows.Regular.copy(
                color = Color.Black.copy(alpha = (0.05f * scale).coerceIn(0f, 0.6f)),
            )
        }
        drawGlassShadow(GlassShape(cornerRadius()), shadow, 1f)
    }
}

/** 胶囊阴影离屏层外扩：Regular 半径 64/源密度 3 ≈ 21.3dp，防止 graphicsLayer 裁出方边。 */
internal fun balanceCapsuleShadowOutsets(): LayerOutsets {
    val shadow = GlassShadows.Regular
    val reach = (shadow.radius / GlassDefaults.SourceDensity).dp
    val offsetX = (shadow.offsetX / GlassDefaults.SourceDensity).dp
    val offsetY = (shadow.offsetY / GlassDefaults.SourceDensity).dp
    return LayerOutsets(
        left = (reach - offsetX).coerceAtLeast(0.dp),
        top = (reach - offsetY).coerceAtLeast(0.dp),
        right = (reach + offsetX).coerceAtLeast(0.dp),
        bottom = (reach + offsetY).coerceAtLeast(0.dp),
    )
}

/**
 * 聊天页内余额悬浮胶囊（非系统悬浮窗）：叠加在消息流之上，可拖动贴边、点击展开/收起。
 * 容器本身不拦截触摸，只有胶囊本体可点可拖；底部预留输入栏高度，不遮挡输入框。
 * 展开态下按下胶囊外任意区域（含开始滑动列表）自动收起；外观（大小/颜色/透明度/阴影）
 * 读取 [BalanceCapsuleSettings] 的外观字段渲染，与设置页预览同一套参数。
 */
@Composable
internal fun BalanceCapsuleOverlay(
    conversationId: String?,
    selectedModel: AgentModelOptionUi?,
    isStreaming: Boolean,
    liveSessionInputTokens: Long = 0L,
    liveSessionOutputTokens: Long = 0L,
    streamingEstimatedTokens: Long = 0L,
    topInset: Dp,
    modifier: Modifier = Modifier,
) {
    val settings by SettingsDataStore.balanceCapsuleSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = null)
    val currentSettings = settings
    // 云析直达下载进行中时，即使余额胶囊被关/未选模型，也要有液体胶囊显示进度
    // 与暂停/取消入口，不能下载了却无处看（2.1.8）。
    val yunxiState by YunxiChatDownload.state.collectAsStateWithLifecycle()
    if (currentSettings == null || !currentSettings.enabled || selectedModel == null) {
        if (yunxiState != null) {
            YunxiStandaloneCapsule(topInset = topInset, modifier = modifier)
        }
        return
    }
    BalanceCapsuleContent(
        settings = currentSettings,
        conversationId = conversationId,
        selectedModel = selectedModel,
        isStreaming = isStreaming,
        liveSessionInputTokens = liveSessionInputTokens,
        liveSessionOutputTokens = liveSessionOutputTokens,
        streamingEstimatedTokens = streamingEstimatedTokens,
        topInset = topInset,
        modifier = modifier,
    )
}

@Composable
private fun BalanceCapsuleContent(
    settings: BalanceCapsuleSettings,
    conversationId: String?,
    selectedModel: AgentModelOptionUi,
    isStreaming: Boolean,
    liveSessionInputTokens: Long,
    liveSessionOutputTokens: Long,
    streamingEstimatedTokens: Long,
    topInset: Dp,
    modifier: Modifier = Modifier,
) {
    val providers by ProviderRepository.providersFlow()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val provider = providers.firstOrNull { it.id == selectedModel.providerId } ?: return
    BalanceCapsuleLoaded(
        settings = settings,
        provider = provider,
        conversationId = conversationId,
        selectedModel = selectedModel,
        isStreaming = isStreaming,
        liveSessionInputTokens = liveSessionInputTokens,
        liveSessionOutputTokens = liveSessionOutputTokens,
        streamingEstimatedTokens = streamingEstimatedTokens,
        topInset = topInset,
        modifier = modifier,
    )
}

@Composable
private fun BalanceCapsuleLoaded(
    settings: BalanceCapsuleSettings,
    provider: ProviderSetting,
    conversationId: String?,
    selectedModel: AgentModelOptionUi,
    isStreaming: Boolean,
    liveSessionInputTokens: Long,
    liveSessionOutputTokens: Long,
    streamingEstimatedTokens: Long,
    topInset: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = rememberFlatChatPalette()
    val customEndpoint = settings.customEndpointFor(provider.id)
    val showsBalance = settings.displayContent.showsBalance
    val showsToken = settings.displayContent.showsToken

    var balanceResult by remember(provider.id) { mutableStateOf<BalanceFetchResult?>(null) }
    var refreshing by remember(provider.id) { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }

    // 本会话 token 实时刷新：账本 Flow 落盘即推（修结束 500ms 一次性读与异步落盘的竞态），
    // 运行中再与本会话实时统计逐项取大，数字随每步推进、不等整轮结束。
    val ledgerTokenUsage by remember(context, conversationId, showsToken) {
        if (showsToken) {
            TokenUsageRepository.capsuleUsageFlow(context, conversationId)
        } else {
            kotlinx.coroutines.flow.flowOf<CapsuleTokenUsage?>(null)
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    // 2.0.7 用户改定：胶囊只显示合计（账本+已确认实时统计，不带流式估算滚动），
    // 展开面板才显示实时更新（含流式估算）。
    val capsuleTokenUsage = if (showsToken) {
        TokenUsageRepository.mergeLiveSessionUsage(
            ledger = ledgerTokenUsage,
            liveInputTokens = liveSessionInputTokens,
            liveOutputTokens = liveSessionOutputTokens,
            streamingEstimatedTokens = 0L,
        )
    } else {
        null
    }
    val tokenUsage = if (showsToken) {
        TokenUsageRepository.mergeLiveSessionUsage(
            ledger = ledgerTokenUsage,
            liveInputTokens = liveSessionInputTokens,
            liveOutputTokens = liveSessionOutputTokens,
            streamingEstimatedTokens = if (isStreaming) streamingEstimatedTokens else 0L,
        )
    } else {
        null
    }

    suspend fun refreshBalance(force: Boolean): BalanceFetchResult? {
        if (!showsBalance || refreshing) return balanceResult
        refreshing = true
        try {
            balanceResult = ProviderBalanceClient.fetch(provider, customEndpoint, force = force)
        } finally {
            refreshing = false
        }
        return balanceResult
    }

    // 进入聊天页 / 切供应商 / 改自定义接口时自动刷新；按设置间隔轮询（手动则不轮询）。
    LaunchedEffect(
        provider.id,
        provider.baseUrl,
        provider.apiKey.hashCode(),
        customEndpoint,
        settings.refreshInterval,
        showsBalance,
    ) {
        if (!showsBalance) return@LaunchedEffect
        // 手动刷新档不自动刷（1.7.5 真修）：只点胶囊刷新键才拉取。
        // 查不到就停（1.7.7）：无接口/无 Key/失败无缓存不再轮询重试，
        // 切供应商/Key/接口时本 Effect 重跑再判断一次。手动点刷新仍可重试。
        fun hopeless(r: BalanceFetchResult?) = r is BalanceFetchResult.UnsupportedOfficial ||
            r is BalanceFetchResult.NoApiKey ||
            (r is BalanceFetchResult.Failed && r.cached == null)
        if (settings.refreshInterval.intervalMs > 0L && hopeless(refreshBalance(force = false))) {
            return@LaunchedEffect
        }
        val intervalMs = settings.refreshInterval.intervalMs
        while (intervalMs > 0L) {
            delay(intervalMs)
            if (hopeless(refreshBalance(force = false))) break
        }
    }

    // 位置用 Animatable 保存分数坐标：拖动时 snapTo 直接跟手（无动画追赶），
    // 松手 animateTo 贴边；offset 只在布局阶段读取 value，拖动不重组胶囊内容。
    val positionX = remember { Animatable(settings.positionXFraction.coerceIn(0f, 1f)) }
    val positionY = remember { Animatable(settings.positionYFraction.coerceIn(0f, 1f)) }
    // dragging 只在手势/副作用里读写，不参与组合，避免拖动起止触发重组与动画规格切换。
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(settings.positionXFraction, settings.positionYFraction) {
        // 拖动中或松手贴边动画的目标已与持久化值一致时不要打断当前运动；
        // 只有外部改动（如设置页调整）才平滑移动到新位置。
        if (dragging) return@LaunchedEffect
        if (abs(settings.positionXFraction - positionX.targetValue) > 0.001f) {
            scope.launch {
                positionX.animateTo(
                    settings.positionXFraction.coerceIn(0f, 1f),
                    MotionTokens.standard(),
                )
            }
        }
        if (abs(settings.positionYFraction - positionY.targetValue) > 0.001f) {
            scope.launch {
                positionY.animateTo(
                    settings.positionYFraction.coerceIn(0f, 1f),
                    MotionTokens.standard(),
                )
            }
        }
    }
    // 外观数值（大小/透明度/阴影）平滑过渡，与展开收起共用同一动画时长，
    // 设置页改动回流到聊天页时不跳变。
    val animatedScale by animateFloatAsState(
        targetValue = settings.sizeScale.coerceIn(
            BalanceCapsuleSettings.SIZE_SCALE_MIN,
            BalanceCapsuleSettings.SIZE_SCALE_MAX,
        ),
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleScale",
    )
    val animatedOpacity by animateFloatAsState(
        targetValue = settings.opacity.coerceIn(BalanceCapsuleSettings.OPACITY_MIN, 1f),
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleOpacity",
    )
    val animatedShadow by animateDpAsState(
        targetValue = if (settings.shadowEnabled) {
            settings.shadowElevationDp
                .coerceIn(0f, BalanceCapsuleSettings.SHADOW_ELEVATION_MAX_DP).dp
        } else {
            0.dp
        },
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleShadow",
    )
    // 圆角在两个端点间插值：收起态药丸半径 = 最小高度 44dp 的一半，
    // 展开态 20dp。不要用 999dp 表示药丸——插值时半径要到动画末尾才降到
    // 可见范围，展开时圆角会迟滞后突然跳变；22dp 与预览 CircleShape
    // 在 44dp 高度下的半径一致，阴影轮廓也与预览相同。
    val cornerRadius by animateDpAsState(
        targetValue = (if (expanded) 20.dp else 22.dp) * animatedScale,
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleCorner",
    )
    // 展开/收起过渡：尺寸、内容淡入淡出、圆角共用 MotionTokens 标准档，
    // 同一时刻起步、同一曲线推进；中途反向点击也从当前尺寸/透明度连续反转。
    val expandTransition = updateTransition(expanded, label = "balanceCapsuleExpand")
    // 展开锚点跟随贴边位置：贴右时右边缘不动、向左展开，贴左反之，
    // 纵向同理；内容对齐与缩放原点都用同一锚点，避免展开时内容横向漂移。
    val anchorX = settings.positionXFraction.coerceIn(0f, 1f)
    val anchorY = settings.positionYFraction.coerceIn(0f, 1f)

    var capsuleSize by remember { mutableStateOf(IntSize.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val marginPx = with(density) { 12.dp.roundToPx() }
    val topSafePx = with(density) { (topInset + 8.dp).roundToPx() }
    // 底部预留输入栏区域，胶囊拖到最下也不遮挡输入框与最后一条消息的落点。
    val bottomReservePx = with(density) { 104.dp.roundToPx() }
    val currentMarginPx by rememberUpdatedState(marginPx)
    val currentTopSafePx by rememberUpdatedState(topSafePx)
    val currentBottomReservePx by rememberUpdatedState(bottomReservePx)
    // 可移动行程只由容器/胶囊尺寸决定；容器不加 imePadding，键盘弹出时
    // 行程与胶囊位置保持不变，不随 IME 跳动（胶囊在键盘下方时被键盘盖住）。
    fun travelPx(): IntSize = IntSize(
        width = (containerSize.width - capsuleSize.width - currentMarginPx * 2).coerceAtLeast(0),
        height = (containerSize.height - currentTopSafePx - currentBottomReservePx - capsuleSize.height)
            .coerceAtLeast(0),
    )
    val shape = RoundedCornerShape(cornerRadius)
    // 外观设置（大小/颜色/透明度/阴影）与设置页共用同一配置，改动实时生效；
    // 底色/前景色同样走平滑动画，深色底自动配白字保证可读。
    val targetBackground =
        if (settings.backgroundColorArgb == BalanceCapsuleSettings.COLOR_FOLLOW_THEME) {
            palette.surfaceElevated
        } else {
            Color(settings.backgroundColorArgb)
        }
    val capsuleBackground by animateColorAsState(
        targetValue = targetBackground,
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleBackground",
    )
    val capsuleForeground by animateColorAsState(
        targetValue = if (targetBackground.luminance() > 0.5f) {
            palette.textPrimary
        } else {
            Color.White
        },
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleForeground",
    )
    val capsuleSecondary by animateColorAsState(
        targetValue = if (targetBackground.luminance() > 0.5f) {
            palette.textSecondary
        } else {
            Color.White.copy(alpha = 0.75f)
        },
        animationSpec = MotionTokens.standard(),
        label = "balanceCapsuleSecondary",
    )
    // 胶囊在容器坐标系中的当前边界，供展开态「点外收起」判定；
    // 用普通持有者而非 State，拖动/展开动画中每帧更新不触发重组。
    val capsuleBounds = remember { CapsuleBoundsHolder() }
    val quarkProgress = rememberQuarkLiquidProgress()
    // 云析直达下载（2.1.8）：下载期间余额让位，胶囊内容与液体都切到下载态；
    // 完成绿✓/失败变红短暂停留后引擎清状态，自动恢复余额。
    val yunxiState by YunxiChatDownload.state.collectAsStateWithLifecycle()
    val toggleDescription = stringResource(
        if (expanded) R.string.balance_capsule_collapse else R.string.balance_capsule_expand,
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            // 展开态自动收起：Initial pass 只观察不消费，列表滚动/下方点击照常进行；
            // 按下点落在胶囊外（点其他区域或开始滑动列表）即收起，动画与手动点击一致。
            // 仅展开时挂载，收起态容器完全不参与触摸；展开的那次按下发生在挂载之前，不会误收。
            .then(
                if (expanded) {
                    Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val down = event.changes.firstOrNull { it.changedToDown() }
                                if (down != null && !capsuleBounds.contains(down.position)) {
                                    expanded = false
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .offset {
                    val travel = travelPx()
                    IntOffset(
                        x = currentMarginPx + (positionX.value * travel.width).roundToInt(),
                        y = currentTopSafePx + (positionY.value * travel.height).roundToInt(),
                    )
                }
                .onSizeChanged { capsuleSize = it }
                .onGloballyPositioned { coordinates ->
                    val topLeft = coordinates.positionInParent()
                    capsuleBounds.rect = Rect(
                        left = topLeft.x,
                        top = topLeft.y,
                        right = topLeft.x + coordinates.size.width,
                        bottom = topLeft.y + coordinates.size.height,
                    )
                }
                // 透明度作用于胶囊整体（背景+内容+阴影），与设置页预览一致；
                // 大小缩放走内容布局缩放（见 capsuleContentScale），不在这里做 layer 缩放，
                // 否则布局尺寸/贴边行程与视觉大小不一致，放大时会被屏幕边缘裁掉。
                .graphicsLayer {
                    alpha = animatedOpacity
                    outsets = balanceCapsuleShadowOutsets()
                }
                // 阴影与 Token 用量面板同款 GlassShadows.Regular，强度走
                // animatedShadow 实时跟随设置；graphicsLayer outsets 已外扩防裁边。
                .balanceCapsuleDropShadow(cornerRadius, animatedShadow.value)
                .clip(shape)
                .background(capsuleBackground, shape)
                .then(
                    if (yunxiState != null) {
                        Modifier.yunxiLiquidFill(yunxiState)
                    } else {
                        Modifier.quarkLiquidFill(quarkProgress)
                    },
                )
                .border(0.5.dp, palette.borderSubtle, shape)
                .semantics {
                    contentDescription = toggleDescription
                    role = Role.Button
                    onClick {
                        expanded = !expanded
                        true
                    }
                }
                // 点按与拖动统一判定，避免拖动结束误触展开/收起；
                // 展开态刷新按钮已消费的按下不会触发这里。
                // pointerInput 不以行程/尺寸为 key：尺寸变化（展开动画、余额文字变宽）
                // 不再重启手势检测导致拖动中断；行程在事件里现读最新尺寸。
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        var dragged = false
                        var released = false
                        var totalDrag = Offset.Zero
                        // 本地维护当前分数坐标，避免 snapTo 协程未执行时读到旧值。
                        var currentX = positionX.value
                        var currentY = positionY.value
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // 本 Compose 版本无 changedToUpOrCanceled：抬起/取消都表现为 pressed=false。
                            if (!change.pressed) {
                                released = change.changedToUp()
                                if (dragged) change.consume()
                                break
                            }
                            // positionChange() 是框架校正过的位移；不要用
                            // change.position 与上次本地坐标相减——胶囊跟手移动后
                            // 本地坐标被位移抵消，会出现隔帧为零、半速阶梯移动。
                            val delta = change.positionChange()
                            totalDrag += delta
                            val justStartedDrag = !dragged &&
                                totalDrag.getDistance() > viewConfiguration.touchSlop
                            if (justStartedDrag) {
                                dragged = true
                                dragging = true
                            }
                            if (dragged) {
                                change.consume()
                                val applied = if (justStartedDrag) totalDrag else delta
                                val travel = travelPx()
                                if (travel.width > 0) {
                                    currentX = (currentX + applied.x / travel.width)
                                        .coerceIn(0f, 1f)
                                }
                                if (travel.height > 0) {
                                    currentY = (currentY + applied.y / travel.height)
                                        .coerceIn(0f, 1f)
                                }
                                scope.launch {
                                    positionX.snapTo(currentX)
                                    positionY.snapTo(currentY)
                                }
                            }
                        }
                        if (dragged) {
                            // 松手贴左右边：动画与持久化目标一致，设置回流不会打断动画。
                            val targetX = if (currentX < 0.5f) 0f else 1f
                            val targetY = currentY
                            dragging = false
                            scope.launch {
                                positionX.animateTo(
                                    targetX,
                                    MotionTokens.standard(),
                                )
                            }
                            scope.launch {
                                SettingsDataStore.updateBalanceCapsuleSettings { current ->
                                    current.copy(
                                        positionXFraction = targetX,
                                        positionYFraction = targetY,
                                    )
                                }
                            }
                        } else if (released) {
                            expanded = !expanded
                        }
                    }
                }
                // 展开/收起的尺寸动画由下方 AnimatedContent 的 SizeTransform
                // 驱动；animateContentSize 只在过渡 settled 后接管余额文字
                // 变宽等数据驱动的尺寸变化，避免两套尺寸动画叠加追赶、拖长尾巴。
                .then(
                    if (expandTransition.isRunning) {
                        Modifier
                    } else {
                        Modifier.animateContentSize(
                            animationSpec = MotionTokens.standard(),
                        )
                    },
                ),
        ) {
            Box(modifier = Modifier.capsuleContentScale(animatedScale)) {
                // 内容交叉过渡与尺寸/圆角同步：新内容标准档淡入并从 0.96
                // 轻微放大，旧内容退出档淡出缩小，尺寸标准档插值并裁剪到
                // 当前边界。收起时展开内容随缩小淡出、药丸内容同时淡入，
                // 不再出现「内容先换掉、空盒子再缩小」的跳变与闪烁。
                expandTransition.AnimatedContent(
                    transitionSpec = {
                        val enter = fadeIn(
                            animationSpec = MotionTokens.standard(delayMillis = 40),
                        ) + scaleIn(
                            animationSpec = MotionTokens.standard(),
                            initialScale = 0.96f,
                            transformOrigin = TransformOrigin(anchorX, anchorY),
                        )
                        val exit = fadeOut(
                            animationSpec = MotionTokens.exit(),
                        ) + scaleOut(
                            animationSpec = MotionTokens.exit(),
                            targetScale = 0.96f,
                            transformOrigin = TransformOrigin(anchorX, anchorY),
                        )
                        enter togetherWith exit using SizeTransform(clip = true) { _, _ ->
                            MotionTokens.standard()
                        }
                    },
                    contentAlignment = BiasAlignment(
                        horizontalBias = anchorX * 2f - 1f,
                        verticalBias = anchorY * 2f - 1f,
                    ),
                ) { isExpanded ->
                    val download = yunxiState
                    if (download != null && isExpanded) {
                        YunxiDownloadDetail(
                            state = download,
                            foreground = capsuleForeground,
                            secondaryForeground = capsuleSecondary,
                        )
                    } else if (download != null) {
                        YunxiDownloadCollapsed(
                            state = download,
                            foreground = capsuleForeground,
                        )
                    } else if (isExpanded) {
                        ExpandedCapsule(
                            settings = settings,
                            foreground = capsuleForeground,
                            secondaryForeground = capsuleSecondary,
                            provider = provider,
                            modelDisplayName = selectedModel.displayName,
                            balanceResult = balanceResult,
                            tokenUsage = tokenUsage,
                            refreshing = refreshing,
                            onRefresh = {
                                // 收起过渡中旧内容仍在淡出，此时点刷新不生效，
                                // 避免已收起的胶囊在后台触发请求。
                                if (expanded) {
                                    scope.launch {
                                        refreshBalance(force = true)
                                    }
                                }
                            },
                        )
                    } else {
                        CollapsedCapsule(
                            settings = settings,
                            foreground = capsuleForeground,
                            secondaryForeground = capsuleSecondary,
                            balanceResult = balanceResult,
                            tokenUsage = capsuleTokenUsage,
                        )
                    }
                }
            }
        }
    }
}

/** 胶囊边界持有者：布局阶段写入、手势阶段读取，不进组合状态。 */
private class CapsuleBoundsHolder {
    var rect: Rect = Rect.Zero

    fun contains(position: Offset): Boolean =
        rect != Rect.Zero && position.x >= rect.left && position.x <= rect.right &&
            position.y >= rect.top && position.y <= rect.bottom
}

/**
 * 内容布局缩放：子内容按原尺寸测量，布局上报缩放后尺寸，绘制时 layer 同倍率放大。
 * 这样胶囊的布局尺寸、贴边行程、触摸区域与视觉大小始终一致（纯 graphicsLayer
 * 缩放只改视觉，放大到 1.4 倍贴右边缘时会被裁、拖动行程也会算错）。
 */
private fun Modifier.capsuleContentScale(scale: Float): Modifier {
    val safeScale = scale.takeIf { it.isFinite() && it > 0f } ?: 1f
    if (safeScale == 1f) return this
    return this
        .layout { measurable, constraints ->
            val childConstraints = Constraints(
                minWidth = 0,
                minHeight = 0,
                maxWidth = if (constraints.hasBoundedWidth) {
                    (constraints.maxWidth / safeScale).toInt().coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                },
                maxHeight = if (constraints.hasBoundedHeight) {
                    (constraints.maxHeight / safeScale).toInt().coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                },
            )
            val placeable = measurable.measure(childConstraints)
            layout(
                width = (placeable.width * safeScale).roundToInt(),
                height = (placeable.height * safeScale).roundToInt(),
            ) {
                placeable.place(0, 0)
            }
        }
        .graphicsLayer {
            scaleX = safeScale
            scaleY = safeScale
            transformOrigin = TransformOrigin(0f, 0f)
        }
}

@Composable
private fun CollapsedCapsule(
    settings: BalanceCapsuleSettings,
    foreground: Color,
    secondaryForeground: Color,
    balanceResult: BalanceFetchResult?,
    tokenUsage: CapsuleTokenUsage?,
) {
    val balance = (balanceResult as? BalanceFetchResult.Success)?.balance
        ?: (balanceResult as? BalanceFetchResult.Failed)?.cached
    val stale = balanceResult is BalanceFetchResult.Failed && balance != null
    // 查不到/还没查到都不占位 ¥…（1.7.7）：有 token 就直接只显 token，
    // 查到余额才显示余额。手动刷新档未拉取时同理不再卡 ¥…。
    val showTokenInstead = !settings.displayContent.showsBalance ||
        (balance == null && settings.displayContent.showsToken)
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (showTokenInstead) Icons.Rounded.Toll else Icons.Rounded.AccountBalanceWallet,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = foreground,
        )
        Spacer(modifier = Modifier.width(6.dp))
        if (showTokenInstead) {
            // 仅 token 排版（1.5.4 重排）：数字等宽大字 + 小号单位基线对齐，
            // 数字变化时胶囊宽度不跳。
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = (if (tokenUsage?.estimated == true) "~" else "") +
                        formatCompactTokens(tokenUsage?.conversationTotalTokens ?: 0L),
                    style = MiuixTheme.textStyles.body2.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "tok",
                    style = MiuixTheme.textStyles.footnote1,
                    color = secondaryForeground,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(bottom = 1.dp),
                )
            }
        } else {
            Text(
                text = when {
                    balance == null && balanceResult == null -> "¥…"
                    balance == null -> "¥--"
                    balance.isPoints -> formatPoints(balance.amount)
                    balance.isUnlimited -> "¥∞"
                    else -> formatCny(balance.amountInCny(settings.usdToCnyRate))
                },
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = foreground,
                maxLines = 1,
            )
        }
        if (stale) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE8A13A)),
            )
        }
    }
}

@Composable
private fun ExpandedCapsule(
    settings: BalanceCapsuleSettings,
    foreground: Color,
    secondaryForeground: Color,
    provider: ProviderSetting,
    modelDisplayName: String,
    balanceResult: BalanceFetchResult?,
    tokenUsage: CapsuleTokenUsage?,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(252.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val hasBalance = (balanceResult as? BalanceFetchResult.Success)?.balance != null ||
            (balanceResult as? BalanceFetchResult.Failed)?.cached != null
        val tokenOnly = settings.displayContent.showsToken &&
            (!settings.displayContent.showsBalance || !hasBalance)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (tokenOnly) Icons.Rounded.Toll
                else Icons.Rounded.AccountBalanceWallet,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = foreground,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = BuiltinProviders.localizedDisplayName(provider.id, provider.name),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = modelDisplayName,
                    style = MiuixTheme.textStyles.footnote1,
                    color = secondaryForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 手动刷新常驻（2.0.2 恢复）：查得到余额、查不到只显 token 两种状态都能点，
            // 此前被 tokenOnly 条件一并隐藏。仅当设置本身不显示余额时才不出现。
            if (settings.displayContent.showsBalance) Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = !refreshing,
                        role = Role.Button,
                        onClick = onRefresh,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                // 刷新中图标缓慢旋转作轻反馈，尺寸固定不引起画面跳动。
                val refreshRotation = if (refreshing) {
                    val transition = rememberInfiniteTransition(label = "balanceRefresh")
                    val angle by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 900, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                        label = "balanceRefreshAngle",
                    )
                    angle
                } else {
                    0f
                }
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.balance_capsule_refresh),
                    modifier = Modifier
                        .size(19.dp)
                        .graphicsLayer { rotationZ = refreshRotation },
                    tint = foreground.copy(alpha = if (refreshing) 0.55f else 0.85f),
                )
            }
        }

        if (settings.displayContent.showsBalance && !tokenOnly) {
            CapsuleDivider(color = secondaryForeground.copy(alpha = 0.18f))
            BalanceSection(
                settings = settings,
                foreground = foreground,
                secondaryForeground = secondaryForeground,
                balanceResult = balanceResult,
            )
        }
        if (settings.displayContent.showsToken) {
            CapsuleDivider(color = secondaryForeground.copy(alpha = 0.18f))
            TokenUsageRows(
                foreground = foreground,
                secondaryForeground = secondaryForeground,
                label = stringResource(R.string.balance_capsule_conversation_usage),
                inputTokens = tokenUsage?.conversationInputTokens ?: 0L,
                outputTokens = tokenUsage?.conversationOutputTokens ?: 0L,
                estimated = tokenUsage?.estimated == true,
            )
            TokenUsageRows(
                foreground = foreground,
                secondaryForeground = secondaryForeground,
                label = stringResource(R.string.balance_capsule_today_usage),
                inputTokens = tokenUsage?.todayInputTokens ?: 0L,
                outputTokens = tokenUsage?.todayOutputTokens ?: 0L,
                estimated = tokenUsage?.estimated == true,
            )
        }
    }
}

@Composable
private fun CapsuleDivider(color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(color),
    )
}

@Composable
private fun BalanceSection(
    settings: BalanceCapsuleSettings,
    foreground: Color,
    secondaryForeground: Color,
    balanceResult: BalanceFetchResult?,
) {
    when (balanceResult) {
        null -> {
            Text(
                text = "¥…",
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.Bold,
                color = foreground,
            )
            Text(
                text = stringResource(R.string.balance_capsule_loading),
                style = MiuixTheme.textStyles.footnote1,
                color = secondaryForeground,
            )
        }
        BalanceFetchResult.UnsupportedOfficial -> {
            Text(
                text = stringResource(R.string.balance_capsule_official_unsupported),
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = foreground,
            )
            Text(
                text = stringResource(R.string.balance_capsule_official_unsupported_summary),
                style = MiuixTheme.textStyles.footnote1,
                color = secondaryForeground,
            )
        }
        BalanceFetchResult.NoApiKey -> {
            Text(
                text = "¥--",
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.Bold,
                color = foreground,
            )
            Text(
                text = stringResource(R.string.balance_capsule_no_api_key),
                style = MiuixTheme.textStyles.footnote1,
                color = secondaryForeground,
            )
        }
        is BalanceFetchResult.Success -> BalanceAmount(
            settings = settings,
            foreground = foreground,
            secondaryForeground = secondaryForeground,
            balance = balanceResult.balance,
            statusText = stringResource(
                R.string.balance_capsule_updated_at,
                formatClockTime(balanceResult.balance.fetchedAtMs),
            ),
        )
        is BalanceFetchResult.Failed -> {
            val cached = balanceResult.cached
            if (cached != null) {
                BalanceAmount(
                    settings = settings,
                    foreground = foreground,
                    secondaryForeground = secondaryForeground,
                    balance = cached,
                    statusText = stringResource(
                        R.string.balance_capsule_cached_at,
                        formatClockTime(cached.fetchedAtMs),
                    ),
                )
            } else {
                Text(
                    text = "¥--",
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.Bold,
                    color = foreground,
                )
                Text(
                    text = balanceResult.reason,
                    style = MiuixTheme.textStyles.footnote1,
                    color = secondaryForeground,
                )
            }
        }
    }
}

@Composable
private fun BalanceAmount(
    settings: BalanceCapsuleSettings,
    foreground: Color,
    secondaryForeground: Color,
    balance: ProviderBalance,
    statusText: String,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = when {
                balance.isPoints -> formatPoints(balance.amount)
                balance.isUnlimited -> "¥∞"
                else -> formatCny(balance.amountInCny(settings.usdToCnyRate))
            },
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.Bold,
            color = foreground,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = when {
                balance.isPoints -> "All-in 网关积分"
                balance.isUnlimited -> stringResource(R.string.balance_capsule_unlimited)
                balance.currency == BalanceCurrency.USD -> stringResource(
                    R.string.balance_capsule_original_rate,
                    formatOriginalAmount(balance),
                    formatRate(settings.usdToCnyRate),
                )
                else -> formatOriginalAmount(balance) + " CNY"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = secondaryForeground,
            maxLines = 1,
        )
    }
    Text(
        text = "${balanceSourceLabel(balance.source)} · $statusText",
        style = MiuixTheme.textStyles.footnote1,
        color = secondaryForeground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun balanceSourceLabel(source: BalanceSource): String = when (source) {
    BalanceSource.DEEPSEEK -> "DeepSeek"
    BalanceSource.OPENROUTER -> "OpenRouter"
    BalanceSource.SILICONFLOW ->
        BuiltinProviders.localizedDisplayName(BuiltinProviders.SILICONFLOW_ID, "硅基流动")
    BalanceSource.MOONSHOT -> "Moonshot"
    BalanceSource.RELAY_SELF -> stringResource(R.string.balance_capsule_source_relay_self)
    BalanceSource.RELAY_BILLING -> stringResource(R.string.balance_capsule_source_relay_billing)
    BalanceSource.CUSTOM -> stringResource(R.string.balance_capsule_source_custom)
    BalanceSource.ALLIN -> "All-in 网关"
    BalanceSource.VOLCENGINE -> "火山引擎"
}

@Composable
private fun TokenUsageRows(
    foreground: Color,
    secondaryForeground: Color,
    label: String,
    inputTokens: Long,
    outputTokens: Long,
    estimated: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = secondaryForeground,
            modifier = Modifier.weight(1f),
        )
        Text(
            // 合计处显示合计；流式估算中带 ~ 表示实时更新中，结束真值校准。
            text = (if (estimated) "~" else "") + stringResource(
                R.string.balance_capsule_token_total,
                formatGroupedTokens(inputTokens + outputTokens),
            ),
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = foreground,
        )
    }
    Text(
        text = stringResource(
            R.string.balance_capsule_token_in_out,
            formatGroupedTokens(inputTokens),
            formatGroupedTokens(outputTokens),
        ),
        style = MiuixTheme.textStyles.footnote1,
        color = secondaryForeground,
    )
}

private fun formatGroupedTokens(value: Long): String =
    NumberFormat.getIntegerInstance(Locale.getDefault()).format(value)

private fun formatCompactTokens(value: Long): String {
    val absolute = kotlin.math.abs(value)
    return when {
        absolute >= 1_000_000L -> trimCompact(value / 1_000_000.0) + "M"
        absolute >= 1_000L -> trimCompact(value / 1_000.0) + "K"
        else -> value.toString()
    }
}

private fun trimCompact(value: Double): String =
    String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

private fun formatClockTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))

/**
 * 余额胶囊关闭/未选模型时的云析下载兜底胶囊（2.1.8）：右上角液体胶囊，
 * 点击展开详情（文件名/速度/剩余/暂停/取消），与余额胶囊内同款内容。
 */
@Composable
private fun YunxiStandaloneCapsule(topInset: Dp, modifier: Modifier = Modifier) {
    val state by YunxiChatDownload.state.collectAsStateWithLifecycle()
    val download = state ?: return
    val palette = rememberFlatChatPalette()
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topInset + 8.dp, end = 12.dp),
        contentAlignment = Alignment.TopEnd,
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                .balanceCapsuleDropShadow(cornerRadius = 22.dp, elevationDp = 6f)
                .clip(RoundedCornerShape(if (expanded) 20.dp else 22.dp))
                .background(palette.surfaceElevated)
                .yunxiLiquidFill(download)
                .border(
                    0.5.dp,
                    palette.borderSubtle,
                    RoundedCornerShape(if (expanded) 20.dp else 22.dp),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = !expanded }
                .animateContentSize(animationSpec = MotionTokens.standard()),
        ) {
            if (expanded) {
                YunxiDownloadDetail(
                    state = download,
                    foreground = palette.textPrimary,
                    secondaryForeground = palette.textSecondary,
                )
            } else {
                YunxiDownloadCollapsed(state = download, foreground = palette.textPrimary)
            }
        }
    }
}
