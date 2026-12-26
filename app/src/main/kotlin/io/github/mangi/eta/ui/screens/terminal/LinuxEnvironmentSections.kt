package io.github.mangi.eta.ui.screens.terminal

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import io.github.mangi.eta.ui.components.nextai.NextAiCrossfade
import io.github.mangi.eta.ui.components.nextai.NextAiDimens
import io.github.mangi.eta.ui.components.nextai.NextAiInlineButton
import io.github.mangi.eta.ui.components.nextai.NextAiPrimaryButton
import io.github.mangi.eta.ui.components.nextai.NextAiTone
import io.github.mangi.eta.ui.components.nextai.SettingsGroupCard
import io.github.mangi.eta.ui.components.nextai.StatusText
import io.github.mangi.eta.ui.components.nextai.animateNextAiProgress
import io.github.mangi.eta.ui.components.nextai.rememberNextAiHaptics
import io.github.mangi.eta.ui.state.DependencyInstallStage
import io.github.mangi.eta.ui.state.DependencyInstallState
import io.github.mangi.eta.ui.state.isPending
import io.github.mangi.eta.ui.state.labelRes
import kotlinx.coroutines.delay
import io.github.mangi.eta.ui.components.coui.BasicComponent
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.CouiDimens
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.nextai.color
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 顶部状态卡：发行版与版本、执行方式、当前状态一句话，以及主动作。
 * 摘要预留两行、动作按钮常驻占位，安装开始/结束时卡片高度不变，下面的列表不被顶着跳；
 * 摘要只淡入淡出，不再叠加尺寸动画（双重尺寸弹簧是画面抖动的来源之一）。
 */
