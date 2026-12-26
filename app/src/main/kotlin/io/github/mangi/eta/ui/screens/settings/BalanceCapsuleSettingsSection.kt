package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CurrencyExchange
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Toll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.balance.formatRate
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.BalanceCapsuleSettings
import io.github.mangi.eta.data.model.BalanceDisplayContent
import io.github.mangi.eta.data.model.BalanceRefreshInterval
import io.github.mangi.eta.data.model.normalizeUsdToCnyRate
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import io.github.mangi.eta.ui.components.coui.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassTextField
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.SliderPreference
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * 设置页「余额悬浮胶囊」母项：母行开关管启停、整行点击展开子项
 * （刷新间隔 / 显示内容 / 美元汇率 / 大小 / 颜色 / 透明度 / 阴影 + 实时预览），
 * 子项不再散落在分组顶层。外观字段与胶囊渲染共用
 * [BalanceCapsuleSettings] 同一存储（SettingsDataStore `balance_capsule_settings_v1`）。
 * 自定义余额接口在各供应商详情页填写（按供应商保存）。
 *
 * @param forceExpanded 搜索命中子项关键词时由设置页强制展开，保证搜得到也看得见。
 */
@Composable
internal fun BalanceCapsuleSettingsRows(forceExpanded: Boolean = false) {
    val scope = rememberCoroutineScope()
    val settings by SettingsDataStore.balanceCapsuleSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = BalanceCapsuleSettings())
    var showRateDialog by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }

    fun update(transform: (BalanceCapsuleSettings) -> BalanceCapsuleSettings) {
        scope.launch { SettingsDataStore.updateBalanceCapsuleSettings(transform) }
    }

    SettingsMotherRow(
        title = stringResource(R.string.balance_capsule_title),
        summary = stringResource(R.string.settings_row_summary_balance),
        icon = Icons.Rounded.AccountBalanceWallet,
        expanded = expanded || forceExpanded,
        onToggleExpanded = { expanded = !expanded },
        switchChecked = settings.enabled,
        onSwitchChange = { enabled ->
            update { it.copy(enabled = enabled) }
            // 打开功能即展开子项，让用户顺手完成配置；关闭不强制收起。
            if (enabled) expanded = true
        },
    )
    SettingsChildGroup(expanded = expanded || forceExpanded) {
        BalanceCapsulePreview(settings = settings)
        val refreshLabels = listOf(
            stringResource(R.string.balance_capsule_refresh_manual),
            stringResource(R.string.balance_capsule_refresh_1m),
            stringResource(R.string.balance_capsule_refresh_5m),
        )
        GlassDropdownPreference(
            title = stringResource(R.string.balance_capsule_refresh_interval),
            summary = "手动档只点刷新键更新",
            items = refreshLabels,
            selectedIndex = settings.refreshInterval.ordinal,
            backdrop = currentGlassOverlayBackdrop(),
            onSelectedIndexChange = { index ->
                BalanceRefreshInterval.entries.getOrNull(index)?.let { interval ->
                    update { it.copy(refreshInterval = interval) }
                }
            },
            startAction = { BalanceSettingsIcon(Icons.Rounded.Schedule) },
        )
        val displayLabels = listOf(
            stringResource(R.string.balance_capsule_display_balance),
            stringResource(R.string.balance_capsule_display_token),
            stringResource(R.string.balance_capsule_display_both),
        )
        GlassDropdownPreference(
            title = stringResource(R.string.balance_capsule_display_content),
            summary = "胶囊显示余额、Token 或两者",
            items = displayLabels,
            selectedIndex = settings.displayContent.ordinal,
            backdrop = currentGlassOverlayBackdrop(),
            onSelectedIndexChange = { index ->
                BalanceDisplayContent.entries.getOrNull(index)?.let { content ->
                    update { it.copy(displayContent = content) }
                }
            },
            startAction = { BalanceSettingsIcon(Icons.Rounded.Toll) },
        )
        ArrowPreference(
            title = stringResource(R.string.balance_capsule_rate_title),
            summary = "美元余额换算人民币的汇率",
            startAction = { BalanceSettingsIcon(Icons.Rounded.CurrencyExchange) },
            endActions = {
                Text(
                    text = "¥${formatRate(settings.usdToCnyRate)}",
                    style = MiuixTheme.textStyles.body2.copy(fontFeatureSettings = "tnum"),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            },
            onClick = { showRateDialog = true },
        )
        BalanceAppearanceControls(settings = settings, onUpdate = ::update)
    }

    val rateInputState = remember(showRateDialog, settings.usdToCnyRate) {
        TextFieldState(formatRate(settings.usdToCnyRate))
    }
    GlassDialog(
        show = showRateDialog,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.balance_capsule_rate_dialog_title),
        summary = stringResource(R.string.balance_capsule_rate_dialog_summary),
        onDismissRequest = { showRateDialog = false },
    ) {
        Column {
            GlassTextField(
                state = rateInputState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.balance_capsule_rate_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            DialogActions(
                confirmText = stringResource(R.string.action_save),
                confirmEnabled = rateInputState.text.toString().trim()
                    .toDoubleOrNull()?.let { it > 0.0 } == true,
                onCancel = { showRateDialog = false },
                onConfirm = {
                    val parsed = rateInputState.text.toString().trim().toDoubleOrNull()
                    if (parsed != null && parsed > 0.0) {
                        update { it.copy(usdToCnyRate = normalizeUsdToCnyRate(parsed)) }
                    }
                    showRateDialog = false
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

/** 胶囊底色预设：0 = 跟随主题，其余为 ARGB。 */
private val BalanceColorPresets: List<Long> = listOf(
    BalanceCapsuleSettings.COLOR_FOLLOW_THEME,
    0xFFFFFFFFL,
    0xFF1C1C1EL,
    0xFF0A84FFL,
    0xFF30D158L,
    0xFFFF9F0AL,
    0xFFFF375FL,
    0xFFBF5AF2L,
)

/**
 * 外观子项：大小 / 颜色 / 透明度 / 阴影。滑杆本地状态保证拖动跟手，
 * 每次变化即写入同一配置存储，预览与聊天页胶囊同步生效。
 */
@Composable
private fun BalanceAppearanceControls(
    settings: BalanceCapsuleSettings,
    onUpdate: ((BalanceCapsuleSettings) -> BalanceCapsuleSettings) -> Unit,
) {
    var sizeScale by remember(settings.sizeScale) { mutableFloatStateOf(settings.sizeScale) }
    SliderPreference(
        title = stringResource(R.string.balance_capsule_size),
        summary = "调整余额胶囊大小",
        value = sizeScale,
        valueRange = BalanceCapsuleSettings.SIZE_SCALE_MIN..BalanceCapsuleSettings.SIZE_SCALE_MAX,
        steps = 11,
        valueText = "${(sizeScale * 100).roundToInt()}%",
        onValueChange = { value ->
            sizeScale = value
            onUpdate { it.copy(sizeScale = value) }
        },
    )
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.balance_capsule_color),
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BalanceColorPresets.forEach { argb ->
                val selected = settings.backgroundColorArgb == argb
                val swatch = if (argb == BalanceCapsuleSettings.COLOR_FOLLOW_THEME) {
                    MiuixTheme.colorScheme.surfaceContainer
                } else {
                    Color(argb)
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(swatch, CircleShape)
                        .border(
                            width = if (selected) 2.dp else 0.5.dp,
                            color = if (selected) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.outline.copy(alpha = 0.4f)
                            },
                            shape = CircleShape,
                        )
                        .clickable { onUpdate { it.copy(backgroundColorArgb = argb) } },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = stringResource(
                                if (argb == BalanceCapsuleSettings.COLOR_FOLLOW_THEME) {
                                    R.string.balance_capsule_color_follow_theme
                                } else {
                                    R.string.balance_capsule_color
                                },
                            ),
                            modifier = Modifier.size(16.dp),
                            tint = if (swatch.luminance() > 0.5f) Color.Black else Color.White,
                        )
                    }
                }
            }
        }
    }
    var opacity by remember(settings.opacity) { mutableFloatStateOf(settings.opacity) }
    SliderPreference(
        title = stringResource(R.string.balance_capsule_opacity),
        summary = "调整余额胶囊透明度",
        value = opacity,
        valueRange = BalanceCapsuleSettings.OPACITY_MIN..1f,
        steps = 11,
        valueText = "${(opacity * 100).roundToInt()}%",
        onValueChange = { value ->
            opacity = value
            onUpdate { it.copy(opacity = value) }
        },
    )
    SwitchPreference(
        title = stringResource(R.string.balance_capsule_shadow),
        summary = "给余额胶囊加阴影",
        checked = settings.shadowEnabled,
        onCheckedChange = { enabled -> onUpdate { it.copy(shadowEnabled = enabled) } },
    )
    SettingsChildGroup(expanded = settings.shadowEnabled) {
        var elevation by remember(settings.shadowElevationDp) {
            mutableFloatStateOf(settings.shadowElevationDp)
        }
        SliderPreference(
            title = stringResource(R.string.balance_capsule_shadow_elevation),
            summary = "调整阴影浓淡",
            value = elevation,
            valueRange = 0f..BalanceCapsuleSettings.SHADOW_ELEVATION_MAX_DP,
            steps = 31,
            valueText = "${elevation.roundToInt()}dp",
            onValueChange = { value ->
                elevation = value
                onUpdate { it.copy(shadowElevationDp = value) }
            },
        )
    }
}

