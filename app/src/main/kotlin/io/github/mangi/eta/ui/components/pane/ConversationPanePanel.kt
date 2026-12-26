package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.model.ProjectSummaryUi
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.BookOutline
import top.yukonga.miuix.kmp.icon.glass.ChevronForward
import top.yukonga.miuix.kmp.icon.glass.ClockOutline
import top.yukonga.miuix.kmp.icon.glass.Contacts
import top.yukonga.miuix.kmp.icon.glass.Delete
import top.yukonga.miuix.kmp.icon.glass.Download
import top.yukonga.miuix.kmp.icon.glass.Edit
import top.yukonga.miuix.kmp.icon.glass.GridView
import top.yukonga.miuix.kmp.icon.glass.More
import top.yukonga.miuix.kmp.icon.glass.Pin
import top.yukonga.miuix.kmp.icon.glass.Processor
import top.yukonga.miuix.kmp.icon.glass.Search
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.CharacterAvatar
import io.github.mangi.eta.ui.components.coui.CouiFloatingBallIcon
import io.github.mangi.eta.ui.components.coui.couiCanvasColor
import io.github.mangi.eta.ui.components.coui.CouiIconTile
import io.github.mangi.eta.ui.components.coui.CouiMemoryMapIcon
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.label
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.foundation.border
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets

@Stable
private class PaneBarInsets {
    var top by mutableStateOf(0.dp)
    var bottom by mutableStateOf(0.dp)
}

