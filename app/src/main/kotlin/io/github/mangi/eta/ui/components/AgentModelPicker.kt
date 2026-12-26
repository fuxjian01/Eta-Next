package io.github.mangi.eta.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.ChatBackgroundType
import io.github.mangi.eta.data.model.ChatChromeStyle
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.app.LocalGlassPageBackdrop
import io.github.mangi.eta.ui.components.chat.shell.ChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.LocalChatShellMode
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.chat.shell.resolveFlatChromeBorderBrush
import io.github.mangi.eta.ui.components.chat.shell.resolveFlatChromeFillAlpha
import io.github.mangi.eta.ui.model.AgentModelOptionUi
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import io.github.mangi.eta.ui.model.filterGroups
import io.github.mangi.eta.ui.model.modelCount
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Check
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleDropShadow
import io.github.mangi.eta.ui.components.chat.balanceCapsuleShadowOutsets
import androidx.compose.ui.graphics.graphicsLayer

/**
 * 聊天首页顶栏的复合标题与模型切换入口：
 * - 新对话：居中呈现轻盈的模型胶囊 `[ ✦ 模型名 ▾ ]`
 * - 对话进行中：上行会话标题，下行紧凑模型副标题，整块可点切换模型
 * - 角色对话：左侧头像直达角色详情，右侧双行展示会话标题（无标题时回落角色名）与当前模型
 */