/** 实时预览：与聊天页胶囊同一套外观参数（缩放/底色/透明度/阴影）。 */
@Composable
private fun BalanceCapsulePreview(settings: BalanceCapsuleSettings) {
    val shape = CircleShape
    val background = if (settings.backgroundColorArgb == BalanceCapsuleSettings.COLOR_FOLLOW_THEME) {
        MiuixTheme.colorScheme.surfaceContainer
    } else {
        Color(settings.backgroundColorArgb)
    }
    val foreground = if (background.luminance() > 0.5f) {
        MiuixTheme.colorScheme.onSurface
    } else {
        Color.White
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.balance_capsule_appearance_preview),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.align(Alignment.Start),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Row(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = settings.sizeScale
                    scaleY = settings.sizeScale
                    alpha = settings.opacity
                    outsets = balanceCapsuleShadowOutsets()
                }
                // 阴影与对话页胶囊、Token 用量面板同款 GlassShadows.Regular，
                // 强度/开关直接读设置实时生效；预览高 44dp，药丸半径 22dp。
                .balanceCapsuleDropShadow(
                    22.dp,
                    if (settings.shadowEnabled) settings.shadowElevationDp else 0f,
                )
                .clip(shape)
                .background(background, shape)
                .border(0.5.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.3f), shape)
                .height(44.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.AccountBalanceWallet,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = foreground,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "¥128.60",
                style = MiuixTheme.textStyles.body1.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = foreground,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun BalanceSettingsIcon(icon: ImageVector) {
    // 与全设置页同一 COUI 图标块（32dp 占位/26dp 彩色图案），
    // 旧版 24dp 黑色小图标会让本区标题左缘比相邻行错位 8dp。
    SettingsIconTile(icon = icon)
}
