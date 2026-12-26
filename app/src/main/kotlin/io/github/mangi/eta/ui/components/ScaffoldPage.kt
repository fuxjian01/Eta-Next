package io.github.mangi.eta.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.app.LocalGlassPageBackdrop
import io.github.mangi.eta.ui.layout.WidePageContent
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.coui.CouiPageTitle
import io.github.mangi.eta.ui.components.coui.CouiTopBar
import io.github.mangi.eta.ui.components.coui.couiCanvasColor
import io.github.mangi.eta.ui.components.coui.couiNestedScroll
import io.github.mangi.eta.ui.layout.rememberIsWideScreen
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 二级列表页的统一骨架：扁平外观走 COUI（画布底 + 大标题折叠进居中小标题顶栏，
 * 与设置主页同一形态），玻璃外观走 OS4 玻璃顶栏；横屏安全区、宽屏内容居中、
 * 滚动边界触感与越界回弹均由此处统一提供。全部设置子页/详情页经此一处统一。
 */
@Composable
fun ScaffoldPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    topBarBottomContent: @Composable (Backdrop?) -> Unit = {},
    overlay: @Composable () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    scrollBehavior: ScrollBehavior = MiuixScrollBehavior(),
    compactTitle: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val surfaceColor = MiuixTheme.colorScheme.surface
    val pageBackdrop = rememberGlassBackdrop(surfaceColor)
    val demandPageBackdrop = remember(pageBackdrop, surfaceColor) {
        pageBackdrop?.let { DemandSceneBackdrop(it, fallbackColor = surfaceColor) }
    }
    if (demandPageBackdrop != null) {
        LaunchedEffect(demandPageBackdrop.isActive) {
            if (!demandPageBackdrop.isActive) return@LaunchedEffect
            while (demandPageBackdrop.isActive) {
                delay(250L)
                demandPageBackdrop.refreshIdleState()
            }
        }
    }
    val isContentScrolled by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val expandable = !compactTitle && !rememberIsWideScreen()
    val scrollState = scrollBehavior.state
    val isTopBarGlassActive by remember(listState, scrollState) {
        derivedStateOf {
            listState.canScrollBackward ||
                scrollState.contentOffset < -1f ||
                scrollState.overscrollOffset < -1f
        }
    }
    val captureActive = isTopBarGlassActive || demandPageBackdrop?.isActive == true ||
        LocalChatShellMode.current == ChatShellMode.FlatMinimal
    if (demandPageBackdrop != null) {
        SideEffect {
            demandPageBackdrop.setDelegateAttached(captureActive)
        }
    }
    val onOverscrollChanged: (Float) -> Unit = remember(scrollState) {
        { scrollState.overscrollOffset = it }
    }
    // COUI 扁平分支：与设置主页同画布、同顶栏；大标题在列表首项，滚动收进小标题。
    val flat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val canvasColor = couiCanvasColor()
    val showSmallTitle by remember(listState, expandable) {
        derivedStateOf {
            !expandable ||
                listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > 48
        }
    }
    val smallTitleAlpha by animateFloatAsState(
        targetValue = if (showSmallTitle) 1f else 0f,
        animationSpec = MotionTokens.standard(),
        label = "coui_subpage_small_title_alpha",
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = if (flat) canvasColor else surfaceColor,
        topBar = {
            if (flat) {
                // COUI 顶栏渐进模糊：滚动内容在顶栏下缘渐隐模糊（与玻璃顶栏同一毛玻璃层）。
                TopBarBackdrop(
                    progressiveBackdrop = progressiveTopBarBackdrop(pageBackdrop),
                    backgroundColor = canvasColor,
                    fallbackBrush = Brush.verticalGradient(
                        listOf(canvasColor, canvasColor.copy(alpha = 0.92f), Color.Transparent),
                    ),
                ) {
                    Column {
                        CouiTopBar(
                            title = title,
                            onBack = onBack,
                            titleAlpha = smallTitleAlpha,
                            trailingButton = { Row { actions() } },
                        )
                        topBarBottomContent(demandPageBackdrop)
                    }
                }
            } else {
                AdaptiveTopAppBar(
                    title = title,
                    backdrop = if (isTopBarGlassActive) pageBackdrop else null,
                    expandable = expandable,
                    scrollBehavior = scrollBehavior,
                    isContentScrolled = isContentScrolled,
                    navigationIcon = { TopBarBackButton(onClick = onBack) },
                    actions = actions,
                    bottomContent = { topBarBottomContent(demandPageBackdrop) },
                )
            }
        },
    ) { innerPadding ->
        CompositionLocalProvider(LocalGlassPageBackdrop provides demandPageBackdrop) {
          Box(modifier = Modifier.fillMaxSize()) {
            WidePageContent { sidePadding ->
                // 保留 MiuixTheme 注入的默认越界工厂，并同步回弹偏移给顶栏。
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .captureGlassBackdrop(
                            if (captureActive) pageBackdrop else null,
                        )
                        .horizontalCutoutPadding()
                        .scrollEndHaptic()
                        .overScrollVertical(onOffsetChanged = onOverscrollChanged)
                        .couiNestedScroll(scrollBehavior.nestedScrollConnection),
                    overscrollEffect = null,
                    contentPadding = PaddingValues(
                        start = sidePadding,
                        top = innerPadding.calculateTopPadding(),
                        end = sidePadding,
                    ),
                ) {
                    if (flat && expandable) {
                        item(key = "coui_page_title") {
                            CouiPageTitle(title = title)
                        }
                    }
                    content()
                    item(key = "bottom_spacer") {
                        PageBottomSpacer()
                    }
                }
            }
            overlay()
            // 点击状态栏回顶部（2.1.8）：设置子页等全部 ScaffoldPage
            // 二级列表页共用；只占状态栏高度，不挡顶栏返回/操作按键。
            StatusBarTapToTopOverlay(
                listState = listState,
                modifier = Modifier.align(Alignment.TopStart),
            )
          }
        }
    }
}