@Composable
internal fun ConversationPanePanel(
    state: ConversationPaneUiState,
    width: Dp,
    listState: LazyListState,
    isRevealed: Boolean,
    activeModelLabel: String?,
    hasPermissionAttention: Boolean,
    hasUpdateAttention: Boolean = false,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit = {},
    onOpenBrowser: () -> Unit = {},
    onConversationSelected: (String) -> Unit,
    onConversationTogglePin: (ConversationSummaryUi) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onConversationsBatchDelete: (List<String>) -> Unit = {},
    onCreateProject: () -> Unit = {},
    onProjectNewConversation: (String) -> Unit = {},
    onProjectEdit: (String) -> Unit = {},
    onProjectDelete: (String) -> Unit = {},
    onConversationMoveToProject: (ConversationSummaryUi) -> Unit = {},
    onConversationRemoveFromProject: (ConversationSummaryUi) -> Unit = {},
    onConversationsMoveToProject: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenQuickCard: (String) -> Unit = {},
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    onQuickCardDraggingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // state.conversations 已由 AgentAppState 按标题、预览与消息内容过滤。
    val isFlatShell = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val flatPalette = rememberFlatChatPalette()
    val query = state.searchQuery.trim()
    val isSearching = query.isNotBlank()
    val historyConversations = remember(state.conversations, state.projects, isSearching) {
        if (isSearching || state.projects.isEmpty()) {
            state.conversations
        } else {
            // 非搜索模式下，未置顶且归属项目的对话收纳进可折叠「项目」树；置顶对话仍在顶部置顶区。
            state.conversations.filter { it.isPinned || it.projectId == null }
        }
    }
    val conversationsByProjectId = remember(state.conversations) {
        state.conversations.filter { it.projectId != null }.groupBy { it.projectId!! }
    }
    var projectsSectionExpanded by remember { mutableStateOf(true) }
    val expandedProjectIds = remember { mutableStateMapOf<String, Boolean>() }
    val shownAllProjectIds = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(state.activeProjectId) {
        state.activeProjectId?.let { id -> expandedProjectIds[id] = true }
    }
    val groups = remember(historyConversations) { historyConversations.groupForDrawer() }
    // 1.5.5：侧栏底色改设置页画布底色（双外壳），白卡片在画面中更明显。
    val containerColor = couiCanvasColor()
    // 扁平外壳也捕获列表供顶部渐进模糊采样（与设置页 COUI 顶栏同做法）。
    val paneBackdrop = rememberGlassBackdrop(containerColor)
    val barInsets = remember { PaneBarInsets() }
    val keyboard = LocalSoftwareKeyboardController.current
    var selectionMode by remember { mutableStateOf(false) }
    val paneContext = androidx.compose.ui.platform.LocalContext.current
    var quickCardIds by remember { mutableStateOf(PaneQuickCards.loadIds(paneContext)) }
    var showQuickCardEditor by remember { mutableStateOf(false) }
    var quickCardDragging by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    // 删除粒子消散：记录每行在窗口中的位置与侧栏位置，行从列表消失
    // （删除已完成）时在原位置播粒子散开。动画纯视觉，不阻塞删除流程。
    val rowBoundsById = remember { mutableMapOf<String, Rect>() }
    var paneBounds by remember { mutableStateOf(Rect.Zero) }
    var deleteBursts by remember { mutableStateOf(emptyList<ConversationDeleteBurst>()) }
    val deleteHaptic = LocalHapticFeedback.current
    var previousConversationIds by remember { mutableStateOf<Set<String>?>(null) }
    var previousSearchQuery by remember { mutableStateOf(query) }
    LaunchedEffect(state.conversations, query) {
        val currentIds = state.conversations.map { it.id }.toSet()
        val previousIds = previousConversationIds
        // 搜索词变化造成的列表增减不是删除，不播消散；批量删除封顶行数。
        if (previousIds != null && query == previousSearchQuery) {
            val removedIds = (previousIds - currentIds).take(
                ConversationDeleteParticlePolicy.MAX_BURSTS,
            )
            val nowMs = android.os.SystemClock.uptimeMillis()
            val newBursts = removedIds.mapNotNull { id ->
                val row = rowBoundsById[id] ?: return@mapNotNull null
                if (paneBounds == Rect.Zero) return@mapNotNull null
                ConversationDeleteBurst(
                    id = id,
                    bounds = Rect(
                        left = row.left - paneBounds.left,
                        top = row.top - paneBounds.top,
                        right = row.right - paneBounds.left,
                        bottom = row.bottom - paneBounds.top,
                    ),
                    startedAtMs = nowMs,
                )
            }
            if (newBursts.isNotEmpty()) {
                // 粒子散开瞬间轻震一次（批量删除也只震一次）。
                // LocalHapticFeedback 走 View.performHapticFeedback 且不带
                // 忽略全局设置标志，遵循系统触感开关。
                deleteHaptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                deleteBursts = (deleteBursts + newBursts)
                    .takeLast(ConversationDeleteParticlePolicy.MAX_BURSTS)
            }
            removedIds.forEach { rowBoundsById.remove(it) }
        }
        previousConversationIds = currentIds
        previousSearchQuery = query
    }
    val selectableIds = remember(state.conversations) {
        state.conversations.filterNot { it.isActiveRun }.map { it.id }
    }
    val selectableAllIds = remember(state.conversations) {
        state.conversations.map { it.id }
    }
    val unpinnedSelectableIds = remember(state.conversations) {
        state.conversations.filter { !it.isPinned && !it.isActiveRun }.map { it.id }
    }
    val effectiveSelectedIds = remember(selectedIds, selectableAllIds) {
        selectedIds.intersect(selectableAllIds.toSet())
    }
    val selectedConversations = remember(state.conversations, effectiveSelectedIds) {
        state.conversations.filter { it.id in effectiveSelectedIds }
    }
    val hasSelectedActiveRun = remember(selectedConversations) {
        selectedConversations.any { it.isActiveRun }
    }
    LaunchedEffect(isRevealed) {
        if (!isRevealed && selectionMode) {
            selectionMode = false
            selectedIds = emptySet()
            showBatchDeleteConfirm = false
        }
    }
    LaunchedEffect(state.conversations) {
        if (selectionMode && state.conversations.isEmpty()) {
            selectionMode = false
            selectedIds = emptySet()
            showBatchDeleteConfirm = false
        }
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) keyboard?.hide()
    }
    val bodyCaptureModifier = if (isRevealed && paneBackdrop != null) {
        Modifier.captureGlassBackdrop(paneBackdrop)
    } else {
        Modifier
    }
    val listScrollModifier = Modifier
        .scrollEndHaptic()
        .overScrollVertical()
    val flingBehavior = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior()

    Box(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .background(containerColor)
            .onGloballyPositioned { paneBounds = it.boundsInWindow() },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 测量顶栏与底栏真实高度（含安全区与 IME），同步给滚动画布的 contentPadding，
            // 使列表自然穿梭于顶底浮层之下并分别被各自 backdrop 采样，同时避免 Subcompose 重组开销。
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(containerColor)
                            .then(bodyCaptureModifier),
                    ) {
                        LazyColumn(
                            state = listState,
                            // 1.5.5：长按拖卡片时锁列表滚动，侧栏不跟着移动。
                            userScrollEnabled = !quickCardDragging,
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                                )
                                .then(listScrollModifier),
                            contentPadding = PaddingValues(
                                top = barInsets.top + 10.dp,
                                bottom = barInsets.bottom + 10.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(ConversationPanelMetrics.RowGap),
                            flingBehavior = flingBehavior,
                            overscrollEffect = null,
                        ) {
                            if (!isSearching) {
                                item(key = "pane_workbench") {
                                    // 1.5.3：扁平/玻璃双外壳共用同一三列九宫格常用工具
                                    // （不分外壳分支，避免一处改一处漏，E-014 教训）
                                    PaneWorkbenchSection(
                                        onOpenModelProviders = onOpenModelProviders,
                                        onOpenCharacters = onOpenCharacters,
                                        onOpenTools = onOpenTools,
                                        onOpenSkills = onOpenSkills,
                                        onOpenScheduledTasks = onOpenScheduledTasks,
                                        quickCardIds = quickCardIds,
                                        onOpenQuickCard = onOpenQuickCard,
                                        onCustomizeQuickCards = { showQuickCardEditor = true },
                                        onDraggingChange = { dragging ->
                                            quickCardDragging = dragging
                                            onQuickCardDraggingChange(dragging)
                                        },
                                        onReorderQuickCards = { ids ->
                                            quickCardIds = ids
                                            PaneQuickCards.saveIds(paneContext, ids)
                                        },
                                    )
                                }
                            }

                            if (!isSearching) {
                                item(key = "pane_projects_header") {
                                    PaneProjectsSectionHeader(
                                        expanded = projectsSectionExpanded,
                                        isFlatShell = isFlatShell,
                                        onToggleExpand = { projectsSectionExpanded = !projectsSectionExpanded },
                                        onCreateProject = onCreateProject,
                                    )
                                }
                                if (projectsSectionExpanded) {
                                    if (state.projects.isEmpty()) {
                                        item(key = "pane_create_project_empty") {
                                            PaneCreateProjectEmptyRow(
                                                isFlatShell = isFlatShell,
                                                onClick = onCreateProject,
                                            )
                                        }
                                    } else {
                                        state.projects.forEach { project ->
                                            val projectChats = conversationsByProjectId[project.id].orEmpty()
                                            val isProjectExpanded = expandedProjectIds[project.id]
                                                ?: (project.id == state.activeProjectId)
                                            val showAll = shownAllProjectIds[project.id] == true
                                            val visibleChats = if (showAll) {
                                                projectChats
                                            } else {
                                                projectChats.take(PROJECT_COLLAPSED_PREVIEW_LIMIT)
                                            }
                                            val hiddenCount = (projectChats.size - visibleChats.size).coerceAtLeast(0)

                                            item(key = "project-folder-${project.id}") {
                                                PaneProjectFolderRow(
                                                    project = project,
                                                    expanded = isProjectExpanded,
                                                    active = project.id == state.activeProjectId,
                                                    isFlatShell = isFlatShell,
                                                    backdrop = paneBackdrop,
                                                    onToggleExpand = {
                                                        expandedProjectIds[project.id] = !isProjectExpanded
                                                    },
                                                    onNewConversation = {
                                                        expandedProjectIds[project.id] = true
                                                        onProjectNewConversation(project.id)
                                                    },
                                                    onEditProject = { onProjectEdit(project.id) },
                                                    onDeleteProject = { onProjectDelete(project.id) },
                                                )
                                            }
                                            if (isProjectExpanded) {
                                                if (projectChats.isEmpty()) {
                                                    item(key = "project-empty-${project.id}") {
                                                        PaneProjectEmptyChatsHint(
                                                            isFlatShell = isFlatShell,
                                                            onClick = { onProjectNewConversation(project.id) },
                                                        )
                                                    }
                                                } else {
                                                    itemsIndexed(
                                                        items = visibleChats,
                                                        key = { _, conversation -> "proj-${project.id}-${conversation.id}" },
                                                    ) { index, conversation ->
                                                        Column(
                                                            modifier = Modifier.animateItem(
                                                                fadeInSpec = null,
                                                                placementSpec = tween(450),
                                                                fadeOutSpec = null,
                                                            ),
                                                        ) {
                                                        ConversationSwipeRow(
                                                            enabled = !selectionMode,
                                                            onSwipeRight = { onConversationTogglePin(conversation) },
                                                            onSwipeLeft = { if (!conversation.isPinned) onConversationDelete(conversation) },
                                                            modifier = Modifier
                                                                .onGloballyPositioned {
                                                                    rowBoundsById[conversation.id] =
                                                                        it.boundsInWindow()
                                                                },
                                                        ) {
                                                        ConversationHistoryRow(
                                                            conversation = conversation,
                                                            selected = conversation.id == state.selectedConversationId,
                                                            backdrop = paneBackdrop,
                                                            isFlatShell = isFlatShell,
                                                            childIndent = 16.dp,
                                                            selectionMode = selectionMode,
                                                            checked = conversation.id in effectiveSelectedIds,
                                                            onClick = {
                                                                if (selectionMode) {
                                                                    selectedIds = if (conversation.id in effectiveSelectedIds) {
                                                                        effectiveSelectedIds - conversation.id
                                                                    } else {
                                                                        effectiveSelectedIds + conversation.id
                                                                    }
                                                                } else {
                                                                    onConversationSelected(conversation.id)
                                                                }
                                                            },
                                                            onEnterSelectionMode = {
                                                                selectionMode = true
                                                                selectedIds = setOf(conversation.id)
                                                            },
                                                            onTogglePin = { onConversationTogglePin(conversation) },
                                                            onRename = { onConversationRename(conversation) },
                                                            onMoveToProject = { onConversationMoveToProject(conversation) },
                                                            onRemoveFromProject = { onConversationRemoveFromProject(conversation) },
                                                            onExport = { onConversationExport(conversation) },
                                                            onDelete = { onConversationDelete(conversation) },
                                                        )
                                                        }
                                                        if (index < visibleChats.lastIndex) {
                                                            ConversationRowDivider(
                                                                isFlatShell = isFlatShell,
                                                                childIndent = 16.dp,
                                                                // 方框选中行上下不显示分隔线，其余照常。
                                                                visible = !conversation.hasSelectionBox(
                                                                    state.selectedConversationId,
                                                                    isFlatShell,
                                                                    selectionMode,
                                                                ) && !visibleChats[index + 1].hasSelectionBox(
                                                                    state.selectedConversationId,
                                                                    isFlatShell,
                                                                    selectionMode,
                                                                ),
                                                            )
                                                        }
                                                        }
                                                    }
                                                    if (hiddenCount > 0 || (showAll && projectChats.size > PROJECT_COLLAPSED_PREVIEW_LIMIT)) {
                                                        item(key = "project-toggle-more-${project.id}") {
                                                            PaneProjectShowMoreRow(
                                                                hiddenCount = hiddenCount,
                                                                showingAll = showAll,
                                                                isFlatShell = isFlatShell,
                                                                onClick = {
                                                                    shownAllProjectIds[project.id] = !showAll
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

                            if (historyConversations.isEmpty()) {
                                if (isSearching || state.projects.isEmpty()) {
                                    item(key = "pane_empty_conversations") {
                                        EmptyConversations(
                                            isSearching = isSearching,
                                            isFlatShell = isFlatShell,
                                        )
                                    }
                                }
                            } else {
                                groups.forEachIndexed { groupIndex, group ->
                                    item(key = "section-${group.section}") {
                                        ConversationSectionHeader(
                                            group = group,
                                            isFirstSection = groupIndex == 0,
                                            hasWorkbenchAbove = !isSearching,
                                            isFlatShell = isFlatShell,
                                        )
                                    }
                                    itemsIndexed(
                                        items = group.items,
                                        key = { _, conversation -> conversation.id },
                                    ) { index, conversation ->
                                        Column(
                                            modifier = Modifier.animateItem(
                                                fadeInSpec = null,
                                                placementSpec = tween(450),
                                                fadeOutSpec = null,
                                            ),
                                        ) {
                                        ConversationSwipeRow(
                                            enabled = !selectionMode,
                                            onSwipeRight = { onConversationTogglePin(conversation) },
                                            onSwipeLeft = { if (!conversation.isPinned) onConversationDelete(conversation) },
                                            modifier = Modifier
                                                .onGloballyPositioned {
                                                    rowBoundsById[conversation.id] =
                                                        it.boundsInWindow()
                                                },
                                        ) {
                                        ConversationHistoryRow(
                                            conversation = conversation,
                                            selected = conversation.id == state.selectedConversationId,
                                            backdrop = paneBackdrop,
                                            isFlatShell = isFlatShell,
                                            showProjectSubtitle = isSearching,
                                            selectionMode = selectionMode,
                                            checked = conversation.id in effectiveSelectedIds,
                                            onClick = {
                                                if (selectionMode) {
                                                    selectedIds = if (conversation.id in effectiveSelectedIds) {
                                                        effectiveSelectedIds - conversation.id
                                                    } else {
                                                        effectiveSelectedIds + conversation.id
                                                    }
                                                } else {
                                                    onConversationSelected(conversation.id)
                                                }
                                            },
                                            onEnterSelectionMode = {
                                                selectionMode = true
                                                selectedIds = setOf(conversation.id)
                                            },
                                            onTogglePin = { onConversationTogglePin(conversation) },
                                            onRename = { onConversationRename(conversation) },
                                            onMoveToProject = { onConversationMoveToProject(conversation) },
                                            onRemoveFromProject = { onConversationRemoveFromProject(conversation) },
                                            onExport = { onConversationExport(conversation) },
                                            onDelete = { onConversationDelete(conversation) },
                                        )
                                        }
                                        if (index < group.items.lastIndex) {
                                            ConversationRowDivider(
                                                isFlatShell = isFlatShell,
                                                // 方框选中行上下不显示分隔线，其余照常。
                                                visible = !conversation.hasSelectionBox(
                                                    state.selectedConversationId,
                                                    isFlatShell,
                                                    selectionMode,
                                                ) && !group.items[index + 1].hasSelectionBox(
                                                    state.selectedConversationId,
                                                    isFlatShell,
                                                    selectionMode,
                                                ),
                                            )
                                        }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (isFlatShell) {
                        FlatPaneHeader(
                            onCustomizeQuickCards = { showQuickCardEditor = true },
                            selectionMode = selectionMode,
                            onNewConversation = onNewConversation,
                            onOpenTerminal = onOpenTerminal,
                            onOpenBrowser = onOpenBrowser,
                            selectedCount = effectiveSelectedIds.size,
                            allSelected = selectableAllIds.isNotEmpty() && effectiveSelectedIds.size == selectableAllIds.size,
                            hasUnpinnedSelectable = unpinnedSelectableIds.isNotEmpty(),
                            onToggleSelectAll = {
                                selectedIds = if (effectiveSelectedIds.size == selectableAllIds.size) {
                                    emptySet()
                                } else {
                                    selectableAllIds.toSet()
                                }
                            },
                            onSelectUnpinned = {
                                selectedIds = unpinnedSelectableIds.toSet()
                            },
                            onExitSelectionMode = {
                                selectionMode = false
                                selectedIds = emptySet()
                            },
                            containerColor = containerColor,
                            backdrop = paneBackdrop,
                        )
                        FlatPaneBottomBar(
                            query = state.searchQuery,
                            onSearchChange = onSearchChange,
                            hasPermissionAttention = hasPermissionAttention,
                            hasUpdateAttention = hasUpdateAttention,
                            onOpenPermissions = onOpenPermissions,
                            onOpenSettings = onOpenSettings,
                            selectionMode = selectionMode,
                            selectedCount = effectiveSelectedIds.size,
                            onRequestBatchMove = {
                                if (selectedConversations.isNotEmpty()) {
                                    onConversationsMoveToProject(selectedConversations) {
                                        selectionMode = false
                                        selectedIds = emptySet()
                                    }
                                }
                            },
                            onRequestBatchDelete = {
                                if (effectiveSelectedIds.isNotEmpty()) {
                                    showBatchDeleteConfirm = true
                                }
                            },
                            modifier = Modifier.background(containerColor.copy(alpha = 0.96f)),
                        )
                    } else {
                        ConversationPaneTopBar(
                            containerColor = containerColor,
                            backdrop = paneBackdrop,
                            onNewConversation = onNewConversation,
                            onOpenTerminal = onOpenTerminal,
                            onOpenBrowser = onOpenBrowser,
                            onCustomizeQuickCards = { showQuickCardEditor = true },
                        )
                        ConversationPaneBottomDock(
                            query = state.searchQuery,
                            isRevealed = isRevealed,
                            hasPermissionAttention = hasPermissionAttention,
                            hasUpdateAttention = hasUpdateAttention,
                            containerColor = containerColor,
                            backdrop = paneBackdrop,
                            onSearchChange = onSearchChange,
                            onOpenPermissions = onOpenPermissions,
                            onOpenSettings = onOpenSettings,
                        )
                    }
                },
            ) { measurables, constraints ->
                val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
                val topBar = measurables[1].measure(looseConstraints)
                val bottomDock = measurables[2].measure(looseConstraints)
                val topDp = topBar.height.toDp()
                val bottomDp = bottomDock.height.toDp()
                if (barInsets.top != topDp) barInsets.top = topDp
                if (barInsets.bottom != bottomDp) barInsets.bottom = bottomDp
                val body = measurables[0].measure(constraints)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    body.placeRelative(0, 0)
                    topBar.placeRelative(0, 0)
                    bottomDock.placeRelative(0, constraints.maxHeight - bottomDock.height)
                }
            }

            // 侧栏物理右侧细微收边，保证浅/深/纯黑模式下与右侧聊天舞台始终保持利落边界。
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(0.5.dp)
                    .background(if (isFlatShell) flatPalette.borderSubtle else conversationPaneEdgeBorderColor()),
            )
            // 删除粒子消散覆盖层：行已删除后在原位置散开，触摸穿透。
            ConversationDeleteParticleOverlay(
                bursts = deleteBursts,
                color = androidx.compose.ui.graphics.lerp(
                    MiuixTheme.colorScheme.onSurface,
                    MiuixTheme.colorScheme.error,
                    0.35f,
                ),
                onFinished = { doneIds ->
                    deleteBursts = deleteBursts.filterNot { it.id in doneIds }
                },
            )
            if (showQuickCardEditor) {
                QuickCardEditorDialog(
                    selectedIds = quickCardIds,
                    onDismiss = { showQuickCardEditor = false },
                    onSave = { ids ->
                        quickCardIds = ids
                        PaneQuickCards.saveIds(paneContext, ids)
                        showQuickCardEditor = false
                    },
                )
            }
            GlassDialog(
                show = showBatchDeleteConfirm && effectiveSelectedIds.isNotEmpty(),
                backdrop = currentGlassOverlayBackdrop() ?: paneBackdrop,
                title = stringResource(R.string.conversation_batch_delete_confirm_title),
                summary = if (hasSelectedActiveRun) {
                    "${stringResource(R.string.conversation_batch_delete_confirm_summary, effectiveSelectedIds.size)}\n${stringResource(R.string.conversation_batch_running_protected)}"
                } else {
                    stringResource(R.string.conversation_batch_delete_confirm_summary, effectiveSelectedIds.size)
                },
                onDismissRequest = { showBatchDeleteConfirm = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.conversation_batch_delete_action, effectiveSelectedIds.size),
                    destructive = true,
                    onCancel = { showBatchDeleteConfirm = false },
                    onConfirm = {
                        val targets = selectableIds.filter { it in effectiveSelectedIds }
                        showBatchDeleteConfirm = false
                        selectionMode = false
                        selectedIds = emptySet()
                        onConversationsBatchDelete(targets)
                    },
                )
            }
        }
    }
}

/**
 * 侧栏常用工具（1.5.3 三列九宫格，玻璃/扁平双外壳共用同一实现）：
 * 原固定四项与自定义项统一成一份清单（PaneQuickCards，最多 9 个），
 * 一行 3 个、固定 3 行，区域高度恒定（3×92dp 卡 + 2×10dp 行距），
 * 与改版前三行卡片高度相当，增删工具时下方列表不跳动；
 * 空位留白占位。图标复用设置页 CouiIconTile（无框彩色、同图标同色），
 * 卡片白底、克制阴影 + 发丝边框，按压缩放缓慢平滑。
 */
private object WorkbenchMetrics {
    const val COLUMNS = 3
    const val ROWS = 2
    val CardHeight = 92.dp
    val CardGap = 10.dp
    val CardRadius = 18.dp
}

@Composable
private fun PaneWorkbenchSection(
    onOpenModelProviders: () -> Unit,
    onOpenCharacters: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    quickCardIds: List<String> = emptyList(),
    onOpenQuickCard: (String) -> Unit = {},
    onCustomizeQuickCards: () -> Unit = {},
    onDraggingChange: (Boolean) -> Unit = {},
    onReorderQuickCards: (List<String>) -> Unit = {},
) {
    // 长按拖动排序（1.5.4）：长按震动拾起，拖到目标格实时换位并落盘。
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var sectionWidthPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val gapPx = with(density) { WorkbenchMetrics.CardGap.toPx() }
    val rowPitchPx = with(density) { (WorkbenchMetrics.CardHeight + WorkbenchMetrics.CardGap).toPx() }
    // 原固定四项保留各自专用回调，其余走统一路由；标题沿用原字符串资源。
    // 1.5.4：模型卡不显示模型名称副标题，卡片只留图标+标题，与其它卡同高同齐。
    val dedicatedClicks: Map<String, () -> Unit> = mapOf(
        "models" to onOpenModelProviders,
        "skills" to onOpenSkills,
        "characters" to onOpenCharacters,
        "scheduled" to onOpenScheduledTasks,
        "tools" to onOpenTools,
    )
    val dedicatedTitles: Map<String, String> = mapOf(
        "models" to stringResource(R.string.conversation_dock_models),
        "skills" to stringResource(R.string.route_skills),
        "characters" to stringResource(R.string.conversation_dock_characters),
        "scheduled" to stringResource(R.string.route_scheduled_tasks),
    )
    // 2.2.0：放下先本地落位（乐观顺序），不等落盘回流——此前松手先回原位、
    // 落盘顺序回来再跳新位，卡片消失再出现。回流一致后清本地顺序。
    var localOrderIds by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(quickCardIds) {
        if (localOrderIds != null && quickCardIds.take(PaneQuickCards.MAX_CARDS) == localOrderIds) {
            localOrderIds = null
        }
    }
    val options = (localOrderIds ?: quickCardIds)
        .mapNotNull { PaneQuickCards.option(it) }
        .take(PaneQuickCards.MAX_CARDS)
    // 拖动让位预览：目标格卡片弹簧滑向拖拽卡原位，松手才真正换位落盘。
    val draggingIndex = options.indexOfFirst { it.id == draggingId }
    val dragTargetIndex = if (draggingIndex >= 0 && sectionWidthPx > 0) {
        val colPitchPx = (sectionWidthPx - gapPx * 2) / 3f + gapPx
        val targetCol = (draggingIndex % WorkbenchMetrics.COLUMNS +
            kotlin.math.round(dragOffset.x / colPitchPx).toInt())
            .coerceIn(0, WorkbenchMetrics.COLUMNS - 1)
        val targetRow = (draggingIndex / WorkbenchMetrics.COLUMNS +
            kotlin.math.round(dragOffset.y / rowPitchPx).toInt())
            .coerceIn(0, WorkbenchMetrics.ROWS - 1)
        (targetRow * WorkbenchMetrics.COLUMNS + targetCol).coerceAtMost(options.lastIndex)
    } else {
        -1
    }
    fun yieldOffsetFor(index: Int): Offset {
        if (draggingIndex < 0 || dragTargetIndex < 0 || index != dragTargetIndex ||
            index == draggingIndex || sectionWidthPx <= 0
        ) {
            return Offset.Zero
        }
        val colPitchPx = (sectionWidthPx - gapPx * 2) / 3f + gapPx
        return Offset(
            x = (draggingIndex % WorkbenchMetrics.COLUMNS -
                index % WorkbenchMetrics.COLUMNS) * colPitchPx,
            y = (draggingIndex / WorkbenchMetrics.COLUMNS -
                index / WorkbenchMetrics.COLUMNS) * rowPitchPx,
        )
    }
    // 2.2.1：六卡拍平在同一父级下按格位 offset，不再一行一个 Row 父级。
    // 此前上下调换时两卡跨 Row，key(id) 保不住组合状态、被销毁重建，
    // 入场动画（alpha 0 + 错落延迟）重播，松手两图标消失一瞬；同行调换
    // 不跨父级所以没事。拍平后换位只是同父级内 key 移位，状态/动画全
    // 保留，配合乐观落位与 snap 偏移，松手直接落位、无消失间隔。
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            // 拖拽中整区抬层，手上卡片浮于下层内容之上（1.7.6）。
            .zIndex(if (draggingId != null) 10f else 0f)
            .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding)
            .onSizeChanged { sectionWidthPx = it.width }
            .height(
                WorkbenchMetrics.CardHeight * WorkbenchMetrics.ROWS +
                    WorkbenchMetrics.CardGap * (WorkbenchMetrics.ROWS - 1),
            ),
    ) {
        // 1.5.3：用户定版删「常用工具」标题字，不显示
        // 固定 2 行高：不足 6 个时空位留白，区域高度不随数量变化。
        val cardWidth = (maxWidth -
            WorkbenchMetrics.CardGap * (WorkbenchMetrics.COLUMNS - 1)) /
            WorkbenchMetrics.COLUMNS
        fun slotModifier(index: Int): Modifier = Modifier
            .offset(
                x = (cardWidth + WorkbenchMetrics.CardGap) *
                    (index % WorkbenchMetrics.COLUMNS),
                y = (WorkbenchMetrics.CardHeight + WorkbenchMetrics.CardGap) *
                    (index / WorkbenchMetrics.COLUMNS),
            )
            .width(cardWidth)
        if (options.isEmpty()) {
            WorkbenchAddCard(
                onClick = onCustomizeQuickCards,
                modifier = slotModifier(0),
            )
        }
        options.forEachIndexed { index, option ->
            androidx.compose.runtime.key(option.id) {
                WorkbenchCard(
                    index = index,
                    yieldOffset = yieldOffsetFor(index),
                    option = option,
                    title = dedicatedTitles[option.id] ?: option.title,
                    onClick = dedicatedClicks[option.id]
                        ?: { onOpenQuickCard(option.id) },
                    dragging = draggingId == option.id,
                    dragOffset = if (draggingId == option.id) dragOffset else Offset.Zero,
                    onDragStart = {
                        draggingId = option.id
                        dragOffset = Offset.Zero
                        onDraggingChange(true)
                    },
                    // 1.5.6 跟手拖动：拖动中不换位，卡片偏移=手指总位移，
                    // 严格跟手；松手才按落点换位落盘。此前拖动中实时换位
                    // 并扣格距，卡片跳格、没放手就移动，不跟手。
                    onDrag = { delta -> dragOffset += delta },
                    onDragEnd = {
                        val current = options.indexOfFirst { it.id == option.id }
                        if (current >= 0 && sectionWidthPx > 0) {
                            val colPitchPx = (sectionWidthPx - gapPx * 2) / 3f + gapPx
                            val startCol = current % WorkbenchMetrics.COLUMNS
                            val startRow = current / WorkbenchMetrics.COLUMNS
                            val targetCol = (startCol + kotlin.math.round(dragOffset.x / colPitchPx).toInt())
                                .coerceIn(0, WorkbenchMetrics.COLUMNS - 1)
                            val targetRow = (startRow + kotlin.math.round(dragOffset.y / rowPitchPx).toInt())
                                .coerceIn(0, WorkbenchMetrics.ROWS - 1)
                            val target = (targetRow * WorkbenchMetrics.COLUMNS + targetCol)
                                .coerceAtMost(options.lastIndex)
                            if (target != current) {
                                // 只与目标图标调换，其他图标不动（1.7.5）。
                                val ids = options.map { it.id }.toMutableList()
                                val tmp = ids[current]; ids[current] = ids[target]; ids[target] = tmp
                                localOrderIds = ids
                                onReorderQuickCards(ids)
                            }
                        }
                        draggingId = null
                        dragOffset = Offset.Zero
                        onDraggingChange(false)
                    },
                    modifier = slotModifier(index),
                )
            }
        }
    }
}

/**
 * 常用工具图标：与设置页同一定义——定制图标渲染共享组件，其余走同一
 * CouiIconTile 参数（32dp 占位、26dp 图案、共享色板/显式色）。卡片与
 * 编辑弹窗共用，保证两处逐项一致。
 */
@Composable
private fun PaneQuickCardIcon(option: PaneQuickCardOption) {
    when (option.customIcon) {
        PaneQuickCustomIcon.MemoryMap -> CouiMemoryMapIcon(endPadding = 0.dp)
        PaneQuickCustomIcon.FloatingBall -> CouiFloatingBallIcon(endPadding = 0.dp)
        null -> CouiIconTile(icon = option.icon, color = option.color, endPadding = 0.dp)
    }
}

@Composable
private fun WorkbenchCard(
    index: Int = 0,
    yieldOffset: Offset = Offset.Zero,
    option: PaneQuickCardOption,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dragging: Boolean = false,
    dragOffset: Offset = Offset.Zero,
    onDragStart: () -> Unit = {},
    onDrag: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    val shape = RoundedCornerShape(WorkbenchMetrics.CardRadius)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    // 入场错落滑入（2.1.7 物理弹簧）：打开侧栏六卡依次滑入带弹性回弹。
    var entered by remember(option.id) { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(index * MotionTokens.CardStaggerMillis)
        entered = true
    }
    val entranceProgress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = MotionTokens.cardEntrance(),
        label = "workbench_card_entrance",
    )
    // 按压物理弹簧：轻微缩小下沉，松手弹性弹回；拖动浮起放大。
    val scale by animateFloatAsState(
        targetValue = when {
            dragging -> 1.06f
            pressed -> 0.96f
            else -> 1f
        },
        animationSpec = if (pressed && !dragging) {
            MotionTokens.cardPress()
        } else {
            MotionTokens.cardRelease()
        },
        label = "workbench_card_press",
    )
    val pressSinkPx = with(LocalDensity.current) { 2.dp.toPx() }
    // 阴影强度动画只调 balanceCapsuleDropShadow 的 elevationDp（同组件同参数，
    // 6 = GlassShadows.Regular 原样；拖起不另加图层投影，避免边角）。
    val cardShadowElevation by animateFloatAsState(
        targetValue = when {
            dragging -> 6f
            pressed -> 2f
            else -> 6f
        },
        animationSpec = MotionTokens.standard(),
        label = "workbench_card_shadow",
    )
    val animatedOffset by androidx.compose.animation.core.animateOffsetAsState(
        targetValue = dragOffset + yieldOffset,
        animationSpec = when {
            dragging -> androidx.compose.animation.core.snap()
            yieldOffset != Offset.Zero -> MotionTokens.cardYield()
            // 2.1.9：放下直接落位，不重播落位/入场动画（防闪现重跑）。
            else -> androidx.compose.animation.core.snap()
        },
        label = "workbench_card_offset",
    )
    Column(
        modifier = modifier
            .height(WorkbenchMetrics.CardHeight)
            .zIndex(if (dragging) 10f else 0f)
            .graphicsLayer {
                outsets = balanceCapsuleShadowOutsets()
                val entranceScale = 0.92f + 0.08f * entranceProgress
                scaleX = scale * entranceScale; scaleY = scale * entranceScale
                alpha = entranceProgress.coerceIn(0f, 1f)
                translationX = animatedOffset.x
                translationY = animatedOffset.y +
                    (1f - entranceProgress) * 36f +
                    if (pressed && !dragging) pressSinkPx else 0f
            }
            // 阴影统一（2.1.8 定版）：余额胶囊同款 balanceCapsuleDropShadow 同参数原样，
            // graphicsLayer outsets 外扩防拖动/缩放时阴影被图层裁出边角。
            .balanceCapsuleDropShadow(
                cornerRadius = WorkbenchMetrics.CardRadius,
                elevationDp = cardShadowElevation,
            )
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainer, shape)
            // 1.5.5：去除线框，靠加深阴影分层。
            .pointerInput(option.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDragStart()
                    },
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragEnd,
                ) { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount)
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PaneQuickCardIcon(option)
        Spacer(Modifier.height(6.dp))
        Text(
            text = title,
            style = MiuixTheme.textStyles.body2.copy(
                fontSize = 13.sp,
                lineHeight = 16.sp,
            ),
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            // 长标题（如 Token 使用明细 / Linux 工具环境）两行完整显示，不裁字。
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Visible,
        )
    }
}

/** 工具删光时的占位卡：点按打开编辑页重新添加。 */
@Composable
private fun WorkbenchAddCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(WorkbenchMetrics.CardRadius)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = MotionTokens.standard(),
        label = "workbench_add_card_press",
    )
    val shadowElevation by animateFloatAsState(
        targetValue = if (pressed) 2f else 6f,
        animationSpec = MotionTokens.standard(),
        label = "workbench_add_card_shadow",
    )
    Column(
        modifier = modifier
            .height(WorkbenchMetrics.CardHeight)
            .graphicsLayer {
                outsets = balanceCapsuleShadowOutsets()
                scaleX = scale; scaleY = scale
            }
            // 阴影统一（2.1.8 定版）：余额胶囊同款 balanceCapsuleDropShadow 同参数原样，
            // graphicsLayer outsets 外扩防拖动/缩放时阴影被图层裁出边角。
            .balanceCapsuleDropShadow(
                cornerRadius = WorkbenchMetrics.CardRadius,
                elevationDp = shadowElevation,
            )
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainer, shape)
            // 1.5.5：去除线框，靠加深阴影分层。
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "添加常用工具",
            style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp, lineHeight = 16.sp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/** 自定义常用工具编辑：从设置页选项中勾选添加/移除，一行 3 个、最多 9 个；
 *  已在常用工具中的显示「已添加」标识，不可重复添加，点按移除。 */
@Composable
private fun QuickCardEditorDialog(
    selectedIds: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var draft by remember(selectedIds) { mutableStateOf(selectedIds) }
    // 1.5.8：只改一个图标时新图标顶替被删位置，其他顺序不变（不再追加到末尾挤动其余）。
    var lastRemovedIndex by remember(selectedIds) { mutableStateOf<Int?>(null) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                .balanceCapsuleDropShadow(cornerRadius = 24.dp, elevationDp = 6f)
                .clip(RoundedCornerShape(24.dp))
                .background(MiuixTheme.colorScheme.surface)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "自定义常用工具",
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            // 1.5.6：顶部小字说明删掉（用户定版），只留标题+列表。
            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(PaneQuickCards.options, key = { it.id }) { option ->
                    // 已在常用工具清单中（含原固定四项）即「已添加」，不可重复添加。
                    val selected = option.id in draft
                    val full = !selected && draft.size >= PaneQuickCards.MAX_CARDS
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (selected) {
                                    Modifier.background(
                                        MiuixTheme.colorScheme.primary.copy(alpha = 0.10f),
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(role = Role.Checkbox, enabled = !full) {
                                draft = when {
                                    selected -> {
                                        lastRemovedIndex = draft.indexOf(option.id)
                                        draft - option.id
                                    }
                                    draft.size >= PaneQuickCards.MAX_CARDS -> draft
                                    else -> {
                                        val at = lastRemovedIndex
                                        lastRemovedIndex = null
                                        if (at != null) {
                                            draft.toMutableList().apply {
                                                add(at.coerceIn(0, size), option.id)
                                            }
                                        } else {
                                            draft + option.id
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 与侧栏卡片、设置页同款图标（同一定制/共享定义）。
                        PaneQuickCardIcon(option)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = option.title,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                        )
                        if (selected) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MiuixTheme.colorScheme.primary)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = MiuixTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = "已添加",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onPrimary,
                                    maxLines = 1,
                                )
                            }
                        } else {
                            Text(
                                text = if (full) "已满" else "添加",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    .copy(alpha = if (full) 0.45f else 1f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant)
                        .clickable(role = Role.Button, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "取消", color = MiuixTheme.colorScheme.onSurface)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.primary)
                        .clickable(role = Role.Button) { onSave(draft) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "保存", color = MiuixTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

@Composable
private fun ConversationSectionHeader(
    group: ConversationDrawerGroup,
    isFirstSection: Boolean,
    hasWorkbenchAbove: Boolean,
    isFlatShell: Boolean = false,
) {
    val label = group.localizedLabel()
    val flatPalette = rememberFlatChatPalette()
    val topPadding = when {
        isFirstSection && hasWorkbenchAbove -> if (isFlatShell) 18.dp else ConversationPanelMetrics.FirstSectionTopPadding
        isFirstSection -> 8.dp
        else -> ConversationPanelMetrics.SectionTopPadding
    }
    val horizontalInset = if (isFlatShell) {
        20.dp
    } else {
        ConversationPanelMetrics.PaneHorizontalPadding +
            ConversationPanelMetrics.RowHorizontalPadding
    }

    Text(
        text = label,
        style = MiuixTheme.textStyles.footnote1,
        fontWeight = FontWeight.Medium,
        color = if (isFlatShell) flatPalette.textSecondary else MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalInset,
                top = topPadding,
                end = horizontalInset,
                bottom = ConversationPanelMetrics.SectionBottomPadding,
            )
            .semantics { heading() },
    )
}

/**
 * 该行当前是否显示选中方框，须与行内描边条件一致：
 * 扁平外壳见 FlatConversationRow（非批量选择、非置顶的当前会话才描边）；
 * 玻璃外壳见 ConversationHistoryRow 的 rowModifier（置顶蓝底时不描边，批量选择时置顶蓝底取消、描边恢复）。
 */
private fun ConversationSummaryUi.hasSelectionBox(
    selectedConversationId: String?,
    isFlatShell: Boolean,
    selectionMode: Boolean,
): Boolean {
    if (id != selectedConversationId) return false
    return if (isFlatShell) {
        !selectionMode && !isPinned
    } else {
        !isPinned || selectionMode
    }
}

/**
 * 对话行之间的浅灰细分隔线（参照系统列表样式）：0.5dp，左右留边距与行内文字对齐，
 * 上方留一个 RowGap 与列表行距对称；颜色随外壳取边框/分隔色，深色模式自动适配。
 * [visible] 为 false 时（相邻行有方框选中）只留等高空白，行距不变、画面不跳动。
 */
@Composable
private fun ConversationRowDivider(
    isFlatShell: Boolean,
    childIndent: Dp = 0.dp,
    visible: Boolean = true,
) {
    if (!visible) {
        Spacer(Modifier.height(ConversationPanelMetrics.RowGap + 0.5.dp))
        return
    }
    val flatPalette = rememberFlatChatPalette()
    val horizontalInset = if (isFlatShell) {
        // 扁平行外层 10dp + 内层 10dp，与标题文字左缘对齐。
        20.dp
    } else {
        ConversationPanelMetrics.PaneHorizontalPadding +
            ConversationPanelMetrics.RowHorizontalPadding
    }
    HorizontalDivider(
        modifier = Modifier.padding(
            start = horizontalInset + childIndent,
            end = horizontalInset,
            top = ConversationPanelMetrics.RowGap,
        ),
        thickness = 0.5.dp,
        color = if (isFlatShell) {
            flatPalette.borderSubtle
        } else {
            MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.55f)
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationHistoryRow(
    conversation: ConversationSummaryUi,
    selected: Boolean,
    backdrop: Backdrop?,
    isFlatShell: Boolean = false,
    childIndent: Dp = 0.dp,
    showProjectSubtitle: Boolean = false,
    selectionMode: Boolean = false,
    checked: Boolean = false,
    onClick: () -> Unit,
    onEnterSelectionMode: () -> Unit = {},
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onMoveToProject: () -> Unit = {},
    onRemoveFromProject: () -> Unit = {},
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var showActionMenu by remember { mutableStateOf(false) }
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    val hapticFeedback = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    @Suppress("DEPRECATION")
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    val moreAnchor = rememberGlassPopupAnchor()
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f

    // 置顶行用品牌蓝底白字，优先级高于当前会话高亮。
    val pinnedRow = conversation.isPinned && !selectionMode && !isFlatShell
    val rowBackground = when {
        pinnedRow -> Color(0xFF007AFF)
        selected -> colors.tertiaryContainer.copy(alpha = if (isDark) 0.72f else 0.90f)
        else -> Color.Transparent
    }
    val rowModifier = Modifier
        .squircleSurface(
            color = rowBackground,
            cornerRadius = ConversationPanelMetrics.RowCornerRadius,
        )
        .then(
            if (selected && !pinnedRow) {
                Modifier.border(0.7.dp, Color.Black, androidx.compose.foundation.shape.RoundedCornerShape(ConversationPanelMetrics.RowCornerRadius))
            } else {
                Modifier
            },
        )

    val titleColor = if (pinnedRow) Color.White else colors.onSurface
    val summaryColor = if (pinnedRow) Color.White.copy(alpha = 0.82f) else colors.onSurfaceVariantSummary
    val accentColor = if (pinnedRow) Color.White else colors.primary
    val avatarBorderColor = if (isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isFlatShell) {
                    Modifier
                        .padding(start = childIndent)
                        .onGloballyPositioned { rowBounds = it.boundsInWindow() }
                } else {
                    Modifier
                        .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding)
                        .padding(start = childIndent)
                },
            ),
    ) {
        if (isFlatShell) {
            val title = conversation.title.ifBlank { conversation.preview }
            val subtitleParts = buildList {
                if (showProjectSubtitle) {
                    conversation.projectName?.takeIf { it.isNotBlank() }?.let(::add)
                }
                conversation.characterName?.takeIf { it != title }?.let(::add)
                    ?: conversation.timeLabel.takeIf { it.isNotBlank() }?.let(::add)
            }
            val subtitle = subtitleParts.joinToString(" · ").ifBlank { null }
            FlatConversationRow(
                title = title,
                subtitle = subtitle,
                statusText = conversation.runStatus,
                selected = selected,
                isPinned = conversation.isPinned,
                isActiveRun = conversation.isActiveRun,
                selectionMode = selectionMode,
                checked = checked,
                characterAvatar = conversation.characterName?.let { name ->
                    {
                        CharacterAvatar(
                            name = name,
                            avatarPath = conversation.characterAvatarPath,
                            size = 30.dp,
                            shape = CircleShape,
                            borderWidth = 0.5.dp,
                            borderColor = avatarBorderColor,
                        )
                    }
                },
                onClick = onClick,
                onLongClick = {
                    if (!selectionMode) {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        showActionMenu = true
                    }
                },
                onMoreClick = { showActionMenu = true },
                onTogglePin = onTogglePin,
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ConversationPanelMetrics.RowMinHeight)
                    .onGloballyPositioned { rowBounds = it.boundsInWindow() }
                    .then(rowModifier)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            showActionMenu = true
                        },
                    )
                    .padding(
                        start = ConversationPanelMetrics.RowHorizontalPadding,
                        end = if (selected) 8.dp else ConversationPanelMetrics.RowHorizontalPadding,
                        top = ConversationPanelMetrics.RowVerticalPadding,
                        bottom = ConversationPanelMetrics.RowVerticalPadding,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (conversation.characterName != null) {
                    CharacterAvatar(
                        name = conversation.characterName,
                        avatarPath = conversation.characterAvatarPath,
                        size = ConversationPanelMetrics.CharacterAvatarSize,
                        shape = CircleShape,
                        borderWidth = 0.5.dp,
                        borderColor = avatarBorderColor,
                    )
                    Spacer(Modifier.width(ConversationPanelMetrics.CharacterAvatarGap))
                }

                Column(modifier = Modifier.weight(1f)) {
                    val title = conversation.title.ifBlank { conversation.preview }
                    Text(
                        text = title,
                        color = titleColor,
                        style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 标题与角色名相同（如尚未发起首轮对话的角色会话）时不再重复第二行。
                    conversation.characterName?.takeIf { it != title }?.let { name ->
                        Text(
                            text = name,
                            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                            color = summaryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    conversation.runStatus?.let { status ->
                        Text(
                            text = status,
                            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }

                if (conversation.isActiveRun) {
                    Box(
                        modifier = Modifier
                            .padding(start = ConversationPanelMetrics.ActiveDotGap)
                            .size(ConversationPanelMetrics.ActiveDotSize)
                            .clip(CircleShape)
                            .background(accentColor),
                    )
                } else if (conversation.isPinned) {
                    Icon(
                        imageVector = MiuixIcons.Glass.Pin,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .size(16.dp),
                        tint = summaryColor.copy(alpha = 0.72f),
                    )
                }

                if (selected) {
                    val moreLabel = stringResource(R.string.action_more)
                    Box(
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .glassPopupAnchor(
                                anchor = moreAnchor,
                                cornerRadius = 14.dp,
                            )
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = moreLabel,
                            ) {
                                showActionMenu = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Glass.More,
                            contentDescription = moreLabel,
                            modifier = Modifier
                                .size(20.dp)
                                .glassPopupAnchorContent(moreAnchor),
                            tint = summaryColor,
                        )
                    }
                }
            }

            // 将选中指示条放在左内边距留白区，普通与角色会话共用同一套选中反馈语言与左对齐节奏。
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 5.5.dp)
                        .width(2.5.dp)
                        .height(16.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            }
        }

        val pinText = stringResource(
            if (conversation.isPinned) {
                R.string.action_unpin_conversation
            } else {
                R.string.action_pin_conversation
            },
        )
        val renameText = stringResource(R.string.action_rename)
        val moveProjectText = stringResource(R.string.project_move_action)
        val removeProjectText = stringResource(R.string.project_remove_action)
        val exportText = stringResource(R.string.action_export)
        val insertReferenceText = stringResource(R.string.chat_conversation_ref_insert)
        val copyIdText = stringResource(R.string.chat_conversation_ref_copy_id)
        val batchSelectText = stringResource(R.string.conversation_batch_select_action)
        val deleteText = stringResource(R.string.action_delete)
        val overlayBackdrop = currentGlassOverlayBackdrop() ?: backdrop
        val menuContent: @Composable ColumnScope.() -> Unit = {
            GlassPopupItem(
                text = pinText,
                icon = MiuixIcons.Glass.Pin,
                onClick = {
                    showActionMenu = false
                    onTogglePin()
                },
            )
            GlassPopupItem(
                text = renameText,
                icon = MiuixIcons.Glass.Edit,
                onClick = {
                    showActionMenu = false
                    onRename()
                },
            )
            GlassPopupItem(
                text = moveProjectText,
                icon = Icons.Rounded.DriveFileMove,
                onClick = {
                    showActionMenu = false
                    onMoveToProject()
                },
            )
            if (conversation.projectId != null) {
                GlassPopupItem(
                    text = removeProjectText,
                    icon = Icons.Rounded.RemoveCircleOutline,
                    onClick = {
                        showActionMenu = false
                        onRemoveFromProject()
                    },
                )
            }
            GlassPopupItem(
                text = exportText,
                icon = MiuixIcons.Glass.Download,
                onClick = {
                    showActionMenu = false
                    onExport()
                },
            )
            GlassPopupItem(
                text = insertReferenceText,
                icon = Icons.Rounded.FormatQuote,
                onClick = {
                    showActionMenu = false
                    // 只传 id + 当前标题，输入框按 id 解析展示，改名/重名不失效。
                    io.github.mangi.eta.ui.components.chat.ConversationReferenceBus.insert(
                        io.github.mangi.eta.ui.components.chat.ConversationRef(
                            id = conversation.id,
                            title = conversation.title,
                        ),
                    )
                },
            )
            GlassPopupItem(
                text = copyIdText,
                icon = Icons.Rounded.ContentCopy,
                onClick = {
                    showActionMenu = false
                    @Suppress("DEPRECATION")
                    clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(conversation.id))
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.chat_conversation_ref_id_copied),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            if (isFlatShell) {
                GlassPopupItem(
                    text = batchSelectText,
                    icon = Icons.Rounded.Checklist,
                    onClick = {
                        showActionMenu = false
                        onEnterSelectionMode()
                    },
                )
            }
            if (!conversation.isPinned) {
                HorizontalDivider(
                    modifier = Modifier.padding(
                        horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                        vertical = GlassPopupDefaults.DividerPaddingVertical,
                    ),
                    thickness = GlassPopupDefaults.DividerThickness,
                )
                GlassPopupItem(
                    text = deleteText,
                    icon = MiuixIcons.Glass.Delete,
                    contentColor = MiuixTheme.colorScheme.error,
                    onClick = {
                        showActionMenu = false
                        onDelete()
                    },
                )
            }
        }
        TopLayer {
            if (selected && !isFlatShell) {
                GlassTransformPopup(
                    show = showActionMenu,
                    onDismissRequest = { showActionMenu = false },
                    anchor = moreAnchor,
                    backdrop = overlayBackdrop,
                    anchorContent = {
                        Icon(
                            imageVector = MiuixIcons.Glass.More,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = summaryColor,
                        )
                    },
                    content = menuContent,
                )
            } else {
                GlassPopup(
                    show = showActionMenu,
                    onDismissRequest = { showActionMenu = false },
                    anchorBounds = rowBounds,
                    backdrop = overlayBackdrop,
                    content = menuContent,
                )
            }
        }
    }
}

@Composable
private fun EmptyConversations(
    isSearching: Boolean,
    isFlatShell: Boolean = false,
) {
    val flatPalette = rememberFlatChatPalette()
    val primaryTextColor = if (isFlatShell) flatPalette.textSecondary else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val badgeBg = if (isFlatShell) flatPalette.surfaceMuted else conversationPaneCardColor()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ConversationPanelMetrics.PaneHorizontalPadding + 12.dp,
                vertical = ConversationPanelMetrics.EmptyVerticalPadding,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .squircleSurface(color = badgeBg, cornerRadius = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isSearching) MiuixIcons.Glass.Search else ConversationPaneIcons.BrandEta,
                contentDescription = null,
                modifier = Modifier.size(if (isSearching) 24.dp else 20.dp),
                tint = primaryTextColor.copy(alpha = 0.72f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(
                if (isSearching) R.string.conversation_no_results else R.string.conversation_empty,
            ),
            color = primaryTextColor,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        if (!isSearching) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.conversation_empty_hint),
                color = primaryTextColor.copy(alpha = 0.75f),
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                textAlign = TextAlign.Center,
            )
        }
    }
}

private data class ConversationDrawerGroup(
    val section: ConversationDrawerSection,
    val items: List<ConversationSummaryUi>,
)

private sealed interface ConversationDrawerSection {
    data object Pinned : ConversationDrawerSection
    data object Today : ConversationDrawerSection
    data object Yesterday : ConversationDrawerSection
    data class Dated(val label: String) : ConversationDrawerSection
}

@Composable
private fun ConversationDrawerGroup.localizedLabel(): String = when (val value = section) {
    ConversationDrawerSection.Pinned -> stringResource(R.string.conversation_section_pinned)
    ConversationDrawerSection.Today -> stringResource(R.string.conversation_section_today)
    ConversationDrawerSection.Yesterday -> stringResource(R.string.time_yesterday)
    is ConversationDrawerSection.Dated -> value.label
}

private fun List<ConversationSummaryUi>.groupForDrawer(): List<ConversationDrawerGroup> {
    if (isEmpty()) return emptyList()
    val groups = mutableListOf<ConversationDrawerGroup>()
    for (conversation in this) {
        val section = conversation.drawerSection()
        val last = groups.lastOrNull()
        if (last?.section == section) {
            groups[groups.lastIndex] = last.copy(items = last.items + conversation)
        } else {
            groups += ConversationDrawerGroup(section = section, items = listOf(conversation))
        }
    }
    return groups
}

private fun ConversationSummaryUi.drawerSection(): ConversationDrawerSection = when {
    isPinned -> ConversationDrawerSection.Pinned
    isActiveRun || isUpdatedToday(updatedAtMillis) -> ConversationDrawerSection.Today
    isUpdatedYesterday(updatedAtMillis) -> ConversationDrawerSection.Yesterday
    // 分组头只显示自然日（M月d日/跨年日期），不带时分；原用完整 timeLabel
    // 导致每条对话各成一组、分组头与标题下具体时间重复（2.1.3 真机 Bug）。
    else -> ConversationDrawerSection.Dated(
        io.github.mangi.eta.ui.state.ConversationTimeLabels.sectionLabel(updatedAtMillis),
    )
}

private fun isUpdatedYesterday(timestampMillis: Long): Boolean {
    if (timestampMillis <= 0L) return false
    val yesterday = java.util.Calendar.getInstance().apply {
        add(java.util.Calendar.DAY_OF_YEAR, -1)
    }
    val target = java.util.Calendar.getInstance().apply { timeInMillis = timestampMillis }
    return yesterday.get(java.util.Calendar.ERA) == target.get(java.util.Calendar.ERA) &&
        yesterday.get(java.util.Calendar.YEAR) == target.get(java.util.Calendar.YEAR) &&
        yesterday.get(java.util.Calendar.DAY_OF_YEAR) == target.get(java.util.Calendar.DAY_OF_YEAR)
}

private fun isUpdatedToday(timestampMillis: Long): Boolean {
    if (timestampMillis <= 0L) return true
    val now = java.util.Calendar.getInstance()
    val target = java.util.Calendar.getInstance().apply { timeInMillis = timestampMillis }
    return now.get(java.util.Calendar.ERA) == target.get(java.util.Calendar.ERA) &&
        now.get(java.util.Calendar.YEAR) == target.get(java.util.Calendar.YEAR) &&
        now.get(java.util.Calendar.DAY_OF_YEAR) == target.get(java.util.Calendar.DAY_OF_YEAR)
}

private const val PROJECT_COLLAPSED_PREVIEW_LIMIT = 5

@Composable
private fun PaneProjectsSectionHeader(
    expanded: Boolean,
    isFlatShell: Boolean,
    onToggleExpand: () -> Unit,
    onCreateProject: () -> Unit,
) {
    val flatPalette = rememberFlatChatPalette()
    val textColor = if (isFlatShell) flatPalette.textSecondary else MiuixTheme.colorScheme.onBackgroundVariant
    val horizontalInset = if (isFlatShell) {
        20.dp
    } else {
        ConversationPanelMetrics.PaneHorizontalPadding + ConversationPanelMetrics.RowHorizontalPadding
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 460f),
        label = "ProjectsHeaderChevron",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalInset,
                top = if (isFlatShell) 18.dp else ConversationPanelMetrics.FirstSectionTopPadding,
                end = if (isFlatShell) 14.dp else ConversationPanelMetrics.PaneHorizontalPadding + 4.dp,
                bottom = 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onToggleExpand,
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.project_section_title),
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = textColor,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                tint = textColor.copy(alpha = 0.85f),
            )
        }
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onCreateProject),
            contentAlignment = Alignment.Center,
        ) {
            // 恢复原样（1.5.4）：新建项目文件夹+号为灰色小图标，不用 COUI 彩色大图标。
            Icon(
                imageVector = Icons.Rounded.CreateNewFolder,
                contentDescription = stringResource(R.string.project_create),
                modifier = Modifier.size(20.dp),
                tint = textColor,
            )
        }
    }
}

