package io.github.mangi.eta.data.model

import androidx.compose.ui.graphics.Color
import io.github.mangi.eta.ui.components.chat.shell.ChatBackgroundPresets
import io.github.mangi.eta.ui.components.chat.shell.resolveChatMessageCardBorder
import io.github.mangi.eta.ui.components.chat.shell.resolveChatMessageCardSurface
import io.github.mangi.eta.ui.components.chat.shell.WallpaperTransform
import io.github.mangi.eta.ui.components.chat.shell.wallpaperDrawRect
import io.github.mangi.eta.ui.components.chat.shell.wallpaperTransform
import io.github.mangi.eta.ui.components.chat.shell.wallpaperTransformAfterGesture
import io.github.mangi.eta.ui.components.chat.shell.withWallpaperTransform
import androidx.compose.ui.geometry.Offset
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 聊天背景设置的契约测试：默认值、序列化往返、预设完整性与卡片材质解析。
 *
 * 这些是纯数据 / 纯函数，不进入 Compose 组合，因此可直接在 JVM 单测里跑。
 */
class ChatBackgroundSettingsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Test
    fun defaultsAreNoBackgroundWithNeutralSurface() {
        val settings = ChatBackgroundSettings()

        assertEquals(ChatBackgroundType.NONE, settings.type)
        assertEquals("mist_blue", settings.presetId)
        assertNull(settings.customImagePath)
        assertEquals(0f, settings.blurDp, 0.0001f)
        assertEquals(0.16f, settings.dimAlpha, 0.0001f)
        assertEquals(ChatMessageSurfaceStyle.SOLID_CARD, settings.surfaceStyle)
        assertEquals(0.92f, settings.cardAlpha, 0.0001f)

        // 默认态必须完全不变：无背景 + 无底板
        assertNull(resolveChatMessageCardSurface(settings, isDark = false))
        assertNull(resolveChatMessageCardSurface(settings, isDark = true))
        assertEquals(Color.Transparent, resolveChatMessageCardBorder(settings, isDark = true))
        assertEquals(Color.Transparent, resolveChatMessageCardBorder(settings, isDark = false))
    }

    @Test
    fun defaultsAreCarriedByAppearanceSettings() {
        val appearance = AppearanceSettings()
        assertEquals(ChatBackgroundSettings(), appearance.chatBackground)
    }

    @Test
    fun serializationRoundTripsThroughJson() {
        val original = ChatBackgroundSettings(
            type = ChatBackgroundType.CUSTOM_IMAGE,
            presetId = "deep_nebula",
            customImagePath = "/storage/emulated/0/Pictures/wall.webp",
            blurDp = 12.5f,
            dimAlpha = 0.42f,
            surfaceStyle = ChatMessageSurfaceStyle.TRANSLUCENT_CARD,
            cardAlpha = 0.8f,
        )
        val encoded = json.encodeToString(ChatBackgroundSettings.serializer(), original)
        val decoded = json.decodeFromString(ChatBackgroundSettings.serializer(), encoded)

        assertEquals(original, decoded)
        assertEquals(ChatBackgroundType.CUSTOM_IMAGE, decoded.type)
        assertEquals("deep_nebula", decoded.presetId)
        assertEquals("/storage/emulated/0/Pictures/wall.webp", decoded.customImagePath)
        assertEquals(12.5f, decoded.blurDp, 0.0001f)
        assertEquals(0.42f, decoded.dimAlpha, 0.0001f)
        assertEquals(ChatMessageSurfaceStyle.TRANSLUCENT_CARD, decoded.surfaceStyle)
        assertEquals(0.8f, decoded.cardAlpha, 0.0001f)
    }

    @Test
    fun unknownOrMissingFieldsFallBackToDefaults() {
        val partial = json.decodeFromString(
            ChatBackgroundSettings.serializer(),
            """{"type":"PRESET_GRADIENT"}""",
        )
        assertEquals(ChatBackgroundType.PRESET_GRADIENT, partial.type)
        assertEquals("mist_blue", partial.presetId)
        assertEquals(0.16f, partial.dimAlpha, 0.0001f)
        assertEquals(ChatMessageSurfaceStyle.SOLID_CARD, partial.surfaceStyle)

        val empty = json.decodeFromString(ChatBackgroundSettings.serializer(), "{}")
        assertEquals(ChatBackgroundSettings(), empty)

        val extra = json.decodeFromString(
            ChatBackgroundSettings.serializer(),
            """{"type":"NONE","futureField":123}""",
        )
        assertEquals(ChatBackgroundType.NONE, extra.type)
    }

    @Test
    fun enumPersistedValuesRoundTripAndRejectUnknown() {
        ChatBackgroundType.entries.forEach { type ->
            assertEquals(type, ChatBackgroundType.fromPersistedValue(type.persistedValue))
        }
        assertEquals(ChatBackgroundType.NONE, ChatBackgroundType.fromPersistedValue("bogus"))
        assertEquals(ChatBackgroundType.NONE, ChatBackgroundType.fromPersistedValue(null))

        ChatMessageSurfaceStyle.entries.forEach { style ->
            assertEquals(style, ChatMessageSurfaceStyle.fromPersistedValue(style.persistedValue))
        }
        assertEquals(
            ChatMessageSurfaceStyle.SOLID_CARD,
            ChatMessageSurfaceStyle.fromPersistedValue("bogus"),
        )
        assertEquals(
            ChatMessageSurfaceStyle.SOLID_CARD,
            ChatMessageSurfaceStyle.fromPersistedValue(null),
        )
    }

    @Test
    fun fivePresetsArePresentWithStableIds() {
        val ids = ChatBackgroundPresets.all.map { it.id }
        assertEquals(5, ids.size)
        assertEquals(
            listOf(
                "mist_blue",
                "twilight_violet",
                "warm_sand",
                "celadon_fog",
                "deep_nebula",
            ),
            ids,
        )
        assertEquals("id 必须唯一", ids.size, ids.toSet().size)

        ChatBackgroundPresets.all.forEach { preset ->
            assertTrue("${preset.id} 必须有浅色渐变", preset.lightColors.size >= 2)
            assertTrue("${preset.id} 必须有深色渐变", preset.darkColors.size >= 2)
            assertTrue("${preset.id} 的 labelRes 必须有效", preset.labelRes != 0)
        }
    }

    @Test
    fun findPresetFallsBackToFirstEntry() {
        assertEquals("mist_blue", ChatBackgroundPresets.findPreset("mist_blue").id)
        assertEquals("deep_nebula", ChatBackgroundPresets.findPreset("deep_nebula").id)
        assertEquals("mist_blue", ChatBackgroundPresets.findPreset("does_not_exist").id)
        assertEquals("mist_blue", ChatBackgroundPresets.findPreset("").id)
        assertEquals("mist_blue", ChatBackgroundPresets.findPreset("  ").id)
    }

    @Test
    fun brushIsAvailableForEveryPresetInBothThemes() {
        ChatBackgroundPresets.all.forEach { preset ->
            assertNotNull(
                "${preset.id} 浅色主题应可构建渐变",
                ChatBackgroundPresets.brushFor(preset, isDark = false),
            )
            assertNotNull(
                "${preset.id} 深色主题应可构建渐变",
                ChatBackgroundPresets.brushFor(preset, isDark = true),
            )
        }
    }

    @Test
    fun solidCardSurfaceIsOpaqueInBothThemes() {
        val settings = ChatBackgroundSettings(
            type = ChatBackgroundType.PRESET_GRADIENT,
            surfaceStyle = ChatMessageSurfaceStyle.SOLID_CARD,
        )

        val light = resolveChatMessageCardSurface(settings, isDark = false)
        assertNotNull(light)
        assertEquals(Color(0xFFFFFFFF), light)
        assertEquals(1f, light!!.alpha, 0.0001f)

        val dark = resolveChatMessageCardSurface(settings, isDark = true)
        assertNotNull(dark)
        assertEquals(Color(0xFF1C1D21), dark)
        assertEquals(1f, dark!!.alpha, 0.0001f)

        assertTrue(
            "纯色卡片描边应几乎不可见但非全透明",
            resolveChatMessageCardBorder(settings, isDark = true).alpha in 0.01f..0.2f,
        )
    }

    @Test
    fun translucentCardSurfaceClampsAlphaIntoRange() {
        // Compose Color 的 alpha 是 8 bit 量化存储（0.55f ≈ 140/255 ≈ 0.5490），
        // 因此这里用 0.01 容差比较钳位结果，而不是精确浮点相等。
        val low = ChatBackgroundSettings(
            type = ChatBackgroundType.PRESET_GRADIENT,
            surfaceStyle = ChatMessageSurfaceStyle.TRANSLUCENT_CARD,
            cardAlpha = 0.1f,
        )
        val lowSurface = resolveChatMessageCardSurface(low, isDark = false)
        assertNotNull(lowSurface)
        assertEquals(0.55f, lowSurface!!.alpha, 0.01f)

        // cardAlpha 高于上限 → 压到 0.96
        val high = low.copy(cardAlpha = 1.4f)
        val highSurface = resolveChatMessageCardSurface(high, isDark = true)
        assertNotNull(highSurface)
        assertEquals(0.96f, highSurface!!.alpha, 0.01f)

        // 区间内原样保留
        val mid = low.copy(cardAlpha = 0.84f)
        val midSurface = resolveChatMessageCardSurface(mid, isDark = true)
        assertNotNull(midSurface)
        assertEquals(0.84f, midSurface!!.alpha, 0.01f)
    }

    @Test
    fun transparentSurfaceReturnsNullEvenWithBackground() {
        val gradientTransparent = ChatBackgroundSettings(
            type = ChatBackgroundType.PRESET_GRADIENT,
            surfaceStyle = ChatMessageSurfaceStyle.TRANSPARENT,
        )
        assertNull(resolveChatMessageCardSurface(gradientTransparent, isDark = false))
        assertNull(resolveChatMessageCardSurface(gradientTransparent, isDark = true))
        assertEquals(Color.Transparent, resolveChatMessageCardBorder(gradientTransparent, isDark = false))
        assertEquals(Color.Transparent, resolveChatMessageCardBorder(gradientTransparent, isDark = true))

        val imageTransparent = gradientTransparent.copy(
            type = ChatBackgroundType.CUSTOM_IMAGE,
            customImagePath = "/tmp/wall.jpg",
        )
        assertNull(resolveChatMessageCardSurface(imageTransparent, isDark = false))
        assertEquals(Color.Transparent, resolveChatMessageCardBorder(imageTransparent, isDark = true))
    }

    @Test
    fun customImageTypeAlsoProducesCardSurface() {
        val settings = ChatBackgroundSettings(
            type = ChatBackgroundType.CUSTOM_IMAGE,
            customImagePath = "/tmp/wall.jpg",
            surfaceStyle = ChatMessageSurfaceStyle.TRANSLUCENT_CARD,
        )
        val surface = resolveChatMessageCardSurface(settings, isDark = true)
        assertNotNull("开启自定义壁纸后必须有卡片底板", surface)
        assertTrue(surface!!.alpha in 0.55f..0.96f)
        assertTrue(resolveChatMessageCardBorder(settings, isDark = true).alpha > 0f)
    }

    @Test
    fun fadeAlphaAndBlurStayUsableAcrossExtremeValues() {
        // 滑块允许的极端值不应破坏解析结果的可用性
        val extreme = ChatBackgroundSettings(
            type = ChatBackgroundType.PRESET_GRADIENT,
            blurDp = 999f,
            dimAlpha = 5f,
            surfaceStyle = ChatMessageSurfaceStyle.TRANSLUCENT_CARD,
            cardAlpha = -3f,
        )
        val surface = resolveChatMessageCardSurface(extreme, isDark = false)
        assertNotNull(surface)
        assertEquals(0.55f, surface!!.alpha, 0.01f)

        // 反向极端：全 0 也应给出合法底板
        val zeros = extreme.copy(dimAlpha = 0f, blurDp = 0f, cardAlpha = 0.92f)
        val zeroSurface = resolveChatMessageCardSurface(zeros, isDark = false)
        assertNotNull(zeroSurface)
        assertEquals(0.92f, zeroSurface!!.alpha, 0.01f)
    }

    @Test
    fun legacyJsonWithoutTransformDefaultsToCenteredCrop() {
        val legacy = json.decodeFromString(
            ChatBackgroundSettings.serializer(),
            """{"type":"CUSTOM_IMAGE","customImagePath":"/tmp/old.jpg","blurDp":6.0}""",
        )
        assertEquals(1f, legacy.imageScale, 0.0001f)
        assertEquals(0f, legacy.imageOffsetX, 0.0001f)
        assertEquals(0f, legacy.imageOffsetY, 0.0001f)
        assertEquals(WallpaperTransform(), legacy.wallpaperTransform())
    }

    @Test
    fun transformRoundTripsAndNormalizes() {
        val original = ChatBackgroundSettings(
            type = ChatBackgroundType.CUSTOM_IMAGE,
            customImagePath = "/tmp/wall.jpg",
            imageScale = 2.5f,
            imageOffsetX = -0.4f,
            imageOffsetY = 0.75f,
        )
        val decoded = json.decodeFromString(
            ChatBackgroundSettings.serializer(),
            json.encodeToString(ChatBackgroundSettings.serializer(), original),
        )
        assertEquals(original, decoded)

        val clamped = original.copy(imageScale = 99f, imageOffsetX = -9f, imageOffsetY = Float.NaN)
            .normalized()
        assertEquals(MAX_WALLPAPER_IMAGE_SCALE, clamped.imageScale, 0.0001f)
        assertEquals(-1f, clamped.imageOffsetX, 0.0001f)
        assertEquals(0f, clamped.imageOffsetY, 0.0001f)
        assertEquals(
            ChatBackgroundSettings(),
            ChatBackgroundSettings().withWallpaperTransform(WallpaperTransform()),
        )
        assertEquals(
            WallpaperTransform(),
            original.withResetImageTransform().wallpaperTransform(),
        )
    }

    @Test
    fun defaultTransformIsCenteredCropFill() {
        // 容器 400x800（竖屏），图片 1000x1000：Crop 基础缩放 0.8，绘制 800x800 居中。
        val rect = wallpaperDrawRect(400f, 800f, 1000f, 1000f, 1f, 0f, 0f)
        assertEquals(800f, rect.width, 0.01f)
        assertEquals(800f, rect.height, 0.01f)
        assertEquals(-200f, rect.left, 0.01f)
        assertEquals(0f, rect.top, 0.01f)
    }

    @Test
    fun offsetExtremesAlignImageEdgesWithoutGaps() {
        val left = wallpaperDrawRect(400f, 800f, 1000f, 1000f, 1f, -1f, 0f)
        assertEquals(400f, left.left + left.width, 0.01f)
        val right = wallpaperDrawRect(400f, 800f, 1000f, 1000f, 1f, 1f, 0f)
        assertEquals(0f, right.left, 0.01f)
        // 放大后任意偏移都盖满容器
        val zoomed = wallpaperDrawRect(400f, 800f, 1000f, 500f, 3f, 0.9f, -0.9f)
        assertTrue(zoomed.left <= 0f && zoomed.top <= 0f)
        assertTrue(zoomed.left + zoomed.width >= 400f)
        assertTrue(zoomed.top + zoomed.height >= 800f)
    }

    @Test
    fun gesturePanAndZoomClampToCover() {
        val start = WallpaperTransform()
        // 向右拖 100px：overflowX=400，半行程 200，offsetX 应为 0.5
        val panned = wallpaperTransformAfterGesture(
            start, 400f, 800f, 1000f, 1000f,
            centroid = Offset(200f, 400f), pan = Offset(100f, 0f), zoom = 1f,
        )
        assertEquals(0.5f, panned.offsetX, 0.01f)
        assertEquals(1f, panned.scale, 0.01f)
        // 拖过头钳到 1
        val overPanned = wallpaperTransformAfterGesture(
            start, 400f, 800f, 1000f, 1000f,
            centroid = Offset(200f, 400f), pan = Offset(9999f, 0f), zoom = 1f,
        )
        assertEquals(1f, overPanned.offsetX, 0.01f)
        // 缩小到 1 以下钳到 1（不露边），放大钳到上限
        val zoomOut = wallpaperTransformAfterGesture(
            start, 400f, 800f, 1000f, 1000f,
            centroid = Offset(200f, 400f), pan = Offset.Zero, zoom = 0.2f,
        )
        assertEquals(MIN_WALLPAPER_IMAGE_SCALE, zoomOut.scale, 0.01f)
        val zoomIn = wallpaperTransformAfterGesture(
            start, 400f, 800f, 1000f, 1000f,
            centroid = Offset(200f, 400f), pan = Offset.Zero, zoom = 99f,
        )
        assertEquals(MAX_WALLPAPER_IMAGE_SCALE, zoomIn.scale, 0.01f)
        // 以中心放大时中心点不动：offset 保持 0
        val centeredZoom = wallpaperTransformAfterGesture(
            start, 400f, 800f, 1000f, 1000f,
            centroid = Offset(200f, 400f), pan = Offset.Zero, zoom = 2f,
        )
        assertEquals(2f, centeredZoom.scale, 0.01f)
        assertEquals(0f, centeredZoom.offsetX, 0.01f)
        assertEquals(0f, centeredZoom.offsetY, 0.01f)
    }
}