@Composable
internal fun AgentTopBarChatHeader(
    conversationTitle: String?,
    character: RoleplayChatUi?,
    state: AgentModelPickerUiState,
    isStreaming: Boolean,
    onModelSelected: (String) -> Unit,
    onOpenCharacter: () -> Unit,
    modifier: Modifier = Modifier,
    reasoningEffort: ReasoningEffort = ReasoningEffort.DEFAULT,
    availableReasoningEfforts: List<ReasoningEffort> = emptyList(),
    onReasoningEffortChange: (ReasoningEffort) -> Unit = {},
) {
    var showPopup by remember { mutableStateOf(false) }
    var showSheet by remember { mutableStateOf(false) }
    var sheetSession by remember { mutableIntStateOf(0) }
    val selected = state.selectedModel
    val enabled = !isStreaming && state.providerGroups.isNotEmpty()
    val canTriggerPicker = enabled && !state.isChanging
    LaunchedEffect(enabled) {
        if (!enabled) {
            showPopup = false
            showSheet = false
        }
    }

    val currentModel = selected?.displayName ?: stringResource(R.string.model_not_selected)
    val showReasoningControl = availableReasoningEfforts.size > 1
    val displayModelWithEffort = if (showReasoningControl) {
        "$currentModel · ${reasoningEffort.shortLabel()}"
    } else {
        currentModel
    }
    val switchModelDescription = stringResource(R.string.model_switch_current, displayModelWithEffort)
    val popupAnchor = rememberGlassPopupAnchor()
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val ink = MiuixTheme.colorScheme.onSurface.copy(alpha = 1f)
    val subtitleColor = ink.copy(alpha = if (isDark) 0.56f else 0.52f)
    val chevronColor = ink.copy(alpha = if (isDark) 0.46f else 0.42f)
    val interactionSource = remember { MutableInteractionSource() }
    val pageBackdrop = LocalGlassPageBackdrop.current
    val appearance = LocalAppearanceSettings.current
    val chatBg = appearance.chatBackground
    val isFlatMode = LocalChatShellMode.current == ChatShellMode.FlatMinimal
    val useLiquidGlassPill = isFlatMode &&
        appearance.chatChromeStyle == ChatChromeStyle.LIQUID_GLASS &&
        pageBackdrop != null &&
        isRuntimeShaderSupported()
    val hasCustomBg = isFlatMode && chatBg.type != ChatBackgroundType.NONE
    val useFloatingTitleShadow = isFlatMode && !useLiquidGlassPill && chatBg.type == ChatBackgroundType.CUSTOM_IMAGE
    val headerTextShadow = if (useFloatingTitleShadow) {
        Shadow(
            color = if (isDark) Color.Black.copy(alpha = 0.50f) else Color.White.copy(alpha = 0.72f),
            blurRadius = 8f,
        )
    } else {
        null
    }
    val liquidPillShape = remember { GlassShape(22.dp) }
    val headerPillModifier = if (useLiquidGlassPill) {
        Modifier
            .clip(RoundedCornerShape(22.dp))
            .glassPanel(
                backdrop = pageBackdrop,
                shape = liquidPillShape,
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
            .padding(horizontal = 14.dp, vertical = 5.dp)
    } else {
        Modifier
    }

    val triggerModelPicker: () -> Unit = {
        if (canTriggerPicker) {
            if (state.modelCount <= ModelPopupLimit) {
                showPopup = true
            } else {
                sheetSession += 1
                showSheet = true
            }
        }
    }

    Box(modifier = modifier) {
        when {
            character != null -> {
                val avatarInteractionSource = remember { MutableInteractionSource() }
                val avatarBorderColor = if (isDark) {
                    Color.White.copy(alpha = 0.14f)
                } else {
                    Color.Black.copy(alpha = 0.08f)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = headerPillModifier,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .glassPress(avatarInteractionSource, enabled = true)
                            .clickable(
                                interactionSource = avatarInteractionSource,
                                indication = null,
                                role = Role.Button,
                                onClick = onOpenCharacter,
                            )
                            .semantics { contentDescription = character.characterName }
                            .padding(2.dp),
                    ) {
                        CharacterAvatar(
                            name = character.characterName,
                            avatarPath = character.avatarPath,
                            size = 28.dp,
                            shape = CircleShape,
                            borderWidth = 0.5.dp,
                            borderColor = avatarBorderColor,
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .glassPopupAnchor(
                                anchor = popupAnchor,
                                cornerRadius = 10.dp,
                            )
                            .clip(RoundedCornerShape(10.dp))
                            .glassPress(interactionSource, enabled = enabled)
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                enabled = enabled,
                                role = Role.Button,
                                onClick = triggerModelPicker,
                            )
                            .semantics { contentDescription = switchModelDescription }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    ) {
                        val headerTitle = conversationTitle?.takeIf(String::isNotBlank) ?: character.characterName
                        Text(
                            text = headerTitle,
                            style = MiuixTheme.textStyles.body1.copy(
                                fontSize = 15.5.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                shadow = headerTextShadow,
                            ),
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ModelSubtitleRow(
                            selected = selected,
                            modelName = displayModelWithEffort,
                            textColor = subtitleColor,
                            chevronColor = chevronColor,
                            showChevron = enabled,
                            textShadow = headerTextShadow,
                        )
                    }
                }
            }

            !conversationTitle.isNullOrBlank() -> {
                val pillCorner = if (useLiquidGlassPill) 22.dp else 12.dp
                val pillContainerModifier = if (useLiquidGlassPill) {
                    Modifier
                        .glassPopupAnchor(
                            anchor = popupAnchor,
                            cornerRadius = pillCorner,
                        )
                        .clip(RoundedCornerShape(pillCorner))
                        .glassPanel(
                            backdrop = pageBackdrop,
                            shape = liquidPillShape,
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
                } else {
                    Modifier
                        .glassPopupAnchor(
                            anchor = popupAnchor,
                            cornerRadius = pillCorner,
                        )
                        .clip(RoundedCornerShape(pillCorner))
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = pillContainerModifier
                        .glassPress(interactionSource, enabled = enabled)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onClick = triggerModelPicker,
                        )
                        .semantics { contentDescription = switchModelDescription }
                        .padding(
                            horizontal = if (useLiquidGlassPill) 18.dp else 10.dp,
                            vertical = if (useLiquidGlassPill) 5.dp else 3.dp,
                        ),
                ) {
                    Text(
                        text = conversationTitle,
                        style = MiuixTheme.textStyles.body1.copy(
                            fontSize = 15.5.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            shadow = headerTextShadow,
                        ),
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ModelSubtitleRow(
                        selected = selected,
                        modelName = displayModelWithEffort,
                        textColor = subtitleColor,
                        chevronColor = chevronColor,
                        showChevron = enabled,
                        textShadow = headerTextShadow,
                    )
                }
            }

            else -> {
                val pillShape = GlassShape(20.dp)
                val emptyCapsuleBgModifier = if (!useLiquidGlassPill && hasCustomBg) {
                    val palette = rememberFlatChatPalette()
                    val fillColor = palette.surfaceElevated.copy(alpha = resolveFlatChromeFillAlpha(chatBg, palette.isDark))
                    Modifier
                        // 阴影统一（2.1.8）：余额胶囊同款同参数原样。
                        .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                        .balanceCapsuleDropShadow(cornerRadius = 20.dp, elevationDp = 6f)
                        .clip(CircleShape)
                        .background(fillColor, CircleShape)
                        .border(0.75.dp, resolveFlatChromeBorderBrush(palette, hasCustomBg = true), CircleShape)
                } else {
                    Modifier.glassPanel(
                        backdrop = pageBackdrop,
                        shape = pillShape,
                        style = GlassDefaults.style(isDark),
                        material = GlassMaterials.puredThinGlass(isDark),
                        stroke = GlassEdgeStrokes.forTheme(
                            isDark = isDark,
                            light = GlassEdgeStrokes.SmallLight,
                            dark = GlassEdgeStrokes.SmallDark,
                        ),
                        shadow = GlassShadows.Regular, // 阴影统一（2.1.8）：与余额胶囊同参数
                        shading = false,
                        fallback = Modifier
                            .clip(CircleShape)
                            .background(GlassTopAppBarDefaults.buttonFill()),
                    )
                }
                val capsuleModifier = Modifier
                    .heightIn(min = 40.dp)
                    .glassPress(interactionSource, enabled = enabled)
                    .then(emptyCapsuleBgModifier)
                    .padding(start = 13.dp, end = if (enabled) 10.dp else 14.dp, top = 8.dp, bottom = 8.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .glassPopupAnchor(
                            anchor = popupAnchor,
                            cornerRadius = 20.dp,
                            floating = true,
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onClick = triggerModelPicker,
                        )
                        .semantics { contentDescription = switchModelDescription }
                        .then(capsuleModifier),
                ) {
                    ModelBrandMark(
                        modelId = selected?.modelId,
                        sourceType = selected?.providerSourceType,
                        size = 15.dp,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = displayModelWithEffort,
                        style = MiuixTheme.textStyles.body2.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 212.dp),
                    )
                    if (enabled) {
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = chevronColor,
                        )
                    }
                }
            }
        }

        val overlayBackdrop = currentGlassOverlayBackdrop() ?: pageBackdrop
        val select = rememberConfirmedSelection { modelId ->
            showPopup = false
            if (modelId != null) onModelSelected(modelId)
        }
        val selectedId = select.pending?.let { it.modelId } ?: state.selectedModel?.id
        val showGroupLabels = state.providerGroups.size > 1

        TopLayer {
            GlassTransformPopup(
                show = showPopup,
                onDismissRequest = { showPopup = false },
                anchor = popupAnchor,
                backdrop = overlayBackdrop,
                sizing = GlassPopupSizing(
                    minWidth = if (showReasoningControl) 288.dp else ModelPopupWidth,
                    maxWidth = 320.dp,
                    maxHeight = 420.dp,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                anchorContent = {
                    when {
                        character != null -> {
                            val headerTitle = conversationTitle?.takeIf(String::isNotBlank) ?: character.characterName
                            Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)) {
                                Text(
                                    text = headerTitle,
                                    style = MiuixTheme.textStyles.body1.copy(
                                        fontSize = 15.5.sp,
                                        lineHeight = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ModelSubtitleRow(
                                    selected = selected,
                                    modelName = displayModelWithEffort,
                                    textColor = subtitleColor,
                                    chevronColor = chevronColor,
                                    showChevron = enabled,
                                )
                            }
                        }
                        !conversationTitle.isNullOrBlank() -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = conversationTitle,
                                    style = MiuixTheme.textStyles.body1.copy(
                                        fontSize = 15.5.sp,
                                        lineHeight = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ModelSubtitleRow(
                                    selected = selected,
                                    modelName = displayModelWithEffort,
                                    textColor = subtitleColor,
                                    chevronColor = chevronColor,
                                    showChevron = enabled,
                                )
                            }
                        }
                        else -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .padding(start = 13.dp, end = if (enabled) 10.dp else 14.dp, top = 8.dp, bottom = 8.dp),
                            ) {
                                ModelBrandMark(
                                    modelId = selected?.modelId,
                                    sourceType = selected?.providerSourceType,
                                    size = 15.dp,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = displayModelWithEffort,
                                    style = MiuixTheme.textStyles.body2.copy(
                                        fontSize = 14.sp,
                                        lineHeight = 18.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 212.dp),
                                )
                                if (enabled) {
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = chevronColor,
                                    )
                                }
                            }
                        }
                    }
                },
            ) {
                state.providerGroups.forEachIndexed { groupIndex, group ->
                    if (showGroupLabels && groupIndex > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(
                                horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                                vertical = GlassPopupDefaults.DividerPaddingVertical,
                            ),
                            thickness = GlassPopupDefaults.DividerThickness,
                        )
                    }
                    group.models.forEach { model ->
                        GlassModelPopupItem(
                            model = model,
                            summary = if (showGroupLabels) group.providerName else null,
                            selected = model.id == selectedId,
                            onClick = { select(model.id) },
                        )
                    }
                }
                if (showReasoningControl) {
                    HorizontalDivider(
                        modifier = Modifier.padding(
                            horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                            vertical = GlassPopupDefaults.DividerPaddingVertical,
                        ),
                        thickness = GlassPopupDefaults.DividerThickness,
                    )
                    ReasoningDepthBar(
                        effort = reasoningEffort,
                        options = availableReasoningEfforts,
                        enabled = enabled,
                        onSelect = onReasoningEffortChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }

        GlassBottomSheet(
            show = showSheet,
            backdrop = overlayBackdrop,
            progressiveBlur = false,
            title = stringResource(R.string.model_picker_title),
            onDismissRequest = { showSheet = false },
            insideMargin = DpSize(0.dp, 0.dp),
        ) { _ ->
            key(sheetSession) {
                ModelSheetContent(
                    state = state,
                    reasoningEffort = reasoningEffort,
                    availableReasoningEfforts = availableReasoningEfforts,
                    onReasoningEffortChange = onReasoningEffortChange,
                    onModelSelected = { modelId ->
                        showSheet = false
                        onModelSelected(modelId)
                    },
                )
            }
        }
    }
}

