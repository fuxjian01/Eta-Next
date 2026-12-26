package io.github.mangi.eta.ui.screens.settings

import io.github.mangi.eta.ui.components.nextai.rememberNextAiHaptics
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AppearanceAccentColor
import io.github.mangi.eta.data.model.AppearancePaletteStyle
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.data.model.ChatBackgroundSettings
import io.github.mangi.eta.data.model.ChatBackgroundType
import io.github.mangi.eta.data.model.ChatChromeStyle
import io.github.mangi.eta.data.model.CustomQuickPrompt
import io.github.mangi.eta.data.model.DEFAULT_INTERFACE_SCALE
import io.github.mangi.eta.data.model.EmptyStateSuggestionMode
import io.github.mangi.eta.data.model.MAX_INTERFACE_SCALE
import io.github.mangi.eta.data.model.MIN_INTERFACE_SCALE
import io.github.mangi.eta.data.model.StartupConversationMode
import io.github.mangi.eta.data.model.normalizeInterfaceScale
import io.github.mangi.eta.data.repository.AppearanceSettingsRepository
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.chat.shell.ChatBackgroundStorage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import io.github.mangi.eta.ui.components.coui.Card
import top.yukonga.miuix.kmp.basic.Icon
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import io.github.mangi.eta.ui.components.coui.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import io.github.mangi.eta.ui.components.coui.ArrowPreference
import io.github.mangi.eta.ui.components.coui.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.mangi.eta.ui.animation.MotionTokens
import io.github.mangi.eta.ui.theme.BubbleStyleStore
import io.github.mangi.eta.ui.theme.UserBubbleStyle

