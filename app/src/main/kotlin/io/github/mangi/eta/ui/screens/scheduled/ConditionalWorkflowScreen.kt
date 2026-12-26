package io.github.mangi.eta.ui.screens.scheduled

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.AgentNotificationHistoryService
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunner
import io.github.mangi.eta.agent.scheduler.ScheduledTaskScheduleCalculator
import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskSchedule
import io.github.mangi.eta.data.model.ScheduledTaskTriggerKind
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiRowDivider
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.Switch
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.NumberPicker
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Add
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 条件工作流设置详情页：充电 / 到点 / 指定通知自动跑预设任务。
 *
 * 数据与执行全部复用定时任务底子（[ScheduledTaskRepository] + [ScheduledTaskRunner]）；
 * 到点型即 DAILY 闹钟任务，事件型不排闹钟、由充电广播/通知监听分发。
 * 接线：协调者在设置主页加入口，路由建议 `AppRoute.ConditionalWorkflows` -> 本页。
 */
@Composable
internal fun ConditionalWorkflowScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val allTasks by remember(context) { ScheduledTaskRepository.observeTasks(context) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val workflows = allTasks.filter {
        it.schedule.isConditionalWorkflow || it.schedule.kind.isEventTrigger
    }

    var listenerEnabled by remember(context) {
        mutableStateOf(AgentNotificationHistoryService.isEnabled(context))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                listenerEnabled = AgentNotificationHistoryService.isEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 编辑表单状态：editingTaskId 为 null 且 formOpen 时是新建。
    var formOpen by remember { mutableStateOf(false) }
    var editingTaskId by remember { mutableStateOf<String?>(null) }
    var formNonce by remember { mutableIntStateOf(0) }
    val editingTask = workflows.firstOrNull { it.id == editingTaskId }
    val formKey = "${editingTaskId ?: "new"}#$formNonce"

    var triggerKind by remember { mutableStateOf(ScheduledTaskTriggerKind.CHARGING_CONNECTED) }
    var hour by remember { mutableIntStateOf(9) }
    var minute by remember { mutableIntStateOf(0) }
    var cooldownMinutes by remember {
        mutableIntStateOf(ScheduledTaskSchedule.DEFAULT_COOLDOWN_MINUTES)
    }
    var formError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var pickerHour by remember { mutableIntStateOf(9) }
    var pickerMinute by remember { mutableIntStateOf(0) }

    val nameState = remember(formKey) { TextFieldState(editingTask?.name.orEmpty()) }
    val promptState = remember(formKey) { TextFieldState(editingTask?.prompt.orEmpty()) }
    val packageState = remember(formKey) {
        TextFieldState(editingTask?.schedule?.notificationPackage.orEmpty())
    }
    val keywordState = remember(formKey) {
        TextFieldState(editingTask?.schedule?.notificationKeyword.orEmpty())
    }

    fun openForm(task: ScheduledTask?) {
        editingTaskId = task?.id
        triggerKind = task?.schedule?.kind ?: ScheduledTaskTriggerKind.CHARGING_CONNECTED
        hour = task?.schedule?.hour ?: 9
        minute = task?.schedule?.minute ?: 0
        cooldownMinutes = task?.schedule?.cooldownMinutes
            ?: ScheduledTaskSchedule.DEFAULT_COOLDOWN_MINUTES
        formError = null
        formNonce++
        formOpen = true
    }

    fun toast(resId: Int) {
        Toast.makeText(context, resources.getString(resId), Toast.LENGTH_SHORT).show()
    }

    val onToggleEnabled: (ScheduledTask, Boolean) -> Unit = { task, enabled ->
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    ScheduledTaskRepository.setEnabled(task.id, enabled, context = context)
                }
            }.onFailure { toast(R.string.conditional_workflow_toggle_failed) }
        }
    }

    val onSave: () -> Unit = save@{
        val name = nameState.text.toString().trim()
        val prompt = promptState.text.toString().trim()
        if (name.isEmpty()) {
            formError = resources.getString(R.string.conditional_workflow_error_name)
            return@save
        }
        if (prompt.isEmpty()) {
            formError = resources.getString(R.string.conditional_workflow_error_prompt)
            return@save
        }
        val schedule = (editingTask?.schedule ?: ScheduledTaskSchedule()).copy(
            kind = triggerKind,
            hour = hour,
            minute = minute,
            notificationPackage = packageState.text.toString().trim(),
            notificationKeyword = keywordState.text.toString().trim(),
            cooldownMinutes = cooldownMinutes,
            isConditionalWorkflow = true,
        )
        val validationError = ScheduledTaskScheduleCalculator.validateSchedule(
            schedule,
            System.currentTimeMillis(),
        )
        if (validationError != null) {
            formError = validationError
            return@save
        }
        formError = null
        saving = true
        scope.launch {
            val taskToSave = (editingTask ?: ScheduledTask(
                id = UUID.randomUUID().toString(),
                name = name,
                prompt = prompt,
            )).copy(name = name, prompt = prompt, schedule = schedule)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    ScheduledTaskRepository.saveTask(task = taskToSave, context = context)
                }
            }
            saving = false
            result.fold(
                onSuccess = {
                    formOpen = false
                    toast(R.string.conditional_workflow_saved)
                },
                onFailure = { toast(R.string.conditional_workflow_save_failed) },
            )
        }
    }

    // 20 个内置条件 + 1 个自定义条件（指定通知：包名/关键词）。
    val triggerOptions = listOf(
        ScheduledTaskTriggerKind.DAILY to "到点",
        ScheduledTaskTriggerKind.CHARGING_CONNECTED to "开始充电",
        ScheduledTaskTriggerKind.CHARGING_DISCONNECTED to "断开充电",
        ScheduledTaskTriggerKind.BATTERY_LOW to "电量低",
        ScheduledTaskTriggerKind.BATTERY_OKAY to "电量恢复",
        ScheduledTaskTriggerKind.BATTERY_FULL to "充满电",
        ScheduledTaskTriggerKind.SCREEN_ON to "亮屏",
        ScheduledTaskTriggerKind.SCREEN_OFF to "熄屏",
        ScheduledTaskTriggerKind.USER_PRESENT to "解锁",
        ScheduledTaskTriggerKind.HEADSET_CONNECTED to "耳机插入",
        ScheduledTaskTriggerKind.HEADSET_DISCONNECTED to "耳机拔出",
        ScheduledTaskTriggerKind.WIFI_CONNECTED to "WiFi 连接",
        ScheduledTaskTriggerKind.WIFI_DISCONNECTED to "WiFi 断开",
        ScheduledTaskTriggerKind.BLUETOOTH_ON to "蓝牙开启",
        ScheduledTaskTriggerKind.BLUETOOTH_OFF to "蓝牙关闭",
        ScheduledTaskTriggerKind.AIRPLANE_ON to "飞行模式开",
        ScheduledTaskTriggerKind.AIRPLANE_OFF to "飞行模式关",
        ScheduledTaskTriggerKind.DND_ON to "勿扰开启",
        ScheduledTaskTriggerKind.DND_OFF to "勿扰关闭",
        ScheduledTaskTriggerKind.APP_OPENED to "指定应用打开",
        ScheduledTaskTriggerKind.NOTIFICATION to "自定义：指定通知",
    )
    val cooldownOptions = listOf(5, 15, 30, 60, 180).map { minutes ->
        minutes to if (minutes < 60) {
            stringResource(R.string.conditional_workflow_cooldown_minutes, minutes)
        } else {
            stringResource(R.string.conditional_workflow_cooldown_hours, minutes / 60)
        }
    }
    val needsListener = !listenerEnabled &&
        (workflows.any { it.schedule.kind == ScheduledTaskTriggerKind.NOTIFICATION } ||
            (formOpen && triggerKind == ScheduledTaskTriggerKind.NOTIFICATION))

    ScaffoldPage(
        title = stringResource(R.string.conditional_workflow_title),
        onBack = onBack,
        modifier = Modifier.imePadding(),
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Glass.Add,
                contentDescription = stringResource(R.string.conditional_workflow_add),
                onClick = { openForm(null) },
            )
        },
        overlay = {
            GlassDialog(
                show = showTimePicker,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.conditional_workflow_time_label),
                onDismissRequest = { showTimePicker = false },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NumberPicker(
                        value = pickerHour,
                        onValueChange = { pickerHour = it },
                        range = 0..23,
                        label = { it.toString().padStart(2, '0') },
                        wrapAround = true,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = ":",
                        style = MiuixTheme.textStyles.title1,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    NumberPicker(
                        value = pickerMinute,
                        onValueChange = { pickerMinute = it },
                        range = 0..59,
                        label = { it.toString().padStart(2, '0') },
                        wrapAround = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                DialogActions(
                    confirmText = stringResource(R.string.action_confirm),
                    onCancel = { showTimePicker = false },
                    onConfirm = {
                        hour = pickerHour
                        minute = pickerMinute
                        showTimePicker = false
                    },
                )
            }
        },
    ) {
        if (needsListener) {
            item(key = "listener_hint") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 12.dp),
                ) {
                    BasicComponent(
                        title = stringResource(R.string.conditional_workflow_listener_off),
                        endActions = {
                            TextButton(
                                text = stringResource(R.string.conditional_workflow_listener_open),
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            }
        }

        item(key = "form") {
            AnimatedVisibility(
                visible = formOpen,
                enter = fadeIn(tween(300)) + expandVertically(tween(300)),
                exit = fadeOut(tween(300)) + shrinkVertically(tween(300)),
            ) {
                Column {
                    SmallTitle(
                        text = stringResource(
                            if (editingTaskId == null) {
                                R.string.conditional_workflow_add
                            } else {
                                R.string.conditional_workflow_section_edit
                            },
                        ),
                    )
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TextField(
                                state = nameState,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                inputTransformation = InputTransformation.maxLengthTrim(80),
                                label = stringResource(R.string.conditional_workflow_name_label),
                            )
                            TextField(
                                state = promptState,
                                lineLimits = TextFieldLineLimits.MultiLine(
                                    minHeightInLines = 3,
                                    maxHeightInLines = 8,
                                ),
                                inputTransformation = InputTransformation.maxLengthTrim(8000),
                                label = stringResource(R.string.conditional_workflow_prompt_label),
                            )
                        }
                        WorkflowTriggerGroups(
                            options = triggerOptions,
                            selected = triggerKind,
                            onSelect = { triggerKind = it },
                        )
                        when (triggerKind) {
                            ScheduledTaskTriggerKind.DAILY -> ArrowPreference(
                                title = stringResource(R.string.conditional_workflow_time_label),
                                summary = ScheduledTaskScheduleCalculator
                                    .formatHourMinute(hour, minute),
                                onClick = {
                                    pickerHour = hour
                                    pickerMinute = minute
                                    showTimePicker = true
                                },
                            )
                            ScheduledTaskTriggerKind.APP_OPENED -> Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                TextField(
                                    state = packageState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    inputTransformation = InputTransformation.maxLengthTrim(128),
                                    label = "应用包名（如 com.tencent.mm）",
                                )
                            }
                            ScheduledTaskTriggerKind.NOTIFICATION -> Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                TextField(
                                    state = packageState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    inputTransformation = InputTransformation.maxLengthTrim(128),
                                    label = stringResource(
                                        R.string.conditional_workflow_package_label,
                                    ),
                                )
                                TextField(
                                    state = keywordState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    inputTransformation = InputTransformation.maxLengthTrim(80),
                                    label = stringResource(
                                        R.string.conditional_workflow_keyword_label,
                                    ),
                                )
                            }
                            else -> Unit
                        }
                        if (triggerKind.isEventTrigger) {
                            WorkflowPillsRow(
                                title = stringResource(
                                    R.string.conditional_workflow_cooldown_label,
                                ),
                                options = cooldownOptions,
                                selected = cooldownMinutes,
                                onSelect = { cooldownMinutes = it },
                            )
                        }
                        formError?.let { error ->
                            Text(
                                text = error,
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                        // 按键区：等宽等高两行，层级清楚（删除/试跑一行，取消/保存一行，保存为主操作）。
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (editingTask != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WorkflowActionButton(
                                        text = stringResource(R.string.action_delete),
                                        modifier = Modifier.weight(1f),
                                        containerColor = MiuixTheme.colorScheme.error
                                            .copy(alpha = 0.12f),
                                        textColor = MiuixTheme.colorScheme.error,
                                        onClick = {
                                            val taskId = editingTask.id
                                            scope.launch {
                                                val result = runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        ScheduledTaskRepository.deleteTask(
                                                            taskId,
                                                            context = context,
                                                        )
                                                    }
                                                }
                                                result.fold(
                                                    onSuccess = {
                                                        formOpen = false
                                                        toast(R.string.conditional_workflow_deleted)
                                                    },
                                                    onFailure = {
                                                        toast(
                                                            R.string.conditional_workflow_delete_failed,
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                    WorkflowActionButton(
                                        text = stringResource(R.string.scheduled_action_run_now),
                                        modifier = Modifier.weight(1f),
                                        containerColor = MiuixTheme.colorScheme.surfaceVariant,
                                        textColor = MiuixTheme.colorScheme.onSurface,
                                        onClick = {
                                            val taskId = editingTask.id
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    ScheduledTaskRunner.triggerManualRun(
                                                        context,
                                                        taskId,
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WorkflowActionButton(
                                    text = stringResource(R.string.action_cancel),
                                    modifier = Modifier.weight(1f),
                                    containerColor = MiuixTheme.colorScheme.surfaceVariant,
                                    textColor = MiuixTheme.colorScheme.onSurface,
                                    onClick = { formOpen = false },
                                )
                                WorkflowActionButton(
                                    text = stringResource(R.string.action_save),
                                    modifier = Modifier.weight(1f),
                                    containerColor = MiuixTheme.colorScheme.primary,
                                    textColor = MiuixTheme.colorScheme.onPrimary,
                                    enabled = !saving,
                                    onClick = onSave,
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "list_header") {
            SmallTitle(text = stringResource(R.string.conditional_workflow_section_list))
        }
        if (workflows.isEmpty()) {
            item(key = "empty") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                ) {
                    BasicComponent(
                        title = stringResource(R.string.conditional_workflow_empty),
                    )
                }
            }
        } else {
            item(key = "list") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                ) {
                    workflows.forEachIndexed { index, task ->
                        if (index > 0) CouiRowDivider()
                        BasicComponent(
                            title = task.name,
                            summary = ScheduledTaskScheduleCalculator
                                .describeSchedule(task.schedule) + " · " + task.prompt,
                            onClick = { openForm(task) },
                            endActions = {
                                Switch(
                                    checked = task.enabled,
                                    onCheckedChange = { enabled ->
                                        onToggleEnabled(task, enabled)
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 触发条件分组（1.7.2 重排）：按类折叠，母行显示已选，展开后一行一个条件打勾。 */
private data class TriggerGroup(
    val title: String,
    val icon: ImageVector,
    val kinds: List<ScheduledTaskTriggerKind>,
)

private val triggerGroups = listOf(
    TriggerGroup("时间", Icons.Rounded.Schedule, listOf(ScheduledTaskTriggerKind.DAILY)),
    TriggerGroup(
        "电源",
        Icons.Rounded.BatteryChargingFull,
        listOf(
            ScheduledTaskTriggerKind.CHARGING_CONNECTED,
            ScheduledTaskTriggerKind.CHARGING_DISCONNECTED,
            ScheduledTaskTriggerKind.BATTERY_LOW,
            ScheduledTaskTriggerKind.BATTERY_OKAY,
            ScheduledTaskTriggerKind.BATTERY_FULL,
        ),
    ),
    TriggerGroup(
        "屏幕",
        Icons.Rounded.PhoneAndroid,
        listOf(
            ScheduledTaskTriggerKind.SCREEN_ON,
            ScheduledTaskTriggerKind.SCREEN_OFF,
            ScheduledTaskTriggerKind.USER_PRESENT,
        ),
    ),
    TriggerGroup(
        "连接",
        Icons.Rounded.Wifi,
        listOf(
            ScheduledTaskTriggerKind.HEADSET_CONNECTED,
            ScheduledTaskTriggerKind.HEADSET_DISCONNECTED,
            ScheduledTaskTriggerKind.WIFI_CONNECTED,
            ScheduledTaskTriggerKind.WIFI_DISCONNECTED,
            ScheduledTaskTriggerKind.BLUETOOTH_ON,
            ScheduledTaskTriggerKind.BLUETOOTH_OFF,
            ScheduledTaskTriggerKind.AIRPLANE_ON,
            ScheduledTaskTriggerKind.AIRPLANE_OFF,
        ),
    ),
    TriggerGroup(
        "系统",
        Icons.Rounded.Settings,
        listOf(ScheduledTaskTriggerKind.DND_ON, ScheduledTaskTriggerKind.DND_OFF),
    ),
    TriggerGroup(
        "应用与通知",
        Icons.Rounded.Apps,
        listOf(ScheduledTaskTriggerKind.APP_OPENED, ScheduledTaskTriggerKind.NOTIFICATION),
    ),
)

@Composable
private fun WorkflowTriggerGroups(
    options: List<Pair<ScheduledTaskTriggerKind, String>>,
    selected: ScheduledTaskTriggerKind,
    onSelect: (ScheduledTaskTriggerKind) -> Unit,
) {
    val labels = options.toMap()
    var expandedTitle by remember { mutableStateOf<String?>(null) }
    val selectedGroup = triggerGroups.firstOrNull { selected in it.kinds }?.title
    val expanded = expandedTitle ?: selectedGroup
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.conditional_workflow_trigger_label),
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
        triggerGroups.forEachIndexed { index, group ->
            if (index > 0) CouiRowDivider()
            val isExpanded = expanded == group.title
            val selectedInGroup = selected.takeIf { it in group.kinds }
            BasicComponent(
                title = group.title,
                summary = selectedInGroup?.let { labels[it] },
                startAction = { CouiIconTile(icon = group.icon) },
                endActions = {
                    top.yukonga.miuix.kmp.basic.Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.rotate(if (isExpanded) 180f else 0f),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                },
                onClick = { expandedTitle = if (isExpanded) "" else group.title },
            )
            AnimatedVisibility(
                visible = isExpanded,
                enter = fadeIn(tween(220)) + expandVertically(tween(220)),
                exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp),
                ) {
                    group.kinds.forEach { kind ->
                        val isSelected = kind == selected
                        BasicComponent(
                            title = labels[kind].orEmpty(),
                            endActions = {
                                if (isSelected) {
                                    top.yukonga.miuix.kmp.basic.Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                    )
                                }
                            },
                            onClick = { onSelect(kind) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> WorkflowPillsRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val accent = MiuixTheme.colorScheme.primary
    val inactiveBg = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    val inactiveFg = MiuixTheme.colorScheme.onSurface
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, label) ->
                val isSelected = value == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isSelected) accent else inactiveBg)
                        .clickable(role = Role.RadioButton) { onSelect(value) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                        color = if (isSelected) Color.White else inactiveFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkflowActionButton(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: androidx.compose.ui.graphics.Color,
    textColor: androidx.compose.ui.graphics.Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .background(
                if (enabled) containerColor else containerColor.copy(alpha = 0.4f),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}
