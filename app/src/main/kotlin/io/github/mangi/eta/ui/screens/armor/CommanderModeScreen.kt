package io.github.mangi.eta.ui.screens.armor

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.armor.ArmorConfig
import io.github.mangi.eta.agent.armor.CommanderOrchestration
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.SubagentSettings
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.app.LocalGlassPageBackdrop
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.nextai.NextAiActionRow
import io.github.mangi.eta.ui.components.nextai.NextAiDimens
import io.github.mangi.eta.ui.components.nextai.NextAiPrimaryButton
import io.github.mangi.eta.ui.components.nextai.NextAiSecondaryButton
import io.github.mangi.eta.ui.components.nextai.SettingsIcon
import io.github.mangi.eta.ui.components.nextai.settingsGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 分工模式当前要选择的模型槽位。 */
private enum class CommanderModelSlot {
    Commander,
    Worker,
    Planner,
}

/**
 * 分工模式设置页：状态 → 指挥链（一行四步）→ 预设（等宽双按钮）→ 模型设置。
 * 指挥链只有一条：用户给目标 → 指挥官拆解派发 → 工人（子代理）执行 →
 * 指挥官验收汇总；规划层只是可选顾问。文案只留必要信息，间距走 8dp 体系。
 *
 * 与破甲页分开的独立设置页，入口在「扩展与自动化」。
 */
