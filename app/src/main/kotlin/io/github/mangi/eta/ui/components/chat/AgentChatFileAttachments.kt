package io.github.mangi.eta.ui.components.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.JoinLeft
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.FlatAttachmentMenuItem
import io.github.mangi.eta.ui.components.chat.shell.FlatAttachmentPopup
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Add
import top.yukonga.miuix.kmp.icon.glass.Edit
import top.yukonga.miuix.kmp.icon.glass.File
import top.yukonga.miuix.kmp.icon.glass.FolderOutline
import top.yukonga.miuix.kmp.icon.glass.ImageOutline
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.LocalWindowComponentFrame
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.label
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal val ChatInputPopupMargin = 8.dp
internal val ChatInputActionSize = 40.dp
internal val ChatInputActionIconSize = 24.dp

internal data class InputBarPopupLayout(
    val gap: Dp,
    val maxHeight: Dp,
)

/**
 * 底部输入区弹窗需悬浮在整块输入容器上方，避免回退向上展开时压住按钮与输入栏本身。
 *
 * 与 `TopLayerHost` 注入给 `GlassPopupSurface` 的安全区（`systemBars ∪ displayCutout ∪ ime`）
 * 保持一致：先以相同边界判定实际对齐方向，当轻量菜单高度小于输入栏下方剩余空间而触发向下对齐时，
 * 反推 `gap` 使菜单底边始终停在输入栏上方 [ChatInputPopupMargin]。
 */
internal fun calculateInputBarPopupLayout(
    inputContainerTopPx: Float,
    anchorTopPx: Float,
    anchorBottomPx: Float,
    measuredHeightPx: Float,
    statusBarTopPx: Float,
    windowBottomPx: Float,
    safeMarginPx: Float,
    marginPx: Float,
    density: Float,
    defaultMaxHeightDp: Dp = GlassPopupDefaults.MaxHeight,
): InputBarPopupLayout {
    val maxHeightDp = if (inputContainerTopPx > statusBarTopPx) {
        ((inputContainerTopPx - statusBarTopPx - marginPx - safeMarginPx) / density).dp
    } else {
        defaultMaxHeightDp
    }.coerceIn(96.dp, defaultMaxHeightDp)

    if (inputContainerTopPx <= 0f || anchorBottomPx <= 0f) {
        return InputBarPopupLayout(gap = 0.dp, maxHeight = maxHeightDp)
    }

    val targetBottomPx = inputContainerTopPx - marginPx
    val baseGapPx = (targetBottomPx - anchorBottomPx).coerceAtMost(0f)
    val gapPx = if (measuredHeightPx > 0f && anchorTopPx > 0f) {
        val minTopPx = statusBarTopPx + safeMarginPx
        val shiftedTop = anchorTopPx + baseGapPx
        val below = windowBottomPx - safeMarginPx - shiftedTop
        val above = targetBottomPx - minTopPx
        val willAlignTop = measuredHeightPx <= below || below >= above
        if (willAlignTop) {
            ((targetBottomPx - measuredHeightPx) - anchorTopPx).coerceAtMost(0f)
        } else {
            baseGapPx
        }
    } else {
        baseGapPx
    }
    return InputBarPopupLayout(gap = (gapPx / density).dp, maxHeight = maxHeightDp)
}

@Composable
internal fun rememberInputBarPopupLayout(
    inputContainerTopPx: Float,
    anchorTopPx: Float,
    anchorBottomPx: Float,
    measuredHeightPx: Float,
): InputBarPopupLayout {
    val density = LocalDensity.current
    val existingFrameInsets = LocalWindowComponentFrame.current?.insets
    val baseSafeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    val safeInsets = if (existingFrameInsets != null) {
        baseSafeInsets.union(existingFrameInsets)
    } else {
        baseSafeInsets
    }
    val statusBarTopPx = safeInsets.getTop(density).toFloat()
    val windowBottomPx = LocalWindowInfo.current.containerSize.height - safeInsets.getBottom(density).toFloat()
    return with(density) {
        calculateInputBarPopupLayout(
            inputContainerTopPx = inputContainerTopPx,
            anchorTopPx = anchorTopPx,
            anchorBottomPx = anchorBottomPx,
            measuredHeightPx = measuredHeightPx,
            statusBarTopPx = statusBarTopPx,
            windowBottomPx = windowBottomPx,
            safeMarginPx = GlassPopupDefaults.SafeMargin.toPx(),
            marginPx = ChatInputPopupMargin.toPx(),
            density = this.density,
        )
    }
}