@Composable
private fun GlassModelPopupItem(
    model: AgentModelOptionUi,
    summary: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressedColor = GlassPopupDefaults.itemPressedColor()
    val pressFill by animateColorAsState(
        targetValue = if (pressed) pressedColor else Color.Transparent,
        animationSpec = if (pressed) MotionTokens.fast() else MotionTokens.exit(),
        label = "glassModelPopupItemPress",
    )
    val selectedColor = MiuixTheme.colorScheme.primary
    val textColor = if (selected) selectedColor else MiuixTheme.colorScheme.onSurfaceContainer
    val summaryColor = MiuixTheme.colorScheme.onSurfaceContainerVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = GlassPopupDefaults.ItemMinHeight)
            .padding(horizontal = GlassPopupDefaults.ItemPressInset)
            .drawBehind {
                drawRoundRect(
                    color = pressFill,
                    cornerRadius = CornerRadius(GlassPopupDefaults.ItemPressRadius.toPx()),
                )
            }
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(
                horizontal = GlassPopupDefaults.ItemPaddingHorizontal - GlassPopupDefaults.ItemPressInset,
                vertical = GlassPopupDefaults.ItemPaddingVertical,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelBrandMark(
            modelId = model.modelId,
            sourceType = model.providerSourceType,
            size = 20.dp,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = model.displayName,
                fontSize = MiuixTheme.textStyles.body1.fontSize,
                fontWeight = FontWeight.Medium,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.body2,
                    color = summaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = MiuixIcons.Basic.Check,
            contentDescription = null,
            modifier = Modifier
                .padding(start = GlassPopupDefaults.ItemIconGap)
                .size(GlassPopupDefaults.ItemTickSize),
            tint = if (selected) selectedColor else Color.Transparent,
        )
    }
}

@Composable
private fun ModelSubtitleRow(
    selected: AgentModelOptionUi?,
    modelName: String,
    textColor: Color,
    chevronColor: Color,
    showChevron: Boolean,
    textShadow: Shadow? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 1.dp),
    ) {
        ModelBrandMark(
            modelId = selected?.modelId,
            sourceType = selected?.providerSourceType,
            size = 11.dp,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = modelName,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                shadow = textShadow,
            ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 168.dp),
        )
        if (showChevron) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = chevronColor,
            )
        }
    }
}

internal data class ModelPickerFollowOption(
    val title: String,
    val subtitle: String?,
    val modelId: String?,
    val sourceType: String?,
)

private sealed interface ModelSheetEntry {
    val key: String

    data class Follow(val option: ModelPickerFollowOption) : ModelSheetEntry {
        override val key: String get() = "follow_primary"
    }

    data class Header(val providerId: String, val name: String) : ModelSheetEntry {
        override val key: String get() = "header:$providerId"
    }

    data class Option(val model: AgentModelOptionUi) : ModelSheetEntry {
        override val key: String get() = "model:${model.providerId}:${model.id}"
    }
}

@Composable
private fun ModelSheetContent(
    state: AgentModelPickerUiState,
    reasoningEffort: ReasoningEffort? = null,
    availableReasoningEfforts: List<ReasoningEffort> = emptyList(),
    onReasoningEffortChange: (ReasoningEffort) -> Unit = {},
    onModelSelected: (String) -> Unit,
) {
    ModelPickerSheetContent(
        pickerState = state,
        selectedModelId = state.selectedModel?.id,
        followOption = null,
        reasoningEffort = reasoningEffort,
        availableReasoningEfforts = availableReasoningEfforts,
        onReasoningEffortChange = onReasoningEffortChange,
        onSelectModel = { modelId ->
            if (modelId != null) onModelSelected(modelId)
        },
    )
}

