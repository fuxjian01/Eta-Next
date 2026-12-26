package io.github.mangi.eta.ui.components.chat.shell

import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.data.model.ChatBackgroundSettings
import io.github.mangi.eta.data.model.ChatBackgroundType
import io.github.mangi.eta.data.model.ChatMessageSurfaceStyle
import io.github.mangi.eta.data.model.MAX_WALLPAPER_IMAGE_SCALE
import io.github.mangi.eta.data.model.MIN_WALLPAPER_IMAGE_SCALE
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 聊天区静态背景层。
 *
 * 设计取舍（与「渐进模糊」壳层的本质区别）：
 * - 这里只画一张**静态**底图，模糊也只在解码后的位图上做单次 `Modifier.blur`；
 * - 绝不对消息卡片做 backdrop 实时采样，滚动时没有任何离屏重绘，长列表也不掉帧；
 * - 任何异常（文件缺失、解码失败、空字节）都静默降级回纯底色，绝不出现黑块或空洞。
 *
 * 自定义壁纸按 [ChatBackgroundSettings.imageScale] / imageOffsetX / imageOffsetY 取景绘制
 * （见 [wallpaperDrawRect]）；旧数据三字段为默认值时与原先 `ContentScale.Crop` 居中填满完全一致。
 * 设置页的取景编辑器复用本层渲染预览，保证预览即所得。
 */
@Composable
internal fun ChatBackgroundLayer(
    settings: ChatBackgroundSettings,
    modifier: Modifier = Modifier,
) {
    val palette = rememberFlatChatPalette()
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val baseColor = if (isDark) palette.pageBackground else Color(0xFFFFFFFF)
    val dimAlpha = settings.dimAlpha.coerceIn(0f, 0.7f)
    val veilColor = if (isDark) Color.Black else Color(0xFFF8F9FC)

    Box(modifier = modifier.fillMaxSize()) {
        when (settings.type) {
            ChatBackgroundType.NONE -> {
                Box(modifier = Modifier.fillMaxSize().background(baseColor))
            }

            ChatBackgroundType.PRESET_GRADIENT -> {
                val preset = ChatBackgroundPresets.findPreset(settings.presetId)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ChatBackgroundPresets.brushFor(preset, isDark)),
                )
                if (dimAlpha > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(veilColor.copy(alpha = dimAlpha)),
                    )
                }
            }

            ChatBackgroundType.CUSTOM_IMAGE -> {
                val bitmap by rememberWallpaperBitmap(settings.customImagePath)
                val image = bitmap
                if (image == null) {
                    // 文件缺失 / 解码失败 / 空字节：直接退默认纯底色，不显示错误状态。
                    Box(modifier = Modifier.fillMaxSize().background(baseColor))
                } else {
                    // 底色垫底：取景钳位保证图片始终盖满容器，这里只防取整露边。
                    Box(modifier = Modifier.fillMaxSize().background(baseColor))
                    val blurDp = settings.blurDp.coerceIn(0f, 24f)
                    val imageModifier = if (blurDp > 0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Modifier.fillMaxSize().blur(blurDp.dp)
                    } else {
                        Modifier.fillMaxSize()
                    }
                    val imageScale = settings.imageScale
                    val imageOffsetX = settings.imageOffsetX
                    val imageOffsetY = settings.imageOffsetY
                    Canvas(modifier = imageModifier) {
                        val rect = wallpaperDrawRect(
                            containerWidth = size.width,
                            containerHeight = size.height,
                            imageWidth = image.width.toFloat(),
                            imageHeight = image.height.toFloat(),
                            scale = imageScale,
                            offsetX = imageOffsetX,
                            offsetY = imageOffsetY,
                        )
                        drawImage(
                            image = image,
                            dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                            dstSize = IntSize(
                                rect.width.roundToInt().coerceAtLeast(1),
                                rect.height.roundToInt().coerceAtLeast(1),
                            ),
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                }

                if (dimAlpha > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(veilColor.copy(alpha = dimAlpha)),
                    )
                }
            }
        }
    }
}

/** 壁纸取景：缩放倍率 + 平移比例，语义见 [ChatBackgroundSettings] 三字段注释。 */
internal data class WallpaperTransform(
    val scale: Float = MIN_WALLPAPER_IMAGE_SCALE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    fun normalized(): WallpaperTransform = WallpaperTransform(
        scale = scale.takeIf { it.isFinite() }
            ?.coerceIn(MIN_WALLPAPER_IMAGE_SCALE, MAX_WALLPAPER_IMAGE_SCALE)
            ?: MIN_WALLPAPER_IMAGE_SCALE,
        offsetX = offsetX.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        offsetY = offsetY.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
    )
}

