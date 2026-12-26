package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.agent.insight.ContextCompositionStore
import io.github.mangi.eta.agent.insight.UsageStripLoader
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.ui.components.chat.ContextCompositionPanel
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassTextField
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.GlassDropdownPreference
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 1.3.2 P1 设置区块（供协调者收进母分组，不平铺顶层）：
 * - 对话与上下文 → [ContextPanelSettingsRows]
 * - Token 使用明细页 → [UsageBudgetSettingsRows]（预算告警/高级预算单价）
 * - 模型与供应商/多模态 → [VisionBridgeSettingsRows]
 * - MCP 服务器页诊断区 → [McpHealthSettingsRows]（健康诊断开关与诊断同区）
 * 全部读写同一份 InsightSettings（SettingsDataStore.insightSettingsFlow），
 * 功能总览开关也应写这里，不要第二套存储。
 */

@Composable
internal fun ContextPanelSettingsRows() {
    val (settings, _) = rememberInsightSettings()
    if (settings.contextPanelEnabled) {
        val snapshot by ContextCompositionStore.latest.collectAsStateWithLifecycle()
        ContextCompositionPanel(
            snapshot = snapshot,
            actualContextTokens = null,
            contextWindow = null,
            compactionCount = 0,
        )
    }
}

@Composable
internal fun McpHealthSettingsRows() {
    val (settings, update) = rememberInsightSettings()
    SwitchPreference(
        title = "MCP 健康诊断",
        summary = "一键诊断 MCP 服务",
        checked = settings.mcpHealthEnabled,
        onCheckedChange = { enabled -> update { it.copy(mcpHealthEnabled = enabled) } },
    )
}

@Composable
internal fun UsageBudgetSettingsRows() {
    val (settings, update) = rememberInsightSettings()
    val context = LocalContext.current
    var alertText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(settings) {
        alertText = runCatching { UsageStripLoader.load(context, settings).alert?.message }.getOrNull()
    }
    alertText?.let { message ->
        Text(
            text = "提醒：$message",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
    SwitchPreference(
        title = "预算告警",
        summary = "超预算只提醒",
        checked = settings.budgetAlertEnabled,
        onCheckedChange = { enabled -> update { it.copy(budgetAlertEnabled = enabled) } },
    )
    // 高级折叠：预算与单价默认收起，已填过任一项时默认展开。
    val budgetConfigured = settings.dailyBudgetCny > 0.0 || settings.monthlyBudgetCny > 0.0 ||
        settings.inputPriceCnyPerMillion > 0.0 || settings.outputPriceCnyPerMillion > 0.0
    var advancedExpanded by remember(budgetConfigured) { mutableStateOf(budgetConfigured) }
    ArrowPreference(
        title = "高级：预算与单价",
        summary = if (advancedExpanded) "收起" else "每日/每月预算与 token 单价",
        onClick = { advancedExpanded = !advancedExpanded },
    )
    if (!advancedExpanded) return
    InsightNumberField(
        label = "每日费用预算（元，0=未设）",
        initial = settings.dailyBudgetCny,
        onSave = { value -> update { it.copy(dailyBudgetCny = value) } },
    )
    InsightNumberField(
        label = "每月费用预算（元，0=未设）",
        initial = settings.monthlyBudgetCny,
        onSave = { value -> update { it.copy(monthlyBudgetCny = value) } },
    )
    InsightNumberField(
        label = "输入单价（元/百万 token，0=不估费用）",
        initial = settings.inputPriceCnyPerMillion,
        onSave = { value -> update { it.copy(inputPriceCnyPerMillion = value) } },
    )
    InsightNumberField(
        label = "输出单价（元/百万 token，0=不估费用）",
        initial = settings.outputPriceCnyPerMillion,
        onSave = { value -> update { it.copy(outputPriceCnyPerMillion = value) } },
    )
    Text(
        text = "费用按上面单价估算；未填单价时只统计 token。日 token 预算仍在用量页设置，告警会一并尊重。",
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
internal fun VisionBridgeSettingsRows(includeSwitch: Boolean = true) {
    val (settings, update) = rememberInsightSettings()
    if (includeSwitch) SwitchPreference(
        title = "图片理解桥",
        summary = "纯文本模型看图转文字",
        checked = settings.visionBridgeEnabled,
        onCheckedChange = { enabled -> update { it.copy(visionBridgeEnabled = enabled) } },
    )
    if (!settings.visionBridgeEnabled) return
    val providers by remember { ProviderRepository.providersFlow() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val visionModels = providers.filter { it.isEnabled }.flatMap { provider ->
        provider.models.filter { it.isEnabled && it.supportsVision }
            .map { provider to it }
    }
    // 桥模型改下拉选择：自动选择 + 各供应商视觉模型，一行收纳不平铺。
    val bridgeItems = listOf("自动选择") + visionModels.map { (provider, model) ->
        "${model.displayName.ifBlank { model.modelId }} · ${provider.name}"
    }
    val bridgeSelected = visionModels.indexOfFirst { (_, model) ->
        settings.visionBridgeModelId == model.id
    }.let { if (it >= 0) it + 1 else 0 }
    GlassDropdownPreference(
        title = "桥模型",
        items = bridgeItems,
        selectedIndex = bridgeSelected,
        summary = if (settings.visionBridgeModelId.isBlank()) {
            "自动挑第一个支持视觉的已启用模型"
        } else {
            "当前桥模型"
        },
        backdrop = currentGlassOverlayBackdrop(),
        onSelectedIndexChange = { idx ->
            val modelId = if (idx == 0) "" else visionModels.getOrNull(idx - 1)?.second?.id.orEmpty()
            update { it.copy(visionBridgeModelId = modelId) }
        },
    )
    if (visionModels.isEmpty()) {
        Text(
            text = "未配置支持视觉的模型，桥暂不可用；先在供应商里启用一个视觉模型。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun rememberInsightSettings(): Pair<InsightSettings, ((InsightSettings) -> InsightSettings) -> Unit> {
    val settings by remember { SettingsDataStore.insightSettingsFlow() }
        .collectAsStateWithLifecycle(initialValue = InsightSettings())
    val scope = rememberCoroutineScope()
    val update: ((InsightSettings) -> InsightSettings) -> Unit = { transform ->
        scope.launch { SettingsDataStore.updateInsightSettings(transform) }
    }
    return settings to update
}

@Composable
private fun InsightNumberField(
    label: String,
    initial: Double,
    onSave: (Double) -> Unit,
) {
    val state = remember(initial) {
        TextFieldState(initialText = if (initial > 0.0) trimNumber(initial) else "")
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        GlassTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = label,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            text = "保存",
            onClick = {
                val value = state.text.toString().trim().toDoubleOrNull() ?: 0.0
                onSave(value.coerceAtLeast(0.0))
            },
        )
    }
}

private fun trimNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
