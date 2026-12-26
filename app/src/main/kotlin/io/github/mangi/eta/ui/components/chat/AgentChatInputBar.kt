package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.data.lore.ContextExtensionsRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.PromptEnhancer
import kotlinx.coroutines.launch
import io.github.mangi.eta.data.model.ChatBackgroundType
import io.github.mangi.eta.data.model.ChatChromeStyle
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.app.LocalPlatformDensity
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.flatInputContainer
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.markdown.EditorialLineHeightStyle
import io.github.mangi.eta.ui.model.AgentContextUsageUi
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import io.github.mangi.eta.ui.model.PendingImageUi
import io.github.mangi.eta.ui.model.QueuedMessageUi
import io.github.mangi.eta.ui.model.QuotedMessageUi
import io.github.mangi.eta.ui.components.SpeechDictationButton
import io.github.mangi.eta.ui.components.SpeechInputFeedback
import io.github.mangi.eta.ui.components.rememberSpeechInput
import io.github.mangi.eta.ui.components.ReasoningEffortSlider
import io.github.mangi.eta.ui.components.shortLabel
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Close
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.LocalRoleplayChat
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.label
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue


/**
 * 输入栏底部按键行自适应缩放：系统显示缩放调最大（screenWidthDp 变小）、
 * 界面缩放调最大（density 被放大、screenWidthDp 不变）、字体调最大时，
 * 按键行等比缩小到能完整放下左右两组+思考胶囊，任何档位零重叠。
 * effectiveWidthDp 先除界面缩放还原真实可用 dp，再按整行需求宽 372dp 缩放。
 */
internal fun inputActionScale(
    screenWidthDp: Int,
    interfaceScale: Float,
    fontScale: Float,
): Float {
    val safeInterface = interfaceScale.takeIf { it.isFinite() && it > 0f } ?: 1f
    val effectiveWidthDp = screenWidthDp / safeInterface - 24f
    return minOf(
        1f,
        effectiveWidthDp / 372f,
        1f / kotlin.math.sqrt(fontScale.coerceAtLeast(1f)),
    ).coerceIn(0.58f, 1f)
}

/**
 * 底部行宽度分配：右侧图标组保完整宽度，左侧（思考胶囊）优先收缩，
 * 保证 left+right 不超过可用宽、bounds 零重叠。
 */
internal fun allocateInputActionWidths(
    availableWidth: Int,
    leftIntrinsicWidth: Int,
    rightIntrinsicWidth: Int,
): Pair<Int, Int> {
    val available = availableWidth.coerceAtLeast(0)
    val right = rightIntrinsicWidth.coerceIn(0, available)
    val left = leftIntrinsicWidth.coerceIn(0, available - right)
    return left to right
}

/** 输入文本变化上报（草稿持久化）：由上层注入，未注入时不上报。 */
internal val LocalChatInputChanged = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** 扁平输入栏展开/收起的统一过渡时长：与软键盘收起节奏对齐，避免高度、圆角、边框各走各的。 */
private const val FlatInputTransitionMillis = 220
/** 发送↔停止 morph 的统一时长：底色、图标淡入缩放同走一条曲线，不跳动。 */
private const val SendStopTransitionMillis = 340

/** 发送/停止键热区：视觉圆与布局槽位不变，热区以溢出方式扩到 44dp。 */
private val SendStopHotSize = 44.dp

/** 运行占位文案（2.1.8）：共 6 句，每打开一个新对话按顺序轮换一句。 */
private val ChatWorkingPlaceholderResIds = listOf(
    R.string.chat_working_placeholder_1,
    R.string.chat_working_placeholder_2,
    R.string.chat_working_placeholder_3,
    R.string.chat_working_placeholder_4,
    R.string.chat_working_placeholder_5,
    R.string.chat_working_placeholder_6,
)

/**
 * 运行占位轮换状态：下一句下标持久化在既有 chat_input 偏好里，重启不从头；
 * 每个对话首次出现时领走当前一句并推进下标，进程内重开同一对话仍是同一句。
 * 新对话草稿（id 为空）只预览下一句、不消费，发出首条消息后正好锁定预览的
 * 那一句，空闲占位与任务运行占位同句、不跳变。
 */
private object ChatWorkingPlaceholderRotation {
    private const val NEXT_INDEX_KEY = "working_placeholder_next_index"
    private val indexByConversation = LinkedHashMap<String, Int>()

    @Synchronized
    fun indexFor(context: Context, conversationId: String?): Int {
        val prefs = context.getSharedPreferences("chat_input", Context.MODE_PRIVATE)
        val next = Math.floorMod(
            prefs.getInt(NEXT_INDEX_KEY, 0),
            ChatWorkingPlaceholderResIds.size,
        )
        if (conversationId.isNullOrBlank()) return next
        indexByConversation[conversationId]?.let { return it }
        prefs.edit()
            .putInt(NEXT_INDEX_KEY, (next + 1) % ChatWorkingPlaceholderResIds.size)
            .apply()
        if (indexByConversation.size >= 64) {
            indexByConversation.remove(indexByConversation.keys.first())
        }
        indexByConversation[conversationId] = next
        return next
    }
}

