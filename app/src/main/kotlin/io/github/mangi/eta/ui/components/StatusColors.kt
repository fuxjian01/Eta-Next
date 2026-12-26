package io.github.mangi.eta.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.model.PermissionStatusUi
import io.github.mangi.eta.ui.model.RunStatusUi
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 语义状态色（对齐 Google 标准色系，饱和度克制柔和）
val StatusSuccess = Color(0xFF34A853)
val StatusWarning = Color(0xFFF9AB00)
val StatusError: Color @Composable get() = MiuixTheme.colorScheme.error
val StatusRunning: Color @Composable get() = MiuixTheme.colorScheme.primary
val StatusIdle: Color @Composable get() = MiuixTheme.colorScheme.onSurfaceVariantSummary

// ── 任务线状态色 ──────────────────────────────────────────────────────
// 工作过程时间线 / 工具调用行 / 任务清单共用一套克制色：成功恢复原样
// 次级墨色（用户反馈绿色不好看）、失败红、进行中沿用主题色、等待/跳过灰。
// 深浅色各一套，失败文字与小图标用全强度色保证对比度，连线再降透明度，
// 避免整条线抢正文。全局 StatusSuccess/StatusError 不动，其他界面不受影响。

/** 任务线节点的四种状态语义，与各组件自己的状态枚举一一映射到这里。 */
internal enum class TaskLineTone { Running, Success, Failed, Waiting }

/** 成功 / 失败的全强度色（状态文字与节点图标共用）。 */
internal data class TaskLineStatusColors(val success: Color, val failure: Color)

internal fun taskLineStatusColors(isDark: Boolean): TaskLineStatusColors = if (isDark) {
    // 时间线节点图标与竖线统一天蓝色（2026-12-19 用户定版，取代成功图标气泡绿）；
    // 只染图标与连线，右边文字不变色。共用此色的工具行/任务清单一并统一，不一半绿一半蓝。
    TaskLineStatusColors(success = Color(0xFF4FC3F7), failure = Color(0xFFEE7B72))
} else {
    TaskLineStatusColors(success = Color(0xFF29B6F6), failure = Color(0xFFC23B3B))
}

/** 等待中状态文字的灰：与任务清单次级墨色一致，深浅色下都够读。 */
internal fun taskLineWaitingInk(isDark: Boolean): Color =
    if (isDark) Color(0xFF9A9AA6) else Color(0xFF6E6E80)

/** 状态文字 / 节点图标色：进行中为主题色，等待/跳过为灰，成功原样墨色、失败红。 */
@Composable
internal fun taskLineToneColor(tone: TaskLineTone, isDark: Boolean): Color = when (tone) {
    TaskLineTone.Running -> MiuixTheme.colorScheme.primary
    TaskLineTone.Success -> taskLineStatusColors(isDark).success
    TaskLineTone.Failed -> taskLineStatusColors(isDark).failure
    TaskLineTone.Waiting -> taskLineWaitingInk(isDark)
}

/**
 * 时间线连线色：同色系降透明度，只做状态轨迹不抢正文；
 * 等待段保持原有极淡灰线。
 */
@Composable
internal fun taskLineColor(tone: TaskLineTone, isDark: Boolean): Color = when (tone) {
    // 时间线竖线与左侧节点图标同色统一天蓝（成功/等待段同色降透明度），失败段保留红。
    TaskLineTone.Success, TaskLineTone.Waiting ->
        taskLineStatusColors(isDark).success.copy(alpha = if (isDark) 0.55f else 0.50f)
    else -> taskLineToneColor(tone, isDark).copy(alpha = if (isDark) 0.55f else 0.50f)
}

// ── RunStatusUi 映射 ──────────────────────────────────────────────────

@Composable
fun RunStatusUi.color(): Color = when (this) {
    RunStatusUi.Running -> StatusRunning
    RunStatusUi.Success -> StatusSuccess
    RunStatusUi.Failed -> StatusError
    RunStatusUi.Cancelled -> StatusIdle
}

@Composable
fun RunStatusUi.label(): String = stringResource(when (this) {
    RunStatusUi.Running -> R.string.tool_status_running
    RunStatusUi.Success -> R.string.tool_status_success
    RunStatusUi.Failed -> R.string.tool_status_failed
    RunStatusUi.Cancelled -> R.string.status_cancelled
})

// ── PermissionStatusUi 映射 ───────────────────────────────────────────

@Composable
fun PermissionStatusUi.color(): Color = when (this) {
    PermissionStatusUi.Available -> StatusIdle
    PermissionStatusUi.Warning -> StatusWarning
    PermissionStatusUi.Missing -> StatusError
    PermissionStatusUi.Disabled -> StatusIdle
}

@Composable
fun PermissionStatusUi.label(): String = stringResource(when (this) {
    PermissionStatusUi.Available -> R.string.status_ready
    PermissionStatusUi.Warning -> R.string.status_needs_attention
    PermissionStatusUi.Missing -> R.string.status_unauthorized
    PermissionStatusUi.Disabled -> R.string.status_disabled
})
