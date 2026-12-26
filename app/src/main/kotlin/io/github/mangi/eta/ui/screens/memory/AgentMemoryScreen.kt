package io.github.mangi.eta.ui.screens.memory

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.coui.CouiSearchCapsule
import io.github.mangi.eta.agent.memory.MemoryEntries
import io.github.mangi.eta.agent.memory.MemoryMapGraph
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.PageScaffold
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.FlatCircleIconButton
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import io.github.mangi.eta.ui.markdown.LazyStaticMarkdown
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.model.AgentMemoryAction
import io.github.mangi.eta.ui.model.AgentMemoryUiState
import java.text.NumberFormat
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Delete
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.SliderPreference
import io.github.mangi.eta.ui.components.coui.SmallTitle
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import io.github.mangi.eta.ui.components.coui.couiNestedScroll
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class MemoryViewMode { Preview, Edit }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentMemoryScreen(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
    conversations: List<MemoryMapGraph.ConversationTopic> = emptyList(),
    onOpenConversation: (String) -> Unit = {},
    /** 设置页「记忆地图」独立入口：直接打开地图，返回退回设置（逐级返回）。 */
    startInMap: Boolean = false,
) {
    var showClearDialog by remember { mutableStateOf(false) }
    var retainedNotice by remember { mutableStateOf(state.notice) }
    if (state.notice != null) retainedNotice = state.notice
    var mode by rememberSaveable {
        mutableStateOf(
            if (!state.isLoading && state.savedContent.isBlank()) MemoryViewMode.Edit else MemoryViewMode.Preview,
        )
    }
    var initialModeResolved by rememberSaveable { mutableStateOf(!state.isLoading) }
    LaunchedEffect(state.isLoading) {
        if (!state.isLoading && !initialModeResolved) {
            initialModeResolved = true
            mode = if (state.savedContent.isBlank()) MemoryViewMode.Edit else MemoryViewMode.Preview
        }
    }
    val currentMode = mode
    var showMap by rememberSaveable { mutableStateOf(startInMap) }
    val memoryMapGraph = remember(state.savedContent, conversations) {
        MemoryMapGraph.build(conversations, MemoryEntries.parse(state.savedContent))
    }
    val imeVisible = WindowInsets.isImeVisible
    val canClear = !state.isLoading && !state.isSaving && state.draft.isNotEmpty()

    // 地图是页内子页：系统返回/顶栏返回先关地图回记忆页，再返回才退页（逐级返回）。
    val mapBackState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = mapBackState,
        // 独立入口时系统返回直接退回设置，不先关地图露出记忆页。
        isBackEnabled = showMap && !startInMap,
        onBackCompleted = { showMap = false },
    )
    PageScaffold(
        title = stringResource(
            if (showMap) R.string.memory_map_title else R.string.ui_memory_b55ff5,
        ),
        onBack = {
            if (showMap && !startInMap) showMap = false
            else onAction(AgentMemoryAction.NavigateBack)
        },
        showBigTitle = !showMap,
        actions = {
            // 删除键与返回键同直径同容器：扁平 COUI 顶栏返回键是 38dp 圆形钮
            // （CouiTopBar），删除键同用 38dp FlatCircleIconButton；玻璃顶栏
            // 返回键 44dp，删除键同用 44dp TopBarActionButton。左右圆圈等大。
            if (LocalChatShellMode.current == ChatShellMode.FlatMinimal) {
                val palette = rememberFlatChatPalette()
                FlatCircleIconButton(
                    onClick = { showClearDialog = true },
                    size = 38.dp,
                    enabled = canClear,
                    contentDescription = stringResource(
                        R.string.ui_clear_all_memory_a43bd3,
                    ),
                    palette = palette,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Glass.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (canClear) {
                            palette.textPrimary
                        } else {
                            MiuixTheme.colorScheme.disabledOnSecondaryVariant
                        },
                    )
                }
            } else {
                TopBarActionButton(
                    icon = MiuixIcons.Glass.Delete,
                    contentDescription = stringResource(
                        R.string.ui_clear_all_memory_a43bd3,
                    ),
                    enabled = canClear,
                    onClick = { showClearDialog = true },
                )
            }
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()
            GlassDialog(
                show = showClearDialog,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.ui_clear_all_memory_a43bd3),
                summary = stringResource(R.string.ui_the_entire_contents_of_memory_md_will_be_deleted_and_83a8ac),
                onDismissRequest = { showClearDialog = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.memory_clear),
                    destructive = true,
                    confirmEnabled = !state.isSaving,
                    onCancel = { showClearDialog = false },
                    onConfirm = {
                        showClearDialog = false
                        onAction(AgentMemoryAction.Clear)
                    },
                )
            }

            val activeNotice = state.notice ?: retainedNotice
            GlassDialog(
                show = state.notice != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.ui_memory_b55ff5),
                summary = activeNotice,
                onDismissRequest = { onAction(AgentMemoryAction.DismissNotice) },
                onDismissFinished = { if (state.notice == null) retainedNotice = null },
            ) {
                GlassDialogButton(
                    onClick = { onAction(AgentMemoryAction.DismissNotice) },
                    role = GlassDialogButtonRole.Normal,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.ui_knew_cb63c6),
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }
        },
    ) { paddingValues, scrollBehavior, sidePadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .horizontalCutoutPadding()
                .padding(top = paddingValues.calculateTopPadding())
                .padding(horizontal = sidePadding)
                .couiNestedScroll(scrollBehavior.nestedScrollConnection)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            if (showMap) {
                MemoryMapCanvas(
                    graph = memoryMapGraph,
                    onOpenConversation = onOpenConversation,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                return@Column
            }
            AnimatedVisibility(
                visible = !imeVisible,
                enter = MotionTokens.ExpandEnter,
                exit = MotionTokens.CollapseExit,
            ) {
                MemorySettingsGroup(
                    state = state,
                    onAction = onAction,
                    onOpenMap = { showMap = true },
                )
            }
            MemoryEntriesCard(state = state, onAction = onAction)
            MemoryDocumentCard(
                state = state,
                mode = currentMode,
                onModeChange = { mode = it },
                onDraftChange = { onAction(AgentMemoryAction.DraftChanged(it)) },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
            )
            MemorySaveBar(
                state = state,
                onDiscard = { onAction(AgentMemoryAction.DraftChanged(state.savedContent)) },
                onSave = { onAction(AgentMemoryAction.Save) },
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MemorySettingsGroup(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
    onOpenMap: () -> Unit,
) {
    Column {
        SmallTitle("记忆设置")
        Card(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
        ) {
        SwitchPreference(
            title = stringResource(R.string.ui_enable_memory_4b69b7),
            summary = stringResource(R.string.ui_after_closing_no_memory_will_be_injected_and_the_mod_db3d23),
            checked = state.enabled,
            enabled = !state.isLoading,
            onCheckedChange = { onAction(AgentMemoryAction.ToggleEnabled(it)) },
        )
        SliderPreference(
            title = stringResource(R.string.ui_core_memory_injection_budget_48b5d5),
            summary = stringResource(R.string.memory_budget_summary, formatNumber(state.injectBudgetChars)),
            value = state.injectBudgetChars.toFloat(),
            valueRange = 300f..2_400f,
            steps = 20,
            valueText = stringResource(R.string.memory_budget_value, formatNumber(state.injectBudgetChars)),
            onValueChange = { onAction(AgentMemoryAction.SetInjectBudget(it.toInt())) },
        )
        ArrowPreference(
            title = stringResource(R.string.memory_map_title),
            summary = stringResource(R.string.memory_map_summary),
            onClick = onOpenMap,
        )
        }
    }
}


@Composable
private fun MemoryEntriesCard(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // 1.5.8：记忆要点可收起，点标题行展开/收起搜索与列表。
    var expanded by rememberSaveable { mutableStateOf(false) } // 1.7.5 默认收起
    val entries = remember(state.savedContent) { MemoryEntries.parse(state.savedContent) }
    val visible = if (query.isBlank()) entries else entries.filter {
        it.text.contains(query, ignoreCase = true) ||
            it.category.contains(query, ignoreCase = true) ||
            it.key.contains(query, ignoreCase = true)
    }
    val colors = MiuixTheme.colorScheme
    Card(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
            ) {
                Text(
                    text = "记忆要点",
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .background(colors.surfaceContainerHigh, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "${entries.size} 条",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "收起记忆要点" else "展开记忆要点",
                    modifier = Modifier.size(20.dp),
                    tint = colors.onSurfaceVariantSummary,
                )
            }
            AnimatedVisibility(visible = expanded) {
            Column {
            Spacer(Modifier.height(10.dp))
            CouiSearchCapsule(
                query = query,
                onQueryChange = { query = it },
                hint = stringResource(R.string.memory_search_hint),
            )
            if (visible.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.memory_no_matching_entries),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                )
            } else {
                Column(
                    modifier = Modifier
                        .heightIn(max = 252.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    visible.forEachIndexed { index, entry ->
                        if (index > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(0.5.dp)
                                    .background(colors.dividerLine),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .background(colors.primary.copy(alpha = 0.10f), CircleShape)
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = entry.category,
                                            style = MiuixTheme.textStyles.footnote2,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.primary,
                                            maxLines = 1,
                                        )
                                    }
                                    if (entry.key.isNotBlank()) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = entry.key,
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = colors.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    text = entry.text,
                                    style = MiuixTheme.textStyles.body2,
                                    color = colors.onSurface,
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clickable(
                                        enabled = !state.isSaving && !state.hasUnsavedChanges,
                                    ) {
                                        onAction(
                                            AgentMemoryAction.DeleteEntry(
                                                entry.category, entry.key, entry.text,
                                            ),
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Glass.Delete,
                                    contentDescription = stringResource(R.string.memory_delete_entry),
                                    modifier = Modifier.size(19.dp),
                                    tint = if (!state.isSaving && !state.hasUnsavedChanges) {
                                        colors.onSurfaceVariantSummary
                                    } else {
                                        colors.disabledOnSecondaryVariant
                                    },
                                )
                            }
                        }
                    }
                }
            }
            }
            }
        }
    }
}