/**
 * Agent 输入器始终保持同一空间结构，聚焦、输入和执行过程只改变状态，不搬动操作入口。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AgentChatInputBar(
    input: String,
    isCompacting: Boolean,
    contextUsage: AgentContextUsageUi,
    showContextUsage: Boolean,
    isStreaming: Boolean,
    reasoningEffort: ReasoningEffort,
    availableReasoningEfforts: List<ReasoningEffort>,
    pendingImages: List<PendingImageUi>,
    pendingFileReferences: List<PendingFileReferenceUi>,
    queuedMessages: List<QueuedMessageUi> = emptyList(),
    inputSyncVersion: Int = 0,
    focusInputOnSync: Boolean = true,
    quotedMessage: QuotedMessageUi? = null,
    onClearQuotedMessage: () -> Unit = {},
    isEditingMessage: Boolean,
    editHasLaterTurns: Boolean,
    preserveFollowingMessages: Boolean,
    onReasoningEffortChange: (ReasoningEffort) -> Unit,
    onCompactContext: () -> Unit,
    canCompactContext: Boolean,
    onOpenTokenUsageDashboard: () -> Unit = {},
    onSubmit: (String) -> Unit,
    onInterruptAndSubmit: (String) -> Unit = onSubmit,
    onSteerQueuedMessage: (String) -> Unit = {},
    onRecallQueuedMessage: (String, String) -> Unit = { _, _ -> },
    onRemoveQueuedMessage: (String) -> Unit = {},
    onStop: () -> Unit,
    onAttachImage: (String) -> Unit,
    onRemoveImage: (String) -> Unit,
    onAttachFiles: (List<String>) -> Unit,
    onAttachFolder: (String) -> Unit,
    onAttachFilePath: (String) -> Unit,
    onRemoveFileReference: (String) -> Unit,
    onCancelMessageEdit: () -> Unit,
    glassBackdrop: Backdrop? = null,
    placeholderOverride: String? = null,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val hapticFeedback = LocalHapticFeedback.current
    val focusRequester = remember { FocusRequester() }
    val textFieldState = rememberTextFieldState(initialText = input)
    val speechSettings by remember { SpeechSettingsRepository.settingsFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val quickMessages by remember {
        ContextExtensionsRepository.state.map { it.quickMessages }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = ContextExtensionsRepository.snapshot().quickMessages)
    val recognitionEnabled = speechSettings?.recognitionEnabled == true
    val dictation = rememberSpeechInput(
        onHoldResult = { recognized ->
            val spoken = recognized.trim()
            if (spoken.isEmpty()) return@rememberSpeechInput
            val draft = textFieldState.text.toString()
            val toSubmit = if (draft.isBlank()) {
                spoken
            } else {
                textFieldState.edit {
                    val range = selection
                    replace(range.min, range.max, spoken)
                    selection = TextRange(range.min + spoken.length)
                }
                textFieldState.text.toString().trim()
            }
            textFieldState.clearText()
            // 运行中语音发送同样即插话，与点按发送/回车一致。
            if (isStreaming) onInterruptAndSubmit(toSubmit) else onSubmit(toSubmit)
        },
        onResult = { recognized ->
            textFieldState.edit {
                val range = selection
                replace(range.min, range.max, recognized)
                selection = TextRange(range.min + recognized.length)
            }
        },
    )
    val dictationState by dictation.state.collectAsStateWithLifecycle()
    var holdCancelling by remember { mutableStateOf(false) }
    val isHoldingSpeech =
        dictationState.active && dictationState.holdToTalk &&
            dictationState.phase != io.github.mangi.eta.agent.voice.ui.EtaSpeechPhase.RECOGNIZING
    LaunchedEffect(isHoldingSpeech) {
        if (!isHoldingSpeech) holdCancelling = false
    }
    LaunchedEffect(isEditingMessage, recognitionEnabled) { dictation.cancel() }
    var wasEditingMessage by remember { mutableStateOf(isEditingMessage) }
    var syncedVersion by remember { mutableIntStateOf(inputSyncVersion) }
    // 停止已点击、等待 Runtime 收尾：方块停呼吸变暗 + 震动，给即时反馈，
    // 避免收尾耗时（工具中断/落盘）期间看起来像点击无反应。按键不禁用，
    // 重复点击仍重发取消（首次 IPC 可能被吞）；运行结束自动复位。
    var stopRequested by remember { mutableStateOf(false) }
    LaunchedEffect(isStreaming) {
        if (!isStreaming) stopRequested = false
    }
    val handleStop: () -> Unit = {
        stopRequested = true
        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onStop()
    }
    val canSend = textFieldState.text.isNotBlank() ||
        pendingImages.isNotEmpty() ||
        pendingFileReferences.isNotEmpty()

    val onInputChanged = LocalChatInputChanged.current
    LaunchedEffect(textFieldState, onInputChanged) {
        // 跳过组合时初始值发射，避免切会话时初始空串误清该会话草稿；
        // 上报只更新状态层缓存并防抖落盘，不回写 homeState.input，不带入消息流重组。
        var first = true
        snapshotFlow { textFieldState.text.toString() }.collect { text ->
            if (first) {
                first = false
            } else {
                onInputChanged?.invoke(text)
            }
        }
    }
    LaunchedEffect(Unit) {
        DraftInsertBus.events.collect { text -> appendDraftText(textFieldState, text) }
    }
    // 技能选择面板键入：/技能名称 追加到草稿末尾（已有内容以空格隔开），聚焦可直接续写需求。
    val insertSkillText: (String) -> Unit = { text ->
        val current = textFieldState.text.toString()
        val separator = if (current.isBlank() || current.endsWith(" ") ||
            current.endsWith("\n")
        ) {
            ""
        } else {
            " "
        }
        textFieldState.setTextAndPlaceCursorAtEnd(current + separator + text)
        focusRequester.requestFocus()
        keyboard?.show()
    }
    // 提示词优化（1.7.6）：点一下增强、再点一下恢复原文。
    val promptContext = LocalContext.current
    // 运行占位（2.1.8）：按对话轮换 6 句中的一句，任务运行与空闲占位同句。
    val placeholderConversationId = LocalCurrentConversationId.current
    val workingPlaceholderRes = remember(placeholderConversationId) {
        ChatWorkingPlaceholderResIds[
            ChatWorkingPlaceholderRotation.indexFor(promptContext, placeholderConversationId)
        ]
    }
    val promptScope = rememberCoroutineScope()
    var promptOriginal by remember { mutableStateOf<String?>(null) }
    var promptEnhanced by remember { mutableStateOf<String?>(null) }
    var promptEnhancing by remember { mutableStateOf(false) }
    val togglePromptEnhance: () -> Unit = {
        val current = textFieldState.text.toString()
        when {
            promptEnhancing -> Unit
            promptEnhanced != null && current == promptEnhanced && promptOriginal != null -> {
                textFieldState.setTextAndPlaceCursorAtEnd(promptOriginal.orEmpty())
                promptOriginal = null
                promptEnhanced = null
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            current.isBlank() -> {
                Toast.makeText(promptContext, "先输入内容再优化", Toast.LENGTH_SHORT).show()
            }
            else -> {
                promptEnhancing = true
                promptScope.launch {
                    val result = runCatching { PromptEnhancer().enhance(current) }.getOrNull()
                    promptEnhancing = false
                    if (result.isNullOrBlank()) {
                        Toast.makeText(
                            promptContext,
                            "优化失败，原文已保留（检查模型与网络）",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        promptOriginal = current
                        promptEnhanced = result
                        textFieldState.setTextAndPlaceCursorAtEnd(result)
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            }
        }
    }
    // 输入框拖拽改尺寸（1.7.6）：右上角把手上拉变高、下拉变矮，全局布局跟变，持久化。
    var inputExtraHeightDp by remember {
        mutableFloatStateOf(
            promptContext.getSharedPreferences("chat_input", Context.MODE_PRIVATE)
                .getFloat("extra_height_dp", 0f).coerceIn(0f, 320f),
        )
    }
    LaunchedEffect(Unit) {
        // 引用对话：底层仍插入协议标记（标题 + conversationId），展示层只显示标题。
        // 插入只改草稿，不抢焦点、不弹键盘：侧栏打开时键盘虽已隐藏，输入框焦点
        // 仍可能保留，菜单/侧栏关闭后窗口焦点回落会让系统自动恢复 IME。
        // 清掉焦点后须由用户主动点输入框才弹键盘；光标仍停在草稿末尾。
        ConversationReferenceBus.events.collect { reference ->
            appendDraftText(
                textFieldState,
                formatConversationReference(reference.title, reference.id),
            )
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    LaunchedEffect(isEditingMessage, inputSyncVersion) {
        // 编辑态与排队消息撤回由外部业务状态驱动；普通输入只保留在本地，避免每个字符把聊天舞台
        // 的消息流、滚动和 Markdown 一起带入重组。
        val versionChanged = inputSyncVersion != syncedVersion
        if (isEditingMessage || wasEditingMessage || versionChanged) {
            textFieldState.setTextAndPlaceCursorAtEnd(input)
        }
        if (isEditingMessage || (versionChanged && focusInputOnSync && (input.isNotEmpty() || quotedMessage != null))) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
        wasEditingMessage = isEditingMessage
        syncedVersion = inputSyncVersion
    }

    Column(
        modifier = modifier
            .fillMaxWidth(),
    ) {
        if (recognitionEnabled) SpeechInputFeedback(dictation, holdCancelling = holdCancelling)
        AnimatedVisibility(
            visible = queuedMessages.isNotEmpty(),
            enter = fadeIn(tween(160)) + expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                expandFrom = Alignment.Bottom,
            ),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(150)),
        ) {
            AgentChatQueueStrip(
                queuedMessages = queuedMessages,
                isStreaming = isStreaming,
                onSteer = onSteerQueuedMessage,
                onRecall = { id -> onRecallQueuedMessage(id, textFieldState.text.toString()) },
                onRemove = onRemoveQueuedMessage,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        AnimatedVisibility(
            visible = pendingFileReferences.isNotEmpty(),
            enter = fadeIn(tween(180)) + expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                expandFrom = Alignment.Bottom,
            ),
            exit = fadeOut(tween(120)) + shrinkVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                shrinkTowards = Alignment.Bottom,
            ),
        ) {
            PendingFileReferenceStrip(
                references = pendingFileReferences,
                onRemoveReference = onRemoveFileReference,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = pendingImages.isNotEmpty(),
            enter = fadeIn(tween(180)) + expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                expandFrom = Alignment.Bottom,
            ),
            exit = fadeOut(tween(120)) + shrinkVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                shrinkTowards = Alignment.Bottom,
            ),
        ) {
            PendingImageStrip(
                images = pendingImages,
                onRemoveImage = onRemoveImage,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = quotedMessage != null && !isEditingMessage,
            enter = fadeIn(tween(160)) + expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                expandFrom = Alignment.Bottom,
            ),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            quotedMessage?.let { quote ->
                QuotedMessageBar(
                    quote = quote,
                    onClear = onClearQuotedMessage,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }

        // 快捷消息只在输入框为空、且不在编辑旧消息时出现；点按只填入输入框，不直接发送。
        AnimatedVisibility(
            visible = quickMessages.isNotEmpty() && !isEditingMessage && textFieldState.text.isEmpty(),
            enter = fadeIn(tween(160)) + expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                expandFrom = Alignment.Bottom,
            ),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            QuickMessageStrip(
                messages = quickMessages,
                onPick = { message ->
                    textFieldState.setTextAndPlaceCursorAtEnd(message.content)
                    focusRequester.requestFocus()
                    keyboard?.show()
                },
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = isEditingMessage,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            Text(
                text = if (preserveFollowingMessages) {
                    stringResource(R.string.chat_edit_preserve_following)
                } else if (editHasLaterTurns) {
                    stringResource(R.string.chat_edit_replace_later)
                } else {
                    stringResource(R.string.chat_edit_replace_message)
                },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                // 与输入框内正文同一起点（容器 10dp + 文本 8dp）。
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 8.dp),
            )
        }

        val flatShell = LocalChatShellMode.current == ChatShellMode.FlatMinimal
        val flatPalette = if (flatShell) rememberFlatChatPalette() else null
        val appearance = LocalAppearanceSettings.current
        val useLiquidGlassInput = flatPalette != null &&
            appearance.chatChromeStyle == ChatChromeStyle.LIQUID_GLASS &&
            glassBackdrop != null &&
            isRuntimeShaderSupported()
        val liquidInputShape = remember { GlassShape(26.dp) }
        val density = LocalDensity.current
        // 底部图标自适应缩放（2.0.3）：界面布局/字体调到最大时可用宽度变窄，
        // 图标行按可用宽度与字体缩放等比缩小，避免左右两组重叠挤压。
        val inputConfig = LocalConfiguration.current
        val platformDensity = LocalPlatformDensity.current
        val interfaceScale = if (platformDensity != null && platformDensity.density > 0f) {
            density.density / platformDensity.density
        } else {
            1f
        }
        val actionScale = inputActionScale(
            screenWidthDp = inputConfig.screenWidthDp,
            interfaceScale = interfaceScale,
            fontScale = inputConfig.fontScale,
        )
        // 图标固定 dp 不随字体膨胀：该行 fontScale 封顶 1.0 再等比缩放，
        // 思考胶囊文字不撑宽、图标不被挤压重叠。
        val actionDensity = Density(
            density.density * actionScale,
            minOf(density.fontScale, 1f) * actionScale,
        )
        var isInputFocused by remember { mutableStateOf(false) }
        val imeVisible = WindowInsets.ime.getBottom(density) > 0
        var wasImeVisible by remember { mutableStateOf(false) }
        LaunchedEffect(imeVisible) {
            if (wasImeVisible && !imeVisible) {
                // ime inset 已归零即键盘动画结束；不再额外延迟，否则展开态会先停顿再瞬间切回单行态。
                if (textFieldState.text.isEmpty() &&
                    pendingImages.isEmpty() &&
                    pendingFileReferences.isEmpty() &&
                    quotedMessage == null &&
                    !isEditingMessage
                ) {
                    focusManager.clearFocus()
                }
            }
            wasImeVisible = imeVisible
        }
        // 输入框始终保持展开状态，不自动收起成单行小框；键盘跟随逻辑不变。
        val isFlatExpanded = true
        val flatCornerRadius by animateDpAsState(
            targetValue = if (isFlatExpanded) 24.dp else 28.dp,
            animationSpec = tween(durationMillis = FlatInputTransitionMillis, easing = FastOutSlowInEasing),
            label = "flat_input_corner",
        )

        val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        val inputBg = if (!isDark && MiuixTheme.colorScheme.surfaceContainer == MiuixTheme.colorScheme.surface) {
            Color(0xFFF5F6F8)
        } else {
            MiuixTheme.colorScheme.surfaceContainer
        }
        val defaultInputBorderColor = flatPalette?.borderSubtle ?: MiuixTheme.colorScheme.outline.copy(alpha = 0.5f)
        val inputBorderColor by animateColorAsState(
            targetValue = when {
                isHoldingSpeech && holdCancelling -> StatusError.copy(alpha = 0.45f)
                isHoldingSpeech -> MiuixTheme.colorScheme.primary.copy(alpha = 0.38f)
                else -> defaultInputBorderColor
            },
            animationSpec = tween(durationMillis = FlatInputTransitionMillis, easing = FastOutSlowInEasing),
            label = "input_container_border",
        )
        val inputBorderWidth by animateDpAsState(
            targetValue = if (isHoldingSpeech) 1.dp else if (flatShell) 0.75.dp else 0.5.dp,
            animationSpec = tween(durationMillis = FlatInputTransitionMillis, easing = FastOutSlowInEasing),
            label = "input_container_border_width",
        )
        val inputShape = remember { GlassShape(24.dp) }
        var inputContainerTopPx by remember { mutableFloatStateOf(0f) }

        val enterToSend = appearance.enterToSendEnabled
        val submitDraftFromKeyboard: () -> Unit = {
            if (canSend && !isCompacting) {
                dictation.cancel()
                val submittedText = textFieldState.text.toString()
                textFieldState.clearText()
                if (isStreaming) {
                    onInterruptAndSubmit(submittedText)
                } else {
                    onSubmit(submittedText)
                }
            }
        }

        val inputTextStyle = MiuixTheme.textStyles.body1.copy(
            lineHeight = 22.sp,
            lineHeightStyle = EditorialLineHeightStyle,
        )
        val character = LocalRoleplayChat.current
        // 引用对话展示：底层草稿仍存协议标记（标题 + conversationId），
        // OutputTransformation 只把标记呈现为当前标题（蓝下划线/已删除灰色）。
        val referenceIndex = LocalConversationReferenceIndex.current
        val referencePreview = LocalConversationReferencePreview.current
        val referenceDeletedLabel = stringResource(R.string.chat_conversation_ref_deleted)
        val referenceLinkColor = MiuixTheme.colorScheme.primary
        val referenceDeletedColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
        val draftText = textFieldState.text.toString()
        // 只关心草稿中引用到的会话标题，避免索引每次刷新都重建变换/重排文本。
        val referencedTitles = remember(draftText, referenceIndex) {
            parseConversationReferences(draftText).associate { parsed ->
                parsed.conversationId to referenceIndex?.get(parsed.conversationId)?.title
            }
        }
        val referenceOutputTransformation = remember(
            referencedTitles,
            referenceIndex == null,
            referenceLinkColor,
            referenceDeletedColor,
            referenceDeletedLabel,
        ) {
            conversationReferenceOutputTransformation(
                index = referenceIndex,
                linkColor = referenceLinkColor,
                deletedColor = referenceDeletedColor,
                deletedLabel = referenceDeletedLabel,
            )
        }
        val inputScrollState = rememberScrollState()
        var textLayoutGetter by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
        // 点按标题 → 预览；点按其余位置不拦截，照常定位光标/编辑/弹键盘。
        // 标题是链接而非可编辑文本（光标本就落不进标题内部）：命中时在下方
        // pointerInput 中消费整段点按，避免同一次点按再落到 BasicTextField 与
        // 外层 clickable 上请求焦点、弹出键盘。删除引用仍是点标题外聚焦后退格。
        val referenceHitAt by rememberUpdatedState<(Offset) -> DisplayedConversationReference?> { position ->
            val layout = textLayoutGetter?.invoke()
            val refs = if (layout == null) {
                emptyList()
            } else {
                displayedConversationReferences(
                    text = textFieldState.text.toString(),
                    index = referenceIndex,
                    deletedLabel = referenceDeletedLabel,
                )
            }
            if (layout == null || refs.isEmpty()) {
                null
            } else {
                val offset = layout.getOffsetForPosition(
                    Offset(position.x, position.y + inputScrollState.value),
                )
                refs.firstOrNull { offset in it.transformedRange }
            }
        }
        val onReferenceTap by rememberUpdatedState<(DisplayedConversationReference) -> Unit> { hit ->
            // 打开预览/跳转都不弹键盘：先清焦点并收键盘，抽屉关闭后窗口焦点
            // 回落也不会把 IME 恢复出来，须用户主动点输入框才弹。
            focusManager.clearFocus()
            keyboard?.hide()
            if (referencePreview != null) {
                referencePreview(hit.parsed.conversationId, hit.parsed.embeddedTitle)
            } else if (!hit.deleted) {
                ConversationOpenBus.open(hit.parsed.conversationId)
            }
        }
        val inputBoxContent: @Composable (Modifier) -> Unit = { boxModifier ->
            Box(
                modifier = boxModifier,
                contentAlignment = if (flatPalette != null && !isFlatExpanded) {
                    Alignment.CenterStart
                } else {
                    Alignment.TopStart
                },
            ) {
                if (textFieldState.text.isBlank()) {
                    val hintColor by animateColorAsState(
                        targetValue = when {
                            isHoldingSpeech && holdCancelling -> StatusError
                            isHoldingSpeech -> MiuixTheme.colorScheme.primary
                            else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                        animationSpec = tween(durationMillis = 150),
                        label = "input_hint_color",
                    )
                    Text(
                        text = when {
                            isHoldingSpeech && holdCancelling ->
                                stringResource(R.string.speech_hold_release_to_cancel)
                            isHoldingSpeech -> stringResource(R.string.voice_release_to_send)
                            // 角色对话的占位文字跟随角色，避免“交给 Eta”打断沉浸感。
                            character != null && isStreaming ->
                                stringResource(R.string.chat_character_typing, character.characterName)
                            character != null ->
                                stringResource(R.string.chat_character_input_hint, character.characterName)
                            isStreaming -> stringResource(workingPlaceholderRes)
                            !placeholderOverride.isNullOrBlank() -> placeholderOverride
                            else -> stringResource(workingPlaceholderRes)
                        },
                        style = inputTextStyle,
                        color = hintColor,
                    )
                }
                BasicTextField(
                    state = textFieldState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val down = awaitPointerEvent(PointerEventPass.Initial)
                                        .changes.firstOrNull { it.changedToDown() } ?: continue
                                    val downPosition = down.position
                                    val downTime = down.uptimeMillis
                                    // 命中引用标题才消费：阻止 BasicTextField 聚焦与
                                    // 外层 clickable 的 requestFocus + keyboard.show，
                                    // 打开预览时不自动弹键盘。未命中完全不消费，
                                    // 正常点输入框聚焦/弹键盘、长按选词、拖动选区照旧。
                                    val hit = referenceHitAt(downPosition)
                                    if (hit != null) down.consume()
                                    var moved = false
                                    var tapped = false
                                    while (true) {
                                        val change = awaitPointerEvent(PointerEventPass.Initial)
                                            .changes.firstOrNull { it.id == down.id } ?: continue
                                        if (hit != null) change.consume()
                                        if ((change.position - downPosition).getDistance() >
                                            viewConfiguration.touchSlop
                                        ) {
                                            moved = true
                                        }
                                        if (change.changedToUp()) {
                                            tapped = !moved &&
                                                change.uptimeMillis - downTime < 500L
                                            break
                                        }
                                        if (!change.pressed) break
                                    }
                                    if (tapped && hit != null) onReferenceTap(hit)
                                }
                            }
                        }
                        .focusRequester(focusRequester)
                        .onFocusChanged { isInputFocused = it.isFocused }
                        .onPreviewKeyEvent { keyEvent ->
                            if (enterToSend &&
                                keyEvent.type == KeyEventType.KeyDown &&
                                (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) &&
                                !keyEvent.isShiftPressed &&
                                !keyEvent.isCtrlPressed &&
                                !keyEvent.isAltPressed
                            ) {
                                submitDraftFromKeyboard()
                                true
                            } else {
                                false
                            }
                        },
                    keyboardOptions = KeyboardOptions(
                        imeAction = if (enterToSend) ImeAction.Send else ImeAction.Default,
                    ),
                    onKeyboardAction = if (enterToSend) {
                        KeyboardActionHandler { submitDraftFromKeyboard() }
                    } else {
                        null
                    },
                    textStyle = inputTextStyle.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    inputTransformation = ConversationReferenceInputTransformation,
                    outputTransformation = referenceOutputTransformation,
                    onTextLayout = { getResult -> textLayoutGetter = getResult },
                    scrollState = inputScrollState,
                    lineLimits = TextFieldLineLimits.MultiLine(
                        minHeightInLines = 1,
                        // 拖拽拉高后可显示更多行（1.7.6）。
                        maxHeightInLines = 6 + (inputExtraHeightDp / 22f).toInt().coerceIn(0, 14),
                    ),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coordinates ->
                    inputContainerTopPx = coordinates.boundsInWindow().top
                },
        ) {
            val containerModifier = when {
                useLiquidGlassInput -> {
                    Modifier
                        .fillMaxWidth()
                        .glassPanel(
                            backdrop = glassBackdrop,
                            shape = liquidInputShape,
                            style = GlassDefaults.style(isDark),
                            material = GlassMaterials.puredThinGlass(isDark),
                            stroke = GlassEdgeStrokes.forTheme(
                                isDark = isDark,
                                light = GlassEdgeStrokes.SmallLight,
                                dark = GlassEdgeStrokes.SmallDark,
                            ),
                            shadow = GlassShadows.Regular, // 阴影统一（2.1.8）：与余额胶囊同参数
                            shading = false,
                        )
                        .then(
                            if (isHoldingSpeech) {
                                Modifier.border(inputBorderWidth, inputBorderColor, liquidInputShape)
                            } else {
                                Modifier
                            },
                        )
                }
                flatPalette != null -> {
                    Modifier
                        .fillMaxWidth()
                        .flatInputContainer(
                            palette = flatPalette,
                            borderColor = inputBorderColor,
                            borderWidth = inputBorderWidth,
                            cornerRadius = flatCornerRadius,
                            chatBackground = appearance.chatBackground,
                            useHighlightBorder = !isHoldingSpeech,
                        )
                }
                else -> {
                    Modifier
                        .fillMaxWidth()
                        .glassPanel(
                            backdrop = glassBackdrop,
                            shape = inputShape,
                            style = GlassDefaults.style(isDark),
                            material = GlassMaterials.puredThinGlass(isDark),
                            stroke = GlassEdgeStrokes.forTheme(
                                isDark = isDark,
                                light = GlassEdgeStrokes.SmallLight,
                                dark = GlassEdgeStrokes.SmallDark,
                            ),
                            shadow = GlassShadows.Regular,
                            shading = false,
                            fallback = Modifier
                                .squircleSurface(
                                    color = inputBg,
                                    cornerRadius = 24.dp,
                                )
                                .squircleBorder(
                                    width = inputBorderWidth,
                                    color = inputBorderColor,
                                    cornerRadius = 24.dp,
                                ),
                        )
                        .then(
                            if (isHoldingSpeech && glassBackdrop != null && isRuntimeShaderSupported()) {
                                Modifier.border(inputBorderWidth, inputBorderColor, inputShape)
                            } else {
                                Modifier
                            },
                        )
                }
            }

            if (flatPalette != null) {
                val inputClickSource = remember { MutableInteractionSource() }
                val showStreamingSend = isStreaming && !isCompacting && canSend
                val submitCurrentDraft: (Boolean) -> Unit = { interrupt ->
                    if (canSend) {
                        dictation.cancel()
                        val submittedText = textFieldState.text.toString()
                        textFieldState.clearText()
                        if (interrupt) {
                            onInterruptAndSubmit(submittedText)
                        } else {
                            onSubmit(submittedText)
                        }
                    }
                }
                val showPrimaryStop = isStreaming && !showStreamingSend
                val sendButtonColor = if (showPrimaryStop || canSend) {
                    flatPalette.accentBackground
                } else {
                    flatPalette.disabledBackground
                }
                val innerActionBg = when {
                    useLiquidGlassInput -> if (isDark) {
                        Color.White.copy(alpha = 0.11f)
                    } else {
                        Color.Black.copy(alpha = 0.06f)
                    }
                    appearance.chatBackground.type != ChatBackgroundType.NONE ->
                        flatPalette.surfaceMuted.copy(alpha = 0.65f)
                    else -> flatPalette.surfaceMuted
                }

                // 单一固定 Layout：BasicTextField 永远锚定在槽位 0，展开/收起只调整摆放位置，不搬迁组合节点、绝不掉焦点。
                Layout(
                    modifier = containerModifier
                        // 输入框任意空白处点按都能聚焦弹键盘（1.5.4），按键子项点击优先。
                        .clickable(
                            interactionSource = inputClickSource,
                            indication = null,
                        ) {
                            focusRequester.requestFocus()
                            keyboard?.show()
                        }
                        // 拖拽改高直接跟手不做尺寸动画（1.7.7 用户要求动画流畅、底部按键不动）：
                        // animateContentSize 会让整框追赶手指、底部按键跟着漂移。
                        .padding(
                            horizontal = if (isFlatExpanded) 10.dp else 8.dp,
                            vertical = if (isFlatExpanded) 8.dp else 6.dp,
                        ),
                    content = {
                        // Slot 0: 输入框主体
                        inputBoxContent(
                            Modifier
                                .clickable(
                                    interactionSource = inputClickSource,
                                    indication = null,
                                ) {
                                    focusRequester.requestFocus()
                                    keyboard?.show()
                                }
                                .defaultMinSize(minHeight = (if (isFlatExpanded) 36.dp else 38.dp) + inputExtraHeightDp.dp)
                                .padding(
                                    horizontal = if (isFlatExpanded) 6.dp else 10.dp,
                                    vertical = 5.dp,
                                ),
                        )

                        // Slot 1: 左侧操作区（编辑取消 / +附件按钮 / 展开后的思考深度胶囊）
                        CompositionLocalProvider(LocalDensity provides actionDensity) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isEditingMessage) {
                                IconButton(
                                    onClick = onCancelMessageEdit,
                                    minWidth = ChatInputActionSize,
                                    minHeight = ChatInputActionSize,
                                ) {
                                    Icon(
                                        imageVector = MiuixIcons.Glass.Close,
                                        contentDescription = stringResource(R.string.ui_cancel_edit_c698df),
                                        modifier = Modifier.size(ChatInputActionIconSize),
                                        tint = MiuixTheme.colorScheme.onSurface,
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(innerActionBg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AgentAttachmentPickerButton(
                                        glassBackdrop = glassBackdrop,
                                        inputContainerTopPx = inputContainerTopPx,
                                        onAttachImage = onAttachImage,
                                        onAttachFiles = onAttachFiles,
                                        onAttachFolder = onAttachFolder,
                                        onAttachFilePath = onAttachFilePath,
                                    )
                                }
                                Spacer(modifier = Modifier.width(2.dp))
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(innerActionBg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    SkillPickerButton(onInsertText = insertSkillText)
                                }
                                if (isFlatExpanded && availableReasoningEfforts.isNotEmpty()) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    ThinkingEffortChip(
                                        effort = reasoningEffort,
                                        options = availableReasoningEfforts,
                                        enabled = !isStreaming,
                                        glassBackdrop = glassBackdrop,
                                        inputContainerTopPx = inputContainerTopPx,
                                        onEffortChange = onReasoningEffortChange,
                                    )
                                }
                            }
                        }

                        }
                        // Slot 2: 右侧操作区（上下文用量 / 语音 / 停止 / 发送）
                        CompositionLocalProvider(LocalDensity provides actionDensity) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 提示词优化键在 Token 用量键左边（1.7.6），底部按键统一 36dp 圆底。
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(innerActionBg),
                                contentAlignment = Alignment.Center,
                            ) {
                                PromptEnhanceButton(
                                    enhancing = promptEnhancing,
                                    enhanced = promptEnhanced != null &&
                                        textFieldState.text.toString() == promptEnhanced,
                                    onClick = togglePromptEnhance,
                                )
                            }
                            Spacer(modifier = Modifier.width(2.dp))
                            if (showContextUsage && contextUsage.contextTokens != null) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(innerActionBg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AgentContextUsageButton(
                                        usage = contextUsage,
                                        onCompact = onCompactContext,
                                        canCompact = canCompactContext && !isStreaming,
                                        onOpenTokenUsageDashboard = onOpenTokenUsageDashboard,
                                    )
                                }
                                Spacer(modifier = Modifier.width(2.dp))
                            }

                            if (!isFlatExpanded) {
                                when {
                                    isStreaming -> {
                                        SendStopButton(
                                            showStop = true,
                                            stopping = stopRequested,
                                            enabled = true,
                                            backgroundColor = flatPalette.accentBackground,
                                            stopForeground = flatPalette.accentForeground,
                                            sendForeground = flatPalette.accentForeground,
                                            sendContentDescription = stringResource(R.string.chat_send),
                                            visualSize = 36.dp,
                                            onClick = handleStop,
                                        )
                                    }
                                    recognitionEnabled -> {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(innerActionBg),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            SpeechDictationButton(
                                                controller = dictation,
                                                enabled = !isCompacting,
                                                holdCancelling = holdCancelling,
                                                onHoldCancellingChange = { holdCancelling = it },
                                            )
                                        }
                                    }
                                    else -> {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(flatPalette.disabledBackground),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.ArrowUpward,
                                                contentDescription = stringResource(R.string.chat_send),
                                                modifier = Modifier.size(17.dp),
                                                tint = flatPalette.disabledForeground,
                                            )
                                        }
                                    }
                                }
                            } else {
                                if (recognitionEnabled) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(innerActionBg),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        SpeechDictationButton(
                                            controller = dictation,
                                            enabled = !isCompacting,
                                            holdCancelling = holdCancelling,
                                            onHoldCancellingChange = { holdCancelling = it },
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(2.dp))
                                }

                                AnimatedVisibility(
                                    visible = showStreamingSend,
                                    enter = fadeIn(tween(140)) + scaleIn(tween(160), initialScale = 0.78f) + expandHorizontally(tween(160)),
                                    exit = fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.78f) + shrinkHorizontally(tween(140)),
                                ) {
                                    SecondaryStopButton(
                                        backgroundColor = flatPalette.surfaceMuted,
                                        foreground = flatPalette.textPrimary,
                                        stopping = stopRequested,
                                        onClick = handleStop,
                                    )
                                }

                                SendStopButton(
                                    showStop = showPrimaryStop,
                                    stopping = stopRequested,
                                    enabled = isStreaming || canSend,
                                    backgroundColor = sendButtonColor,
                                    stopForeground = flatPalette.accentForeground,
                                    sendForeground = if (canSend) {
                                        flatPalette.accentForeground
                                    } else {
                                        flatPalette.disabledForeground
                                    },
                                    sendContentDescription = if (isEditingMessage && preserveFollowingMessages) {
                                        stringResource(R.string.chat_save_message)
                                    } else {
                                        stringResource(R.string.chat_send)
                                    },
                                    onClick = {
                                        if (showPrimaryStop) {
                                            handleStop()
                                        } else {
                                            // 运行中点按发送即插话：不打断当前工具，下一模型回合注入；
                                            // 长按则排队，等当前任务结束后再作为新一轮发送。
                                            submitCurrentDraft(isStreaming)
                                        }
                                    },
                                    onLongClick = if (showStreamingSend) {
                                        {
                                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                            submitCurrentDraft(false)
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                        }
                    },
                ) { measurables, constraints ->
                    val maxW = constraints.maxWidth
                    val loose = constraints.copy(minWidth = 0, minHeight = 0)
                    // 先量右侧图标组，再把左侧限制在剩余宽度内测量：
                    // 思考胶囊在剩余宽内收缩省略，左右 bounds 永不重叠
                    // （旧版左右各按固有宽测量、分别贴边，缩放最大时中间重叠）。
                    val rightPlaceable = measurables[2].measure(loose)
                    val leftMaxWidth = allocateInputActionWidths(
                        availableWidth = maxW,
                        leftIntrinsicWidth = maxW,
                        rightIntrinsicWidth = rightPlaceable.width,
                    ).first
                    val leftPlaceable = measurables[1].measure(
                        loose.copy(maxWidth = leftMaxWidth),
                    )
                    if (!isFlatExpanded) {
                        val inputWidth = (maxW - leftPlaceable.width - rightPlaceable.width).coerceAtLeast(0)
                        val inputPlaceable = measurables[0].measure(
                            constraints.copy(minWidth = inputWidth, maxWidth = inputWidth, minHeight = 0),
                        )
                        val minCollapsedHeight = 40.dp.roundToPx()
                        val totalH = maxOf(minCollapsedHeight, leftPlaceable.height, inputPlaceable.height, rightPlaceable.height)
                        layout(maxW, totalH) {
                            // 底部按键贴底不动，拖高只长输入区（1.7.7）。
                            leftPlaceable.placeRelative(0, totalH - leftPlaceable.height)
                            inputPlaceable.placeRelative(leftPlaceable.width, 0)
                            rightPlaceable.placeRelative(maxW - rightPlaceable.width, totalH - rightPlaceable.height)
                        }
                    } else {
                        val inputPlaceable = measurables[0].measure(
                            constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = 0),
                        )
                        val rowGap = 4.dp.roundToPx()
                        val bottomH = maxOf(leftPlaceable.height, rightPlaceable.height)
                        val totalH = inputPlaceable.height + rowGap + bottomH
                        layout(maxW, totalH) {
                            inputPlaceable.placeRelative(0, 0)
                            val bottomY = inputPlaceable.height + rowGap
                            leftPlaceable.placeRelative(0, bottomY + (bottomH - leftPlaceable.height) / 2)
                            rightPlaceable.placeRelative(maxW - rightPlaceable.width, bottomY + (bottomH - rightPlaceable.height) / 2)
                        }
                    }
                }
            } else {
                val inputClickSource = remember { MutableInteractionSource() }
                Column(
                    modifier = containerModifier
                        .clickable(
                            interactionSource = inputClickSource,
                            indication = null,
                        ) {
                            focusRequester.requestFocus()
                            keyboard?.show()
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    inputBoxContent(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 36.dp + inputExtraHeightDp.dp)
                            .padding(horizontal = 6.dp, vertical = 5.dp),
                    )

                    CompositionLocalProvider(LocalDensity provides actionDensity) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isEditingMessage) {
                            IconButton(
                                onClick = onCancelMessageEdit,
                                minWidth = ChatInputActionSize,
                                minHeight = ChatInputActionSize,
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Glass.Close,
                                    contentDescription = stringResource(R.string.ui_cancel_edit_c698df),
                                    modifier = Modifier.size(ChatInputActionIconSize),
                                    tint = MiuixTheme.colorScheme.onSurface,
                                )
                            }
                        } else {
                            AgentAttachmentPickerButton(
                                glassBackdrop = glassBackdrop,
                                inputContainerTopPx = inputContainerTopPx,
                                onAttachImage = onAttachImage,
                                onAttachFiles = onAttachFiles,
                                onAttachFolder = onAttachFolder,
                                onAttachFilePath = onAttachFilePath,
                            )

                            Spacer(modifier = Modifier.width(2.dp))

                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                SkillPickerButton(onInsertText = insertSkillText)
                            }

                            Spacer(modifier = Modifier.width(2.dp))

                            if (availableReasoningEfforts.isNotEmpty()) {
                                ThinkingEffortChip(
                                    effort = reasoningEffort,
                                    options = availableReasoningEfforts,
                                    enabled = !isStreaming,
                                    glassBackdrop = glassBackdrop,
                                    inputContainerTopPx = inputContainerTopPx,
                                    onEffortChange = onReasoningEffortChange,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            PromptEnhanceButton(
                                enhancing = promptEnhancing,
                                enhanced = promptEnhanced != null &&
                                    textFieldState.text.toString() == promptEnhanced,
                                onClick = togglePromptEnhance,
                            )
                        }
                        Spacer(modifier = Modifier.width(2.dp))

                        if (showContextUsage && contextUsage.contextTokens != null) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                AgentContextUsageButton(
                                    usage = contextUsage,
                                    inputContainerTopPx = inputContainerTopPx,
                                    onCompact = onCompactContext,
                                    canCompact = canCompactContext && !isStreaming,
                                    onOpenTokenUsageDashboard = onOpenTokenUsageDashboard,
                                )
                            }
                            Spacer(modifier = Modifier.width(2.dp))
                        }

                        if (recognitionEnabled) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                SpeechDictationButton(
                                    controller = dictation,
                                    enabled = !isCompacting,
                                    holdCancelling = holdCancelling,
                                    onHoldCancellingChange = { holdCancelling = it },
                                )
                            }
                            Spacer(modifier = Modifier.width(2.dp))
                        }

                        val showStreamingSend = isStreaming && !isCompacting && canSend
                        val submitCurrentDraft: (Boolean) -> Unit = { interrupt ->
                            if (canSend) {
                                dictation.cancel()
                                val submittedText = textFieldState.text.toString()
                                textFieldState.clearText()
                                if (interrupt) {
                                    onInterruptAndSubmit(submittedText)
                                } else {
                                    onSubmit(submittedText)
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = showStreamingSend,
                            enter = fadeIn(tween(140)) + scaleIn(tween(160), initialScale = 0.78f) + expandHorizontally(tween(160)),
                            exit = fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.78f) + shrinkHorizontally(tween(140)),
                        ) {
                            SecondaryStopButton(
                                backgroundColor = MiuixTheme.colorScheme.surfaceContainerHigh,
                                foreground = MiuixTheme.colorScheme.onSurface,
                                stopping = stopRequested,
                                onClick = handleStop,
                            )
                        }

                        val showPrimaryStop = isStreaming && !showStreamingSend
                        val ink = MiuixTheme.colorScheme.onSurface.copy(alpha = 1f)
                        val sendButtonColor = when {
                            showPrimaryStop -> MiuixTheme.colorScheme.onSurface
                            canSend -> MiuixTheme.colorScheme.primary
                            else -> ink.copy(alpha = if (isDark) 0.08f else 0.06f)
                        }
                        SendStopButton(
                            showStop = showPrimaryStop,
                            stopping = stopRequested,
                            enabled = isStreaming || canSend,
                            backgroundColor = sendButtonColor,
                            stopForeground = MiuixTheme.colorScheme.surface,
                            sendForeground = if (canSend) {
                                MiuixTheme.colorScheme.onPrimary
                            } else {
                                ink.copy(alpha = if (isDark) 0.28f else 0.24f)
                            },
                            sendContentDescription = if (isEditingMessage && preserveFollowingMessages) {
                                stringResource(R.string.chat_save_message)
                            } else {
                                stringResource(R.string.chat_send)
                            },
                            onClick = {
                                if (showPrimaryStop) {
                                    handleStop()
                                } else {
                                    // 运行中点按发送即插话；长按排队等任务结束（同扁平输入栏）。
                                    submitCurrentDraft(isStreaming)
                                }
                            },
                            onLongClick = if (showStreamingSend) {
                                {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    submitCurrentDraft(false)
                                }
                            } else {
                                null
                            },
                        )
                    }
                    }
                }
            }
            // 右上角拖拽把手（1.7.6）：上拉增高、下拉减小，无极震动随拖动量变化。
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(36.dp)
                    .pointerInput(Unit) {
                        var lastVibrateAt = 0L
                        detectVerticalDragGestures(
                            onDragEnd = {
                                promptContext.getSharedPreferences("chat_input", Context.MODE_PRIVATE)
                                    .edit().putFloat("extra_height_dp", inputExtraHeightDp).apply()
                            },
                        ) { change, dragAmount ->
                            change.consume()
                            val deltaDp = -dragAmount / density.density
                            inputExtraHeightDp =
                                (inputExtraHeightDp + deltaDp).coerceIn(0f, 320f)
                            val now = System.currentTimeMillis()
                            if (now - lastVibrateAt >= 32L && kotlin.math.abs(deltaDp) > 0.4f) {
                                lastVibrateAt = now
                                vibrateStepless(
                                    promptContext,
                                    (kotlin.math.abs(deltaDp) * 18f).toInt().coerceIn(12, 180),
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.TopEnd,
            ) {
                // 斜线拖拽纹（1.7.7 用户选定）：右上角三条斜线。
                // 2.1.9 定版：斜线颜色显示工具模式（全能蓝/开发橙/纯聊绿），取代加号圆点。
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    io.github.mangi.eta.config.Prefs.syncToolProfileState()
                }
                val toolProfileWire by io.github.mangi.eta.config.Prefs.toolProfileState
                    .collectAsStateWithLifecycle()
                val slashColor = toolProfileColor(toolProfileWire)
                androidx.compose.foundation.Canvas(
                    modifier = Modifier
                        .padding(top = 6.dp, end = 6.dp)
                        .size(16.dp),
                ) {
                    val color = slashColor.copy(alpha = 0.9f)
                    val stroke = 1.8.dp.toPx()
                    val cap = androidx.compose.ui.graphics.StrokeCap.Round
                    drawLine(color, androidx.compose.ui.geometry.Offset(size.width * 0.45f, size.height * 0.95f), androidx.compose.ui.geometry.Offset(size.width * 0.95f, size.height * 0.45f), stroke, cap)
                    drawLine(color, androidx.compose.ui.geometry.Offset(size.width * 0.15f, size.height * 0.95f), androidx.compose.ui.geometry.Offset(size.width * 0.95f, size.height * 0.15f), stroke, cap)
                    drawLine(color, androidx.compose.ui.geometry.Offset(size.width * 0.15f, size.height * 0.65f), androidx.compose.ui.geometry.Offset(size.width * 0.65f, size.height * 0.15f), stroke, cap)
                }
            }
        }
    }

}

/** 无极震动：振幅随拖动量连续变化（API 26+），旧设备退普通震动。 */
private fun vibrateStepless(context: Context, amplitude: Int) {
    runCatching {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator?.vibrate(
                VibrationEffect.createOneShot(12L, amplitude.coerceIn(1, 255)),
            )
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(10L)
        }
    }
}

