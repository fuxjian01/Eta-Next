package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.CapsuleTimingPolicy
import io.github.mangi.eta.agent.overlay.OverlaySettingsStore
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.nextai.settingsGroup
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import io.github.mangi.eta.ui.components.coui.SliderPreference
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val AccentBlue = Color(0xFF0A84FF)
// 2.1.5 深色审计：原 SegOff 写死浅灰 E9E9EE 且已无引用，删除防同类浅底浅字。

@Composable
internal fun OverlaySettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val initial = remember { OverlaySettingsStore.current(context) }
    var idleOpacity by remember { mutableStateOf(initial.idleOpacity) }
    var edgeGlow by remember { mutableStateOf(initial.edgeGlow) }
    var autoCollapseSeconds by remember { mutableStateOf(initial.autoCollapseSeconds) }
    var useLiveUpdate by remember { mutableStateOf(initial.useLiveUpdate) }
    var returnWhenDone by remember { mutableStateOf(initial.returnWhenDone) }
    var virtualDisplayIme by remember { mutableStateOf(initial.virtualDisplayIme) }
    var completionBallDwellSeconds by remember {
        mutableStateOf(initial.completionBallDwellSeconds)
    }

    ScaffoldPage(title = stringResource(R.string.settings_overlay_title), onBack = onBack) {
        item(key = "overlay_ball_title") {
            SmallTitle(text = stringResource(R.string.overlay_settings_group_ball))
        }
        settingsGroup(key = "overlay_ball", titleRes = null) {
            SliderPreference(
                title = stringResource(R.string.overlay_idle_opacity_title),
                summary = stringResource(R.string.overlay_idle_opacity_summary),
                value = idleOpacity,
                valueRange = 0.3f..1f,
                steps = 0,
                valueText = "${(idleOpacity * 100).toInt()}%",
                onValueChange = { value ->
                    idleOpacity = value
                    OverlaySettingsStore.update(context) { it.copy(idleOpacity = value) }
                },
            )
            SwitchPreference(
                title = stringResource(R.string.overlay_edge_glow_title),
                summary = stringResource(R.string.overlay_edge_glow_summary),
                checked = edgeGlow,
                onCheckedChange = { value ->
                    edgeGlow = value
                    OverlaySettingsStore.update(context) { it.copy(edgeGlow = value) }
                },
            )
            // 滑块最右一档（61）为「永不」：与秒数同一控件完成开关+时长，避免两个设置互相矛盾。
            SliderPreference(
                title = stringResource(R.string.overlay_auto_collapse_title),
                summary = stringResource(R.string.overlay_auto_collapse_summary),
                value = CapsuleTimingPolicy.autoCollapseSecondsToSliderValue(autoCollapseSeconds),
                valueRange = CapsuleTimingPolicy.AUTO_COLLAPSE_MIN_SECONDS.toFloat()..
                    (CapsuleTimingPolicy.AUTO_COLLAPSE_MAX_SECONDS + 1).toFloat(),
                steps = CapsuleTimingPolicy.AUTO_COLLAPSE_MAX_SECONDS -
                    CapsuleTimingPolicy.AUTO_COLLAPSE_MIN_SECONDS,
                valueText = if (autoCollapseSeconds == CapsuleTimingPolicy.AUTO_COLLAPSE_NEVER_SECONDS) {
                    stringResource(R.string.overlay_auto_collapse_never)
                } else {
                    stringResource(R.string.overlay_auto_collapse_seconds, autoCollapseSeconds)
                },
                onValueChange = { value ->
                    // 四舍五入而非截断，避免吸附浮点值把 5 秒存成 4 秒。
                    val seconds = CapsuleTimingPolicy.sliderValueToAutoCollapseSeconds(value)
                    autoCollapseSeconds = seconds
                    OverlaySettingsStore.update(context) { it.copy(autoCollapseSeconds = seconds) }
                },
            )
            // 0–10 秒共 11 档（每档 1 秒）；0 秒任务完成后悬浮球立即消失。
            SliderPreference(
                title = stringResource(R.string.overlay_completion_dwell_title),
                summary = stringResource(R.string.overlay_completion_dwell_summary),
                value = completionBallDwellSeconds.toFloat(),
                valueRange = CapsuleTimingPolicy.COMPLETION_BALL_DWELL_MIN_SECONDS.toFloat()..
                    CapsuleTimingPolicy.COMPLETION_BALL_DWELL_MAX_SECONDS.toFloat(),
                steps = CapsuleTimingPolicy.COMPLETION_BALL_DWELL_MAX_SECONDS -
                    CapsuleTimingPolicy.COMPLETION_BALL_DWELL_MIN_SECONDS - 1,
                valueText = if (completionBallDwellSeconds == 0) {
                    stringResource(R.string.overlay_completion_dwell_immediate)
                } else {
                    stringResource(
                        R.string.overlay_auto_collapse_seconds,
                        completionBallDwellSeconds,
                    )
                },
                onValueChange = { value ->
                    val seconds = CapsuleTimingPolicy
                        .sliderValueToCompletionBallDwellSeconds(value)
                    completionBallDwellSeconds = seconds
                    OverlaySettingsStore.update(context) {
                        it.copy(completionBallDwellSeconds = seconds)
                    }
                },
            )
            SwitchPreference(
                title = stringResource(R.string.overlay_live_update_title),
                summary = stringResource(R.string.overlay_live_update_summary),
                checked = useLiveUpdate,
                onCheckedChange = { value ->
                    useLiveUpdate = value
                    OverlaySettingsStore.update(context) { it.copy(useLiveUpdate = value) }
                },
            )
            SwitchPreference(
                title = "虚拟屏输入法",
                summary = "虚拟屏用自己的输入法",
                checked = virtualDisplayIme,
                onCheckedChange = { value ->
                    virtualDisplayIme = value
                    OverlaySettingsStore.update(context) {
                        it.copy(virtualDisplayIme = value)
                    }
                    io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
                        .applyImeSetting(value)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.overlay_return_when_done_title),
                summary = stringResource(R.string.overlay_return_when_done_summary),
                checked = returnWhenDone,
                onCheckedChange = { value ->
                    returnWhenDone = value
                    OverlaySettingsStore.update(context) { it.copy(returnWhenDone = value) }
                },
            )
        }

    }
}