@Composable
internal fun ModelPickerSheetContent(
    pickerState: AgentModelPickerUiState,
    selectedModelId: String?,
    followOption: ModelPickerFollowOption?,
    onSelectModel: (String?) -> Unit,
    reasoningEffort: ReasoningEffort? = null,
    availableReasoningEfforts: List<ReasoningEffort> = emptyList(),
    onReasoningEffortChange: (ReasoningEffort) -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    var providerFilter by remember { mutableStateOf<String?>(null) }
    // 测速：只测当前选中标签下的模型，全部并发测（全局/同供应商限流见 ModelSpeedTestPolicy）。
    // 测速中列表保持原顺序不跳动，每行只更新自身状态；全部完成或取消后才一次性按耗时排序，
    // 失败/已取消排最后并标明原因。
    var speedRunning by remember { mutableStateOf(false) }
    var speedStates by remember { mutableStateOf<Map<String, ModelSpeedState>>(emptyMap()) }
    // 排序只认终态快照：单模型复测中（Running）保留旧终态，行不掉队尾、不跳动。
    var speedSortStates by remember { mutableStateOf<Map<String, ModelSpeedState>>(emptyMap()) }
    var speedSortApplied by remember { mutableStateOf(false) }
    var speedJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // 单模型测速：每行独立任务，可与其它行的单测并行；整体测速进行中禁用单测，
    // 避免同一模型被两路同时请求。整体测速启动时先取消在途单测，代次号丢弃其迟到回调。
    var singleSpeedJobs by remember { mutableStateOf<Map<String, kotlinx.coroutines.Job>>(emptyMap()) }
    var speedGeneration by remember { mutableIntStateOf(0) }
    val singleSpeedControllers = remember { ConcurrentHashMap<String, AgentRunController>() }
    val speedScope = rememberCoroutineScope()
    // onState 回调来自 IO 线程，状态表读改写需串行化。
    val speedStateLock = remember { Any() }
    // 在途请求的控制器，取消时逐个打断阻塞中的 HTTP 调用。
    val speedControllers = remember {
        Collections.newSetFromMap(ConcurrentHashMap<AgentRunController, Boolean>())
    }
    val sortedGroups = remember(pickerState.providerGroups, speedSortStates, speedSortApplied) {
        if (speedSortApplied) {
            sortProviderGroupsBySpeed(pickerState.providerGroups, speedSortStates)
        } else {
            pickerState.providerGroups
        }
    }
    val entries = remember(sortedGroups, query, providerFilter, followOption, speedStates) {
        val followEntries = if (followOption != null && query.isBlank() && providerFilter == null) {
            listOf(ModelSheetEntry.Follow(followOption))
        } else {
            emptyList()
        }
        val groupEntries = sortedGroups
            .filter { providerFilter == null || it.providerId == providerFilter }
            .flatMap { group ->
                // 1.5.6：测速失败/取消的模型自动隐藏，只显示成功（未测/测速中照常显示）；
                // 整组都失败时分组标题一并隐藏。
                val visibleModels = group.models.filter { model ->
                    val state = speedStates[model.id]
                    state !is ModelSpeedState.Failed && state != ModelSpeedState.Cancelled
                }
                if (visibleModels.isEmpty()) return@flatMap emptyList()
                // 只看一个服务商时，筛选标签已经说明了归属，分组标题只会重复。
                val header = if (providerFilter == null) {
                    listOf(ModelSheetEntry.Header(group.providerId, group.providerName))
                } else {
                    emptyList()
                }
                header + visibleModels.map(ModelSheetEntry::Option)
            }
        followEntries + groupEntries
    }
    val scopedSpeedTargets = remember(pickerState.providerGroups, providerFilter) {
        pickerState.providerGroups
            .filter { providerFilter == null || it.providerId == providerFilter }
            .flatMap { it.models }
    }
    val selectedIndex = entries.indexOfFirst { entry ->
        when (entry) {
            is ModelSheetEntry.Follow -> selectedModelId == null
            is ModelSheetEntry.Option -> entry.model.id == selectedModelId
            is ModelSheetEntry.Header -> false
        }
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (selectedIndex - 2).coerceAtLeast(0))
    LaunchedEffect(listState) {
        snapshotFlow { query to providerFilter }.drop(1).collect { listState.scrollToItem(0) }
    }
    val select = rememberConfirmedSelection(onSelectModel)
    val effectiveSelectedId = select.pending?.let { it.modelId } ?: selectedModelId
    val isFollowSelected = if (select.pending != null) {
        select.pending?.modelId == null
    } else {
        selectedModelId == null
    }
    DisposableEffect(Unit) {
        onDispose { speedControllers.forEach { it.cancel() } }
    }
    val density = LocalDensity.current
    val sheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.68f

    // 单模型测速开关：未测/已完成点按开始（复测覆盖旧速率），测速中点按取消该行。
    // 结果同步写回 speedStates（行内速率）与 speedSortStates（排序数据），成功后按新速率重排。
    val toggleSingleSpeed: (AgentModelOptionUi) -> Unit = { model ->
        if (!speedRunning) {
            val existing = singleSpeedJobs[model.id]
            if (existing != null && existing.isActive) {
                singleSpeedControllers[model.id]?.cancel()
                existing.cancel()
            } else {
                val generation = speedGeneration
                lateinit var job: kotlinx.coroutines.Job
                job = speedScope.launch {
                    try {
                        runSingleModelSpeedTest(
                            target = model,
                            onState = { target, state ->
                                synchronized(speedStateLock) {
                                    if (generation == speedGeneration) {
                                        speedStates = speedStates + (target.id to state)
                                        if (state.isTerminal) {
                                            speedSortStates = mergeSpeedSortState(
                                                speedSortStates, target.id, state,
                                            )
                                            // 尚未排序时只有成功才触发重排，失败/取消不让列表无故跳动；
                                            // 已排序时终态更新经 speedSortStates 自动同步重排。
                                            if (state is ModelSpeedState.Success) {
                                                speedSortApplied = true
                                            }
                                        }
                                    }
                                }
                            },
                        ) { target ->
                            probeModelSpeed(target, speedControllers) { controller ->
                                if (controller != null) {
                                    singleSpeedControllers[target.id] = controller
                                } else {
                                    singleSpeedControllers.remove(target.id)
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        // 单行取消是正常收尾：状态已由引擎标记。
                    } finally {
                        if (singleSpeedJobs[model.id] === job) {
                            singleSpeedJobs = singleSpeedJobs - model.id
                        }
                    }
                }
                singleSpeedJobs = singleSpeedJobs + (model.id to job)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(sheetHeight)
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InputField(
                query = query,
                onQueryChange = { query = it },
                onSearch = {},
                expanded = false,
                onExpandedChange = {},
                label = stringResource(R.string.ui_search_model_df5586),
                color = glassOverlayFieldBackgroundColor(),
                modifier = Modifier.weight(1f),
            )
            val speedDone = speedStates.values.count { it.isTerminal }
            val runningProgress = if (speedStates.isNotEmpty()) {
                speedDone.toFloat() / speedStates.size
            } else {
                0f
            }
            val speedAllDescription = stringResource(
                if (speedRunning) R.string.model_speed_test_stop_all
                else R.string.model_speed_test_all,
            )
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (speedRunning) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                        else glassOverlayFieldBackgroundColor(),
                    )
                    .semantics { contentDescription = speedAllDescription }
                    .clickable(role = Role.Button) {
                        if (speedRunning) {
                            // 先打断阻塞中的请求，再取消协程；已完成结果保留，
                            // 未完成的由引擎标记为已取消，finally 里一次性排序。
                            speedControllers.forEach { it.cancel() }
                            speedJob?.cancel()
                        } else {
                            val targets = scopedSpeedTargets
                            if (targets.isNotEmpty()) {
                                // 先停在途单测并推进代次，其迟到回调不再写回。
                                speedGeneration += 1
                                singleSpeedControllers.values.forEach { it.cancel() }
                                singleSpeedJobs.values.forEach { it.cancel() }
                                singleSpeedJobs = emptyMap()
                                speedStates = targets.associate { it.id to ModelSpeedState.Pending }
                                speedSortStates = emptyMap()
                                speedSortApplied = false
                                speedRunning = true
                                speedJob = speedScope.launch {
                                    try {
                                        runModelSpeedTests(
                                            targets = targets,
                                            providerKey = { it.providerId },
                                            onState = { model, state ->
                                                synchronized(speedStateLock) {
                                                    speedStates = speedStates + (model.id to state)
                                                }
                                            },
                                        ) { model ->
                                            probeModelSpeed(model, speedControllers) {}
                                        }
                                    } catch (e: CancellationException) {
                                        // 取消是正常收尾：各模型状态已由引擎标记。
                                    } finally {
                                        speedRunning = false
                                        speedJob = null
                                        synchronized(speedStateLock) {
                                            speedSortStates = speedStates.filterValues { it.isTerminal }
                                        }
                                        speedSortApplied = true
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                SpeedTestGlyph(
                    running = speedRunning,
                    progress = runningProgress,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        if (pickerState.providerGroups.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                item(key = "all") {
                    ChoiceChip(
                        text = stringResource(R.string.model_picker_filter_all),
                        selected = providerFilter == null,
                        onClick = { providerFilter = null },
                    )
                }
                items(pickerState.providerGroups, key = { it.providerId }) { group ->
                    ChoiceChip(
                        text = group.providerName,
                        selected = providerFilter == group.providerId,
                        onClick = {
                            providerFilter = if (providerFilter == group.providerId) null else group.providerId
                        },
                    )
                }
            }
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (entries.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.page_no_matching_model_found_ae7e96),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 48.dp),
                    )
                }
            }
            items(entries, key = ModelSheetEntry::key, contentType = { it::class }) { entry ->
                // 测完一次性排序时平滑滑动到新位置，不做淡入淡出以免闪烁。
                val itemModifier = Modifier.animateItem(
                    fadeInSpec = null,
                    placementSpec = tween<IntOffset>(
                        durationMillis = MotionTokens.StandardMillis,
                        easing = MotionTokens.Easing,
                    ),
                    fadeOutSpec = null,
                )
                when (entry) {
                    is ModelSheetEntry.Follow -> ModelPickerOptionRow(
                        title = entry.option.title,
                        subtitle = entry.option.subtitle,
                        modelId = entry.option.modelId,
                        sourceType = entry.option.sourceType,
                        selected = isFollowSelected,
                        onClick = { select(null) },
                        modifier = itemModifier,
                    )
                    is ModelSheetEntry.Header -> ModelProviderLabel(entry.name, modifier = itemModifier)
                    is ModelSheetEntry.Option -> ModelPickerOptionRow(
                        title = entry.model.displayName,
                        subtitle = entry.model.modelId.takeIf {
                            !it.equals(entry.model.displayName, ignoreCase = true)
                        },
                        modelId = entry.model.modelId,
                        sourceType = entry.model.providerSourceType,
                        selected = entry.model.id == effectiveSelectedId,
                        onClick = { select(entry.model.id) },
                        modifier = itemModifier,
                        speedState = speedStates[entry.model.id],
                        onSpeedTest = { toggleSingleSpeed(entry.model) },
                        speedEnabled = !speedRunning,
                    )
                }
            }
        }
        if (reasoningEffort != null && availableReasoningEfforts.size > 1) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                thickness = 0.5.dp,
            )
            ReasoningDepthBar(
                effort = reasoningEffort,
                options = availableReasoningEfforts,
                enabled = true,
                onSelect = onReasoningEffortChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
internal fun ReasoningEffort.shortLabel(): String = when (this) {
    ReasoningEffort.OFF -> stringResource(R.string.flat_reasoning_short_off)
    ReasoningEffort.DEFAULT -> stringResource(R.string.flat_reasoning_short_default)
    ReasoningEffort.MINIMAL -> stringResource(R.string.flat_reasoning_short_minimal)
    ReasoningEffort.LOW -> stringResource(R.string.flat_reasoning_short_low)
    ReasoningEffort.MEDIUM -> stringResource(R.string.flat_reasoning_short_medium)
    ReasoningEffort.HIGH -> stringResource(R.string.flat_reasoning_short_high)
    ReasoningEffort.XHIGH -> stringResource(R.string.flat_reasoning_short_xhigh)
    ReasoningEffort.MAX -> stringResource(R.string.flat_reasoning_short_max)
}

/**
 * 思考强度滑块的纯数值策略（可单测）：横坐标 -> 轨道比例 -> 最近段位。
 * 轨道两端各内缩一个滑块半径，热区外（左右越界）钳制到首/末段。
 */
internal object ReasoningEffortSliderPolicy {

    fun fractionFor(xPx: Float, widthPx: Int, thumbRadiusPx: Float): Float {
        val usable = (widthPx - thumbRadiusPx * 2).coerceAtLeast(1f)
        return ((xPx - thumbRadiusPx) / usable).coerceIn(0f, 1f)
    }

    fun indexFor(xPx: Float, widthPx: Int, thumbRadiusPx: Float, optionCount: Int): Int {
        if (optionCount <= 1) return 0
        val fraction = fractionFor(xPx, widthPx, thumbRadiusPx)
        return (fraction * (optionCount - 1) + 0.5f).toInt().coerceIn(0, optionCount - 1)
    }
}

/**
 * 思考强度左右滑块：中文段位（不思考/思考/极低/低/中/高/超高/最高），
 * 分段吸附，拖动跨段时轻震动，当前段位文字加粗对齐段位中心。
 *
 * 手势要点（此前「有时候选不了」的根因与修复）：
 * - pointerInput 的 key 不含 effort，闭包会捕获首次组合的旧 effort，
 *   拖回原段位时被 `options[idx] != effort` 误判为未变化而不回写；
 *   改用 rememberUpdatedState 取最新值，并以本次手势已发出的段位
 *   （emittedIndex）判重，快速来回拖也不丢段位。
 * - 热区只覆盖轨道 44dp，点段位文字或略偏上下都无反应；热区扩大到
 *   轨道 + 段位文字整块（纵向约 68dp），点文字即选对应段位。
 * - 父级（模型弹层的 LazyColumn 滚动、玻璃弹窗的拖拽关闭）会在
 *   Main 阶段抢走带纵向分量的拖动并取消本手势；在 Initial 阶段
 *   消费按下与移动，父级在 Main 阶段看到已消费便不再介入。
 * - 手势被取消/重启时 dragFraction 曾残留，滑块卡在拖动位置；
 *   try-finally 保证复位。抬起时按最终位置再吸附一次，快速点选/
 *   甩动不丢最后一格。
 */
@Composable
internal fun ReasoningEffortSlider(
    effort: ReasoningEffort,
    options: List<ReasoningEffort>,
    enabled: Boolean,
    onSelect: (ReasoningEffort) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val palette = rememberFlatChatPalette()
    val haptic = LocalHapticFeedback.current
    val currentEffort by rememberUpdatedState(effort)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val selectedIndex = options.indexOf(effort).coerceAtLeast(0)
    var dragFraction by remember(options) { mutableStateOf<Float?>(null) }
    val targetFraction = dragFraction ?: if (options.size == 1) 0f else selectedIndex.toFloat() / (options.size - 1)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = if (dragFraction != null) 60 else 260),
        label = "reasoning_slider",
    )
    var lastHapticIndex by remember(options) { mutableIntStateOf(selectedIndex) }
    // 段位被外部改变（如二态开关、重开面板）时同步震动基准，避免下次点选误震/漏震。
    LaunchedEffect(selectedIndex) {
        if (dragFraction == null) lastHapticIndex = selectedIndex
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.flat_reasoning_depth_title),
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = palette.textSecondary,
            )
            Text(
                text = effort.shortLabel(),
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary,
            )
        }
        // 热区：轨道 + 段位文字整块，横坐标决定段位，纵向偏差不影响点选。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(options, enabled) {
                    if (!enabled || options.size < 2) return@pointerInput
                    val thumbRadiusPx = 14.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        down.consume()
                        var emittedIndex = options.indexOf(currentEffort).coerceAtLeast(0)
                        fun applyAt(x: Float) {
                            dragFraction = ReasoningEffortSliderPolicy.fractionFor(
                                x, size.width, thumbRadiusPx,
                            )
                            val idx = ReasoningEffortSliderPolicy.indexFor(
                                x, size.width, thumbRadiusPx, options.size,
                            )
                            if (idx != lastHapticIndex) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                lastHapticIndex = idx
                            }
                            if (idx != emittedIndex) {
                                emittedIndex = idx
                                currentOnSelect(options[idx])
                            }
                        }
                        try {
                            applyAt(down.position.x)
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: break
                                change.consume()
                                if (!change.pressed) {
                                    // 抬起位置仍在热区附近才按它吸附，避免拖出面板
                                    // 松手时被钳制到首/末段误选。
                                    val slackPx = 24.dp.toPx()
                                    if (change.position.x in -slackPx..(size.width + slackPx) &&
                                        change.position.y in -slackPx..(size.height + slackPx)
                                    ) {
                                        applyAt(change.position.x)
                                    }
                                    break
                                }
                                applyAt(change.position.x)
                            }
                        } finally {
                            dragFraction = null
                            lastHapticIndex = emittedIndex
                        }
                    }
                },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 不用 BoxWithConstraints：本滑杆会进玻璃弹窗，弹窗列会对前 8 个
            // 子节点查固有尺寸，SubcomposeLayout 被查即抛 IllegalStateException 崩溃。
            // 改用 onSizeChanged 拿实测宽度，轨道/刻度/滑块位置数值不变。
            var trackBoxWidthPx by remember { mutableIntStateOf(0) }
            val density = LocalDensity.current
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .onSizeChanged { trackBoxWidthPx = it.width },
            ) {
                val trackWidth = with(density) {
                    (trackBoxWidthPx.toDp() - 28.dp).coerceAtLeast(0.dp)
                }
                // 轨道
                Box(
                    modifier = Modifier
                        .offset(x = 14.dp, y = 19.dp)
                        .width(trackWidth)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f)),
                )
                // 已选填充
                Box(
                    modifier = Modifier
                        .offset(x = 14.dp, y = 19.dp)
                        .width(trackWidth * animatedFraction)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(palette.textPrimary.copy(alpha = 0.85f)),
                )
                // 段位刻度点
                options.forEachIndexed { index, _ ->
                    val fraction = if (options.size == 1) 0f else index.toFloat() / (options.size - 1)
                    Box(
                        modifier = Modifier
                            .offset(x = 14.dp + trackWidth * fraction - 2.dp, y = 20.dp)
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(palette.surfaceElevated.copy(alpha = 0.9f)),
                    )
                }
                // 滑块
                Box(
                    modifier = Modifier
                        .offset(x = trackWidth * animatedFraction, y = 8.dp)
                        .size(28.dp)
                        // 阴影统一（2.1.8）：余额胶囊同款同参数原样。
                        .graphicsLayer { outsets = balanceCapsuleShadowOutsets() }
                        .balanceCapsuleDropShadow(cornerRadius = 14.dp, elevationDp = 6f)
                        .clip(CircleShape)
                        .background(palette.surfaceElevated, CircleShape)
                        .border(0.5.dp, palette.borderSubtle, CircleShape),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                options.forEachIndexed { index, option ->
                    Text(
                        text = option.shortLabel(),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 11.sp,
                            fontWeight = if (index == selectedIndex) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = if (index == selectedIndex) palette.textPrimary else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReasoningDepthBar(
    effort: ReasoningEffort,
    options: List<ReasoningEffort>,
    enabled: Boolean,
    onSelect: (ReasoningEffort) -> Unit,
    modifier: Modifier = Modifier,
) {
    ReasoningEffortSlider(effort, options, enabled, onSelect, modifier)
}

private class PendingModelSelection(val modelId: String?)

/**
 * 点选后先把对勾移到新模型上，停留片刻再收起弹层，让人看清选中了谁。
 * 弹层收起会让作用域随组合一起离开，未完成的确认随之取消，不会回写已关闭的界面。
 */
private class ConfirmedSelection(
    private val onConfirm: (String?) -> Unit,
    private val launch: (suspend () -> Unit) -> Unit,
) {
    var pending by mutableStateOf<PendingModelSelection?>(null)
        private set

    operator fun invoke(modelId: String?) {
        if (pending != null) return
        pending = PendingModelSelection(modelId)
        launch {
            try {
                delay(SelectionConfirmMs)
                onConfirm(modelId)
                // 等待关闭动画完成后再清状态，避免淡出期间对勾回跳，也防止未销毁宿主再次打开时锁定点击。
                delay(400L)
            } finally {
                pending = null
            }
        }
    }
}

@Composable
private fun rememberConfirmedSelection(onConfirm: (String?) -> Unit): ConfirmedSelection {
    val scope = rememberCoroutineScope()
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    return remember { ConfirmedSelection({ currentOnConfirm(it) }) { block -> scope.launch { block() } } }
}

@Composable
private fun ModelProviderLabel(
    name: String,
    horizontalPadding: Dp = 24.dp,
    modifier: Modifier = Modifier,
) {
    Text(
        text = name,
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(top = 12.dp, bottom = 4.dp),
    )
}

/**
 * 模型行（紧凑）：品牌标 + 名称/副标题（长名跑马灯滚动）+ 速率 + 单模型测速键（闪电，
 * 与顶部整体测速的仪表盘图标区分）+ 行尾选中方格。单测键与方格热区均 44dp，
 * 视觉图标更小；点行内任意处（含方格）选中，点单测键只测速不选中。
 * [onSpeedTest] 为空（跟随主模型行）时以等宽占位保持方格与名称列对齐。
 */
@Composable
private fun ModelPickerOptionRow(
    title: String,
    subtitle: String?,
    modelId: String?,
    sourceType: String?,
    selected: Boolean,
    onClick: () -> Unit,
    horizontalPadding: Dp = 12.dp,
    modifier: Modifier = Modifier,
    speedState: ModelSpeedState? = null,
    onSpeedTest: (() -> Unit)? = null,
    speedEnabled: Boolean = true,
) {
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val containerColor = if (selected) {
        MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.16f else 0.08f)
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 2.dp)
            .then(
                if (selected) {
                    Modifier.squircleSurface(color = containerColor, cornerRadius = 14.dp)
                } else {
                    Modifier.clip(RoundedCornerShape(14.dp))
                },
            )
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelBrandMark(
            modelId = modelId,
            sourceType = sourceType,
            size = 20.dp,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                // 名称放不下时自动横向滚动看全名；放得下时静止不扰人。
                modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (speedState != null) {
            Spacer(modifier = Modifier.width(6.dp))
            ModelSpeedStateLabel(speedState)
        }
        if (onSpeedTest != null) {
            SingleModelSpeedButton(
                title = title,
                state = speedState,
                enabled = speedEnabled,
                onClick = onSpeedTest,
            )
        } else {
            Spacer(modifier = Modifier.width(44.dp))
        }
        ModelSelectionSquare(
            title = title,
            selected = selected,
            onClick = onClick,
        )
    }
}

/** 单模型测速键：44dp 热区内 19dp 闪电图标；测速中变转圈+停止方块，点按取消该行。 */
@Composable
private fun SingleModelSpeedButton(
    title: String,
    state: ModelSpeedState?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val running = state is ModelSpeedState.Running
    val description = stringResource(
        if (running) R.string.model_speed_test_stop_single else R.string.model_speed_test_single,
        title,
    )
    val tint = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.38f)
        state is ModelSpeedState.Failed -> MiuixTheme.colorScheme.error
        state is ModelSpeedState.Success -> MiuixTheme.colorScheme.primary
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (running) {
            Box(contentAlignment = Alignment.Center) {
                SpeedRunningIndicator(indicatorSize = 20.dp)
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MiuixTheme.colorScheme.primary),
                )
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = tint,
            )
        }
    }
}