@Composable
private fun MemoryDocumentCard(
    state: AgentMemoryUiState,
    mode: MemoryViewMode,
    onModeChange: (MemoryViewMode) -> Unit,
    onDraftChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val overLimit = state.draftBytes > state.maxBytes
    Card(modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 16.dp,
                    end = 12.dp,
                    top = 12.dp,
                    bottom = 12.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Notes,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = colors.primary,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MEMORY.md",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                Text(
                    text = "${formatBytes(state.draftBytes)} / ${formatBytes(state.maxBytes)}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (overLimit) colors.error else colors.onSurfaceVariantSummary,
                )
            }
            MemoryModeSwitch(mode = mode, enabled = !state.isLoading, onModeChange = onModeChange)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(colors.dividerLine),
        )
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    InfiniteProgressIndicator(size = 24.dp)
                }
                else -> Crossfade(targetState = mode, animationSpec = MotionTokens.standard(), label = "memory_mode") { current ->
                    when (current) {
                        MemoryViewMode.Preview -> MemoryPreview(
                            content = state.draft,
                            onStartEditing = { onModeChange(MemoryViewMode.Edit) },
                        )
                        MemoryViewMode.Edit -> MemoryEditor(
                            value = state.draft,
                            enabled = !state.isSaving,
                            onValueChange = onDraftChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryPreview(content: String, onStartEditing: () -> Unit) {
    if (content.isBlank()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onStartEditing)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.memory_empty_title),
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.ui_core_memory_user_name_long_term_preferences_aa6ff9),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        return
    }
    LazyStaticMarkdown(
        content = content,
        tone = MarkdownTone.Answer,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        overscrollEffect = null,
    )
}

