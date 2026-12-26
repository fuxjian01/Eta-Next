package io.github.mangi.eta.ui.screens.terminal

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.linux.CustomLinuxTools
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.ui.app.rememberExecutionNotificationRequest
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.nextai.NextAiArrowPreference
import io.github.mangi.eta.ui.components.nextai.NextAiDimens
import io.github.mangi.eta.ui.components.nextai.NextAiInlineButton
import io.github.mangi.eta.ui.components.nextai.NextAiInlineError
import io.github.mangi.eta.ui.components.nextai.rememberNextAiHaptics
import io.github.mangi.eta.ui.components.nextai.NextAiLoadingState
import io.github.mangi.eta.ui.components.nextai.nextaiAnimateItem
import io.github.mangi.eta.ui.components.nextai.settingsGroup
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.state.DependencyInstallState
import io.github.mangi.eta.ui.state.DependencyInstallStore
import io.github.mangi.eta.ui.state.DependencyTarget
import io.github.mangi.eta.ui.state.DependencyTargetId
import io.github.mangi.eta.ui.state.isPending
import io.github.mangi.eta.ui.state.labelRes
import io.github.mangi.eta.ui.state.packageSummaryRes
import io.github.mangi.eta.ui.state.titleRes
import io.github.mangi.eta.ui.state.unavailableReasonRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 可选工具行文案：[purposeRes] 是一句作用说明，[detailRes] 是会装上的命令/包清单。
 * 两者都不随安装状态切换——以前未装/已装换一套说明、换行数不同，行高跟着变，列表就跳。
 */
private data class OptionalToolUi(
    val target: DependencyTarget,
    @param:StringRes val purposeRes: Int,
    @param:StringRes val detailRes: Int,
    @param:StringRes val debianPurposeRes: Int = purposeRes,
    @param:StringRes val debianDetailRes: Int = detailRes,
)

private val optionalToolUis = listOf(
    OptionalToolUi(
        target = DependencyTarget.PYTHON,
        purposeRes = R.string.next_dependencies_purpose_python,
        detailRes = R.string.linux_python_tools_summary,
        debianDetailRes = R.string.linux_python_tools_summary_debian,
    ),
    OptionalToolUi(
        DependencyTarget.NODE,
        R.string.next_dependencies_purpose_node,
        R.string.linux_node_tools_summary,
    ),
    OptionalToolUi(
        DependencyTarget.SSH,
        R.string.next_dependencies_purpose_ssh,
        R.string.linux_ssh_tools_summary,
    ),
    OptionalToolUi(
        DependencyTarget.APK_ANALYSIS,
        R.string.next_dependencies_purpose_apk_alpine,
        R.string.linux_apk_tools_summary,
        debianPurposeRes = R.string.next_dependencies_purpose_apk_debian,
        debianDetailRes = R.string.next_dependencies_apk_summary_debian,
    ),
    OptionalToolUi(DependencyTarget.REA, R.string.next_rea_summary, R.string.next_rea_ready),
)

/** 工具组的一句作用说明；包清单仍走 packageSummaryRes 显示在动作行左侧。 */
@StringRes
private fun toolGroupPurposeRes(target: DependencyTarget): Int = when (target) {
    DependencyTarget.DEVELOPMENT -> R.string.next_dependencies_purpose_development
    DependencyTarget.GIT -> R.string.next_dependencies_purpose_git
    DependencyTarget.NATIVE_TOOLS -> R.string.next_dependencies_purpose_native
    DependencyTarget.ANDROID_BUILD -> R.string.next_dependencies_purpose_android_build
    else -> R.string.next_dependencies_purpose_base_tools
}

private sealed interface StatusAction {
    data object Enhancements : StatusAction
    data object Busy : StatusAction
    data class Install(val target: DependencyTarget) : StatusAction
    data class Retry(val target: DependencyTarget) : StatusAction
}

