package io.github.mangi.eta.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 点击状态栏回到顶部（2.1.8）：透明拦截层，高度严格等于状态栏 inset，
 * 只占状态栏区域、不下探顶栏行；各页顶栏按键都在状态栏下方（顶栏均已
 * 做 statusBars/safeDrawing 顶部内边距），因此不会挡住原有顶栏按键，
 * 也不绘制任何可见元素、无涟漪、不进无障碍语义树（纯手势捷径）。
 *
 * 注意：Android 系统状态栏窗口位于应用窗口之上，点击是否下发到应用
 * 取决于系统/ROM，下拉通知栏手势仍归系统；本层只负责下发到应用的
 * 点击，平滑滚回列表顶部。真机若系统不下发，需再评估下探方案。
 *
 * 调用方把本层放在页面根 Box 的最上层并 align 到 TopStart。
 */
@Composable
internal fun StatusBarTapToTopOverlay(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    /** 回顶前回调（如对话页先解除贴底锚定，避免流式跟底把列表拉回去）。 */
    onBeforeScrollToTop: () -> Unit = {},
) {
    val density = LocalDensity.current
    val statusBarHeight = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    if (statusBarHeight <= 0.dp) return
    val scope = rememberCoroutineScope()
    // 2.2.0 修复：系统状态栏窗口拦截点击、只占状态栏高度的层真机收不到，
    // 全界面没生效。热区下探到状态栏下方 28dp、居中 44% 宽（顶栏两侧
    // 返回/操作键不受影响，点标题/状态栏正下方居中区即回顶）。
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + 28.dp)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.44f)
                .fillMaxHeight()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (listState.layoutInfo.totalItemsCount == 0) return@clickable
                    onBeforeScrollToTop()
                    scope.launch {
                        listState.animateScrollToItem(0)
                    }
                },
        )
    }
}