/**
 * 自定义内容二级页的低层骨架（扁平 COUI / 玻璃 OS4 同 ScaffoldPage）。调用方负责把顶部 padding、横向安全区与 nested scroll
 * 接入自己的内容；[sidePadding] 用于在宽屏限制实际内容宽度，滚动容器本身仍应保持全宽。
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    topBarBottomContent: @Composable (Backdrop?) -> Unit = {},
    overlay: @Composable () -> Unit = {},
    scrollBehavior: ScrollBehavior = MiuixScrollBehavior(),
    isContentScrolled: Boolean? = null,
    /** COUI 大标题（2.1.5 全局覆盖补齐）：PageScaffold 页此前只有居中小标题，
     *  与设置主页/ScaffoldPage 子页不一致；开启后扁平模式在顶栏下显示大标题，
     *  滚动后小标题渐显。内容顶部 padding 由骨架扣除，调用方无需改。 */
    showBigTitle: Boolean = false,
    content: @Composable (
        paddingValues: PaddingValues,
        scrollBehavior: ScrollBehavior,
        sidePadding: Dp,
    ) -> Unit,
) {
    val surfaceColor = MiuixTheme.colorScheme.surface
    val pageBackdrop = rememberGlassBackdrop(surfaceColor)
    val demandPageBackdrop = remember(pageBackdrop, surfaceColor) {
        pageBackdrop?.let { DemandSceneBackdrop(it, fallbackColor = surfaceColor) }
    }
    if (demandPageBackdrop != null) {
        LaunchedEffect(demandPageBackdrop.isActive) {
            if (!demandPageBackdrop.isActive) return@LaunchedEffect
            while (demandPageBackdrop.isActive) {
                delay(250L)
                demandPageBackdrop.refreshIdleState()
            }
        }
    }
    val scrollState = scrollBehavior.state
    val isTopBarGlassActive by remember(scrollState, isContentScrolled) {
        derivedStateOf {
            isContentScrolled == true ||
                scrollState.contentOffset < -1f ||
                scrollState.overscrollOffset < -1f
        }
    }
    val flat = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val canvasColor = couiCanvasColor()
    // 与 ScaffoldPage 一致：扁平 COUI 顶栏渐进模糊靠列表捕获供样，扁平时常开捕获；
    // 只靠 isContentScrolled/scrollBehavior 时，未传参的页面（如记忆页）捕获永不开启、模糊采到空底。
    // 注意 E-007：这里只开捕获，不给列表挂嵌套滚动连接，滚动量仍全归列表。
    val captureActive = isTopBarGlassActive || demandPageBackdrop?.isActive == true || flat
    if (demandPageBackdrop != null) {
        SideEffect {
            demandPageBackdrop.setDelegateAttached(captureActive)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = if (flat) canvasColor else surfaceColor,
        topBar = {
            if (flat) {
                TopBarBackdrop(
                    progressiveBackdrop = progressiveTopBarBackdrop(pageBackdrop),
                    backgroundColor = canvasColor,
                    fallbackBrush = Brush.verticalGradient(
                        listOf(canvasColor, canvasColor.copy(alpha = 0.92f), Color.Transparent),
                    ),
                ) {
                    Column {
                        CouiTopBar(
                            title = title,
                            onBack = onBack,
                            titleAlpha = if (!showBigTitle || isContentScrolled == true) 1f else 0f,
                            trailingButton = { Row { actions() } },
                        )
                        topBarBottomContent(demandPageBackdrop)
                    }
                }
            } else {
                AdaptiveTopAppBar(
                    title = title,
                    backdrop = if (isTopBarGlassActive) pageBackdrop else null,
                    scrollBehavior = scrollBehavior,
                    isContentScrolled = isContentScrolled,
                    navigationIcon = { TopBarBackButton(onClick = onBack) },
                    actions = actions,
                    bottomContent = { topBarBottomContent(demandPageBackdrop) },
                )
            }
        },
    ) { paddingValues ->
        CompositionLocalProvider(LocalGlassPageBackdrop provides demandPageBackdrop) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .captureGlassBackdrop(
                        if (captureActive) pageBackdrop else null,
                    ),
            ) {
                WidePageContent { sidePadding ->
                    content(paddingValues, scrollBehavior, sidePadding)
                }
            }
            overlay()
        }
    }
}