/**
 * Linux 环境与依赖。安装状态、进度与日志全部来自 [DependencyInstallStore]，
 * 页面只负责展示和发起动作；离开页面后安装继续，回来时看到的是同一份状态。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun LinuxEnvironmentScreen(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    val appContext = context.applicationContext
    val store = remember(appContext) { DependencyInstallStore.get(appContext) }
    val root by RootAccess.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(appContext) {
        RootAccess.refresh(appContext)
        onPauseOrDispose { }
    }
    val requestExecutionNotifications = rememberExecutionNotificationRequest()
    val coroutineScope = rememberCoroutineScope()
    val configurationFlow = remember(appContext, root.isGranted) {
        LinuxEnvironmentSettingsRepository.selectedFlow(appContext).flatMapLatest { distribution ->
            LinuxEnvironmentSettingsRepository.backendFlow(appContext, distribution).map { distribution to it }
        }.flowOn(Dispatchers.IO)
    }
    val configuration by configurationFlow.collectAsStateWithLifecycle(initialValue = null)
    val currentConfiguration = configuration
    if (currentConfiguration == null) {
        ScaffoldPage(title = stringResource(R.string.ui_linux_tool_environment_314d22), onBack = onBack) {
            item(key = "loading") {
                NextAiLoadingState(
                    text = stringResource(R.string.next_state_loading),
                    modifier = nextaiAnimateItem(),
                )
            }
        }
        return
    }
    val (selectedDistribution, backend) = currentConfiguration
    // 页面结构只关心阶段和结果；字节、包计数与日志更新由对应安装行独立消费。
    val overviewFlow = remember(store) {
        store.states.map(::dependencyOverviewStates).distinctUntilChanged()
    }
    val initialOverview = remember(store) { dependencyOverviewStates(store.states.value) }
    val states by overviewFlow.collectAsStateWithLifecycle(initialValue = initialOverview)
    val requiresRoot = backend == LinuxExecutionBackend.CHROOT && !root.isGranted

    // 进入页面、切换发行版或执行方式时重新探测完成标记；探测完成前状态卡显示“加载中”而不是猜测。
    var probed by remember(selectedDistribution, backend) { mutableStateOf(false) }
    LaunchedEffect(store, selectedDistribution, backend) {
        store.refreshNow(DependencyTarget.entries.map { DependencyTargetId(selectedDistribution, it) })
        probed = true
    }

    fun idOf(target: DependencyTarget) = DependencyTargetId(selectedDistribution, target)
    fun stateOf(target: DependencyTarget): DependencyInstallState =
        states[idOf(target).value] ?: DependencyInstallState.NotInstalled
    val baseState = stateOf(DependencyTarget.BASE)
    val toolsState = stateOf(DependencyTarget.BASE_TOOLS)
    val baseReady = baseState is DependencyInstallState.Installed
    val toolsReady = toolsState is DependencyInstallState.Installed
    val anyPending = states.values.any { it.isPending }

    fun startInstall(target: DependencyTarget, retry: Boolean) {
        if (requiresRoot) return
        // 通知权限只能在界面里申请；前台执行资格由 Store 在开始安装时取得。
        if (backend == LinuxExecutionBackend.PROOT) requestExecutionNotifications()
        store.installWithDependencies(idOf(target), reinstall = retry)
    }

    fun installAll() {
        if (requiresRoot) return
        if (backend == LinuxExecutionBackend.PROOT) requestExecutionNotifications()
        store.installAll(selectedDistribution)
    }

    fun startUninstall(target: DependencyTarget) {
        if (requiresRoot) return
        if (backend == LinuxExecutionBackend.PROOT) requestExecutionNotifications()
        store.uninstall(idOf(target))
    }
    var uninstallTarget by remember { mutableStateOf<DependencyTarget?>(null) }
    var logsExpanded by remember { mutableStateOf(false) }
    var toolsExpanded by remember { mutableStateOf(false) }
    val haptics = rememberNextAiHaptics()

    val applicableTargets = DependencyTarget.installOrder(selectedDistribution)
    val missingCount = applicableTargets.count { stateOf(it) !is DependencyInstallState.Installed }
    val pendingCount = applicableTargets.count { stateOf(it).isPending }
    val customTools by CustomLinuxTools.tools.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CustomLinuxTools.current() } }

    val statusAction: StatusAction? = when {
        !probed -> null
        requiresRoot -> StatusAction.Enhancements
        baseState.isPending || toolsState.isPending -> StatusAction.Busy
        baseState is DependencyInstallState.Failed -> StatusAction.Retry(DependencyTarget.BASE)
        !baseReady -> StatusAction.Install(DependencyTarget.BASE)
        toolsState is DependencyInstallState.Failed -> StatusAction.Retry(DependencyTarget.BASE_TOOLS)
        !toolsReady -> StatusAction.Install(DependencyTarget.BASE_TOOLS)
        else -> null
    }
    val activeEnvironment = when {
        baseState.isPending -> DependencyTarget.BASE to baseState
        toolsState.isPending -> DependencyTarget.BASE_TOOLS to toolsState
        else -> null
    }
    val statusSummary = when {
        !probed -> stringResource(R.string.next_state_loading)
        requiresRoot -> stringResource(R.string.capability_linux_root_lost)
        activeEnvironment != null -> {
            val (target, state) = activeEnvironment
            val phase = when (state) {
                is DependencyInstallState.Installing -> stringResource(state.stage.labelRes())
                else -> stringResource(R.string.next_dependencies_state_queued)
            }
            stringResource(target.titleRes) + " · " + phase
        }
        baseState is DependencyInstallState.Failed ->
            stringResource(DependencyTarget.BASE.titleRes) + " · " + stringResource(R.string.next_state_failed)
        toolsReady -> stringResource(R.string.linux_environment_tools_ready)
        toolsState is DependencyInstallState.Failed ->
            stringResource(DependencyTarget.BASE_TOOLS.titleRes) + " · " + stringResource(R.string.next_state_failed)
        baseReady -> stringResource(R.string.linux_environment_base_ready)
        // 单段两行内，与状态卡预留高度一致；换行成三行会在安装开始时顶动列表。
        else -> stringResource(R.string.linux_not_installed) + " · " + stringResource(
            when {
                backend == LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot_requirements
                selectedDistribution == LinuxDistribution.ALPINE -> R.string.linux_requirements
                else -> R.string.linux_debian_requirements
            },
        )
    }
    val statusTitle = listOfNotNull(
        selectedDistribution.displayName(),
        (baseState as? DependencyInstallState.Installed)?.version?.takeIf { it.isNotBlank() },
    ).joinToString(" ")
    // 动作按钮常驻占位：就绪/加载时禁用显示，不收起，避免卡片高度变化顶动列表。
    val statusActionText = when (statusAction) {
        StatusAction.Enhancements -> stringResource(R.string.capability_enhancements)
        StatusAction.Busy -> stringResource(R.string.linux_installing)
        is StatusAction.Retry -> stringResource(R.string.next_action_retry)
        is StatusAction.Install -> stringResource(
            if (statusAction.target == DependencyTarget.BASE) R.string.linux_install_base else R.string.linux_install_base_tools,
        )
        null -> stringResource(
            if (probed) R.string.next_dependencies_status_ready_action else R.string.next_state_loading,
        )
    }
    val statusActionEnabled = statusAction != null && statusAction != StatusAction.Busy
    val backendName = backend.displayName()

    // 1.7.2 重做：一行一个工具，右边安装/卸载；底部统一日志区，修复在日志页。
    val debian = selectedDistribution == LinuxDistribution.DEBIAN
    fun descriptionOf(target: DependencyTarget): String = when (target) {
        DependencyTarget.BASE -> context.getString(R.string.next_dependencies_purpose_base)
        DependencyTarget.BASE_TOOLS -> context.getString(R.string.next_dependencies_purpose_base_tools)
        in DependencyTarget.TOOL_GROUPS -> context.getString(toolGroupPurposeRes(target))
        else -> optionalToolUis.firstOrNull { it.target == target }?.let { tool ->
            context.getString(if (debian) tool.debianPurposeRes else tool.purposeRes)
        }.orEmpty()
    }

    ScaffoldPage(
        title = stringResource(R.string.ui_linux_tool_environment_314d22),
        onBack = onBack,
    ) {
        item(key = "status-card") {
            LinuxEnvironmentStatusCard(
                title = statusTitle,
                mode = backendName,
                summary = statusSummary,
                busy = statusAction == StatusAction.Busy,
                actionText = statusActionText,
                actionEnabled = statusActionEnabled,
                onAction = {
                    when (val action = statusAction) {
                        StatusAction.Enhancements -> onNavigate(AppRoute.SystemEnhance)
                        is StatusAction.Install -> startInstall(action.target, retry = false)
                        is StatusAction.Retry -> startInstall(action.target, retry = true)
                        StatusAction.Busy, null -> Unit
                    }
                },
                modifier = nextaiAnimateItem(),
            )
        }
        settingsGroup(key = "configuration", titleRes = R.string.linux_environment_configuration) {
            LinuxEnvironmentConfigurationRows(
                distribution = selectedDistribution,
                backend = backend,
                rootGranted = root.isGranted,
                enabled = !anyPending,
                onDistributionSelected = { distribution ->
                    if (!anyPending && distribution != selectedDistribution) {
                        coroutineScope.launch { LinuxEnvironmentSettingsRepository.select(distribution) }
                    }
                },
                onBackendSelected = { selectedBackend ->
                    if (!anyPending && selectedBackend != backend &&
                        (selectedBackend == LinuxExecutionBackend.PROOT || root.isGranted)
                    ) {
                        coroutineScope.launch {
                            LinuxEnvironmentSettingsRepository.selectBackend(selectedDistribution, selectedBackend)
                        }
                    }
                },
            )
        }
        settingsGroup(key = "tools", titleRes = R.string.linux_tools_title) {
            // 全部安装母选项（2.0.2）：点行展开/收起全部工具，右侧按键全部安装；
            // 安装进行中右侧变停止键，真中断队列，已装好的保留。
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable {
                        haptics.tick()
                        toolsExpanded = !toolsExpanded
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.next_dependencies_install_all),
                        style = MiuixTheme.textStyles.body1,
                    )
                    Text(
                        text = when {
                            !probed -> stringResource(R.string.next_state_loading)
                            pendingCount > 0 -> stringResource(
                                R.string.next_dependencies_install_all_busy, pendingCount,
                            )
                            missingCount == 0 -> stringResource(
                                R.string.next_dependencies_install_all_done,
                                selectedDistribution.displayName(),
                            )
                            else -> stringResource(
                                R.string.next_dependencies_install_all_summary, missingCount,
                            ) + if (toolsExpanded) " · 点按收起" else " · 点按展开全部工具"
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                NextAiInlineButton(
                    text = if (pendingCount > 0) "停止" else "全部安装",
                    onClick = {
                        haptics.tick()
                        if (pendingCount > 0) {
                            store.stopAll()
                        } else {
                            toolsExpanded = true
                            installAll()
                        }
                    },
                    enabled = pendingCount > 0 ||
                        (probed && !requiresRoot && missingCount > pendingCount),
                    primary = pendingCount == 0,
                    modifier = Modifier.widthIn(min = 88.dp).wrapContentWidth().height(NextAiDimens.InlineButtonHeight),
                )
            }
            AnimatedVisibility(
                visible = toolsExpanded,
                enter = expandVertically(animationSpec = tween(450)) + fadeIn(tween(450)),
                exit = shrinkVertically(animationSpec = tween(450)) + fadeOut(tween(300)),
            ) {
            Column {
            DependencyTarget.entries.forEach { target ->
                val available = target.availableOn(selectedDistribution)
                LiveLinuxToolRow(
                    store = store,
                    id = idOf(target),
                    title = stringResource(target.titleRes),
                    description = descriptionOf(target),
                    icon = target.linuxCardIcon(),
                    enabled = !requiresRoot && available,
                    onInstall = { startInstall(target, retry = stateOf(target) is DependencyInstallState.Failed) },
                    onUninstall = { uninstallTarget = target },
                    unavailableReason = if (available) {
                        null
                    } else {
                        stringResource(target.unavailableReasonRes(selectedDistribution))
                    },
                    detail = buildString {
                        optionalToolUis.firstOrNull { it.target == target }?.let { tool ->
                            append(context.getString(if (debian) tool.debianDetailRes else tool.detailRes))
                        } ?: run {
                            val pkg = target.packageSummaryRes(selectedDistribution)
                                ?.let { context.getString(it) }.orEmpty()
                            if (pkg.isNotBlank()) append(pkg)
                        }
                        target.requires?.let { req ->
                            if (isNotEmpty()) append("\n")
                            append("依赖前置：").append(context.getString(req.titleRes))
                        }
                    }.ifBlank { null },
                )
            }
            }
            }
        }
        settingsGroup(key = "files", titleRes = R.string.linux_environment_files) {
            NextAiArrowPreference(
                title = stringResource(R.string.capability_workspace),
                summary = stringResource(R.string.capability_workspace_summary),
                icon = Icons.Rounded.Workspaces,
                onClick = { onNavigate(AppRoute.Workspace) },
            )
            NextAiArrowPreference(
                title = stringResource(R.string.shared_folders_entry_title),
                summary = stringResource(R.string.linux_environment_shared_folders_summary),
                icon = Icons.Rounded.FolderShared,
                enabled = baseReady,
                onClick = { onNavigate(AppRoute.SharedFolders) },
            )
            NextAiArrowPreference(
                title = stringResource(R.string.linux_files_entry_title),
                summary = stringResource(R.string.linux_files_entry_summary),
                icon = Icons.Rounded.Terminal,
                enabled = baseReady,
                onClick = { onNavigate(AppRoute.LinuxFiles(selectedDistribution.wireName)) },
            )
            NextAiArrowPreference(
                title = stringResource(R.string.next_custom_tools_title),
                summary = when (val tools = customTools) {
                    null -> stringResource(R.string.next_state_loading)
                    else -> if (tools.isEmpty()) {
                        stringResource(R.string.next_custom_tools_entry_summary_empty)
                    } else {
                        stringResource(R.string.next_custom_tools_entry_summary_count, tools.size)
                    }
                },
                icon = Icons.Rounded.Extension,
                enabled = baseReady,
                onClick = { onNavigate(AppRoute.CustomLinuxTools) },
            )
        }
        // 底部所有工具的日志：一行一个工具点进日志页，修复按键在日志页内。
        settingsGroup(key = "tool-logs", titleRes = R.string.linux_tools_log_title) {
            NextAiArrowPreference(
                title = stringResource(R.string.linux_tools_log_title),
                summary = if (logsExpanded) "点按收起" else "点按展开，修复在日志页内",
                onClick = { logsExpanded = !logsExpanded },
            )
            if (logsExpanded) DependencyTarget.entries.forEach { target ->
                NextAiArrowPreference(
                    title = stringResource(target.titleRes),
                    summary = stateOf(target).statusLabel(),
                    icon = target.linuxCardIcon(),
                    onClick = { onNavigate(AppRoute.InstallLog(idOf(target).value)) },
                )
            }
        }
    }

    val pendingUninstall = uninstallTarget
    GlassDialog(
        show = pendingUninstall != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = pendingUninstall?.let {
            stringResource(R.string.linux_uninstall_confirm_title, stringResource(it.titleRes))
        }.orEmpty(),
        summary = stringResource(
            if (pendingUninstall == DependencyTarget.BASE) {
                R.string.linux_uninstall_base_message
            } else {
                R.string.linux_uninstall_confirm_message
            },
        ),
        onDismissRequest = { uninstallTarget = null },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.next_action_uninstall),
            onCancel = { uninstallTarget = null },
            onConfirm = {
                pendingUninstall?.let { startUninstall(it) }
                uninstallTarget = null
            },
        )
    }
}

/** 每个安装目标的卡片图标（彩色图标块按图标名取色，全页稳定）。 */
private fun DependencyTarget.linuxCardIcon(): ImageVector = when (this) {
    DependencyTarget.BASE -> Icons.Rounded.Terminal
    DependencyTarget.BASE_TOOLS -> Icons.Rounded.Build
    DependencyTarget.PYTHON -> Icons.Rounded.Code
    DependencyTarget.NODE -> Icons.Rounded.DataObject
    DependencyTarget.SSH -> Icons.Rounded.VpnKey
    DependencyTarget.APK_ANALYSIS -> Icons.Rounded.Android
    DependencyTarget.REA -> Icons.Rounded.Search
    DependencyTarget.DEVELOPMENT -> Icons.Rounded.Code
    DependencyTarget.GIT -> Icons.Rounded.AccountTree
    DependencyTarget.NATIVE_TOOLS -> Icons.Rounded.Memory
    DependencyTarget.ANDROID_BUILD -> Icons.Rounded.PhoneAndroid
}

