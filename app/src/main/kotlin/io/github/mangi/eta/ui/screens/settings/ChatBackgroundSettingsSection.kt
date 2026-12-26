package io.github.mangi.eta.ui.screens.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ChatBackgroundSettings
import io.github.mangi.eta.data.model.ChatBackgroundType
import io.github.mangi.eta.data.model.ChatChromeStyle
import io.github.mangi.eta.data.model.ChatMessageSurfaceStyle
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.chat.shell.ChatBackgroundLayer
import io.github.mangi.eta.ui.components.chat.shell.ChatBackgroundPreset
import io.github.mangi.eta.ui.components.chat.shell.ChatBackgroundPresets
import io.github.mangi.eta.ui.components.chat.shell.WallpaperTransform
import io.github.mangi.eta.ui.components.chat.shell.presetSwatchBrush
import io.github.mangi.eta.ui.components.chat.shell.rememberFlatChatPalette
import io.github.mangi.eta.ui.components.chat.shell.rememberWallpaperBitmap
import io.github.mangi.eta.ui.components.chat.shell.resolveChatMessageCardBorder
import io.github.mangi.eta.ui.components.chat.shell.resolveChatMessageCardSurface
import io.github.mangi.eta.ui.components.chat.shell.resolveFlatChromeBorderBrush
import io.github.mangi.eta.ui.components.chat.shell.resolveFlatChromeFillAlpha
import io.github.mangi.eta.ui.components.chat.shell.wallpaperTransform
import io.github.mangi.eta.ui.components.chat.shell.wallpaperTransformAfterGesture
import io.github.mangi.eta.ui.components.chat.shell.withWallpaperTransform
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import io.github.mangi.eta.ui.components.coui.Card
import io.github.mangi.eta.ui.components.coui.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val BACKGROUND_GROUP_ANIMATION_MS = 320

/**
 * 外观设置里的「聊天背景」分组，按决策顺序分五组（组间发丝线分隔、统一内边距对齐）：
 * 预览 → 背景来源（纯色/渐变/相册壁纸）→ 壁纸取景（拖动/双指缩放编辑器，仅自定义壁纸）
 * → 背景效果（模糊仅壁纸、压暗通用）→ 消息底板（材质/不透明度）。
 * 无背景时只显示预览与来源，后三组平滑展开/收起，不再把无关滑块堆在一起。
 *
 * 交互原则：
 * - 预览与取景编辑器都直接跑真实渲染管线（[ChatBackgroundLayer]），所见即聊天页所得；
 * - 取景编辑先改本地状态、点「保存取景」才写持久层，避免手势过程频繁写盘；
 * - 其余取值经 `onUpdate` 回写持久层，这里不持有第二份状态。
 */
