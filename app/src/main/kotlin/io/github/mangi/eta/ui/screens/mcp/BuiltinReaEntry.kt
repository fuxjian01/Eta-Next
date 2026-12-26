package io.github.mangi.eta.ui.screens.mcp

import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Icon
import io.github.mangi.eta.ui.components.coui.BasicComponent
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.nextai.NextAiInlineButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.mcp.BuiltinReaMcp
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.ui.app.rememberExecutionNotificationRequest
import io.github.mangi.eta.ui.components.maple.MapleCrossfade
import io.github.mangi.eta.ui.components.maple.MapleInlineError
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.screens.terminal.DependencyInstallRow
import io.github.mangi.eta.ui.screens.terminal.displayName
import io.github.mangi.eta.ui.state.DependencyInstallState
import io.github.mangi.eta.ui.state.DependencyInstallStore
import io.github.mangi.eta.ui.state.DependencyTarget
import io.github.mangi.eta.ui.state.DependencyTargetId
import io.github.mangi.eta.ui.state.titleRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun reaInstallTargets(distribution: LinuxDistribution): List<DependencyTargetId> =
    generateSequence(DependencyTarget.REA) { it.requires }.toList().asReversed()
        .map { DependencyTargetId(distribution, it) }

/** 展示正在执行的真实依赖；前置失败时不被后面的排队状态遮住。 */
internal fun reaPreparationState(
    targets: List<DependencyTargetId>,
    states: Map<String, DependencyInstallState>,
): Pair<DependencyTargetId, DependencyInstallState> {
    fun state(id: DependencyTargetId) = states[id.value] ?: DependencyInstallState.NotInstalled
    val current = targets.firstOrNull { state(it) is DependencyInstallState.Installing }
        ?: targets.firstOrNull { state(it) is DependencyInstallState.Failed }
        ?: targets.firstOrNull { state(it) == DependencyInstallState.Queued }
        ?: targets.last()
    return current to state(current)
}