@Composable
internal fun CommanderModeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pageBackdrop = LocalGlassPageBackdrop.current

    var commanderOn by remember { mutableStateOf(ArmorConfig.commanderEnabled()) }
    var commanderModelId by remember { mutableStateOf(ArmorConfig.commanderModelId()) }
    var splitPlanning by remember { mutableStateOf(ArmorConfig.splitPlanningEnabled()) }
    var plannerModelId by remember { mutableStateOf(ArmorConfig.plannerModelId()) }
    var workerSettings by remember { mutableStateOf(SubagentSettings()) }
    var chatModelId by remember { mutableStateOf("") }
    var subagentAllowed by remember { mutableStateOf(Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED)) }
    var modelOptions by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var modelsLoaded by remember { mutableStateOf(false) }
    var pickerSlot by remember { mutableStateOf<CommanderModelSlot?>(null) }
    // 选模型照搬聊天页（1.5.6）：供应商流投影成聊天页同款 picker 状态。
    val providers by ProviderRepository.providersFlow()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow()
        .collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow()
        .collectAsStateWithLifecycle(initialValue = null)
    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val options = runCatching {
                ProviderRepository.ensureBuiltInsMerged()
                ProviderRepository.allProviders()
                    .filter { it.isEnabled }
                    .flatMap { provider ->
                        provider.models.filter { it.isEnabled }.map { model ->
                            model.id to "${provider.name} · ${model.displayName}"
                        }
                    }
            }.getOrDefault(emptyList())
            val worker = runCatching { RuntimeConfigRepository.subagentSettingsFlow().first() }
                .getOrDefault(SubagentSettings())
            val chatId = runCatching { RuntimeConfigRepository.selectedModelIdFlow().first() }
                .getOrNull().orEmpty()
            withContext(Dispatchers.Main) {
                modelOptions = options
                modelsLoaded = true
                workerSettings = worker
                chatModelId = chatId
            }
        }
    }

    val workerModelId = workerSettings.modelId.orEmpty()
    val status = CommanderOrchestration.evaluate(
        CommanderOrchestration.Input(
            commanderOn = commanderOn,
            splitPlanningOn = splitPlanning,
            subagentToolsOn = subagentAllowed,
            modelsLoaded = modelsLoaded,
            availableModelIds = modelOptions.map { it.first }.toSet(),
            chatModelId = chatModelId,
            commanderModelId = commanderModelId,
            workerModelId = workerModelId,
            plannerModelId = plannerModelId,
        ),
    )

    fun labelOf(id: String): String {
        if (id.isBlank()) return context.getString(R.string.nextai_commander_follow_chat)
        modelOptions.firstOrNull { it.first == id }?.let { return it.second }
        return if (modelsLoaded) {
            context.getString(R.string.nextai_commander_model_invalid, id)
        } else {
            id
        }
    }

    // 实际生效的指挥官/工人标签（已含回退）；回退到对话模型时直接写对话模型名。
    val effectiveCommanderLabel = labelOf(status.effectiveCommanderId)
    val effectiveWorkerLabel = labelOf(status.effectiveWorkerId)
    val chatLabel = if (chatModelId.isBlank()) {
        stringResource(R.string.nextai_commander_chat_model_unknown)
    } else {
        labelOf(chatModelId)
    }

    fun persistWorker(workerId: String?) {
        val updated = workerSettings.copy(modelId = workerId)
        workerSettings = updated
        scope.launch {
            withContext(Dispatchers.IO) { RuntimeConfigRepository.setSubagentSettings(updated) }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.nextai_commander_title),
        onBack = onBack,
    ) {
        // 1) 状态：不可点击的静态行；指挥官/工人各一行、模型名在标题后右侧；不可用逐条指出缺什么（修复在下方模型设置）。
        settingsGroup(key = "commander_status", titleRes = R.string.nextai_commander_status_group) {
            if (status.commanderReady) {
                // 1.5.8：状态不可点击；指挥官/工人各一行，模型名显示在标题后面（右侧）。
                CommanderStatusRow(
                    text = stringResource(R.string.nextai_commander_model_title),
                    value = effectiveCommanderLabel,
                    icon = Icons.Rounded.AccountTree,
                )
                CommanderStatusRow(
                    text = stringResource(R.string.nextai_commander_worker_title),
                    value = effectiveWorkerLabel,
                    icon = Icons.Rounded.Groups,
                )
            }
            if (status.plannerWillRun) {
                CommanderStatusRow(
                    text = stringResource(
                        R.string.nextai_commander_status_planner_running,
                        labelOf(plannerModelId),
                    ),
                    value = null,
                    icon = Icons.Rounded.Psychology,
                )
            }
            status.issues.forEach { issue ->
                key(issue.name) {
                    CommanderStatusRow(
                        text = stringResource(
                            when (issue) {
                                CommanderOrchestration.Issue.CommanderOff ->
                                    R.string.nextai_commander_issue_off
                                CommanderOrchestration.Issue.SubagentToolsOff ->
                                    R.string.nextai_commander_issue_subagent_off
                                CommanderOrchestration.Issue.NoModels ->
                                    R.string.nextai_commander_issue_no_models
                                CommanderOrchestration.Issue.CommanderModelMissing ->
                                    R.string.nextai_commander_issue_commander_missing
                                CommanderOrchestration.Issue.WorkerModelMissing ->
                                    R.string.nextai_commander_issue_worker_missing
                                CommanderOrchestration.Issue.PlannerModelMissing ->
                                    R.string.nextai_commander_issue_planner_missing
                                CommanderOrchestration.Issue.PlannerSameAsCommander ->
                                    R.string.nextai_commander_issue_planner_same
                            },
                        ),
                        value = null,
                        icon = Icons.Rounded.ErrorOutline,
                    )
                }
            }
        }

        // 2) 指挥链：一行四步，只显示步骤名不显示模型名称；规划层只在开启时露一行。
        settingsGroup(key = "commander_chain", titleRes = R.string.nextai_commander_chain_group) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = NextAiDimens.CardContentPadding,
                        vertical = 16.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    CommanderChainStep(
                        modifier = Modifier.weight(1f),
                        title = stringResource(R.string.nextai_commander_chain_step1),
                        summary = null,
                    )
                    CommanderChainArrow()
                    CommanderChainStep(
                        modifier = Modifier.weight(1f),
                        title = stringResource(R.string.nextai_commander_chain_step2),
                        summary = null, // 1.5.8：指挥派发下不显示模型名称
                    )
                    CommanderChainArrow()
                    CommanderChainStep(
                        modifier = Modifier.weight(1f),
                        title = stringResource(R.string.nextai_commander_chain_step3),
                        summary = null, // 1.5.8：工人执行下不显示模型名称
                    )
                    CommanderChainArrow()
                    CommanderChainStep(
                        modifier = Modifier.weight(1f),
                        title = stringResource(R.string.nextai_commander_chain_step4),
                        summary = null,
                    )
                }
                if (splitPlanning) {
                    Text(
                        text = stringResource(R.string.nextai_commander_chain_planner_on),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 3) 预设已删（1.5.6 用户定版）。

        // 4) 模型设置：开关与模型逐项，摘要只留当前模型名（及必要备注）。
        settingsGroup(key = "commander_settings", titleRes = R.string.nextai_commander_settings_group) {
            SwitchPreference(
                title = stringResource(R.string.nextai_commander_enable_title),
                checked = commanderOn,
                onCheckedChange = { value ->
                    commanderOn = value
                    subagentAllowed = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED)
                    scope.launch {
                        withContext(Dispatchers.IO) { ArmorConfig.setCommanderEnabled(value) }
                    }
                },
                startAction = { SettingsIcon(icon = Icons.Rounded.Hub) },
            )
            NextAiActionRow(
                text = stringResource(R.string.nextai_commander_model_title),
                summary = stringResource(
                    R.string.nextai_commander_model_summary,
                    labelOf(commanderModelId),
                ),
                icon = Icons.Rounded.AccountTree,
                onClick = { pickerSlot = CommanderModelSlot.Commander },
            )
            NextAiActionRow(
                text = stringResource(R.string.nextai_commander_worker_title),
                summary = stringResource(
                    R.string.nextai_commander_worker_summary,
                    labelOf(workerModelId),
                ),
                icon = Icons.Rounded.Groups,
                onClick = { pickerSlot = CommanderModelSlot.Worker },
            )
            SwitchPreference(
                title = stringResource(R.string.nextai_commander_split_title),
                summary = stringResource(R.string.nextai_commander_split_summary),
                checked = splitPlanning,
                onCheckedChange = { value ->
                    splitPlanning = value
                    scope.launch {
                        withContext(Dispatchers.IO) { ArmorConfig.setSplitPlanningEnabled(value) }
                    }
                },
                startAction = { SettingsIcon(icon = Icons.Rounded.Lightbulb) },
            )
            NextAiActionRow(
                text = stringResource(R.string.nextai_commander_planner_title),
                summary = stringResource(
                    R.string.nextai_commander_planner_summary,
                    if (plannerModelId.isBlank()) {
                        stringResource(R.string.nextai_commander_follow_planner)
                    } else {
                        labelOf(plannerModelId)
                    },
                ),
                icon = Icons.Rounded.Psychology,
                onClick = { pickerSlot = CommanderModelSlot.Planner },
            )
            NextAiActionRow(
                text = stringResource(R.string.nextai_commander_chat_model_title),
                summary = stringResource(R.string.nextai_commander_chat_model_summary, chatLabel),
                icon = Icons.Rounded.ChatBubble,
                onClick = {
                    Toast.makeText(
                        context,
                        context.getString(R.string.nextai_commander_chat_model_hint),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        }
    }

    val slot = pickerSlot
    if (slot != null) {
        val overlayBackdrop = currentGlassOverlayBackdrop() ?: pageBackdrop
        val title = stringResource(
            when (slot) {
                CommanderModelSlot.Commander -> R.string.nextai_commander_model_title
                CommanderModelSlot.Worker -> R.string.nextai_commander_worker_title
                CommanderModelSlot.Planner -> R.string.nextai_commander_planner_title
            },
        )
        val current = when (slot) {
            CommanderModelSlot.Commander -> commanderModelId
            CommanderModelSlot.Worker -> workerModelId
            CommanderModelSlot.Planner -> plannerModelId
        }

        fun choose(id: String) {
            when (slot) {
                CommanderModelSlot.Commander -> {
                    commanderModelId = id
                    scope.launch { withContext(Dispatchers.IO) { ArmorConfig.setCommanderModelId(id) } }
                }
                CommanderModelSlot.Worker -> persistWorker(id.ifBlank { null })
                CommanderModelSlot.Planner -> {
                    plannerModelId = id
                    scope.launch { withContext(Dispatchers.IO) { ArmorConfig.setPlannerModelId(id) } }
                }
            }
            pickerSlot = null
        }

        GlassBottomSheet(
            show = true,
            backdrop = overlayBackdrop,
            progressiveBlur = false,
            title = title,
            onDismissRequest = { pickerSlot = null },
            insideMargin = DpSize(0.dp, 0.dp),
        ) { _ ->
            // 1.5.6：指挥官/工人/规划选模型照搬聊天页选模型页面
            // （搜索/供应商筛选/测速/选中态与聊天页同一组件）。
            OptionalModelPickerContent(
                pickerState = pickerState,
                selectedSecondaryModelId = current.ifBlank { null },
                followTitle = stringResource(
                    if (slot == CommanderModelSlot.Planner) {
                        R.string.nextai_commander_follow_planner
                    } else {
                        R.string.nextai_commander_follow_chat
                    },
                ),
                followSubtitle = chatLabel,
                onSelectModel = { id -> choose(id.orEmpty()) },
            )
        }
    }
}

/**
 * 状态静态行（1.5.8）：不可点击、无按压反馈；标题在左，设置的模型名在标题后面（右侧，单行省略）。
 * 与 NextAiActionRow 同高同图标，保证状态组与下方设置组视觉对齐。
 */
@Composable
private fun CommanderStatusRow(
    text: String,
    value: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = NextAiDimens.CardContentPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIcon(icon = icon)
        Text(
            text = text,
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (value != null) {
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = value,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 指挥链的一步：标题居中，下方可选模型名（单行省略）。 */
@Composable
private fun CommanderChainStep(modifier: Modifier, title: String, summary: String?) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (summary != null) {
            Text(
                text = summary,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 指挥链步骤之间的箭头，与步骤标题同高对齐。 */
@Composable
private fun CommanderChainArrow() {
    Text(
        text = "›",
        style = MiuixTheme.textStyles.body1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}
