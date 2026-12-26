package io.github.mangi.eta.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 余额胶囊外观字段契约：默认值与旧渲染一致、旧 JSON 缺字段兼容、归一化钳位。
 * 设置页外观控件与聊天页胶囊渲染共用这组键名。
 */
class BalanceCapsuleSettingsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Test
    fun appearanceDefaultsMatchLegacyRendering() {
        val settings = BalanceCapsuleSettings()
        assertEquals(1f, settings.sizeScale, 0.0001f)
        assertEquals(BalanceCapsuleSettings.COLOR_FOLLOW_THEME, settings.backgroundColorArgb)
        assertEquals(0.97f, settings.opacity, 0.0001f)
        assertEquals(true, settings.shadowEnabled)
        assertEquals(6f, settings.shadowElevationDp, 0.0001f)
    }

    @Test
    fun legacyJsonWithoutAppearanceFieldsUsesDefaults() {
        val legacy = json.decodeFromString(
            BalanceCapsuleSettings.serializer(),
            """{"enabled":true,"positionXFraction":0.0,"positionYFraction":0.5}""",
        )
        assertEquals(1f, legacy.sizeScale, 0.0001f)
        assertEquals(0L, legacy.backgroundColorArgb)
        assertEquals(0.97f, legacy.opacity, 0.0001f)
        assertEquals(true, legacy.shadowEnabled)
        assertEquals(6f, legacy.shadowElevationDp, 0.0001f)
    }

    @Test
    fun appearanceRoundTripsAndNormalizes() {
        val original = BalanceCapsuleSettings(
            sizeScale = 1.25f,
            backgroundColorArgb = 0xFF2B2B31L,
            opacity = 0.8f,
            shadowEnabled = false,
            shadowElevationDp = 12f,
        )
        val decoded = json.decodeFromString(
            BalanceCapsuleSettings.serializer(),
            json.encodeToString(BalanceCapsuleSettings.serializer(), original),
        )
        assertEquals(original, decoded)

        val clamped = BalanceCapsuleSettings(
            sizeScale = 99f,
            opacity = 0.01f,
            shadowElevationDp = Float.NaN,
        ).normalized()
        assertEquals(BalanceCapsuleSettings.SIZE_SCALE_MAX, clamped.sizeScale, 0.0001f)
        assertEquals(BalanceCapsuleSettings.OPACITY_MIN, clamped.opacity, 0.0001f)
        assertEquals(
            BalanceCapsuleSettings.DEFAULT_SHADOW_ELEVATION_DP,
            clamped.shadowElevationDp,
            0.0001f,
        )
    }
}