@Composable
internal fun AppearanceSettingsScreen(
    onBack: () -> Unit,
    onOpenAppIconSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val appearance = LocalAppearanceSettings.current
    val coroutineScope = rememberCoroutineScope()

    fun update(transform: (AppearanceSettings) -> AppearanceSettings) {
        coroutineScope.launch {
            AppearanceSettingsRepository.update(transform)
        }
    }

    val wallpaperPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val importedPath = ChatBackgroundStorage.importWallpaper(context, uri)
                if (!importedPath.isNullOrBlank()) {
                    AppearanceSettingsRepository.update { current ->
                        val switchingIntoImage = current.chatBackground.type != ChatBackgroundType.CUSTOM_IMAGE
                        current.copy(
                            chatBackground = current.chatBackground.copy(
                                type = ChatBackgroundType.CUSTOM_IMAGE,
                                customImagePath = importedPath,
                                blurDp = if (switchingIntoImage) 6f else current.chatBackground.blurDp,
                                dimAlpha = if (switchingIntoImage) 0.22f else current.chatBackground.dimAlpha,
                                surfaceStyle = if (switchingIntoImage) {
                                    io.github.mangi.eta.data.model.ChatMessageSurfaceStyle.TRANSLUCENT_CARD
                                } else {
                                    current.chatBackground.surfaceStyle
                                },
                                cardAlpha = if (switchingIntoImage) 0.82f else current.chatBackground.cardAlpha,
                            ),
                        )
                    }
                }
            }
        }
    }

    val themeModes = AppearanceThemeMode.entries
    val themeModeLabels = listOf(
        stringResource(R.string.appearance_theme_system),
        stringResource(R.string.appearance_theme_light),
        stringResource(R.string.appearance_theme_dark),
    )
    val paletteStyles = AppearancePaletteStyle.entries
    val paletteLabels = listOf(
        stringResource(R.string.appearance_palette_tonal_spot),
        stringResource(R.string.appearance_palette_neutral),
        stringResource(R.string.appearance_palette_vibrant),
        stringResource(R.string.appearance_palette_expressive),
        stringResource(R.string.appearance_palette_rainbow),
        stringResource(R.string.appearance_palette_fruit_salad),
        stringResource(R.string.appearance_palette_monochrome),
        stringResource(R.string.appearance_palette_fidelity),
        stringResource(R.string.appearance_palette_content),
        stringResource(R.string.appearance_palette_cmf),
    )
    val accentColors = AppearanceAccentColor.entries
    val accentLabels = listOf(
        stringResource(R.string.appearance_accent_system),
        stringResource(R.string.appearance_accent_blue),
        stringResource(R.string.appearance_accent_purple),
        stringResource(R.string.appearance_accent_pink),
        stringResource(R.string.appearance_accent_red),
        stringResource(R.string.appearance_accent_orange),
        stringResource(R.string.appearance_accent_yellow),
        stringResource(R.string.appearance_accent_green),
        stringResource(R.string.appearance_accent_teal),
    )
    val startupModes = StartupConversationMode.entries
    val startupModeLabels = listOf(
        stringResource(R.string.appearance_startup_last_conversation),
        stringResource(R.string.appearance_startup_new_conversation),
    )
    val suggestionModes = EmptyStateSuggestionMode.entries
    val suggestionModeLabels = listOf(
        stringResource(R.string.appearance_empty_suggestions_smart),
        stringResource(R.string.appearance_empty_suggestions_custom),
        stringResource(R.string.appearance_empty_suggestions_hidden),
    )
    var editingPrompt by remember { mutableStateOf<CustomQuickPrompt?>(null) }
    var showPromptEditor by remember { mutableStateOf(false) }
    // Next 形象子页（更换形象）：收在外观/Next形象母选项内，逐级返回本页。
    var showDollCustom by remember { mutableStateOf(false) }
    if (showDollCustom) {
        DollCustomSettingsScreen(onBack = { showDollCustom = false })
        return
    }

    ScaffoldPage(
        title = stringResource(R.string.appearance_title),
        onBack = onBack,
    ) {
        item(key = "appearance_change_look") {
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                ArrowPreference(
                    title = stringResource(R.string.app_icon_settings_title),
                    summary = stringResource(R.string.app_icon_entry_summary),
                    onClick = onOpenAppIconSettings,
                )
            }
        }

        item(key = "appearance_color") {
            val backdrop = currentGlassOverlayBackdrop()
            SmallTitle(text = stringResource(R.string.appearance_group_color))
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                GlassDropdownPreference(
                    title = stringResource(R.string.appearance_theme_mode),
                    items = themeModeLabels,
                    selectedIndex = appearance.themeMode.ordinal,
                    backdrop = backdrop,
                    onSelectedIndexChange = { index ->
                        themeModes.getOrNull(index)?.let { mode ->
                            update { current -> current.copy(themeMode = mode) }
                        }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.appearance_monet),
                    summary = "跟随壁纸颜色生成主题色",
                    checked = appearance.monetEnabled,
                    onCheckedChange = { enabled ->
                        update { current -> current.copy(monetEnabled = enabled) }
                    },
                )
                // 莫奈取色母开关的子项：缩进子项组，不与顶层行同级。
                SettingsChildGroup(expanded = appearance.monetEnabled) {
                        GlassDropdownPreference(
                            title = stringResource(R.string.appearance_palette_style),
                            items = paletteLabels,
                            selectedIndex = appearance.paletteStyle.ordinal,
                            backdrop = backdrop,
                            onSelectedIndexChange = { index ->
                                paletteStyles.getOrNull(index)?.let { style ->
                                    update { current -> current.copy(paletteStyle = style) }
                                }
                            },
                        )
                        GlassDropdownPreference(
                            title = stringResource(R.string.appearance_accent_color),
                            items = accentLabels,
                            selectedIndex = appearance.accentColor.ordinal,
                            backdrop = backdrop,
                            onSelectedIndexChange = { index ->
                                accentColors.getOrNull(index)?.let { accent ->
                                    update { current -> current.copy(accentColor = accent) }
                                }
                            },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.appearance_pure_black),
                            summary = "深色模式用纯黑省电护眼",
                            checked = appearance.pureBlackEnabled,
                            onCheckedChange = { enabled ->
                                update { current -> current.copy(pureBlackEnabled = enabled) }
                            },
                        )
                }
            }
        }

        item(key = "appearance_bubble_style") {
            SmallTitle(text = "气泡款式")
            val context = LocalContext.current
            val selectedBubble by BubbleStyleStore.style.collectAsState()
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                // 一行四个：8 款两行排完，预览即真实气泡（形状 / 渐变 / 尖角 / 字色）。
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UserBubbleStyle.entries.chunked(4).forEach { rowStyles ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowStyles.forEach { style ->
                                BubbleStylePreview(
                                    style = style,
                                    selected = selectedBubble == style,
                                    modifier = Modifier.weight(1f),
                                    onClick = { BubbleStyleStore.select(context, style) },
                                )
                            }
                            // 末行不满四格时补空位，保持每格等宽。
                            repeat(4 - rowStyles.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        item(key = "appearance_chat_background") {
            ChatBackgroundSettingsSection(
                settings = appearance.chatBackground,
                hasCustomWallpaper = !appearance.chatBackground.customImagePath.isNullOrBlank(),
                onUpdate = { transformBg ->
                    update { current ->
                        current.copy(chatBackground = transformBg(current.chatBackground))
                    }
                },
                onPickCustomWallpaper = {
                    wallpaperPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onResetDefault = {
                    coroutineScope.launch {
                        ChatBackgroundStorage.clearCustomWallpaper(context)
                        AppearanceSettingsRepository.update { current ->
                            current.copy(chatBackground = ChatBackgroundSettings())
                        }
                    }
                },
            )
        }

        item(key = "appearance_interface") {
            SmallTitle(text = stringResource(R.string.appearance_group_interface))
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                SwitchPreference(
                    title = "Next 形象",
                    checked = appearance.dollEnabled,
                    onCheckedChange = { enabled ->
                        update { current -> current.copy(dollEnabled = enabled) }
                    },
                )
                // 更换形象是 Next 形象母选项的子项，开启时展开（选图/AI生图/
                // 形象包/各状态动画/改名都在子页内，不平铺到外观顶层）。
                // 左缘与同卡其他项对齐，不加子项缩进（用户 2.2.1 追加）。
                SettingsChildGroup(expanded = appearance.dollEnabled, indent = 0.dp) {
                    ArrowPreference(
                        title = "更换形象",
                        summary = appearance.dollName.ifBlank { "选图、AI 生图、形象包与各状态动画" }
                            .let { if (appearance.dollName.isBlank()) it else "当前名字：$it" },
                        onClick = { showDollCustom = true },
                    )
                }
                SwitchPreference(
                    title = stringResource(R.string.appearance_swipe_dismiss),
                    summary = "屏幕边缘侧滑返回上一页",
                    checked = appearance.swipeDismissEnabled,
                    onCheckedChange = { enabled ->
                        update { current -> current.copy(swipeDismissEnabled = enabled) }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.appearance_predictive_back),
                    summary = "侧滑时预览上一页再松手",
                    checked = appearance.predictiveBackEnabled,
                    onCheckedChange = { enabled ->
                        update { current -> current.copy(predictiveBackEnabled = enabled) }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.appearance_enter_to_send),
                    summary = stringResource(R.string.appearance_enter_to_send_summary),
                    checked = appearance.enterToSendEnabled,
                    onCheckedChange = { enabled ->
                        update { current -> current.copy(enterToSendEnabled = enabled) }
                    },
                )
                if (isRuntimeShaderSupported()) {
                    SwitchPreference(
                        title = stringResource(R.string.appearance_liquid_glass_chrome),
                        summary = stringResource(R.string.appearance_liquid_glass_chrome_summary),
                        checked = appearance.chatChromeStyle == ChatChromeStyle.LIQUID_GLASS,
                        onCheckedChange = { enabled ->
                            update { current ->
                                current.copy(
                                    chatChromeStyle = if (enabled) {
                                        ChatChromeStyle.LIQUID_GLASS
                                    } else {
                                        ChatChromeStyle.FLAT_MINIMAL
                                    },
                                )
                            }
                        },
                    )
                    // 渐进模糊是液态玻璃的子项：仅液态玻璃开启时在母项下展开。
                    SettingsChildGroup(
                        expanded = appearance.chatChromeStyle == ChatChromeStyle.LIQUID_GLASS,
                    ) {
                    SwitchPreference(
                        title = stringResource(R.string.appearance_progressive_blur),
                        summary = stringResource(R.string.appearance_progressive_blur_summary),
                        checked = appearance.progressiveBlurEnabled,
                        onCheckedChange = { enabled ->
                            update { current -> current.copy(progressiveBlurEnabled = enabled) }
                        },
                    )
                    }
                }
                InterfaceScalePreferenceItem(
                    scale = appearance.interfaceScale,
                    onCommitScale = { nextScale ->
                        update { current ->
                            current.copy(interfaceScale = nextScale).normalized()
                        }
                    },
                )
            }
        }

        item(key = "appearance_empty_suggestions") {
            val backdrop = currentGlassOverlayBackdrop()
            SmallTitle(text = stringResource(R.string.appearance_group_empty_suggestions))
            Card(
                modifier = Modifier
                    .padding(horizontal = SettingsDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
            ) {
                GlassDropdownPreference(
                    title = stringResource(R.string.appearance_empty_suggestions_mode),
                    summary = stringResource(R.string.appearance_empty_suggestions_mode_summary),
                    items = suggestionModeLabels,
                    selectedIndex = appearance.emptyStateSuggestionMode.ordinal,
                    backdrop = backdrop,
                    onSelectedIndexChange = { idx ->
                        suggestionModes.getOrNull(idx)?.let { mode ->
                            update { current -> current.copy(emptyStateSuggestionMode = mode) }
                        }
                    },
                )
                SettingsChildGroup(
                    expanded = appearance.emptyStateSuggestionMode == EmptyStateSuggestionMode.HIDDEN,
                ) {
                    SwitchPreference(
                        title = stringResource(R.string.appearance_hide_empty_greeting),
                        summary = stringResource(R.string.appearance_hide_empty_greeting_summary),
                        checked = appearance.hideEmptyStateGreeting,
                        onCheckedChange = { enabled ->
                            update { current -> current.copy(hideEmptyStateGreeting = enabled) }
                        },
                    )
                }
                SettingsChildGroup(
                    expanded = appearance.emptyStateSuggestionMode == EmptyStateSuggestionMode.CUSTOM,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        appearance.customQuickPrompts.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f))
                                    .clickable {
                                        editingPrompt = item
                                        showPromptEditor = true
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = item.prompt,
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            update { current ->
                                                current.copy(
                                                    customQuickPrompts = current.customQuickPrompts.filterNot { it.id == item.id },
                                                )
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.action_delete),
                                        modifier = Modifier.size(18.dp),
                                        tint = MiuixTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                        if (appearance.customQuickPrompts.size < 6) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                                    .clickable {
                                        editingPrompt = null
                                        showPromptEditor = true
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = MiuixTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(
                                        R.string.appearance_custom_prompt_add,
                                        appearance.customQuickPrompts.size,
                                    ),
                                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                    color = MiuixTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val titleState = remember(showPromptEditor, editingPrompt?.id) {
        TextFieldState(editingPrompt?.title.orEmpty())
    }
    val promptState = remember(showPromptEditor, editingPrompt?.id) {
        TextFieldState(editingPrompt?.prompt.orEmpty())
    }
    var sendImmediately by remember(showPromptEditor, editingPrompt?.id) {
        mutableStateOf(editingPrompt?.sendImmediately ?: false)
    }
    GlassDialog(
        show = showPromptEditor,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(
            if (editingPrompt == null) R.string.appearance_custom_prompt_new_title
            else R.string.appearance_custom_prompt_edit_title,
        ),
        onDismissRequest = { showPromptEditor = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassTextField(
                state = titleState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.appearance_custom_prompt_title_hint),
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = promptState,
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 5),
                label = stringResource(R.string.appearance_custom_prompt_body_hint),
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchPreference(
                title = stringResource(R.string.appearance_custom_prompt_send_immediately),
                summary = stringResource(R.string.appearance_custom_prompt_send_immediately_summary),
                checked = sendImmediately,
                onCheckedChange = { sendImmediately = it },
            )
            DialogActions(
                confirmText = stringResource(R.string.action_save),
                confirmEnabled = titleState.text.isNotBlank() && promptState.text.isNotBlank(),
                onCancel = { showPromptEditor = false },
                onConfirm = {
                    val cleanTitle = titleState.text.toString().trim()
                    val cleanPrompt = promptState.text.toString().trim()
                    if (cleanTitle.isNotEmpty() && cleanPrompt.isNotEmpty()) {
                        val existing = editingPrompt
                        update { current ->
                            val nextList = if (existing == null) {
                                current.customQuickPrompts + CustomQuickPrompt(
                                    id = UUID.randomUUID().toString(),
                                    title = cleanTitle,
                                    prompt = cleanPrompt,
                                    sendImmediately = sendImmediately,
                                )
                            } else {
                                current.customQuickPrompts.map {
                                    if (it.id == existing.id) {
                                        it.copy(
                                            title = cleanTitle,
                                            prompt = cleanPrompt,
                                            sendImmediately = sendImmediately,
                                        )
                                    } else {
                                        it
                                    }
                                }
                            }
                            current.copy(customQuickPrompts = nextList)
                        }
                    }
                    showPromptEditor = false
                },
            )
        }
    }
}

@Composable
private fun InterfaceScalePreferenceItem(
    scale: Float,
    onCommitScale: (Float) -> Unit,
) {
    val persistedScale = normalizeInterfaceScale(scale)
    var draftScale by remember { mutableFloatStateOf(persistedScale) }
    LaunchedEffect(persistedScale) {
        draftScale = persistedScale
    }

    val latestPersistedScale by rememberUpdatedState(persistedScale)
    val currentCommit by rememberUpdatedState(onCommitScale)
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val primary = MiuixTheme.colorScheme.primary
    val secondaryInk = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primaryInk = MiuixTheme.colorScheme.onSurface
    val trackBg = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.10f)
    val knobCore = if (isDark) Color(0xFF1E1F22) else Color.White
    val density = LocalDensity.current
    val trackHeight = with(density) { 5.dp.toPx() }
    val knobRadius = with(density) { 9.dp.toPx() }

    val span = MAX_INTERFACE_SCALE - MIN_INTERFACE_SCALE
    val haptics = rememberNextAiHaptics()
    var snappedToDefault by remember { mutableStateOf(false) }
    fun resolveScaleAt(x: Float, width: Float): Float {
        if (width <= 0f) return draftScale
        val raw = MIN_INTERFACE_SCALE + (x / width).coerceIn(0f, 1f) * span
        // 滑块磁吸 100%：靠近默认档自动吸附并轻震一次，离开后复位。
        return if (abs(raw - DEFAULT_INTERFACE_SCALE) <= 0.02f) {
            if (!snappedToDefault) {
                snappedToDefault = true
                haptics.tick()
            }
            DEFAULT_INTERFACE_SCALE
        } else {
            snappedToDefault = false
            normalizeInterfaceScale(raw)
        }
    }

    val draftPercent = (draftScale * 100f).roundToInt()
    val isDefault = abs(draftScale - DEFAULT_INTERFACE_SCALE) < 0.005f
    val fraction = ((draftScale - MIN_INTERFACE_SCALE) / span).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.appearance_interface_scale),
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.Medium),
                    color = primaryInk,
                )
                Text(
                    text = stringResource(R.string.appearance_interface_scale_summary),
                    style = MiuixTheme.textStyles.footnote1,
                    color = secondaryInk,
                )
            }
            Text(
                text = "$draftPercent%",
                style = MiuixTheme.textStyles.body2.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                ),
                color = primary,
            )
            if (!isDefault) {
                val resetShape = RoundedCornerShape(10.dp)
                Box(
                    modifier = Modifier
                        .clip(resetShape)
                        .background(primary.copy(alpha = 0.12f), resetShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                        ) {
                            draftScale = DEFAULT_INTERFACE_SCALE
                            currentCommit(DEFAULT_INTERFACE_SCALE)
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.appearance_interface_scale_reset),
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                        color = primary,
                    )
                }
            }
        }

        // 拖动时仅更新本地 draftScale，不即时改动全局 LocalDensity，避免手指与滑块互相漂移。
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val next = resolveScaleAt(offset.x, size.width.toFloat())
                        draftScale = next
                        currentCommit(next)
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            draftScale = resolveScaleAt(offset.x, size.width.toFloat())
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            draftScale = resolveScaleAt(change.position.x, size.width.toFloat())
                        },
                        onDragEnd = {
                            currentCommit(draftScale)
                        },
                        onDragCancel = {
                            draftScale = latestPersistedScale
                        },
                    )
                },
        ) {
            val centerY = size.height / 2f
            val usable = (size.width - knobRadius * 2f).coerceAtLeast(1f)
            val startX = knobRadius
            val knobX = startX + usable * fraction
            val top = centerY - trackHeight / 2f

            drawRoundRect(
                color = trackBg,
                topLeft = Offset(startX, top),
                size = Size(usable, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
            )
            if (fraction > 0f) {
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(startX, top),
                    size = Size(usable * fraction, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
                )
            }
            // 100% 刻度点：滑到附近自动吸附（磁吸震动见 resolveScaleAt）；
            // 点在已填充段上用白色、未填充段用主题色，吸附时略放大。
            val defaultFraction =
                ((DEFAULT_INTERFACE_SCALE - MIN_INTERFACE_SCALE) / span).coerceIn(0f, 1f)
            val defaultX = startX + usable * defaultFraction
            drawCircle(
                color = if (fraction >= defaultFraction) {
                    Color.White.copy(alpha = 0.9f)
                } else {
                    primary.copy(alpha = 0.55f)
                },
                radius = with(density) { if (isDefault) 3.2.dp.toPx() else 2.4.dp.toPx() },
                center = Offset(defaultX, centerY),
            )
            drawCircle(color = primary, radius = knobRadius, center = Offset(knobX, centerY))
            drawCircle(color = knobCore, radius = knobRadius * 0.52f, center = Offset(knobX, centerY))
        }

    }
}