/**
 * 自带 COUI 顶栏的页面（设置主页、插件三页）共用骨架：与 ScaffoldPage/模型供应商页同一形态——
 * 滚动内容全屏铺在顶栏下方并捕获供样，顶栏以 TopBarBackdrop 渐进模糊覆盖其上。
 * 此前这些页是 Column{顶栏; 列表}，内容永不滚到顶栏下，渐进模糊无内容可糊、等于没生效。
 * 调用方把 [content] 给的捕获 Modifier 挂到滚动容器、并以 topPadding 作列表顶部 contentPadding；
 * 不挂嵌套滚动连接（E-007：扁平顶栏不消费滚动量）。
 * [extraTopBarHeight] 为顶栏下附加固定区（如搜索胶囊）高度，只作首帧估算，实测后自动校正。
 */
@Composable
internal fun CouiProgressiveBlurPage(
    modifier: Modifier = Modifier,
    canvasColor: Color = couiCanvasColor(),
    extraTopBarHeight: Dp = 0.dp,
    topBar: @Composable () -> Unit,
    content: @Composable (captureModifier: Modifier, topPadding: Dp) -> Unit,
) {
    val pageBackdrop = rememberGlassBackdrop(canvasColor)
    val density = LocalDensity.current
    val estimatedTopBarHeight =
        WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 60.dp + extraTopBarHeight
    var topBarHeight by remember(estimatedTopBarHeight) { mutableStateOf(estimatedTopBarHeight) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(canvasColor),
    ) {
        content(Modifier.captureGlassBackdrop(pageBackdrop), topBarHeight)
        TopBarBackdrop(
            progressiveBackdrop = progressiveTopBarBackdrop(pageBackdrop),
            backgroundColor = canvasColor,
            fallbackBrush = Brush.verticalGradient(
                listOf(canvasColor, canvasColor.copy(alpha = 0.92f), Color.Transparent),
            ),
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    val measured = with(density) { size.height.toDp() }
                    if (abs((measured - topBarHeight).value) > 0.5f) {
                        topBarHeight = measured
                    }
                },
        ) {
            topBar()
        }
    }
}

@Composable
fun PageBottomSpacer(modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .height(24.dp)
            .navigationBarsPadding(),
    )
}