internal fun ChatBackgroundSettings.wallpaperTransform(): WallpaperTransform =
    WallpaperTransform(imageScale, imageOffsetX, imageOffsetY).normalized()

internal fun ChatBackgroundSettings.withWallpaperTransform(
    transform: WallpaperTransform,
): ChatBackgroundSettings {
    val normalized = transform.normalized()
    return copy(
        imageScale = normalized.scale,
        imageOffsetX = normalized.offsetX,
        imageOffsetY = normalized.offsetY,
    )
}

/** 图片在容器坐标系中的绘制矩形（像素，左上可为负）。 */
internal data class WallpaperDrawRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/**
 * 取景数学（渲染与编辑器共用，纯函数可单测）：
 * 先按 Crop 填满求基础缩放，再乘用户倍率；平移比例 -1..1 映射到
 * 「超出容器的那部分」的一半行程，±1 时图片边与容器边贴齐，永不露底。
 * scale=1、offset=0 时即旧版居中 Crop。
 */
internal fun wallpaperDrawRect(
    containerWidth: Float,
    containerHeight: Float,
    imageWidth: Float,
    imageHeight: Float,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
): WallpaperDrawRect {
    if (containerWidth <= 0f || containerHeight <= 0f || imageWidth <= 0f || imageHeight <= 0f) {
        return WallpaperDrawRect(0f, 0f, containerWidth.coerceAtLeast(0f), containerHeight.coerceAtLeast(0f))
    }
    val safeScale = scale.takeIf { it.isFinite() }
        ?.coerceIn(MIN_WALLPAPER_IMAGE_SCALE, MAX_WALLPAPER_IMAGE_SCALE)
        ?: MIN_WALLPAPER_IMAGE_SCALE
    val baseScale = max(containerWidth / imageWidth, containerHeight / imageHeight)
    val drawWidth = imageWidth * baseScale * safeScale
    val drawHeight = imageHeight * baseScale * safeScale
    val overflowX = (drawWidth - containerWidth).coerceAtLeast(0f)
    val overflowY = (drawHeight - containerHeight).coerceAtLeast(0f)
    val safeOffsetX = offsetX.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    val safeOffsetY = offsetY.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    return WallpaperDrawRect(
        left = -overflowX / 2f + safeOffsetX * overflowX / 2f,
        top = -overflowY / 2f + safeOffsetY * overflowY / 2f,
        width = drawWidth,
        height = drawHeight,
    )
}

/**
 * 编辑器手势增量 → 新取景：双指缩放以双指中心为锚点（中心下的图片点保持不动），
 * 单指拖动直接平移；结果钳位到合法取景（不露边）。纯函数可单测。
 *
 * @param centroid 双指中心（单指时为触点）在容器坐标系中的位置，像素。
 * @param pan 本帧平移增量，像素。
 * @param zoom 本帧缩放倍率增量（1 = 不变）。
 */
internal fun wallpaperTransformAfterGesture(
    current: WallpaperTransform,
    containerWidth: Float,
    containerHeight: Float,
    imageWidth: Float,
    imageHeight: Float,
    centroid: Offset,
    pan: Offset,
    zoom: Float,
): WallpaperTransform {
    if (containerWidth <= 0f || containerHeight <= 0f || imageWidth <= 0f || imageHeight <= 0f) {
        return current.normalized()
    }
    val start = current.normalized()
    val safeZoom = zoom.takeIf { it.isFinite() && it > 0f } ?: 1f
    val nextScale = (start.scale * safeZoom)
        .coerceIn(MIN_WALLPAPER_IMAGE_SCALE, MAX_WALLPAPER_IMAGE_SCALE)

    // 缩放前锚点在图片内的相对位置（0..1），缩放后反解平移比例使锚点不动，再叠加拖动。
    val before = wallpaperDrawRect(
        containerWidth, containerHeight, imageWidth, imageHeight,
        start.scale, start.offsetX, start.offsetY,
    )
    val anchorU = if (before.width > 0f) (centroid.x - before.left) / before.width else 0.5f
    val anchorV = if (before.height > 0f) (centroid.y - before.top) / before.height else 0.5f
    val scaled = wallpaperDrawRect(
        containerWidth, containerHeight, imageWidth, imageHeight,
        nextScale, 0f, 0f,
    )
    val desiredLeft = centroid.x - anchorU * scaled.width + pan.x
    val desiredTop = centroid.y - anchorV * scaled.height + pan.y
    val overflowX = (scaled.width - containerWidth).coerceAtLeast(0f)
    val overflowY = (scaled.height - containerHeight).coerceAtLeast(0f)
    return WallpaperTransform(
        scale = nextScale,
        offsetX = if (overflowX > 0f) (desiredLeft + overflowX / 2f) / (overflowX / 2f) else 0f,
        offsetY = if (overflowY > 0f) (desiredTop + overflowY / 2f) / (overflowY / 2f) else 0f,
    ).normalized()
}