@Composable
internal fun AgentAttachmentPickerButton(
    glassBackdrop: Backdrop?,
    inputContainerTopPx: Float,
    onAttachImage: (String) -> Unit,
    onAttachFiles: (List<String>) -> Unit,
    onAttachFolder: (String) -> Unit,
    onAttachFilePath: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val pickerScope = rememberCoroutineScope()
    // 系统文件选择器（ACTION_OPEN_DOCUMENT，显式 DocumentsUI）返回后立即拷进
    // 缓存保留原名再按路径附加，避免异步导入时授权失效。
    // 根因（1.7.7 真机）：此前用 GetMultipleContents（ACTION_GET_CONTENT），
    // ColorOS 把它解析到自带文件管理器目录浏览，不是系统最近文件列表。
    val attachFromRecentPicker: (List<Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) {
            pickerScope.launch {
                val paths = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri -> copyPickedFileToCache(context, uri) }
                }
                if (paths.isEmpty()) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.capability_import_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                } else {
                    paths.forEach { onAttachFilePath(it) }
                }
            }
        }
    }
    val recentFilePicker = rememberLauncherForActivityResult(
        contract = SystemOpenMultipleDocuments(),
    ) { uris -> attachFromRecentPicker(uris) }
    var showPopup by remember { mutableStateOf(false) }
    var showInstalledApps by remember { mutableStateOf(false) }
    var showPathDialog by remember { mutableStateOf(false) }
    var showPhotoPickerFallbackDialog by remember { mutableStateOf(false) }
    val pathInputState = remember { TextFieldState() }
    var buttonTopPx by remember { mutableFloatStateOf(0f) }
    var buttonBottomPx by remember { mutableFloatStateOf(0f) }
    var measuredPopupHeightPx by remember { mutableFloatStateOf(0f) }
    val popupAnchor = rememberGlassPopupAnchor()
    val documentImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        uris.forEach { uri ->
            persistReadPermission(context, uri)
            onAttachImage(uri.toString())
        }
    }
    LaunchedEffect(Unit) {
        io.github.mangi.eta.ui.state.AgentAttachmentController.photoPickerFallbackEvents.collect {
            showPhotoPickerFallbackDialog = true
        }
    }
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        uris.forEach { uri ->
            persistReadPermission(context, uri)
            onAttachImage(uri.toString())
        }
    }
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            // 先把临时授权升级为可持久读取，避免回调返回后异步导入阶段授权失效导致导入失败。
            uris.forEach { uri ->
                persistReadPermission(context, uri)
            }
            onAttachFiles(uris.map { it.toString() })
        }
    }
    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            persistReadPermission(context, uri, requestWrite = true)
            onAttachFolder(uri.toString())
        }
    }
    // ColorOS 默认的「文件」选择器会返回 MediaDocumentsProvider 的 document:<id> URI，
    // 打开 APK 等非媒体文件时提供方会拒绝读取；优先使用系统文档选择器，返回标准存储文档 URI。
    val systemFilePicker = rememberLauncherForActivityResult(
        contract = SystemOpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                persistReadPermission(context, uri)
            }
            onAttachFiles(uris.map { it.toString() })
        }
    }
    val systemFolderPicker = rememberLauncherForActivityResult(
        contract = SystemOpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            persistReadPermission(context, uri)
            onAttachFolder(uri.toString())
        }
    }

    val options = listOf(
        stringResource(R.string.attachment_image),
        stringResource(R.string.attachment_file),
        "应用",
        stringResource(R.string.attachment_folder),
        stringResource(R.string.attachment_enter_path),
    )
    val onSelectOption: (Int) -> Unit = { index ->
        when (index) {
            0 -> {
                val launched = runCatching {
                    photoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                }.isSuccess
                if (!launched) {
                    runCatching { documentImagePicker.launch(arrayOf("image/*")) }
                }
            }
            1 -> {
                // 加号→文件：直接拉起系统 DocumentsUI 最近文件列表（多选），
                // 失败回退普通 ACTION_OPEN_DOCUMENT，绝不走旧文件管理器。
                val launched = runCatching { recentFilePicker.launch(arrayOf("*/*")) }.isSuccess
                if (!launched && !runCatching { systemFilePicker.launch(arrayOf("*/*")) }.isSuccess &&
                    !runCatching { filePicker.launch(arrayOf("*/*")) }.isSuccess
                ) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.capability_import_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            2 -> {
                // 上传应用：列手机已安装的全部应用选择（1.7.7），选中把其 APK 拷缓存附加。
                showInstalledApps = true
            }
            3 -> {
                val launched = runCatching { systemFolderPicker.launch(null) }.isSuccess
                if (!launched && !runCatching { folderPicker.launch(null) }.isSuccess) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.capability_import_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            4 -> {
                pathInputState.clearText()
                showPathDialog = true
            }
        }
    }

    val isFlatShell = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val popupLayout = rememberInputBarPopupLayout(
        inputContainerTopPx = inputContainerTopPx,
        anchorTopPx = buttonTopPx,
        anchorBottomPx = buttonBottomPx,
        measuredHeightPx = measuredPopupHeightPx,
    )
    val optionIcons = remember {
        listOf(
            MiuixIcons.Glass.ImageOutline,
            MiuixIcons.Glass.File,
            Icons.Rounded.Android,
            MiuixIcons.Glass.FolderOutline,
            MiuixIcons.Glass.Edit,
        )
    }
    var toolProfileWire by remember(showPopup) {
        mutableStateOf(io.github.mangi.eta.config.Prefs.toolProfileWire())
    }
    val selectToolProfile: (String) -> Unit = { wire ->
        toolProfileWire = wire
        io.github.mangi.eta.config.Prefs.setToolProfileWire(wire)
    }
    Box(modifier = modifier) {
        IconButton(
            onClick = { showPopup = true },
            // 热区至少 44.dp，23.dp 图标视觉大小不变（contentDescription 已在图标上）。
            minWidth = 44.dp,
            minHeight = 44.dp,
            modifier = Modifier
                .then(
                    if (isFlatShell) {
                        Modifier
                    } else {
                        Modifier.glassPopupAnchor(
                            anchor = popupAnchor,
                            cornerRadius = 22.dp,
                        )
                    },
                )
                .onGloballyPositioned {
                    val bounds = it.boundsInWindow()
                    buttonTopPx = bounds.top
                    buttonBottomPx = bounds.bottom
                },
        ) {
            Box {
                Icon(
                    imageVector = MiuixIcons.Glass.Add,
                    contentDescription = stringResource(R.string.ui_add_attachment_dba9e8),
                    modifier = if (isFlatShell) {
                        Modifier.size(23.dp)
                    } else {
                        Modifier
                            .size(23.dp)
                            .glassPopupAnchorContent(popupAnchor)
                    },
                    tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                )
            }
        }
        // 双阶段编排开关（2.1.7）：按会话持久化，纯聊档禁用并说明原因。
        val orchestratorConversationId = LocalCurrentConversationId.current
        var orchestratorEnabled by remember(orchestratorConversationId, showPopup) {
            mutableStateOf(io.github.mangi.eta.config.Prefs.orchestratorEnabled(orchestratorConversationId))
        }
        val orchestratorPureChat = toolProfileWire == "pure_chat"
        val toggleOrchestrator: () -> Unit = {
            if (!orchestratorPureChat) {
                orchestratorEnabled = !orchestratorEnabled
                io.github.mangi.eta.config.Prefs.setOrchestratorEnabled(
                    orchestratorConversationId,
                    orchestratorEnabled,
                )
            }
        }
        if (isFlatShell) {
            val menuItems = options.mapIndexed { index, label ->
                FlatAttachmentMenuItem(
                    icon = optionIcons[index],
                    label = label,
                    onClick = { onSelectOption(index) },
                )
            } + FlatAttachmentMenuItem(
                icon = Icons.Rounded.JoinLeft,
                label = "双阶段编排",
                onClick = toggleOrchestrator,
                checked = orchestratorEnabled,
                enabled = !orchestratorPureChat,
                subtitle = if (orchestratorPureChat) "纯聊档不可用" else "规划与执行分离",
            )
            FlatAttachmentPopup(
                visible = showPopup,
                items = menuItems,
                onDismiss = { showPopup = false },
                header = {
                    ToolProfileSegmented(
                        current = toolProfileWire,
                        onSelect = selectToolProfile,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                },
            )
        } else {
            val overlayBackdrop = currentGlassOverlayBackdrop() ?: glassBackdrop
            TopLayer {
                GlassTransformPopup(
                    show = showPopup,
                    onDismissRequest = { showPopup = false },
                    anchor = popupAnchor,
                    backdrop = overlayBackdrop,
                    gap = popupLayout.gap,
                    sizing = GlassPopupSizing(maxHeight = popupLayout.maxHeight),
                    onMeasured = { measuredPopupHeightPx = it.height },
                    anchorContent = {
                        Box {
                            Icon(
                                imageVector = MiuixIcons.Glass.Add,
                                contentDescription = null,
                                modifier = Modifier.size(23.dp),
                                tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                            )
                        }
                    },
                ) {
                    ToolProfileSegmented(
                        current = toolProfileWire,
                        onSelect = selectToolProfile,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    options.forEachIndexed { index, option ->
                        GlassPopupItem(
                            text = option,
                            icon = optionIcons[index],
                            onClick = {
                                showPopup = false
                                onSelectOption(index)
                            },
                        )
                    }
                    GlassPopupItem(
                        text = when {
                            orchestratorPureChat -> "双阶段编排（纯聊档不可用）"
                            orchestratorEnabled -> "双阶段编排 · 已开"
                            else -> "双阶段编排 · 已关"
                        },
                        icon = Icons.Rounded.JoinLeft,
                        onClick = {
                            toggleOrchestrator()
                            showPopup = false
                        },
                    )
                }
            }
        }
    }

    if (showInstalledApps) {
        InstalledAppPickerDialog(
            onDismiss = { showInstalledApps = false },
            onPick = { app ->
                showInstalledApps = false
                pickerScope.launch {
                    val path = withContext(Dispatchers.IO) {
                        copyInstalledAppToCache(context, app)
                    }
                    if (path == null) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.capability_import_failed),
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        onAttachFilePath(path)
                    }
                }
            },
        )
    }

    GlassDialog(
        show = showPathDialog,
        backdrop = currentGlassOverlayBackdrop() ?: glassBackdrop,
        title = stringResource(R.string.ui_input_file_path_36d474),
        summary = stringResource(R.string.ui_supports_files_and_folders_under_internal_storage_or_520786),
        onDismissRequest = { showPathDialog = false },
    ) {
        Column {
            GlassTextField(
                state = pathInputState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.ui_absolute_path_9ac6fc),
                useLabelAsPlaceholder = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            DialogActions(
                confirmText = stringResource(R.string.attachment_add),
                confirmEnabled = pathInputState.text.toString().trim().startsWith('/'),
                onCancel = { showPathDialog = false },
                onConfirm = {
                    val path = pathInputState.text.toString().trim()
                    showPathDialog = false
                    onAttachFilePath(path)
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }

    GlassDialog(
        show = showPhotoPickerFallbackDialog,
        backdrop = currentGlassOverlayBackdrop() ?: glassBackdrop,
        title = stringResource(R.string.photo_picker_fallback_title),
        summary = stringResource(R.string.photo_picker_fallback_summary),
        onDismissRequest = { showPhotoPickerFallbackDialog = false },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.photo_picker_fallback_action),
            onCancel = { showPhotoPickerFallbackDialog = false },
            onConfirm = {
                showPhotoPickerFallbackDialog = false
                runCatching { documentImagePicker.launch(arrayOf("image/*")) }
            },
        )
    }
}

@Composable
internal fun PendingFileReferenceStrip(
    references: List<PendingFileReferenceUi>,
    onRemoveReference: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var previousCount by remember { mutableIntStateOf(references.size) }
    LaunchedEffect(references.size) {
        if (references.size > previousCount && references.isNotEmpty()) {
            listState.animateScrollToItem(references.lastIndex)
        }
        previousCount = references.size
    }
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(
            items = references,
            key = { it.id },
        ) { pending ->
            val reference = pending.reference
            Row(
                modifier = Modifier
                    .animateItem(
                        fadeInSpec = null,
                        placementSpec = MotionTokens.SpatialOffset,
                        fadeOutSpec = MotionTokens.exit(),
                    )
                    .attachmentItemEntrance()
                    // 高度随移除按钮的 44.dp 热区走，胶囊其余视觉不变。
                    .height(44.dp)
                    .widthIn(max = 250.dp)
                    .squircleSurface(
                        color = MiuixTheme.colorScheme.surfaceContainerHigh,
                        cornerRadius = 12.dp,
                    )
                    .squircleBorder(
                        width = 0.5.dp,
                        color = MiuixTheme.colorScheme.outline.copy(alpha = 0.5f),
                        cornerRadius = 12.dp,
                    )
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (reference.kind == AgentFileReferenceKind.Directory) {
                        Icons.Rounded.FolderOpen
                    } else {
                        Icons.Rounded.Description
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.primary,
                )
                Text(
                    text = reference.displayName +
                        if (reference.kind == AgentFileReferenceKind.Directory) "/" else "",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        // 热区至少 44.dp，15.dp 关闭图标视觉大小不变。
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { onRemoveReference(pending.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.ui_remove_file_reference_04bbfc),
                        modifier = Modifier.size(15.dp),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    )
                }
            }
        }
    }
}

/**
 * 附件胶囊与缩略图的入场动效：在 graphicsLayer 阶段驱动缩放、纵向微移与透明度，避免引发组合期重组。
 */
internal fun Modifier.attachmentItemEntrance(): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = MotionTokens.spatial(),
        )
    }
    graphicsLayer {
        val p = progress.value
        alpha = p
        val scale = 0.9f + 0.1f * p
        scaleX = scale
        scaleY = scale
        translationY = (1f - p) * 6.dp.toPx()
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun SentFileReferenceFlow(
    references: List<AgentFileReference>,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        references.forEach { reference ->
            Row(
                modifier = Modifier
                    .height(38.dp)
                    .widthIn(max = 280.dp)
                    .squircleSurface(
                        color = MiuixTheme.colorScheme.surface,
                        cornerRadius = 12.dp,
                    )
                    .squircleBorder(
                        width = 0.5.dp,
                        color = MiuixTheme.colorScheme.outline.copy(alpha = 0.45f),
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (reference.kind == AgentFileReferenceKind.Directory) {
                        Icons.Rounded.FolderOpen
                    } else {
                        Icons.Rounded.Description
                    },
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = MiuixTheme.colorScheme.primary,
                )
                Text(
                    text = reference.displayName +
                        if (reference.kind == AgentFileReferenceKind.Directory) "/" else "",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal class InputPopupPositionProvider(
    private val inputContainerTopPx: Int,
    private val windowHorizontalInsetPx: Int? = null,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowBounds: IntRect,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
        popupMargin: IntRect,
        alignment: PopupPositionProvider.Align,
    ): IntOffset {
        val alignToEnd = when (alignment) {
            PopupPositionProvider.Align.End,
            PopupPositionProvider.Align.TopEnd,
            PopupPositionProvider.Align.BottomEnd,
            -> true

            else -> false
        }
        val physicalEnd = if (layoutDirection == LayoutDirection.Ltr) alignToEnd else !alignToEnd
        val requestedX = when {
            windowHorizontalInsetPx != null && physicalEnd ->
                windowBounds.right - popupContentSize.width - popupMargin.right - windowHorizontalInsetPx

            windowHorizontalInsetPx != null ->
                windowBounds.left + popupMargin.left + windowHorizontalInsetPx

            physicalEnd -> anchorBounds.right - popupContentSize.width - popupMargin.right
            else -> anchorBounds.left + popupMargin.left
        }
        val maxX = (windowBounds.right - popupContentSize.width - popupMargin.right)
            .coerceAtLeast(windowBounds.left)
        val requestedY = inputContainerTopPx - popupContentSize.height - popupMargin.bottom
        val maxY = windowBounds.bottom - popupContentSize.height - popupMargin.bottom
        val minY = (windowBounds.top + popupMargin.top).coerceAtMost(maxY)
        return IntOffset(
            x = requestedX.coerceIn(windowBounds.left, maxX),
            y = requestedY.coerceIn(minY, maxY),
        )
    }

    override fun getMargins(): PaddingValues = PaddingValues(vertical = ChatInputPopupMargin)
}


/**
 * 把临时授权升级为可持久读取，避免异步导入阶段授权失效。
 * 文件夹先尝试读写授权，提供方只给读授权时回退只读（此前读写一起申请失败会连读授权也丢掉）。
 */
private fun persistReadPermission(context: Context, uri: Uri, requestWrite: Boolean = false) {
    if (requestWrite) {
        val granted = runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.isSuccess
        if (granted) return
    }
    runCatching {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }
}

private const val SYSTEM_DOCUMENTS_UI_PACKAGE = "com.android.documentsui"

/** 显式指向系统 DocumentsUI，避免 ColorOS 文件管理选择器返回不可读取的 MediaDocumentsProvider URI。 */
private class SystemOpenMultipleDocuments : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).setPackage(SYSTEM_DOCUMENTS_UI_PACKAGE)
}

private class SystemOpenDocumentTree : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input).setPackage(SYSTEM_DOCUMENTS_UI_PACKAGE)
}