/**
 * 提示词优化键（1.7.6）：魔法棒图标，点一下增强、再点一下恢复原文；
 * 增强中图标呼吸变淡，已增强态用主题色标注。
 */
@Composable
private fun PromptEnhanceButton(
    enhancing: Boolean,
    enhanced: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val alpha by animateFloatAsState(
        targetValue = if (enhancing) 0.35f else 1f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "prompt_enhance_alpha",
    )
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(CircleShape)
            .semantics {
                contentDescription = if (enhanced) "恢复原文" else "提示词优化"
            }
            .clickable(enabled = !enhancing, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer { this.alpha = alpha },
            tint = if (enhanced) {
                MiuixTheme.colorScheme.primary
            } else {
                MiuixTheme.colorScheme.onSurface
            },
        )
    }
}

/**
 * 发送/停止合一按键：两种状态共用同一布局槽位与视觉圆，切换只做 morph，
 * 输入栏不跳动、不改布局。停止态沿用现有圆底色，中心只留呼吸的圆角方块。
 * 热区 44dp 以溢出槽位的方式实现（槽位仍为 [slotSize]），视觉与占位不变。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SendStopButton(
    showStop: Boolean,
    stopping: Boolean = false,
    enabled: Boolean,
    backgroundColor: Color,
    stopForeground: Color,
    sendForeground: Color,
    sendContentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    visualSize: Dp = 36.dp,
    slotSize: Dp = 36.dp,
    onLongClick: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "send_stop_press_scale",
    )
    val animatedBackground by animateColorAsState(
        targetValue = backgroundColor,
        animationSpec = tween(durationMillis = SendStopTransitionMillis, easing = FastOutSlowInEasing),
        label = "send_stop_background",
    )
    val animatedSendForeground by animateColorAsState(
        targetValue = sendForeground,
        animationSpec = tween(durationMillis = SendStopTransitionMillis, easing = FastOutSlowInEasing),
        label = "send_stop_send_foreground",
    )
    val label = if (showStop) stringResource(R.string.chat_stop) else sendContentDescription
    val glyphScale = visualSize / 32.dp
    Box(
        modifier = modifier.size(slotSize),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .requiredSize(SendStopHotSize)
                .clip(CircleShape)
                .semantics { contentDescription = label }
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onLongClick = onLongClick,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(visualSize)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                    }
                    .clip(CircleShape)
                    .background(animatedBackground),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = showStop,
                    transitionSpec = {
                        (fadeIn(tween(SendStopTransitionMillis, easing = FastOutSlowInEasing)) +
                            scaleIn(
                                tween(SendStopTransitionMillis, easing = FastOutSlowInEasing),
                                initialScale = 0.3f,
                            )).togetherWith(
                            fadeOut(tween(150, easing = FastOutSlowInEasing)) +
                                scaleOut(
                                    tween(200, easing = FastOutSlowInEasing),
                                    targetScale = 0.3f,
                                ),
                        )
                    },
                    label = "send_stop_morph",
                ) { stop ->
                    // 两态内容同为固定尺寸盒，morph 期间图标中心不漂移。
                    Box(
                        modifier = Modifier.size(20.dp * glyphScale),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (stop) {
                            StopGlyph(color = stopForeground, scale = glyphScale, breathing = !stopping)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp * glyphScale),
                                tint = animatedSendForeground,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 生成中且已输入新草稿时与发送键并排的次级停止键：视觉圆与主按键同为 32dp，
 * 用弱化底色区分主次；槽位保持原 40dp，热区溢出扩到 44dp，布局不跳动。
 */
