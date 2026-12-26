package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.nextai.rememberNextAiHaptics
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 判定一次滑动需要移动的距离（dp）。 */
private val SwipeThreshold = 72.dp

/** 拖动时跟手系数：手指移动 1dp，行移动 0.42dp，留出边界感。 */
private const val SwipeFollow = 0.42f

/**
 * 会话行的左右滑动：
 *
 * - 右滑越过阈值：切换置顶（置顶即不可删除），再右滑一次撤销置顶；
 * - 左滑越过阈值：请求删除，交给上层弹确认框。
 *
 * 两种操作越线时各给一次触感，行随后弹回原位；未越线的滑动不触发任何动作。
 * 手势只在横向位移明显大于纵向时才接管，避免抢掉列表的纵向滚动。
 */
@Composable
internal fun Modifier.conversationSwipeActions(
    enabled: Boolean = true,
    onSwipeRight: () -> Unit,
    onSwipeLeft: () -> Unit,
): Modifier {
    if (!enabled) return this
    // 回调必须取最新值：pointerInput 只以 threshold 为 key 不重启，
    // 直接捕获 onSwipeLeft 会拿到首次组合时的旧 conversation——置顶时
    // 捕获的左滑守卫 (!isPinned) 在取消置顶后仍拦截删除，表现为
    // 「取消置顶后无法删除」。rememberUpdatedState 让手势始终调最新回调。
    val latestOnSwipeRight by rememberUpdatedState(onSwipeRight)
    val latestOnSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val haptics = rememberNextAiHaptics()
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val threshold = with(LocalDensity.current) { SwipeThreshold.toPx() }
    return this
        .graphicsLayer { translationX = offset.value }
        .pointerInput(threshold) {
            var total = 0f
            var triggered = false
            detectHorizontalDragGestures(
                onDragStart = {
                    total = 0f
                    triggered = false
                },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    // 越线后只保留很小的阻尼位移，给出“到顶了”的手感。
                    total = (total + dragAmount).coerceIn(-threshold * 1.6f, threshold * 1.6f)
                    scope.launch { offset.snapTo(total * SwipeFollow) }
                    if (!triggered && abs(total) >= threshold) {
                        triggered = true
                        haptics.confirm()
                        if (total > 0) latestOnSwipeRight() else latestOnSwipeLeft()
                    }
                },
                onDragCancel = {
                    total = 0f
                    triggered = false
                    scope.launch { offset.animateTo(0f, spring(stiffness = Spring.StiffnessHigh)) }
                },
                onDragEnd = {
                    total = 0f
                    triggered = false
                    scope.launch { offset.animateTo(0f, spring(stiffness = Spring.StiffnessHigh)) }
                },
            )
        }
}

/** 供行组件使用的包装：把内容放进滑动手势里，横向滑动不改变它的排版尺寸。 */
@Composable
internal fun ConversationSwipeRow(
    enabled: Boolean,
    onSwipeRight: () -> Unit,
    onSwipeLeft: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.fillMaxWidth().conversationSwipeActions(enabled, onSwipeRight, onSwipeLeft)) {
        content()
    }
}