/**
 * 气泡款式预览格（4 列网格中的一格）：直接用真实气泡形状 / 渐变 / 字色
 * 渲染一颗靠右的出站气泡，所见即聊天里的效果；深浅色随当前主题切换。
 * 选中态：主题色描边 + 浅底 + 右上角对勾徽标 + 标签加粗，全部平滑过渡。
 */
@Composable
private fun BubbleStylePreview(
    style: UserBubbleStyle,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val primary = MiuixTheme.colorScheme.primary
    val cellShape = RoundedCornerShape(14.dp)
    val cellBackground by animateColorAsState(
        targetValue = if (selected) primary.copy(alpha = 0.10f) else Color.Transparent,
        animationSpec = MotionTokens.standard(),
        label = "bubbleCellBackground",
    )
    val cellBorder by animateColorAsState(
        targetValue = if (selected) {
            primary
        } else if (isDark) {
            Color.White.copy(alpha = 0.14f)
        } else {
            Color.Black.copy(alpha = 0.10f)
        },
        animationSpec = MotionTokens.standard(),
        label = "bubbleCellBorder",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        animationSpec = MotionTokens.standard(),
        label = "bubbleCellLabel",
    )
    val bubbleScale by animateFloatAsState(
        targetValue = if (selected) 1.04f else 1f,
        animationSpec = MotionTokens.spatial(),
        label = "bubblePreviewScale",
    )
    val badgeScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.6f,
        animationSpec = MotionTokens.spatial(),
        label = "bubbleBadgeScale",
    )
    val badgeAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MotionTokens.standard(),
        label = "bubbleBadgeAlpha",
    )
    Box(
        modifier = modifier
            .clip(cellShape)
            .background(cellBackground, cellShape)
            .border(
                width = if (selected) 1.5.dp else 0.5.dp,
                color = cellBorder,
                shape = cellShape,
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = style.label
            },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                val previewShape = style.shape(LocalDensity.current)
                val previewBorder = style.borderColor(isDark)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.96f)
                        .height(32.dp)
                        .graphicsLayer {
                            scaleX = bubbleScale
                            scaleY = bubbleScale
                        }
                        .clip(previewShape)
                        .background(style.fillBrush(isDark), previewShape)
                        .then(
                            if (previewBorder != null) {
                                Modifier.border(0.75.dp, previewBorder, previewShape)
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "你好",
                        color = style.foreground(isDark),
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                        modifier = Modifier.padding(
                            start = 4.dp,
                            // 给尖角留位，文字视觉上仍居中于气泡主体。
                            end = if (style.hasTail) 10.dp else 4.dp,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = style.label,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 选中对勾徽标：右上角主题色圆点，缩放 + 淡入。
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(16.dp)
                .graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                    alpha = badgeAlpha
                }
                .clip(CircleShape)
                .background(primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(11.dp),
            )
        }
    }
}