/** 把最近文件选择器选中的文件拷进缓存（保留原名），返回绝对路径；失败返回 null。 */
private fun copyPickedFileToCache(context: Context, uri: Uri): String? = runCatching {
    val resolver = context.contentResolver
    var displayName = "picked_file"
    resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { displayName = it }
            }
        }
    val safeName = displayName.replace(Regex("[\\/:*?\"<>|]"), "_")
    val dir = File(context.cacheDir, "picked_attachments").apply { mkdirs() }
    var target = File(dir, safeName)
    if (target.exists()) {
        val dot = safeName.lastIndexOf('.')
        val base = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var index = 1
        while (target.exists()) {
            target = File(dir, "$base ($index)$ext")
            index++
        }
    }
    resolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    } ?: return null
    target.absolutePath
}.getOrNull()

/** 已安装应用条目（上传应用选择用）。 */
internal data class InstalledAppEntry(
    val label: String,
    val packageName: String,
    val versionName: String,
    val sourceDir: String,
    val splitCount: Int,
    val sizeBytes: Long,
    val isSystem: Boolean,
)

/** 列手机已安装的全部应用（用户应用在前、系统应用在后，各按名称排序）。 */
private fun loadInstalledApps(context: Context): List<InstalledAppEntry> {
    val pm = context.packageManager
    return runCatching {
        pm.getInstalledPackages(0).mapNotNull { pkg ->
            val info = pkg.applicationInfo ?: return@mapNotNull null
            val source = info.sourceDir ?: return@mapNotNull null
            InstalledAppEntry(
                label = pm.getApplicationLabel(info).toString(),
                packageName = pkg.packageName,
                versionName = pkg.versionName.orEmpty(),
                sourceDir = source,
                splitCount = info.splitSourceDirs?.size ?: 0,
                sizeBytes = File(source).length(),
                isSystem = (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0,
            )
        }.sortedWith(compareBy({ it.isSystem }, { it.label.lowercase() }))
    }.getOrDefault(emptyList())
}

/** 把已安装应用的 base APK 拷进缓存（保留应用名），返回路径；分包应用只拷 base。 */
private fun copyInstalledAppToCache(context: Context, app: InstalledAppEntry): String? =
    runCatching {
        val safeName = app.label.replace(Regex("[\\/:*?\"<>|]"), "_").ifBlank { app.packageName }
        val dir = File(context.cacheDir, "picked_attachments").apply { mkdirs() }
        var target = File(dir, "$safeName.apk")
        var index = 1
        while (target.exists()) {
            target = File(dir, "$safeName ($index).apk")
            index++
        }
        File(app.sourceDir).inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target.absolutePath
    }.getOrNull()

/** 已安装应用选择弹窗：搜索 + 全部应用列表（图标/名称/包名/版本/大小），点选上传。 */
@Composable
private fun InstalledAppPickerDialog(
    onDismiss: () -> Unit,
    onPick: (InstalledAppEntry) -> Unit,
) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledAppEntry>?>(null) }
    val queryState = remember { TextFieldState() }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadInstalledApps(context) }
    }
    val query = queryState.text.toString().trim().lowercase()
    val filtered = apps.orEmpty().filter {
        query.isEmpty() || it.label.lowercase().contains(query) ||
            it.packageName.lowercase().contains(query)
    }
    GlassDialog(
        show = true,
        backdrop = currentGlassOverlayBackdrop(),
        title = "选择已安装应用",
        summary = if (apps == null) "正在读取已安装应用…" else "共 ${apps!!.size} 个，点选上传其 APK",
        onDismissRequest = onDismiss,
    ) {
        Column {
            GlassTextField(
                state = queryState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "搜索应用名或包名",
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth(),
            )
            LazyColumn(modifier = Modifier.fillMaxWidth().height(420.dp).padding(top = 8.dp)) {
                items(filtered.size, key = { filtered[it].packageName }) { index ->
                    val app = filtered[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(app) }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val iconBitmap = remember(app.packageName) {
                            runCatching {
                                val drawable = context.packageManager
                                    .getApplicationIcon(app.packageName)
                                val bitmap = android.graphics.Bitmap.createBitmap(
                                    96, 96, android.graphics.Bitmap.Config.ARGB_8888,
                                )
                                val canvas = android.graphics.Canvas(bitmap)
                                drawable.setBounds(0, 0, 96, 96)
                                drawable.draw(canvas)
                                bitmap.asImageBitmap()
                            }.getOrNull()
                        }
                        if (iconBitmap != null) {
                            Image(
                                bitmap = iconBitmap,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Android,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MiuixTheme.colorScheme.primary,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f).padding(start = 12.dp),
                        ) {
                            Text(
                                text = app.label,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(app.packageName)
                                    if (app.versionName.isNotBlank()) {
                                        append(" · v").append(app.versionName)
                                    }
                                    append(" · ").append(app.sizeBytes / 1024 / 1024).append(" MB")
                                    if (app.isSystem) append(" · 系统")
                                    if (app.splitCount > 0) append(" · 分包").append(app.splitCount)
                                },
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            DialogActions(
                confirmText = "取消",
                onCancel = onDismiss,
                onConfirm = onDismiss,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

/** 工具三档配色：全能蓝/开发橙/纯聊绿，+ 键角标与三段选中标签共用，保证一致。 */
internal fun toolProfileColor(wire: String): Color = when (wire) {
    "focus_dev" -> Color(0xFFFF8A00)
    "pure_chat" -> Color(0xFF00C853)
    else -> Color(0xFF0091FF)
}

/**
 * 工具三档三段选择（2.1.7）：+ 菜单顶部，全能/开发/纯聊，选中标签底色随档变
 * （全能蓝/开发橙/纯聊绿，与 + 键角标同色）白字；
 * 点选即切换带震动、写同一 agent_tool_profile 键与设置页下拉同步，下一条消息生效。
 */
@Composable
internal fun ToolProfileSegmented(
    current: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val options = listOf("all" to "全能", "focus_dev" to "开发", "pure_chat" to "纯聊")
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f), RoundedCornerShape(999.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (wire, label) ->
            val selected = wire == current
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (selected) toolProfileColor(wire) else Color.Transparent,
                        RoundedCornerShape(999.dp),
                    )
                    .clickable {
                        if (!selected) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(wire)
                        }
                    }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 14.sp),
                    color = if (selected) Color.White else MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}