@Composable
internal fun LinuxEnvironmentStatusCard(
    title: String,
    mode: String,
    summary: String,
    busy: Boolean,
    actionText: String?,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionEnabled: Boolean = true,
) {
    val shownAction = rememberLatestNonNull(actionText)
    SettingsGroupCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NextAiDimens.CardContentPadding),
            verticalArrangement = Arrangement.spacedBy(NextAiDimens.GroupSpacing),
        ) {
            Column {
                NextAiCrossfade(state = title) { text ->
                    Text(
                        text = text,
                        style = MiuixTheme.textStyles.headline1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                NextAiCrossfade(state = mode) { text ->
                    Text(
                        text = text,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = StatusSummaryMinHeight),
            ) {
                NextAiCrossfade(state = summary, modifier = Modifier.fillMaxWidth()) { text ->
                    Text(
                        text = text,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            if (shownAction != null) {
                NextAiPrimaryButton(
                    text = shownAction,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = actionEnabled,
                    loading = busy,
                )
            } else {
                Spacer(modifier = Modifier.height(NextAiDimens.ButtonHeight))
            }
        }
    }
}

/** 发行版与执行方式两行；外层由 `settingsGroup` 提供分组卡片。 */
@Composable
internal fun ColumnScope.LinuxEnvironmentConfigurationRows(
    distribution: LinuxDistribution,
    backend: LinuxExecutionBackend,
    rootGranted: Boolean,
    enabled: Boolean,
    onDistributionSelected: (LinuxDistribution) -> Unit,
    onBackendSelected: (LinuxExecutionBackend) -> Unit,
) {
    val distributions = LinuxDistribution.entries
    val backends = listOf(LinuxExecutionBackend.PROOT, LinuxExecutionBackend.CHROOT)
    GlassSpinnerPreference(
        title = stringResource(R.string.linux_distribution_title),
        items = distributions.map {
            DropdownItem(
                text = it.displayName(),
                summary = stringResource(
                    when (it) {
                        LinuxDistribution.ALPINE -> R.string.linux_distribution_alpine_summary
                        LinuxDistribution.DEBIAN -> R.string.linux_distribution_debian_summary
                    },
                ),
            )
        },
        selectedIndex = distributions.indexOf(distribution),
        enabled = enabled,
        onSelectedIndexChange = { onDistributionSelected(distributions[it]) },
    )
    if (rootGranted || backend == LinuxExecutionBackend.CHROOT) {
        GlassSpinnerPreference(
            title = stringResource(R.string.capability_linux_backend),
            items = backends.map {
                DropdownItem(
                    text = it.displayName(),
                    summary = stringResource(
                        when (it) {
                            LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot_summary
                            LinuxExecutionBackend.CHROOT -> R.string.capability_linux_chroot_summary
                        },
                    ),
                    enabled = it == LinuxExecutionBackend.PROOT || rootGranted,
                )
            },
            selectedIndex = backends.indexOf(backend),
            enabled = enabled,
            onSelectedIndexChange = { onBackendSelected(backends[it]) },
        )
    } else {
        BasicComponent(
            title = stringResource(R.string.capability_linux_backend),
            summary = "Linux 运行方式",
            endActions = {
                StatusText(text = backend.displayName(), tone = NextAiTone.Neutral)
            },
        )
    }
}

/**
 * 一个可安装目标的统一行：标题、一句作用说明、行尾状态，下面是固定高度的进度槽与动作行。
 *
 * 布局稳定是这里的第一约束：进度槽（状态行 + 进度条）与动作行在未安装、安装中、已安装、
 * 失败、不可用时高度完全一致，内容只在槽内原位替换；“日志 / 修复（安装、重试）”始终在
 * 同一行右对齐、等宽等高，状态变化时按钮不换位、不改尺寸。以前每个状态各展开一块、
 * 主按钮与小按钮互换高度，安装一开始整列就被顶着跳，进度细节出现时再跳一次。
 *
 * [description] 是作用说明，[detail] 是会装上的命令/包清单，显示在动作行左侧；
 * 两者都不随安装状态变化，避免文字换行数改变行高。
 * [unavailableReason] 非空表示所选发行版没有这组软件包：进度槽写明原因，动作禁用。
 * [extraActionText] 是已安装后才出现的附加动作（例如在终端里打开 Kimi CLI），
 * 排在日志左侧，出现时日志与主按钮的位置不变。
 */
@Composable
internal fun DependencyInstallRow(
    title: String,
    description: String,
    state: DependencyInstallState,
    hasLog: Boolean,
    enabled: Boolean,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
    onOpenLog: () -> Unit,
    unavailableReason: String? = null,
    extraActionText: String? = null,
    onExtraAction: () -> Unit = {},
    detail: String? = null,
    // 1.5.8：REA 展开只露日志/修复按键，不重复标题行（不是母设置下拉）。
    showHeader: Boolean = true,
) {
    DependencyOutcomeHaptics(state)
    val unavailable = unavailableReason != null
    val showExtra = extraActionText != null && state is DependencyInstallState.Installed
    val primaryText = stringResource(
        when {
            unavailable -> R.string.next_dependencies_state_unavailable
            state == DependencyInstallState.NotInstalled -> R.string.next_action_install
            state == DependencyInstallState.Queued -> R.string.next_dependencies_state_queued
            state is DependencyInstallState.Installing -> R.string.next_state_installing
            state is DependencyInstallState.Installed -> R.string.next_action_repair
            else -> R.string.next_action_retry
        },
    )
    val primaryEnabled = enabled && !unavailable && !state.isPending
    @Composable
    fun actions() {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = NextAiDimens.IconEndPadding),
                verticalArrangement = Arrangement.spacedBy(NextAiDimens.IconEndPadding),
            ) {
                DependencyProgressSlot(
                    state = state,
                    unavailableReason = unavailableReason,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(NextAiDimens.InlineButtonHeight),
                    horizontalArrangement = Arrangement.spacedBy(NextAiDimens.IconEndPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 左侧清单/失败尾部占满剩余宽度并单行省略；按钮出现时只压缩它，按钮不移动。
                    Text(
                        text = actionRowDetail(state, detail),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (showExtra) {
                        NextAiInlineButton(
                            text = extraActionText.orEmpty(),
                            onClick = onExtraAction,
                            modifier = Modifier
                                .width(ActionButtonWidth)
                                .height(NextAiDimens.InlineButtonHeight),
                        )
                    }
                    if (hasLog) {
                        NextAiInlineButton(
                            text = stringResource(R.string.next_action_view_log),
                            onClick = onOpenLog,
                            modifier = Modifier
                                .width(ActionButtonWidth)
                                .height(NextAiDimens.InlineButtonHeight),
                        )
                    }
                    NextAiInlineButton(
                        text = primaryText,
                        onClick = {
                            when (state) {
                                DependencyInstallState.NotInstalled -> onInstall()
                                is DependencyInstallState.Installed, is DependencyInstallState.Failed -> onRetry()
                                else -> Unit
                            }
                        },
                        enabled = primaryEnabled,
                        primary = true,
                        modifier = Modifier
                            .width(ActionButtonWidth)
                            .height(NextAiDimens.InlineButtonHeight),
                    )
                }
            }
    }
    if (showHeader) {
        BasicComponent(
            title = title,
            summary = description,
            endActions = {
                StatusText(
                    text = if (unavailable) {
                        stringResource(R.string.next_dependencies_state_unavailable)
                    } else {
                        state.statusLabel()
                    },
                    tone = if (unavailable) NextAiTone.Neutral else state.tone,
                    modifier = Modifier.width(StatusLabelWidth),
                )
            },
            bottomAction = { actions() },
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NextAiDimens.CardContentPadding, vertical = 8.dp),
        ) { actions() }
    }
}

/** 动作行左侧的一行小字：平时是包清单，失败时是原因的后续行（首行在进度槽里）。 */
private fun actionRowDetail(state: DependencyInstallState, detail: String?): String =
    if (state is DependencyInstallState.Failed) {
        state.reason.lineSequence().drop(1).joinToString(" · ").ifBlank { detail.orEmpty() }
    } else {
        detail.orEmpty()
    }

/**
 * 固定高度的进度槽：状态行（阶段/提示/失败首行 + 已用时间）与一条常驻进度条。
 * 未安装时轨道为空、已安装时满格、安装中平滑前进（无确定比例时为不确定进度），
 * 细节（下载字节、当前软件包、解压条目）拼在阶段后面单行省略，不再单独展开一行。
 */
@Composable
private fun DependencyProgressSlot(
    state: DependencyInstallState,
    unavailableReason: String?,
) {
    val context = LocalContext.current
    val installing = state as? DependencyInstallState.Installing
    val queued = state == DependencyInstallState.Queued
    val stageText = when {
        unavailableReason != null -> unavailableReason
        state is DependencyInstallState.Failed -> state.reason.lineSequence().firstOrNull().orEmpty()
        queued -> stringResource(R.string.next_dependencies_stage_waiting)
        installing != null && installing.stage == DependencyInstallStage.DOWNLOADING && installing.item != null ->
            stringResource(R.string.next_dependencies_stage_downloading_item, installing.item)
        installing != null -> stringResource(installing.stage.labelRes())
        state is DependencyInstallState.Installed -> stringResource(R.string.next_dependencies_hint_installed)
        else -> stringResource(R.string.next_dependencies_hint_not_installed)
    }
    val detailText = installing?.let { current ->
        val bytesText = current.takeIf { it.totalBytes > 0L }?.let {
            stringResource(
                R.string.next_dependencies_progress_bytes,
                Formatter.formatShortFileSize(context, it.downloadedBytes),
                Formatter.formatShortFileSize(context, it.totalBytes),
            )
        }
        val downloadText = when {
            bytesText == null -> null
            current.stage == DependencyInstallStage.DOWNLOADING && current.fraction != null ->
                stringResource(
                    R.string.linux_progress_percent,
                    bytesText,
                    ((current.fraction ?: 0f) * 100f).toInt(),
                )
            else -> stringResource(R.string.next_dependencies_progress_fetched, bytesText)
        }
        val packageText = current.currentPackage?.let { name ->
            if (current.packageTotal > 0 && current.packageIndex > 0) {
                stringResource(
                    R.string.next_dependencies_progress_package_count,
                    name,
                    current.packageIndex,
                    current.packageTotal,
                )
            } else {
                stringResource(R.string.next_dependencies_progress_package, name)
            }
        }
        val entriesText = current.extractedEntries.takeIf { it > 0L }?.let { entries ->
            stringResource(R.string.next_dependencies_progress_entries, entries)
        }
        listOfNotNull(downloadText, packageText, entriesText).joinToString(" · ").ifBlank { null }
    }
    val elapsedSeconds = rememberElapsedSeconds(installing?.startedAtMillis ?: 0L)
    val targetFraction = installing?.fraction
        ?: if (state is DependencyInstallState.Installed) 1f else 0f
    // 无条件调用，保证切换确定/不确定进度时组合结构不变；比例由弹簧平滑跟随真实进度。
    val animatedFraction = animateNextAiProgress(targetFraction)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(ProgressSlotHeight),
        verticalArrangement = Arrangement.spacedBy(NextAiDimens.IconEndPadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ProgressLineHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 阶段只淡入淡出且容器定高，尺寸不参与动画；数值细节原位更新，不触发过渡。
            NextAiCrossfade(state = stageText, modifier = Modifier.weight(2f, fill = false)) { text ->
                Text(
                    text = text,
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (state is DependencyInstallState.Failed) {
                        MiuixTheme.colorScheme.error
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (detailText != null) {
                Text(
                    text = " · $detailText",
                    style = MiuixTheme.textStyles.footnote1.copy(fontFamily = EtaMonospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            // 已用时间定宽占位：出现、位数变化都不挤压左侧文字。
            Box(modifier = Modifier.width(ElapsedWidth)) {
                if (elapsedSeconds != null) {
                    Text(
                        text = stringResource(
                            R.string.next_dependencies_progress_elapsed,
                            DateUtils.formatElapsedTime(elapsedSeconds),
                        ),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (installing != null && installing.fraction == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else if (installing != null) {
            LinearProgressIndicator(
                progress = { animatedFraction.value },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// 固定占位尺寸：所有工具行共用，保证状态切换时行高与按钮位置不变。
private val StatusSummaryMinHeight = 44.dp
private val StatusLabelWidth = 96.dp
private val ActionButtonWidth = 96.dp
private val ElapsedWidth = 88.dp
private val ProgressLineHeight = 20.dp
private val ProgressSlotHeight = 40.dp

/** 从 [startedAtMillis] 起已过去的秒数，每秒更新；未开始（0）时为 null。 */
@Composable
private fun rememberElapsedSeconds(startedAtMillis: Long): Long? {
    if (startedAtMillis <= 0L) return null
    val elapsed by produceState(
        initialValue = ((System.currentTimeMillis() - startedAtMillis) / 1_000L).coerceAtLeast(0L),
        key1 = startedAtMillis,
    ) {
        while (true) {
            value = ((System.currentTimeMillis() - startedAtMillis) / 1_000L).coerceAtLeast(0L)
            delay(1_000L)
        }
    }
    return elapsed
}

/** 从“安装中/等待中”到达结果时给一次触感：成功 confirm，失败 reject。 */
@Composable
private fun DependencyOutcomeHaptics(state: DependencyInstallState) {
    val haptics = rememberNextAiHaptics()
    val wasPending = remember { Latest(state.isPending) }
    LaunchedEffect(state.isPending) {
        if (wasPending.value) {
            when (state) {
                is DependencyInstallState.Installed -> haptics.confirm()
                is DependencyInstallState.Failed -> haptics.reject()
                else -> Unit
            }
        }
        wasPending.value = state.isPending
    }
}

@Composable
internal fun DependencyInstallState.statusLabel(): String = stringResource(
    when (this) {
        DependencyInstallState.NotInstalled -> R.string.next_state_not_installed
        DependencyInstallState.Queued -> R.string.next_dependencies_state_queued
        is DependencyInstallState.Installing -> R.string.next_state_installing
        is DependencyInstallState.Installed -> R.string.next_state_installed
        is DependencyInstallState.Failed -> R.string.next_state_failed
    },
)

internal val DependencyInstallState.tone: NextAiTone
    get() = when (this) {
        DependencyInstallState.NotInstalled, DependencyInstallState.Queued -> NextAiTone.Neutral
        is DependencyInstallState.Installing -> NextAiTone.Accent
        is DependencyInstallState.Installed -> NextAiTone.Positive
        is DependencyInstallState.Failed -> NextAiTone.Danger
    }

/** 普通对象（非 State）持有最近一次的非空值，只供同一次组合读取。 */
private class Latest<T>(var value: T)

@Composable
private fun <T : Any> rememberLatestNonNull(value: T?): T? {
    val holder = remember { Latest<T?>(null) }
    if (value != null) holder.value = value
    return holder.value
}

@Composable
internal fun LinuxDistribution.displayName(): String = stringResource(
    when (this) {
        LinuxDistribution.ALPINE -> R.string.linux_distribution_alpine
        LinuxDistribution.DEBIAN -> R.string.linux_distribution_debian
    },
)

@Composable
internal fun LinuxExecutionBackend.displayName(): String = stringResource(
    when (this) {
        LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot
        LinuxExecutionBackend.CHROOT -> R.string.capability_linux_chroot
    },
)

/**
 * Linux 工具行（1.7.2 重做）：一行一个工具，图标+标题+一句说明，
 * 右边固定宽安装/卸载按键，状态变化只在行内原位替换、行高不变。
 * 日志与修复不在行内，统一收到底部日志区与日志页。
 */
@Composable
internal fun LinuxToolRow(
    title: String,
    description: String,
    icon: ImageVector,
    state: DependencyInstallState,
    enabled: Boolean,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    unavailableReason: String? = null,
    extraActionText: String? = null,
    onExtraAction: () -> Unit = {},
    detail: String? = null,
) {
    DependencyOutcomeHaptics(state)
    val haptics = rememberNextAiHaptics()
    var detailExpanded by remember(title) { mutableStateOf(false) }
    val unavailable = unavailableReason != null
    val installed = state is DependencyInstallState.Installed
    val version = (state as? DependencyInstallState.Installed)?.version?.takeIf { it.isNotBlank() }
    val summary = when {
        unavailable -> unavailableReason.orEmpty()
        state is DependencyInstallState.Failed -> state.reason.lineSequence().firstOrNull().orEmpty()
        version != null -> description
        else -> description
    }
    val statusText = when {
        unavailable -> stringResource(R.string.next_dependencies_state_unavailable)
        version != null -> if (version.startsWith("v", ignoreCase = true)) version else "v$version"
        else -> state.statusLabel()
    }
    val actionText = stringResource(
        when {
            unavailable -> R.string.next_dependencies_state_unavailable
            installed -> R.string.next_action_uninstall
            state == DependencyInstallState.Queued -> R.string.next_dependencies_state_queued
            state is DependencyInstallState.Installing -> R.string.next_state_installing
            else -> R.string.next_action_install
        },
    )
    val installing = state as? DependencyInstallState.Installing
    val targetFraction = installing?.fraction ?: if (installed) 1f else 0f
    val animatedFraction = animateNextAiProgress(targetFraction)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CouiIconTile(icon = icon, endPadding = 0.dp, enabled = enabled && !unavailable)
            Column(
                modifier = Modifier.weight(1f).clickable {
                    haptics.tick()
                    detailExpanded = !detailExpanded
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusText(
                        text = statusText,
                        tone = if (unavailable) NextAiTone.Neutral else state.tone,
                    )
                }
                if (unavailable || state is DependencyInstallState.Failed) Text(
                    text = summary,
                    style = MiuixTheme.textStyles.body2,
                    color = if (state is DependencyInstallState.Failed) {
                        MiuixTheme.colorScheme.error
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (extraActionText != null && installed) {
                NextAiInlineButton(
                    text = extraActionText,
                    onClick = onExtraAction,
                    modifier = Modifier
                        .width(64.dp)
                        .height(NextAiDimens.InlineButtonHeight),
                )
            }
            NextAiInlineButton(
                text = actionText,
                onClick = { if (installed) onUninstall() else onInstall() },
                enabled = enabled && !unavailable && !state.isPending,
                primary = !installed,
                modifier = Modifier
                    .width(80.dp)
                    .height(NextAiDimens.InlineButtonHeight),
            )
        }
        if (installing != null) Spacer(modifier = Modifier.height(8.dp))
        if (installing != null && installing.fraction == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else if (installing != null) {
            LinearProgressIndicator(
                progress = { animatedFraction.value },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // 工具详情（2.0.2）：点行从上往下平滑展开，再点收起；动画放慢不跳动。
        AnimatedVisibility(
            visible = detailExpanded,
            enter = expandVertically(animationSpec = tween(450)) + fadeIn(tween(450)),
            exit = shrinkVertically(animationSpec = tween(450)) + fadeOut(tween(300)),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(
                    text = description,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Text(
                    text = "状态：" + statusText,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

    }
}