@Composable
private fun PaneCreateProjectEmptyRow(
    isFlatShell: Boolean,
    onClick: () -> Unit,
) {
    val flatPalette = rememberFlatChatPalette()
    val colors = MiuixTheme.colorScheme
    val fg = if (isFlatShell) flatPalette.textSecondary else colors.onSurfaceVariantSummary
    val horizontalInset = if (isFlatShell) 10.dp else ConversationPanelMetrics.PaneHorizontalPadding
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 恢复原样（1.5.4）：灰色文件夹+号；32dp 占位与项目行文件夹图标同宽，标题左缘对齐。
        Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.CreateNewFolder,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = fg,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.project_create),
            style = MiuixTheme.textStyles.body2.copy(fontSize = 14.sp),
            color = fg,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneProjectFolderRow(
    project: ProjectSummaryUi,
    expanded: Boolean,
    active: Boolean,
    isFlatShell: Boolean,
    backdrop: Backdrop?,
    onToggleExpand: () -> Unit,
    onNewConversation: () -> Unit,
    onEditProject: () -> Unit,
    onDeleteProject: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    val hapticFeedback = LocalHapticFeedback.current
    val flatPalette = rememberFlatChatPalette()
    val colors = MiuixTheme.colorScheme
    val titleColor = if (isFlatShell) flatPalette.textPrimary else colors.onSurface
    val subtleColor = if (isFlatShell) flatPalette.textSecondary else colors.onSurfaceVariantSummary
    val rowBg = if (active && isFlatShell) flatPalette.surfaceMuted.copy(alpha = 0.65f) else if (active) colors.tertiaryContainer.copy(alpha = 0.45f) else Color.Transparent
    val rowPaddingH = if (isFlatShell) 10.dp else ConversationPanelMetrics.PaneHorizontalPadding
    val rowShape = RoundedCornerShape(12.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = rowPaddingH)
            .onGloballyPositioned { rowBounds = it.boundsInWindow() },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(rowShape)
                .then(if (rowBg != Color.Transparent) Modifier.background(rowBg, rowShape) else Modifier)
                .combinedClickable(
                    onClick = onToggleExpand,
                    onLongClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        showMenu = true
                    },
                )
                .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // COUI 蓝色文件夹（用户参照定版）
            CouiIconTile(
                icon = Icons.Rounded.Folder,
                color = Color(0xFF2E7CF6),
                endPadding = 0.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = project.name,
                    style = MiuixTheme.textStyles.body1.copy(
                        fontSize = 14.5.sp,
                        fontWeight = if (active || expanded) FontWeight.Medium else FontWeight.Normal,
                    ),
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                project.workingDirLabel?.let { dir ->
                    Text(
                        text = dir,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                        color = subtleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { showMenu = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = stringResource(R.string.action_more),
                    modifier = Modifier.size(20.dp),
                    tint = subtleColor,
                )
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onNewConversation),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.project_new_chat_desc, project.name),
                    modifier = Modifier.size(20.dp),
                    tint = subtleColor,
                )
            }
        }

        val overlayBackdrop = currentGlassOverlayBackdrop() ?: backdrop
        TopLayer {
            GlassPopup(
                show = showMenu,
                onDismissRequest = { showMenu = false },
                anchorBounds = rowBounds,
                backdrop = overlayBackdrop,
            ) {
                GlassPopupItem(
                    text = stringResource(R.string.project_edit),
                    icon = Icons.Rounded.Edit,
                    onClick = {
                        showMenu = false
                        onEditProject()
                    },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(
                        horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                        vertical = GlassPopupDefaults.DividerPaddingVertical,
                    ),
                    thickness = GlassPopupDefaults.DividerThickness,
                )
                GlassPopupItem(
                    text = stringResource(R.string.project_delete),
                    icon = Icons.Rounded.DeleteOutline,
                    contentColor = MiuixTheme.colorScheme.error,
                    onClick = {
                        showMenu = false
                        onDeleteProject()
                    },
                )
            }
        }
    }
}