/** 概览保留真实阶段与最终结果，安装进度仍由每一行直接订阅 Store。 */
internal fun dependencyOverviewStates(states: Map<String, DependencyInstallState>): Map<String, DependencyInstallState> =
    states.mapValues { (_, state) ->
        if (state is DependencyInstallState.Installing) DependencyInstallState.Installing(state.stage) else state
    }

@Composable
private fun LiveDependencyInstallRow(
    store: DependencyInstallStore,
    id: DependencyTargetId,
    title: String,
    description: String,
    enabled: Boolean,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
    onOpenLog: () -> Unit,
    unavailableReason: String? = null,
    extraActionText: String? = null,
    onExtraAction: () -> Unit = {},
    detail: String? = null,
) {
    val stateFlow = remember(store, id) {
        store.states.map { it[id.value] ?: DependencyInstallState.NotInstalled }.distinctUntilChanged()
    }
    val initialState = remember(store, id) { store.state(id) }
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = initialState)
    val logFlow = remember(store, id) {
        store.logsAvailable.map { id.value in it }.distinctUntilChanged()
    }
    val initialHasLog = remember(store, id) { id.value in store.logsAvailable.value }
    val hasLog by logFlow.collectAsStateWithLifecycle(initialValue = initialHasLog)
    DependencyInstallRow(
        title = title,
        description = description,
        state = state,
        hasLog = hasLog,
        enabled = enabled,
        onInstall = onInstall,
        onRetry = onRetry,
        onOpenLog = onOpenLog,
        unavailableReason = unavailableReason,
        extraActionText = extraActionText,
        onExtraAction = onExtraAction,
        detail = detail,
    )
}

@Composable
private fun LiveLinuxToolRow(
    store: DependencyInstallStore,
    id: DependencyTargetId,
    title: String,
    description: String,
    icon: ImageVector,
    enabled: Boolean,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    unavailableReason: String? = null,
    extraActionText: String? = null,
    onExtraAction: () -> Unit = {},
    detail: String? = null,
) {
    val stateFlow = remember(store, id) {
        store.states.map { it[id.value] ?: DependencyInstallState.NotInstalled }.distinctUntilChanged()
    }
    val initialState = remember(store, id) { store.state(id) }
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = initialState)
    LinuxToolRow(
        title = title,
        description = description,
        icon = icon,
        state = state,
        enabled = enabled,
        onInstall = onInstall,
        onUninstall = onUninstall,
        unavailableReason = unavailableReason,
        extraActionText = extraActionText,
        onExtraAction = onExtraAction,
        detail = detail,
    )
}