@Composable
private fun SecondaryStopButton(
    backgroundColor: Color,
    foreground: Color,
    onClick: () -> Unit,
    stopping: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "secondary_stop_press_scale",
    )
    val label = stringResource(R.string.chat_stop)
    Box(
        modifier = modifier.size(ChatInputActionSize),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .requiredSize(SendStopHotSize)
                .clip(CircleShape)
                .semantics { contentDescription = label }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                    }
                    .clip(CircleShape)
                    .background(backgroundColor),
                contentAlignment = Alignment.Center,
            ) {
                StopGlyph(color = foreground, breathing = !stopping)
            }
        }
    }
}

/** 停止字形：只留中心圆角方块呼吸缩放（无转圈/轨道/波纹），生成中一眼可见。 */
@Composable
private fun StopGlyph(
    color: Color,
    scale: Float = 1f,
    breathing: Boolean = true,
) {
    val transition = rememberInfiniteTransition(label = "stop_square")
    // 单程 550ms 往返，完整呼吸周期约 1.1s，缓入缓出。
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "stop_square_breath",
    )
    Box(
        modifier = Modifier
            .size(11.dp * scale)
            .graphicsLayer {
                // 缩放走 graphicsLayer 不改布局尺寸，呼吸与发送↔停止 morph 都不跳动。
                // 已点击停止、等待收尾时停呼吸并变暗：与运行中呼吸态一眼可分，
                // 用户能确认点击已生效，而不是对着无变化的按键反复点。
                val squareScale = if (breathing) 0.82f + 0.26f * breath else 0.82f
                scaleX = squareScale
                scaleY = squareScale
                alpha = if (breathing) 0.75f + 0.25f * breath else 0.45f
            }
            .clip(RoundedCornerShape(3.dp * scale))
            .background(color),
    )
}
/** 竖直滑杆位置（0=底/最低档，1=顶/最高档）映射到档位下标，四舍五入吸附。 */
internal fun thinkingEffortIndexForFraction(fraction: Float, optionCount: Int): Int {
    if (optionCount <= 1) return 0
    return (fraction.coerceIn(0f, 1f) * (optionCount - 1) + 0.5f).toInt()
        .coerceIn(0, optionCount - 1)
}