/** 行尾选中方格：44dp 热区内 22dp 方框，选中填主题色+白勾，未选空心描边。 */
@Composable
private fun ModelSelectionSquare(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val description = stringResource(
        if (selected) R.string.model_picker_selected_model else R.string.model_picker_select_model,
        title,
    )
    val fill by animateColorAsState(
        targetValue = if (selected) MiuixTheme.colorScheme.primary else Color.Transparent,
        animationSpec = MotionTokens.fast(),
        label = "modelSelectionSquareFill",
    )
    val borderColor = if (selected) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
    }
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.Checkbox, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(fill)
                .border(1.5.dp, borderColor, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MiuixTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

/** 行尾测速状态：单行定高，状态切换不改变行高、列表不跳动。 */
@Composable
private fun ModelSpeedStateLabel(state: ModelSpeedState) {
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    when (state) {
        ModelSpeedState.Pending -> Text(
            text = stringResource(R.string.tool_wait),
            style = MiuixTheme.textStyles.footnote2,
            color = muted,
            maxLines = 1,
        )
        ModelSpeedState.Running -> SpeedRunningIndicator()
        is ModelSpeedState.Success -> Text(
            text = "${state.elapsedMs} ms",
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.Medium,
            ),
            color = Color(0xFF2EAD53),
            maxLines = 1,
        )
        is ModelSpeedState.Failed -> Text(
            text = "${stringResource(R.string.tool_status_failed)} · ${state.reason}",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 104.dp),
        )
        ModelSpeedState.Cancelled -> Text(
            text = stringResource(R.string.status_cancelled),
            style = MiuixTheme.textStyles.footnote2,
            color = muted,
            maxLines = 1,
        )
    }
}