/**
 * 消息卡片底板色。
 *
 * 返回 `null` 表示「不要底板」——即 [ChatBackgroundType.NONE] 或 [ChatMessageSurfaceStyle.TRANSPARENT] 时
 * 沿用聊天页通透排版（柔和渐变预设下直接铺在背景上，不强包白卡）。
 */
internal fun resolveChatMessageCardSurface(
    settings: ChatBackgroundSettings,
    isDark: Boolean,
): Color? {
    if (settings.type == ChatBackgroundType.NONE || settings.surfaceStyle == ChatMessageSurfaceStyle.TRANSPARENT) {
        return null
    }
    return when (settings.surfaceStyle) {
        ChatMessageSurfaceStyle.TRANSPARENT -> null
        ChatMessageSurfaceStyle.SOLID_CARD -> {
            if (isDark) Color(0xFF1C1D21) else Color(0xFFFFFFFF)
        }
        ChatMessageSurfaceStyle.TRANSLUCENT_CARD -> {
            val alpha = settings.cardAlpha.coerceIn(0.55f, 0.96f)
            if (isDark) {
                Color(0xFF18191D).copy(alpha = alpha)
            } else {
                Color(0xFFFFFFFF).copy(alpha = alpha)
            }
        }
    }
}

/**
 * 消息卡片描边色：与底板配套，无背景或无底板模式返回全透明（等价于不画描边）。
 */
internal fun resolveChatMessageCardBorder(
    settings: ChatBackgroundSettings,
    isDark: Boolean,
): Color {
    if (settings.type == ChatBackgroundType.NONE || settings.surfaceStyle == ChatMessageSurfaceStyle.TRANSPARENT) {
        return Color.Transparent
    }
    return when (settings.surfaceStyle) {
        ChatMessageSurfaceStyle.TRANSPARENT -> Color.Transparent
        ChatMessageSurfaceStyle.SOLID_CARD -> {
            if (isDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.055f)
        }
        ChatMessageSurfaceStyle.TRANSLUCENT_CARD -> {
            if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.075f)
        }
    }
}

/** 预设渐变的展示用小色块（用于设置页的圆形色标）。 */
internal fun presetSwatchBrush(preset: ChatBackgroundPreset, isDark: Boolean): Brush =
    ChatBackgroundPresets.brushFor(preset, isDark)

/**
 * 加载自定义壁纸位图（单槽缓存 + 后台采样解码），背景层与设置页取景编辑器共用，
 * 保证两处看到的是同一张图、同一尺寸。路径为空/文件缺失/解码失败返回 null。
 */
@Composable
internal fun rememberWallpaperBitmap(path: String?) =
    produceState<ImageBitmap?>(
        initialValue = path?.takeIf { it.isNotBlank() }?.let { peekCachedWallpaper(it) },
        path,
    ) {
        val target = path?.takeIf { it.isNotBlank() }
        value = if (target == null) {
            null
        } else {
            peekCachedWallpaper(target) ?: withContext(Dispatchers.IO) { decodeWallpaper(target) }
        }
    }

@Volatile
private var cachedWallpaperKey: String? = null

@Volatile
private var cachedWallpaperBitmap: ImageBitmap? = null

private fun wallpaperCacheKey(file: File): String =
    "${file.absolutePath}|${file.lastModified()}|${file.length()}"

private fun peekCachedWallpaper(path: String): ImageBitmap? {
    val file = File(path.removePrefix("file://"))
    if (!file.isFile || file.length() <= 0L) return null
    val key = wallpaperCacheKey(file)
    return if (cachedWallpaperKey == key) cachedWallpaperBitmap else null
}

/**
 * 后台采样解码壁纸：长边限制 1920px，PNG/JPEG/WEBP 都走同一个 `BitmapFactory`。
 * 解码成功后放入单槽内存缓存，切页返回时零闪烁直出；任何异常都返回 null，由调用侧降级。
 */
private fun decodeWallpaper(path: String): ImageBitmap? = runCatching {
    val file = File(path.removePrefix("file://"))
    if (!file.isFile || file.length() <= 0L) return null
    val key = wallpaperCacheKey(file)
    if (cachedWallpaperKey == key) {
        cachedWallpaperBitmap?.let { return it }
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null

    var sample = 1
    val limit = 1920
    while ((width / sample) > limit || (height / sample) > limit) {
        sample *= 2
    }

    BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        },
    )?.asImageBitmap()?.also { decoded ->
        cachedWallpaperKey = key
        cachedWallpaperBitmap = decoded
    }
}.getOrNull()