/** 思考强度滑杆淡入/淡出时长：出现与消失都走淡化，不闪现、不硬切。 */
private const val ThinkingSliderFadeInMillis = 200
private const val ThinkingSliderFadeOutMillis = 180

/**
 * 思考强度八档颜色（2.2.1 定版：思考键底色固定不变，原子图案与滑杆滑块同走八档色）：
 * 关闭全灰、中间实色层层递进加深 iOS 蓝、超高为标准 iOS 蓝 007AFF、最高 iOS 蓝荧光 0A84FF（另加光晕，滑杆圆点/刻度同步同色）。
 * 按档位本身取色而非滑杆比例：模型只支持部分档位时颜色仍与档位一一对应。
 */
internal fun thinkingEffortColor(effort: ReasoningEffort): Color = when (effort) {
    ReasoningEffort.OFF -> Color(0xFF8E8E93)
    ReasoningEffort.DEFAULT -> Color(0xFF7E97AD)
    ReasoningEffort.MINIMAL -> Color(0xFF6B9CC4)
    ReasoningEffort.LOW -> Color(0xFF4E97DB)
    ReasoningEffort.MEDIUM -> Color(0xFF2F8FE8)
    ReasoningEffort.HIGH -> Color(0xFF1485F2)
    ReasoningEffort.XHIGH -> Color(0xFF007AFF)
    ReasoningEffort.MAX -> Color(0xFF0A84FF) // iOS 蓝荧光（非青蓝），光晕见 isMax
}

