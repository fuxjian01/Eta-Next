package io.github.mangi.eta.ui.screens.settings

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.InsightSettings
import io.github.mangi.eta.data.model.VideoGenSettings
import io.github.mangi.eta.data.repository.VideoGenSettingsRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 功能总览（1.3.2）：全部/已开启/已关闭筛选，一眼看清哪些功能开着。
 * 每个开关写的都是各功能自己的同一份存储（InsightSettings / Prefs /
 * VideoGenSettings），与母选项详情里的开关完全一致，不做第二套状态。
 * 关掉的功能在这里仍可重新打开；其运行时入口按各功能规则隐藏。
 */
private enum class FeatureFilter(val label: String) {
    ALL("全部"),
    ON("已开启"),
    OFF("已关闭"),
}

private data class FeatureToggle(
    val title: String,
    val summary: String,
    val checked: Boolean,
    val enabled: Boolean = true,
    val onChange: (Boolean) -> Unit,
)

@Composable
internal fun FeatureOverviewRows() {
    var filterName by rememberSaveable { mutableStateOf(FeatureFilter.ALL.name) }
    val filter = FeatureFilter.entries.firstOrNull { it.name == filterName }
        ?: FeatureFilter.ALL
    val scope = rememberCoroutineScope()
    val insight by remember { SettingsDataStore.insightSettingsFlow() }
        .collectAsStateWithLifecycle(initialValue = InsightSettings())
    val videoSettings by remember { VideoGenSettingsRepository.settingsFlow() }
        .collectAsStateWithLifecycle(initialValue = VideoGenSettings())
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    var prefsVersion by remember { mutableStateOf(0) }
    DisposableEffect(agentPrefs) {
        val target = agentPrefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            prefsVersion++
        }
        target.registerOnSharedPreferenceChangeListener(listener)
        onDispose { target.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun updateInsight(transform: (InsightSettings) -> InsightSettings) {
        scope.launch { SettingsDataStore.updateInsightSettings(transform) }
    }

    fun prefToggle(
        title: String,
        summary: String,
        key: String,
    ): FeatureToggle {
        val default = Prefs.Keys.BOOLEAN_DEFAULTS[key] ?: true
        // 读取 prefsVersion 订阅变更，保证外部（母选项）改动后总览同步刷新。
        val checked = if (prefsVersion >= 0) {
            agentPrefs?.getBoolean(key, default) ?: default
        } else {
            default
        }
        return FeatureToggle(
            title = title,
            summary = summary,
            checked = checked,
            enabled = agentPrefs != null,
            onChange = { value ->
                val target = agentPrefs ?: return@FeatureToggle
                if (target.edit().putBoolean(key, value).commit()) {
                    prefsVersion++
                    if (key in Prefs.Keys.LOCAL_AGENT_KEYS) {
                        Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
                    }
                }
            },
        )
    }

    val features = listOf(
        FeatureToggle(
            title = "上下文构成面板",
            summary = "在设置页查看上下文构成",
            checked = insight.contextPanelEnabled,
            onChange = { updateInsight { s -> s.copy(contextPanelEnabled = it) } },
        ),
        FeatureToggle(
            title = "预算告警",
            summary = "超预算只提醒",
            checked = insight.budgetAlertEnabled,
            onChange = { updateInsight { s -> s.copy(budgetAlertEnabled = it) } },
        ),
        FeatureToggle(
            title = "图片理解桥",
            summary = "纯文本模型发图时经视觉模型转文字",
            checked = insight.visionBridgeEnabled,
            onChange = { updateInsight { s -> s.copy(visionBridgeEnabled = it) } },
        ),
        FeatureToggle(
            title = "MCP 健康诊断",
            summary = "MCP 页一键诊断服务通断与工具数",
            checked = insight.mcpHealthEnabled,
            onChange = { updateInsight { s -> s.copy(mcpHealthEnabled = it) } },
        ),
        FeatureToggle(
            title = "生视频",
            summary = "用视频模型按提示词生成视频",
            checked = videoSettings.enabled,
            onChange = { enabled ->
                scope.launch {
                    VideoGenSettingsRepository.save(videoSettings.copy(enabled = enabled))
                }
            },
        ),
        prefToggle("默认深度思考", "新对话默认开启深度思考", Prefs.Keys.AGENT_THINKING_ENABLED),
        prefToggle("自动压缩上下文", "上下文过长时自动压缩", Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
        prefToggle("子代理", "允许 Agent 派子代理并行干活", Prefs.Keys.AGENT_SUBAGENT_ENABLED),
        prefToggle("虚拟屏执行", "打开其他应用走虚拟屏", Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED),
        prefToggle(
            "强制虚拟屏打开应用",
            "失败不回退主屏",
            Prefs.Keys.AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH,
        ),
        prefToggle("任务回放", "关键步骤时间线落盘可回放", Prefs.Keys.AGENT_TASK_REPLAY_ENABLED),
        prefToggle("任务保险", "长任务检查点，断点续跑", Prefs.Keys.AGENT_TASK_INSURANCE_ENABLED),
        prefToggle("回答审查", "任务回答对照工具记录核查", Prefs.Keys.AGENT_ANSWER_REVIEW_ENABLED),
        prefToggle(
            "文件检查点回滚",
            "改文件前自动快照，一键回滚",
            Prefs.Keys.AGENT_FILE_CHECKPOINT_ENABLED,
        ),
        prefToggle("屏幕常亮", "任务运行时保持屏幕常亮", Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED),
    )
    val visible = features.filter { feature ->
        when (filter) {
            FeatureFilter.ALL -> true
            FeatureFilter.ON -> feature.checked
            FeatureFilter.OFF -> !feature.checked
        }
    }

    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FeatureFilter.entries.forEach { option ->
            val count = when (option) {
                FeatureFilter.ALL -> features.size
                FeatureFilter.ON -> features.count { it.checked }
                FeatureFilter.OFF -> features.count { !it.checked }
            }
            ChoiceChip(
                text = "${option.label} $count",
                selected = filter == option,
                onClick = { filterName = option.name },
            )
        }
    }
    if (visible.isEmpty()) {
        Text(
            text = if (filter == FeatureFilter.ON) "暂无已开启的功能" else "暂无已关闭的功能",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
    visible.forEach { feature ->
        SwitchPreference(
            title = feature.title,
            summary = feature.summary,
            checked = feature.checked,
            enabled = feature.enabled,
            onCheckedChange = feature.onChange,
        )
    }
}