@Composable
private fun MemoryEditor(
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(interactionSource = null, indication = null) { focusRequester.requestFocus() }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (value.isEmpty()) {
            Text(
                text = stringResource(R.string.ui_core_memory_user_name_long_term_preferences_aa6ff9),
                style = MemoryTextStyle(),
                color = colors.onSurfaceVariantSummary,
            )
        }
        BasicTextField(
            state = rememberDraftTextFieldState(value, onValueChange),
            enabled = enabled,
            textStyle = MemoryTextStyle().copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
        )
    }
}

@Composable
private fun MemoryTextStyle() = MiuixTheme.textStyles.body2.copy(lineHeight = 22.sp)

@Composable
private fun MemoryModeSwitch(
    mode: MemoryViewMode,
    enabled: Boolean,
    onModeChange: (MemoryViewMode) -> Unit,
) {
    val backdrop = rememberLayerBackdrop()
    val colors = MiuixTheme.colorScheme
    val previewLabel = stringResource(R.string.memory_mode_preview)
    val editLabel = stringResource(R.string.memory_mode_edit)
    val tabs = remember(previewLabel, editLabel) { listOf(previewLabel, editLabel) }
    GlassSegmentedTabRow(
        tabs = tabs,
        selectedIndex = mode.ordinal,
        onSelect = { index ->
            if (enabled) {
                onModeChange(MemoryViewMode.entries[index])
            }
        },
        backdrop = backdrop,
        modifier = Modifier.width(144.dp),
        surfaceAlpha = 0f,
        shadow = null,
        height = 32.dp,
        trackColor = colors.surfaceContainerHigh,
        indicatorColor = colors.surface,
        selectedContentColor = colors.onSurface,
        contentColor = colors.onSurfaceVariantSummary,
    )
}

@Composable
private fun MemorySaveBar(
    state: AgentMemoryUiState,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    val overLimit = state.draftBytes > state.maxBytes
    AnimatedVisibility(
        visible = !state.isLoading && (state.hasUnsavedChanges || state.isSaving),
        enter = MotionTokens.ExpandEnter,
        exit = MotionTokens.CollapseExit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(
                            if (overLimit) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary,
                            CircleShape,
                        ),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(if (overLimit) R.string.memory_over_limit else R.string.memory_unsaved_changes),
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (overLimit) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                )
            }
            TextButton(
                text = stringResource(R.string.memory_discard),
                enabled = !state.isSaving,
                onClick = onDiscard,
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            )
            TextButton(
                text = stringResource(if (state.isSaving) R.string.memory_saving else R.string.memory_save),
                enabled = state.canSave,
                onClick = onSave,
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

private fun formatBytes(bytes: Int): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> "%.1f KiB".format(bytes / 1_024.0)
    bytes % (1_024 * 1_024) == 0 -> "${bytes / (1_024 * 1_024)} MiB"
    else -> "%.2f MiB".format(bytes / (1_024.0 * 1_024.0))
}

private fun formatNumber(value: Int): String = NumberFormat.getIntegerInstance().format(value)