/** 进入页面只读已有状态；点击准备才读取环境、探测就绪并加入原有安装队列。 */
@Composable
internal fun BuiltinReaSetupRow(
    onNavigate: (AppRoute) -> Unit,
    server: McpServerSetting? = null,
    // 全部禁用/启用：原在「服务器」标题右侧，现移入 REA 详情内、日志按键左边做按键。
    allToolsEnabled: Boolean? = null,
    onToggleAllTools: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { DependencyInstallStore.get(context) }
    val scope = rememberCoroutineScope()
    val root by RootAccess.state.collectAsStateWithLifecycle()
    val relevantIds = remember { LinuxDistribution.entries.flatMap(::reaInstallTargets).mapTo(hashSetOf()) { it.value } }
    val preparationStates = remember(store, relevantIds) {
        store.states.map { states -> states.filterKeys { it in relevantIds } }.distinctUntilChanged()
    }
    val states by preparationStates.collectAsStateWithLifecycle(initialValue = emptyMap())
    val logsAvailable by store.logsAvailable.collectAsStateWithLifecycle()
    var requestedConfiguration by remember { mutableStateOf<Pair<LinuxDistribution, LinuxExecutionBackend>?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val installedConfiguration = server?.let { configured ->
        BuiltinReaMcp.distribution(configured)?.let { distribution ->
            BuiltinReaMcp.backend(configured)?.let { distribution to it }
        }
    }
    val knownConfiguration = installedConfiguration ?: requestedConfiguration
    val distribution = knownConfiguration?.first ?: states.keys.toList().asReversed().firstNotNullOfOrNull { key ->
        DependencyTargetId.parse(key)?.takeIf { it.target == DependencyTarget.REA }?.distribution
    }
    val backend = knownConfiguration?.second
    val targets = remember(distribution) { distribution?.let(::reaInstallTargets).orEmpty() }
    val target = targets.lastOrNull()
    val preparation = if (target != null && target.value in states) reaPreparationState(targets, states) else null
    val lastPreparation = remember { arrayOfNulls<Pair<DependencyTargetId, DependencyInstallState>>(1) }
    if (preparation != null) lastPreparation[0] = preparation
    val requiresRoot = backend == LinuxExecutionBackend.CHROOT && !root.isGranted
    val requestNotifications = rememberExecutionNotificationRequest()
    val displayedTarget = preparation?.first
    val logTarget = displayedTarget?.takeIf { it.value in logsAvailable }
        ?: targets.asReversed().firstOrNull { it.value in logsAvailable }
    fun prepare(reinstall: Boolean = false) {
        if (resolving || requiresRoot) return
        resolving = true
        error = null
        scope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    val selectedDistribution = LinuxEnvironmentSettingsRepository.selectedFlow(context).first()
                    selectedDistribution to LinuxEnvironmentSettingsRepository.backendFlow(context, selectedDistribution).first()
                }
                requestedConfiguration = selected
                if (selected.second == LinuxExecutionBackend.CHROOT && !RootAccess.state.value.isGranted) {
                    error = context.getString(R.string.capability_linux_root_lost)
                    return@launch
                }
                if (selected.second == LinuxExecutionBackend.PROOT) requestNotifications()
                val required = reaInstallTargets(selected.first)
                store.refreshNow(required)
                store.installWithDependencies(required.last(), reinstall = reinstall)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: failure.javaClass.simpleName
            } finally {
                resolving = false
            }
        }
    }
    // 1.5.8 纠正：点 REA 行展开日志/修复按键，再点收起；不是母设置下拉，不重复标题、不带子设置行。
    var expanded by remember { mutableStateOf(false) }
    // 1.6.2：MCP 页此前从不刷新依赖状态，进程重启后 states 为空，
    // 展开只剩「安装」按键（日志/修复/全部禁用都不出现，1.6.1 自检实证）。
    // 展开时按已配置/当前选中的发行版真探测一次，状态回来后三按键真实可见。
    LaunchedEffect(expanded) {
        if (!expanded) return@LaunchedEffect
        runCatching {
            val selected = knownConfiguration ?: withContext(Dispatchers.IO) {
                val selectedDistribution =
                    LinuxEnvironmentSettingsRepository.selectedFlow(context).first()
                selectedDistribution to
                    LinuxEnvironmentSettingsRepository.backendFlow(context, selectedDistribution).first()
            }
            if (requestedConfiguration == null && installedConfiguration == null) {
                requestedConfiguration = selected
            }
            store.refreshNow(reaInstallTargets(selected.first))
        }
    }
    BasicComponent(
        title = stringResource(R.string.next_rea_title),
        summary = stringResource(R.string.next_rea_install_summary),
        endActions = {
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "收起" else "展开",
                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
        },
        onClick = { expanded = !expanded },
    )
    // 1.5.9：从上往下弹出展开、向上收起，缓慢平滑。
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(
            expandFrom = Alignment.Top,
            animationSpec = tween(durationMillis = 420),
        ) + fadeIn(animationSpec = tween(durationMillis = 420)),
        exit = shrinkVertically(
            shrinkTowards = Alignment.Top,
            animationSpec = tween(durationMillis = 360),
        ) + fadeOut(animationSpec = tween(durationMillis = 360)),
    ) {
        androidx.compose.foundation.layout.Column {
    MapleCrossfade(state = preparation != null) { hasState ->
        val shown = lastPreparation[0]
        if (!hasState || shown == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                // 状态未刷新回来/探测未就绪时，已配置 REA 的全部禁用与日志也不藏：
                // 全部禁用在日志左边，与已安装态同一顺序。
                if (allToolsEnabled != null) {
                    NextAiInlineButton(
                        text = stringResource(
                            if (allToolsEnabled) R.string.ui_misc_disable_all
                            else R.string.ui_misc_enable_all,
                        ),
                        onClick = onToggleAllTools,
                    )
                }
                (logTarget ?: target)?.let { logId ->
                    NextAiInlineButton(
                        text = stringResource(R.string.next_action_view_log),
                        onClick = { onNavigate(AppRoute.InstallLog(logId.value)) },
                    )
                }
                NextAiInlineButton(
                    text = stringResource(R.string.next_action_install),
                    onClick = { prepare() },
                    enabled = !requiresRoot && !resolving,
                    primary = true,
                )
            }
        } else {
            DependencyInstallRow(
                title = stringResource(R.string.next_rea_title),
                description = if (shown.first.target == DependencyTarget.REA) {
                    stringResource(R.string.next_rea_install_summary)
                } else {
                    stringResource(
                        R.string.next_rea_dependency_summary,
                        shown.first.distribution.displayName(),
                        stringResource(shown.first.target.titleRes),
                    )
                },
                state = shown.second,
                // 已安装时日志按键必须可见：日志文件还没生成也给入口（日志页会显示空态），
                // 不因 logsAvailable 未恢复就把按键藏掉。
                hasLog = (logTarget ?: target) != null,
                enabled = !requiresRoot && !resolving,
                onInstall = { prepare() },
                onRetry = { prepare(reinstall = true) },
                onOpenLog = { (logTarget ?: target)?.let { onNavigate(AppRoute.InstallLog(it.value)) } },
                unavailableReason = if (requiresRoot) stringResource(R.string.capability_linux_root_lost) else null,
                showHeader = false,
                extraActionText = allToolsEnabled?.let { all ->
                    stringResource(if (all) R.string.ui_misc_disable_all else R.string.ui_misc_enable_all)
                },
                onExtraAction = onToggleAllTools,
                // 不再放「恢复 MCP 配置」：它与已安装状态的主按钮「修复」同为 prepare(reinstall = true)，
                // 重装链路末尾本就会重新发现工具并 registerBuiltinRea 写回 MCP 配置，两个键完全重复。
            )
        }
    }
    MapleInlineError(message = error)
        }
    }
}