@Composable
internal fun ChatBackgroundSettingsSection(
    settings: ChatBackgroundSettings,
    hasCustomWallpaper: Boolean,
    onUpdate: ((ChatBackgroundSettings) -> ChatBackgroundSettings) -> Unit,
    onPickCustomWallpaper: () -> Unit,
    onResetDefault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val hasBackground = settings.type != ChatBackgroundType.NONE
    val isCustomImage = settings.type == ChatBackgroundType.CUSTOM_IMAGE

    // 换了新壁纸就回到居中填满，避免旧取景套到新图上；首次进入设置页不触发。
    var previousWallpaperPath by remember { mutableStateOf<String?>(null) }
    var wallpaperPathSeen by remember { mutableStateOf(false) }
    LaunchedEffect(settings.customImagePath) {
        val path = settings.customImagePath
        if (wallpaperPathSeen && previousWallpaperPath != path && !path.isNullOrBlank()) {
            onUpdate { it.withResetImageTransform() }
        }
        previousWallpaperPath = path
        wallpaperPathSeen = true
    }

    Column(modifier = modifier.fillMaxWidth()) {
        SmallTitle(text = stringResource(R.string.appearance_group_chat_background))

        Card(
            modifier = Modifier
                .padding(horizontal = SettingsDimens.PageHorizontal)
                .padding(bottom = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                SettingsGroup(title = stringResource(R.string.chat_bg_group_source)) {
                    PresetSelector(settings = settings, isDark = isDark, onUpdate = onUpdate)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ActionRow(
                            title = stringResource(R.string.chat_bg_pick_album),
                            summary = stringResource(R.string.chat_bg_pick_album_summary),
                            highlighted = hasCustomWallpaper && isCustomImage,
                            onClick = onPickCustomWallpaper,
                        )
                        ActionRow(
                            title = stringResource(R.string.chat_bg_reset_default),
                            summary = stringResource(R.string.chat_bg_reset_default_summary),
                            highlighted = false,
                            onClick = onResetDefault,
                        )
                    }
                }

                AnimatedGroup(visible = isCustomImage) {
                    GroupDivider()
                    Spacer(modifier = Modifier.height(18.dp))
                    SettingsGroup(title = stringResource(R.string.chat_bg_group_position)) {
                        WallpaperFramingEditor(settings = settings, onUpdate = onUpdate)
                    }
                }

                AnimatedGroup(visible = hasBackground) {
                    GroupDivider()
                    Spacer(modifier = Modifier.height(18.dp))
                    SettingsGroup(title = stringResource(R.string.chat_bg_group_effect)) {
                        // 模糊只作用于自定义壁纸（渐变无图可糊），不再对渐变显示无效滑块。
                        if (isCustomImage && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            ValueSlider(
                                label = stringResource(R.string.chat_bg_blur_label),
                                value = settings.blurDp,
                                valueRange = 0f..24f,
                                display = formatDp(settings.blurDp),
                                isDark = isDark,
                                onValueChange = { next -> onUpdate { it.copy(blurDp = next) } },
                            )
                        }
                        ValueSlider(
                            label = stringResource(R.string.chat_bg_dim_label),
                            value = settings.dimAlpha,
                            valueRange = 0f..0.65f,
                            display = formatPercent(settings.dimAlpha),
                            isDark = isDark,
                            onValueChange = { next -> onUpdate { it.copy(dimAlpha = next) } },
                        )
                    }
                }

                AnimatedGroup(visible = hasBackground) {
                    GroupDivider()
                    Spacer(modifier = Modifier.height(18.dp))
                    SettingsGroup(title = stringResource(R.string.chat_bg_group_surface)) {
                        Column {
                        SurfaceStyleSelector(settings = settings, isDark = isDark, onUpdate = onUpdate)
                        AnimatedVisibility(
                            visible = settings.surfaceStyle ==
                                ChatMessageSurfaceStyle.TRANSLUCENT_CARD,
                            enter = expandVertically(
                                tween(BACKGROUND_GROUP_ANIMATION_MS, easing = FastOutSlowInEasing),
                            ) + fadeIn(tween(BACKGROUND_GROUP_ANIMATION_MS)),
                            exit = shrinkVertically(
                                tween(BACKGROUND_GROUP_ANIMATION_MS, easing = FastOutSlowInEasing),
                            ) + fadeOut(tween(BACKGROUND_GROUP_ANIMATION_MS)),
                        ) {
                            Column {
                            Spacer(modifier = Modifier.height(12.dp))
                            ValueSlider(
                                label = stringResource(R.string.chat_bg_card_alpha_label),
                                value = settings.cardAlpha,
                                valueRange = 0.55f..0.96f,
                                display = formatPercent(settings.cardAlpha),
                                isDark = isDark,
                                onValueChange = { next -> onUpdate { it.copy(cardAlpha = next) } },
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

/** 分组容器：标题与内容左对齐、统一间距，组内控件纵向排布。 */
@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    val palette = rememberFlatChatPalette()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = palette.textPrimary,
            maxLines = 1,
        )
        content()
    }
}

@Composable
private fun GroupDivider() {
    val palette = rememberFlatChatPalette()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(palette.borderSubtle),
    )
}

/** 条件分组的平滑展开/收起（高度+淡入），与全仓缓慢平滑动画一致。 */
@Composable
private fun AnimatedGroup(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(
            tween(BACKGROUND_GROUP_ANIMATION_MS, easing = FastOutSlowInEasing),
        ) + fadeIn(tween(BACKGROUND_GROUP_ANIMATION_MS)),
        exit = shrinkVertically(
            tween(BACKGROUND_GROUP_ANIMATION_MS, easing = FastOutSlowInEasing),
        ) + fadeOut(tween(BACKGROUND_GROUP_ANIMATION_MS)),
    ) {
        Column {
            Spacer(modifier = Modifier.height(18.dp))
            content()
        }
    }
}

/**
 * 壁纸取景编辑器：按本机屏幕宽高比的取景框内直接渲染真实背景层，
 * 拖动平移、双指以中心为锚缩放，取景钳位保证不露底边；保存后写
 * imageScale/imageOffsetX/imageOffsetY，聊天页按同一变换渲染。
 */
@Composable
private fun WallpaperFramingEditor(
    settings: ChatBackgroundSettings,
    onUpdate: ((ChatBackgroundSettings) -> ChatBackgroundSettings) -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val savedTransform = settings.wallpaperTransform()
    var transform by remember(
        settings.customImagePath,
        savedTransform.scale,
        savedTransform.offsetX,
        savedTransform.offsetY,
    ) { mutableStateOf(savedTransform) }
    val currentTransform by rememberUpdatedState(transform)
    val bitmap by rememberWallpaperBitmap(settings.customImagePath)
    var editorSize by remember { mutableStateOf(IntSize.Zero) }
    val dirty = abs(transform.scale - savedTransform.scale) > 0.001f ||
        abs(transform.offsetX - savedTransform.offsetX) > 0.001f ||
        abs(transform.offsetY - savedTransform.offsetY) > 0.001f

    val configuration = LocalConfiguration.current
    val screenRatio = if (configuration.screenHeightDp > 0) {
        (configuration.screenWidthDp.toFloat() / configuration.screenHeightDp.toFloat())
            .coerceIn(0.35f, 0.65f)
    } else {
        0.46f
    }
    val editorShape = RoundedCornerShape(16.dp)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val editorHeight = minOf(maxWidth / screenRatio, 400.dp)
            val editorWidth = editorHeight * screenRatio
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(editorWidth)
                    .height(editorHeight)
                    .clip(editorShape)
                    .border(
                        0.5.dp,
                        if (isDark) Color.White.copy(alpha = 0.12f)
                        else Color.Black.copy(alpha = 0.10f),
                        editorShape,
                    )
                    .onSizeChanged { editorSize = it }
                    .pointerInput(settings.customImagePath) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val image = bitmap ?: return@detectTransformGestures
                            if (editorSize.width <= 0 || editorSize.height <= 0) {
                                return@detectTransformGestures
                            }
                            transform = wallpaperTransformAfterGesture(
                                current = currentTransform,
                                containerWidth = editorSize.width.toFloat(),
                                containerHeight = editorSize.height.toFloat(),
                                imageWidth = image.width.toFloat(),
                                imageHeight = image.height.toFloat(),
                                centroid = centroid,
                                pan = pan,
                                zoom = zoom,
                            )
                        }
                    },
            ) {
                ChatBackgroundLayer(
                    settings = settings.withWallpaperTransform(transform),
                    modifier = Modifier.fillMaxSize(),
                )
                // 缩放倍率角标
                Text(
                    text = "×" + String.format(Locale.US, "%.2f", transform.scale),
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
                // 操作提示
                Text(
                    text = stringResource(R.string.chat_bg_position_hint),
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EditorButton(
                text = stringResource(R.string.chat_bg_position_reset),
                primary = false,
                enabled = transform != WallpaperTransform(),
                isDark = isDark,
                modifier = Modifier.weight(1f),
                onClick = { transform = WallpaperTransform() },
            )
            EditorButton(
                text = stringResource(
                    if (dirty) R.string.chat_bg_position_save else R.string.chat_bg_position_saved,
                ),
                primary = true,
                enabled = dirty,
                isDark = isDark,
                modifier = Modifier.weight(1f),
                onClick = {
                    val target = transform
                    onUpdate { it.withWallpaperTransform(target) }
                },
            )
        }
    }
}

@Composable
private fun EditorButton(
    text: String,
    primary: Boolean,
    enabled: Boolean,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val background = when {
        primary && enabled -> MiuixTheme.colorScheme.primary
        primary -> if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
        else -> if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.045f)
    }
    val foreground = when {
        primary && enabled -> Color.White
        enabled -> if (isDark) Color(0xFFF2F2F2) else Color(0xFF1A1A1F)
        else -> if (isDark) Color(0xFF9A9AA6) else Color(0xFF6E6E80)
    }
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(background, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = foreground,
            maxLines = 1,
        )
    }
}