@Composable
private fun PaneProjectEmptyChatsHint(
    isFlatShell: Boolean,
    onClick: () -> Unit,
) {
    val flatPalette = rememberFlatChatPalette()
    val subtle = if (isFlatShell) flatPalette.textSecondary else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val startInset = if (isFlatShell) 40.dp else ConversationPanelMetrics.PaneHorizontalPadding + 42.dp
    Text(
        text = stringResource(R.string.project_empty_chats),
        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
        color = subtle.copy(alpha = 0.8f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = startInset, end = 16.dp, top = 4.dp, bottom = 6.dp),
    )
}

@Composable
private fun PaneProjectShowMoreRow(
    hiddenCount: Int,
    showingAll: Boolean,
    isFlatShell: Boolean,
    onClick: () -> Unit,
) {
    val flatPalette = rememberFlatChatPalette()
    val subtle = if (isFlatShell) flatPalette.textSecondary else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val startInset = if (isFlatShell) 40.dp else ConversationPanelMetrics.PaneHorizontalPadding + 42.dp
    Text(
        text = stringResource(
            if (showingAll) R.string.project_show_less else R.string.project_show_more,
            hiddenCount,
        ),
        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
        color = subtle,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = startInset, end = 16.dp, top = 4.dp, bottom = 6.dp),
    )
}