/** 测速中转圈：匀速旋转的弧线，与测速按钮的环形进度同色。 */
@Composable
private fun SpeedRunningIndicator(indicatorSize: Dp = 14.dp) {
    val transition = rememberInfiniteTransition(label = "SpeedRunning")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "SpeedRunningAngle",
    )
    val tint = MiuixTheme.colorScheme.primary
    Canvas(modifier = Modifier.size(indicatorSize)) {
        val stroke = size.width * 0.14f
        drawArc(
            color = tint.copy(alpha = 0.18f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawArc(
            color = tint,
            startAngle = angle,
            sweepAngle = 110f,
            useCenter = false,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/**
 * 单个模型的测速请求（整体与单行共用）：发一条最小 ping，返回耗时毫秒。
 * 控制器登记到 [controllers] 以便外部取消时打断阻塞中的 HTTP 调用，
 * [onController] 另行回报当前控制器（单行取消用），结束时回报 null。
 */
internal suspend fun probeModelSpeed(
    model: AgentModelOptionUi,
    controllers: MutableSet<AgentRunController>,
    onController: (AgentRunController?) -> Unit,
): Long {
    val config = RuntimeConfigRepository.runtimeConfigFor(model.id)
        ?: throw IllegalStateException("模型配置缺失")
    return probeModelSpeedConfig(config, controllers, onController)
}

/** 按已组装配置测速；未添加的远端候选模型也可用（添加模型面板一键测速）。 */
internal suspend fun probeModelSpeedConfig(
    config: AgentModelClient.ModelConfig,
    controllers: MutableSet<AgentRunController>,
    onController: (AgentRunController?) -> Unit = {},
    timeoutMs: Long? = null,
): Long = withContext(Dispatchers.IO) {
    val request = ProviderRequest(
        config = config,
        messages = org.json.JSONArray().put(
            org.json.JSONObject()
                .put("role", "user")
                .put("content", "ping"),
        ),
        tools = org.json.JSONArray(),
        purpose = ProviderRequestPurpose.TITLE_GENERATION,
    )
    val controller = AgentRunController()
    controllers += controller
    onController(controller)
    try {
        val startedAt = System.currentTimeMillis()
        if (timeoutMs == null) {
            ProviderClientFactory.getClient(config).complete(request, controller) {}
        } else {
            coroutineScope {
                val call = async(Dispatchers.IO) {
                    ProviderClientFactory.getClient(config).complete(request, controller) {}
                }
                if (withTimeoutOrNull(timeoutMs) { call.await() } == null) {
                    // 超时真打断阻塞中的 HTTP，而不是只放弃等待。
                    controller.cancel()
                    call.cancel()
                    throw IllegalStateException("超时（${timeoutMs / 1000} 秒无响应）")
                }
            }
        }
        System.currentTimeMillis() - startedAt
    } finally {
        controllers -= controller
        onController(null)
    }
}

/** 按模型 id 测速（供应商模型列表一键测速复用同一探针）。 */
internal suspend fun probeModelSpeedById(
    modelId: String,
    controllers: MutableSet<AgentRunController>,
): Long = probeModelSpeed(
    AgentModelOptionUi(
        id = modelId, providerId = "", providerName = "",
        providerSourceType = "", modelId = modelId, displayName = modelId,
        contextWindow = null,
    ),
    controllers,
) {}

/**
 * 整体测速按钮图标：半圆仪表盘 + 指针，运行中切换为环形进度与停止方块。
 * 单模型测速键用闪电图标（见 SingleModelSpeedButton），两者一眼可分。
 */
@Composable
private fun SpeedTestGlyph(
    running: Boolean,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val tint = if (running) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface
    val trackAlpha = if (running) 0.18f else 0.92f
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.085f
        // 仪表盘弧：从左下 135° 扫到右下 45°，共 270°
        drawArc(
            color = tint.copy(alpha = trackAlpha),
            startAngle = 135f,
            sweepAngle = 270f,
            useCenter = false,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(w - stroke, h - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        if (running) {
            drawArc(
                color = tint,
                startAngle = 135f,
                sweepAngle = 270f * progress.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(stroke / 2f, stroke / 2f),
                size = Size(w - stroke, h - stroke),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            val half = w * 0.14f
            drawRoundRect(
                color = tint,
                topLeft = Offset(w / 2f - half, h / 2f - half),
                size = Size(half * 2f, half * 2f),
                cornerRadius = CornerRadius(half * 0.45f, half * 0.45f),
            )
        } else {
            // 刻度线
            val cx = w / 2f
            val cy = h / 2f
            val outer = w * 0.33f
            listOf(215f, 270f, 325f).forEach { angle ->
                val rad = Math.toRadians(angle.toDouble())
                val sx = cx + outer * kotlin.math.cos(rad).toFloat()
                val sy = cy + outer * kotlin.math.sin(rad).toFloat()
                val ex = cx + (outer + w * 0.09f) * kotlin.math.cos(rad).toFloat()
                val ey = cy + (outer + w * 0.09f) * kotlin.math.sin(rad).toFloat()
                drawLine(
                    color = tint.copy(alpha = 0.55f),
                    start = Offset(sx, sy),
                    end = Offset(ex, ey),
                    strokeWidth = stroke * 0.7f,
                    cap = StrokeCap.Round,
                )
            }
            // 指针指向右上（高速区）
            val needleAngle = Math.toRadians(300.0)
            val needleCenter = Offset(cx, cy)
            val tip = Offset(
                cx + w * 0.27f * kotlin.math.cos(needleAngle).toFloat(),
                cy + w * 0.27f * kotlin.math.sin(needleAngle).toFloat(),
            )
            drawLine(
                color = tint,
                start = needleCenter,
                end = tip,
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawCircle(color = tint, radius = stroke * 0.95f, center = needleCenter)
        }
    }
}

@Composable
internal fun ModelBrandMark(
    modelId: String?,
    sourceType: String?,
    size: Dp,
) {
    val logo = modelOrProviderBrandLogoRes(modelId, sourceType)
    if (logo != null) {
        Image(
            painter = painterResource(logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .background(MiuixTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Dns,
                contentDescription = null,
                modifier = Modifier.size(size * 0.56f),
                tint = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

private val ModelPopupWidth = 248.dp

/** 不超过这个数量时弹窗一眼就能看完，不需要搜索。 */
private const val ModelPopupLimit = 8

private const val SelectionConfirmMs = 140L