/** 背景来源横滑选择器：默认纯色 + 5 套渐变，色标下带名称，选中态描边+对勾+加粗名称。 */
@Composable
private fun PresetSelector(
    settings: ChatBackgroundSettings,
    isDark: Boolean,
    onUpdate: ((ChatBackgroundSettings) -> ChatBackgroundSettings) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        SourceSwatch(
            label = stringResource(R.string.chat_bg_none),
            selected = settings.type == ChatBackgroundType.NONE,
            isDark = isDark,
            onClick = { onUpdate { it.copy(type = ChatBackgroundType.NONE) } },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = size.minDimension * 0.07f
                drawLine(
                    color = if (isDark) Color(0xFF9A9AA6) else Color(0xFF6E6E80),
                    start = Offset(size.width * 0.22f, size.height * 0.78f),
                    end = Offset(size.width * 0.78f, size.height * 0.22f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }

        ChatBackgroundPresets.all.forEach { preset ->
            PresetSwatch(
                preset = preset,
                selected = settings.type == ChatBackgroundType.PRESET_GRADIENT &&
                    settings.presetId == preset.id,
                isDark = isDark,
                onClick = {
                    onUpdate { current ->
                        val switchingIntoGradient = current.type != ChatBackgroundType.PRESET_GRADIENT
                        current.copy(
                            type = ChatBackgroundType.PRESET_GRADIENT,
                            presetId = preset.id,
                            dimAlpha = if (switchingIntoGradient) 0f else current.dimAlpha,
                            surfaceStyle = if (switchingIntoGradient) {
                                ChatMessageSurfaceStyle.TRANSPARENT
                            } else {
                                current.surfaceStyle
                            },
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun SourceSwatch(
    label: String,
    selected: Boolean,
    isDark: Boolean,
    onClick: () -> Unit,
    swatch: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(58.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(
                    if (isDark) Color.White.copy(alpha = 0.06f)
                    else Color.Black.copy(alpha = 0.045f),
                    CircleShape,
                )
                .border(
                    width = if (selected) 2.dp else 0.5.dp,
                    color = if (selected) {
                        MiuixTheme.colorScheme.primary
                    } else if (isDark) {
                        Color.White.copy(alpha = 0.14f)
                    } else {
                        Color.Black.copy(alpha = 0.10f)
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            swatch()
        }
        SwatchLabel(label = label, selected = selected, isDark = isDark)
    }
}

@Composable
private fun PresetSwatch(
    preset: ChatBackgroundPreset,
    selected: Boolean,
    isDark: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(58.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(presetSwatchBrush(preset, isDark), CircleShape)
                .border(
                    width = if (selected) 2.dp else 0.5.dp,
                    color = if (selected) {
                        MiuixTheme.colorScheme.primary
                    } else if (isDark) {
                        Color.White.copy(alpha = 0.14f)
                    } else {
                        Color.Black.copy(alpha = 0.10f)
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Canvas(modifier = Modifier.size(15.dp)) {
                    val stroke = size.minDimension * 0.22f
                    val w = size.width
                    val h = size.height
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.08f, h * 0.52f),
                        end = Offset(w * 0.38f, h * 0.82f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.38f, h * 0.82f),
                        end = Offset(w * 0.94f, h * 0.20f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
        SwatchLabel(label = stringResource(preset.labelRes), selected = selected, isDark = isDark)
    }
}

@Composable
private fun SwatchLabel(label: String, selected: Boolean, isDark: Boolean) {
    Text(
        text = label,
        style = MiuixTheme.textStyles.footnote2.copy(
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = when {
            selected -> MiuixTheme.colorScheme.primary
            isDark -> Color(0xFF9A9AA6)
            else -> Color(0xFF6E6E80)
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ActionRow(
    title: String,
    summary: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val palette = rememberFlatChatPalette()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (highlighted) MiuixTheme.colorScheme.primary.copy(alpha = 0.08f)
                else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                // 与其他设置行统一字号：标题 body1、说明 body2。
                style = MiuixTheme.textStyles.body1.copy(
                    fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (highlighted) MiuixTheme.colorScheme.primary else palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = summary,
                style = MiuixTheme.textStyles.body2,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (highlighted) {
            Text(
                text = stringResource(R.string.chat_bg_current),
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MiuixTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        MiuixTheme.colorScheme.primary.copy(alpha = 0.12f),
                        CircleShape,
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Text(
            text = "›",
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 18.sp),
            color = palette.textSecondary,
            maxLines = 1,
        )
    }
}

/** 消息材质分段切换：无底板 / 轻透明底板 / 纯色卡片（组标题已说明用途，不再重复标签）。 */
@Composable
private fun SurfaceStyleSelector(
    settings: ChatBackgroundSettings,
    isDark: Boolean,
    onUpdate: ((ChatBackgroundSettings) -> ChatBackgroundSettings) -> Unit,
) {
    val options = listOf(
        ChatMessageSurfaceStyle.TRANSPARENT to stringResource(R.string.chat_bg_surface_transparent),
        ChatMessageSurfaceStyle.TRANSLUCENT_CARD to stringResource(R.string.chat_bg_surface_translucent),
        ChatMessageSurfaceStyle.SOLID_CARD to stringResource(R.string.chat_bg_surface_solid),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.04f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (style, label) ->
            val active = settings.surfaceStyle == style
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (active) {
                            if (isDark) Color(0xFFF2F2F2) else Color(0xFF2B2B31)
                        } else {
                            Color.Transparent
                        },
                    )
                    .clickable { onUpdate { it.copy(surfaceStyle = style) } }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (active) {
                        if (isDark) Color(0xFF0D0D0D) else Color(0xFFFFFFFF)
                    } else if (isDark) {
                        Color(0xFF9A9AA6)
                    } else {
                        Color(0xFF6E6E80)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 自绘数值滑块：与 EtaInteractiveUiCard 的 Slider 同源写法，不引入 Material3。 */
@Composable
private fun ValueSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    display: String,
    isDark: Boolean,
    onValueChange: (Float) -> Unit,
) {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it.isFinite() && it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val density = LocalDensity.current
    val trackHeight = with(density) { 5.dp.toPx() }
    val knobRadius = with(density) { 9.dp.toPx() }
    val activeColor = MiuixTheme.colorScheme.primary
    val trackColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.10f)
    val knobFill = if (isDark) Color(0xFF1E1F22) else Color(0xFFFFFFFF)

    fun commit(x: Float, width: Float) {
        if (width <= 0f) return
        val next = valueRange.start + (x / width).coerceIn(0f, 1f) * span
        onValueChange(next.coerceIn(valueRange.start, valueRange.endInclusive))
    }

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (isDark) Color(0xFF9A9AA6) else Color(0xFF6E6E80),
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = display,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (isDark) Color(0xFFF2F2F2) else Color(0xFF0D0D0D),
                maxLines = 1,
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(valueRange) {
                    detectTapGestures { offset ->
                        commit(offset.x, size.width.toFloat())
                    }
                }
                .pointerInput(valueRange) {
                    detectDragGestures { change, _ ->
                        commit(change.position.x, size.width.toFloat())
                        change.consume()
                    }
                },
        ) {
            val centerY = size.height / 2f
            val usable = (size.width - knobRadius * 2f).coerceAtLeast(1f)
            val startX = knobRadius
            val knobX = startX + usable * fraction
            val top = centerY - trackHeight / 2f

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(startX, top),
                size = Size(usable, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
            )
            if (fraction > 0f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(startX, top),
                    size = Size(usable * fraction, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
                )
            }
            drawCircle(color = activeColor, radius = knobRadius, center = Offset(knobX, centerY))
            drawCircle(
                color = knobFill,
                radius = knobRadius * 0.52f,
                center = Offset(knobX, centerY),
            )
        }
    }
}

private fun formatDp(value: Float): String {
    val rounded = value.roundToInt()
    return if (abs(value - rounded) < 0.05f) "${rounded}dp" else "${((value * 10f).roundToInt() / 10f)}dp"
}

private fun formatPercent(value: Float): String = "${(value * 100f).roundToInt()}%"