/**
 * 思考强度小圆键（2.1.7 定版，废除长文字胶囊；2.1.8 更正图案用回原版原子）：
 * 与相邻图标同大 36dp 永不挤压；点击上方竖起竖直滑杆（刻度点），上下滑动切档每档震动，
 * 松手/点外部收起，滑杆出现与消失均淡入淡出。圆底固定与相邻按键同款底色、不随档位变色，
 * 内部原版原子图案（R.drawable.ic_atom）按八档变色（见 [thinkingEffortColor]）：
 * 关闭全灰，中间层层递进加深 iOS 蓝，最大档荧光另加光晕。
 * 档位经 onEffortChange 持久化，与原思考强度设置同步。
 */
@Composable
private fun ThinkingEffortChip(
    effort: ReasoningEffort,
    options: List<ReasoningEffort>,
    enabled: Boolean,
    glassBackdrop: Backdrop?,
    inputContainerTopPx: Float,
    onEffortChange: (ReasoningEffort) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 滑杆淡入淡出：transition 驱动 AnimatedVisibility，mounted 保证淡出播完才卸 Popup；
    // 淡出中途再点开直接反向淡入，不闪断。
    val sliderTransition = remember { MutableTransitionState(false) }
    var sliderMounted by remember { mutableStateOf(false) }
    fun openSlider() {
        sliderMounted = true
        sliderTransition.targetState = true
    }
    fun closeSlider() {
        sliderTransition.targetState = false
    }
    LaunchedEffect(sliderTransition.currentState, sliderTransition.targetState) {
        if (!sliderTransition.currentState && !sliderTransition.targetState) {
            sliderMounted = false
        }
    }
    val interactive = enabled && options.size > 1
    val haptic = LocalHapticFeedback.current
    val colors = MiuixTheme.colorScheme
    val tierColor = thinkingEffortColor(effort)
    val isMax = effort == ReasoningEffort.MAX
    // 圆底固定不变、原子图案走八档色，切档平滑过渡。
    val iconTint by animateColorAsState(
        targetValue = tierColor,
        animationSpec = tween(durationMillis = 220),
        label = "thinking_icon",
    )
    LaunchedEffect(interactive) { if (!interactive) closeSlider() }
    val accessibilityLabel = stringResource(R.string.chat_reasoning_effort, effort.shortLabel())
    val density = LocalDensity.current
    val liftUp = with(density) { (-44).dp.roundToPx() }

    Box(modifier = modifier.size(36.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .then(
                    if (isMax) {
                        // 最高档光晕：荧光蓝柔光溢出圆底；其余档位无光晕。
                        Modifier.shadow(
                            elevation = 12.dp,
                            shape = CircleShape,
                            ambientColor = tierColor.copy(alpha = 0.65f),
                            spotColor = tierColor.copy(alpha = 0.65f),
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(CircleShape)
                // 底色固定：与相邻圆键同款，不随思考档位变色。
                .background(colors.surfaceContainerHigh, CircleShape)
                .clickable(enabled = interactive, role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (sliderTransition.targetState) closeSlider() else openSlider()
                }
                .semantics { contentDescription = accessibilityLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(R.drawable.ic_atom),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = iconTint,
            )
        }
        if (sliderMounted) {
            Popup(
                alignment = Alignment.BottomCenter,
                offset = IntOffset(0, liftUp),
                onDismissRequest = { closeSlider() },
                properties = PopupProperties(focusable = true),
            ) {
                AnimatedVisibility(
                    visibleState = sliderTransition,
                    enter = fadeIn(animationSpec = tween(durationMillis = ThinkingSliderFadeInMillis)),
                    exit = fadeOut(animationSpec = tween(durationMillis = ThinkingSliderFadeOutMillis)),
                ) {
                    ThinkingEffortVerticalSlider(
                        effort = effort,
                        options = options,
                        onEffortChange = onEffortChange,
                        onRelease = { closeSlider() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ThinkingEffortVerticalSlider(
    effort: ReasoningEffort,
    options: List<ReasoningEffort>,
    onEffortChange: (ReasoningEffort) -> Unit,
    onRelease: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val tierColor = thinkingEffortColor(effort)
    val isMax = effort == ReasoningEffort.MAX
    // 滑块实心色与按钮原子图案同走八档色，切档平滑过渡。
    val thumbColor by animateColorAsState(
        targetValue = tierColor,
        animationSpec = tween(durationMillis = 220),
        label = "thinking_thumb",
    )
    val selectedIndex = options.indexOf(effort).coerceAtLeast(0)
    val fraction = if (options.size <= 1) 0f else selectedIndex.toFloat() / (options.size - 1)
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 180),
        label = "thinking_vertical_fraction",
    )
    val trackHeight = 176.dp
    val currentEffort by rememberUpdatedState(effort)
    val currentOnChange by rememberUpdatedState(onEffortChange)
    Column(
        modifier = Modifier
            .width(92.dp)
            .shadow(
                elevation = if (isMax) 18.dp else 10.dp,
                shape = RoundedCornerShape(24.dp),
                ambientColor = if (isMax) tierColor.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.18f),
                spotColor = if (isMax) tierColor.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.18f),
            )
            .clip(RoundedCornerShape(24.dp))
            .background(colors.surface, RoundedCornerShape(24.dp))
            .border(0.5.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(24.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = effort.shortLabel(),
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            // 档位文字与原子图案同色系；极低/低的淡蓝作文字太浅，压深一档保证可读。
            color = when (effort) {
                ReasoningEffort.OFF -> colors.onSurface.copy(alpha = 0.55f)
                ReasoningEffort.MINIMAL -> Color(0x4D0A84FF)
                ReasoningEffort.LOW -> Color(0x660A84FF)
                else -> tierColor
            },
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(trackHeight)
                .pointerInput(options) {
                    val thumbRadiusPx = 15.dp.toPx()
                    fun applyAt(y: Float) {
                        val usable = (size.height - thumbRadiusPx * 2).coerceAtLeast(1f)
                        val f = 1f - ((y - thumbRadiusPx) / usable).coerceIn(0f, 1f)
                        val idx = thinkingEffortIndexForFraction(f, options.size)
                        if (options[idx] != currentEffort) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnChange(options[idx])
                        }
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        down.consume()
                        applyAt(down.position.y)
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            applyAt(change.position.y)
                        }
                        onRelease()
                    }
                },
        ) {
            // 轨道：整段浅灰，档位只由滑块位置与颜色表意，不做彩色填充。
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(10.dp)
                    .height(trackHeight - 24.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.onSurface.copy(alpha = if (isDark) 0.18f else 0.12f)),
            )
            // 档位刻度点（右侧）：已达档显示该档自身颜色，未达灰。
            options.forEachIndexed { index, option ->
                val tickFraction = if (options.size <= 1) 0f else index.toFloat() / (options.size - 1)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(
                            x = 18.dp,
                            y = 12.dp + (trackHeight - 24.dp) * (1f - tickFraction) - 3.dp,
                        )
                        .size(6.dp)
                        .background(
                            if (index <= selectedIndex) {
                                thinkingEffortColor(option)
                            } else {
                                colors.onSurface.copy(alpha = 0.22f)
                            },
                            CircleShape,
                        ),
                )
            }
            // 滑块：实心圆点与原子图案同色，白描边与浅灰轨道分开，最高档加荧光蓝光晕。
            // 位置按档位均分：不思考在最底、最高在最顶，八档等距。
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (trackHeight - 24.dp) * (1f - animatedFraction))
                    .size(30.dp)
                    .then(
                        if (isMax) {
                            Modifier.shadow(
                                elevation = 14.dp,
                                shape = CircleShape,
                                ambientColor = tierColor.copy(alpha = 0.8f),
                                spotColor = tierColor.copy(alpha = 0.8f),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clip(CircleShape)
                    .background(thumbColor, CircleShape)
                    .border(2.dp, colors.surface, CircleShape),
            )
        }
    }
}

@Composable
private fun PendingImageStrip(
    images: List<PendingImageUi>,
    onRemoveImage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val imagePreviewer = LocalChatImagePreviewer.current
    val itemBounds = remember { HashMap<String, Rect>() }
    var previousCount by remember { mutableIntStateOf(images.size) }
    LaunchedEffect(images.size) {
        if (images.size > previousCount && images.isNotEmpty()) {
            listState.animateScrollToItem(images.lastIndex)
        }
        previousCount = images.size
    }
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(
            items = images,
            key = { _, item -> item.id },
        ) { index, image ->
            Box(
                modifier = Modifier
                    .animateItem(
                        fadeInSpec = null,
                        placementSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                        fadeOutSpec = tween(durationMillis = 120),
                    )
                    .attachmentItemEntrance()
                    .size(64.dp)
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) itemBounds[image.id] = coords.boundsInWindow()
                    }
                    .graphicsLayer {
                        alpha = if (imagePreviewer?.isPresenting(PendingImagesGroupKey, index) == true) 0f else 1f
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .border(
                        width = 0.5.dp,
                        color = MiuixTheme.colorScheme.outline.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .then(
                        if (imagePreviewer != null) {
                            Modifier.clickable {
                                imagePreviewer.open(
                                    images = images.map { it.dataUrl },
                                    initialIndex = index,
                                    groupKey = PendingImagesGroupKey,
                                    sourceBoundsProvider = { page -> images.getOrNull(page)?.let { itemBounds[it.id] } },
                                    sourceCornerRadius = 12.dp,
                                )
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                rememberDataUrlBitmap(image.dataUrl)?.let { bitmap ->
                    Image(
                        bitmap = bitmap,
                        contentDescription = stringResource(R.string.chat_view_image),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                // 可见圆点保持小巧，触控区放大到右上角 32dp，避免误触缩略图。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(32.dp)
                        .clickable(interactionSource = null, indication = null) { onRemoveImage(image.id) },
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(4.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.ui_remove_image_089db3),
                            modifier = Modifier.size(11.dp),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

private const val PendingImagesGroupKey = "pending_images_strip"

@Composable
private fun QuotedMessageBar(
    quote: QuotedMessageUi,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    val shape = RoundedCornerShape(16.dp)
    val roleLabel = stringResource(
        if (quote.role == "user") R.string.chat_quote_role_user else R.string.chat_quote_role_assistant,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.surfaceElevated, shape)
            .border(0.5.dp, palette.borderSubtle, shape)
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(2.5.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(MiuixTheme.colorScheme.primary),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = roleLabel,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MiuixTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = quote.preview,
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp),
                color = palette.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onClear),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.chat_quote_clear),
                modifier = Modifier.size(15.dp),
                tint = palette.textSecondary,
            )
        }
    }
}


/** 把外部插入文本追加到草稿末尾并把光标移到末尾（会话引用、快捷片段共用）。 */
private fun appendDraftText(state: TextFieldState, text: String) {
    val current = state.text.toString()
    val separator = if (current.isBlank() || current.endsWith("\n")) "" else "\n"
    state.setTextAndPlaceCursorAtEnd(current + separator + text)
}
