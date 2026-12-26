package io.github.mangi.eta.data.model

import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

const val MIN_INTERFACE_SCALE = 0.75f
const val MAX_INTERFACE_SCALE = 1.20f
const val DEFAULT_INTERFACE_SCALE = 1.0f

@Serializable
enum class ChatBackgroundType(val persistedValue: String) {
    NONE("none"),
    PRESET_GRADIENT("preset_gradient"),
    CUSTOM_IMAGE("custom_image");

    companion object {
        fun fromPersistedValue(value: String?): ChatBackgroundType =
            entries.firstOrNull { it.persistedValue == value } ?: NONE
    }
}

@Serializable
enum class ChatMessageSurfaceStyle(val persistedValue: String) {
    TRANSPARENT("transparent"),
    SOLID_CARD("solid_card"),
    TRANSLUCENT_CARD("translucent_card");

    companion object {
        fun fromPersistedValue(value: String?): ChatMessageSurfaceStyle =
            entries.firstOrNull { it.persistedValue == value } ?: SOLID_CARD
    }
}

/** 自定义壁纸变换的缩放范围：1 = 居中裁剪填满（Crop），最大放大 4 倍。 */
const val MIN_WALLPAPER_IMAGE_SCALE = 1f
const val MAX_WALLPAPER_IMAGE_SCALE = 4f

@Serializable
data class ChatBackgroundSettings(
    val type: ChatBackgroundType = ChatBackgroundType.NONE,
    val presetId: String = "mist_blue",
    val customImagePath: String? = null,
    val blurDp: Float = 0f,
    val dimAlpha: Float = 0.16f,
    val surfaceStyle: ChatMessageSurfaceStyle = ChatMessageSurfaceStyle.SOLID_CARD,
    val cardAlpha: Float = 0.92f,
    /**
     * 自定义壁纸的取景变换（旧数据无此三字段时走默认值 = 居中填满，与旧渲染一致）：
     * - [imageScale] 相对「Crop 填满」的放大倍率，[MIN_WALLPAPER_IMAGE_SCALE]..
     *   [MAX_WALLPAPER_IMAGE_SCALE]；不小于 1 保证任何取景下都不露底色边。
     * - [imageOffsetX] / [imageOffsetY] 平移量，-1..1，0 = 居中；±1 = 图片对应边
     *   与容器边贴齐。存比例而非像素，换分辨率/容器宽高比时取景语义不变。
     */
    val imageScale: Float = MIN_WALLPAPER_IMAGE_SCALE,
    val imageOffsetX: Float = 0f,
    val imageOffsetY: Float = 0f,
) {
    fun normalized(): ChatBackgroundSettings = copy(
        blurDp = blurDp.takeIf { it.isFinite() }?.coerceIn(0f, 24f) ?: 0f,
        dimAlpha = dimAlpha.takeIf { it.isFinite() }?.coerceIn(0f, 0.7f) ?: 0.16f,
        cardAlpha = cardAlpha.takeIf { it.isFinite() }?.coerceIn(0.55f, 0.96f) ?: 0.92f,
        imageScale = imageScale.takeIf { it.isFinite() }
            ?.coerceIn(MIN_WALLPAPER_IMAGE_SCALE, MAX_WALLPAPER_IMAGE_SCALE)
            ?: MIN_WALLPAPER_IMAGE_SCALE,
        imageOffsetX = imageOffsetX.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        imageOffsetY = imageOffsetY.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
    )

    /** 换新壁纸时回到居中填满，避免旧取景套到新图上。 */
    fun withResetImageTransform(): ChatBackgroundSettings = copy(
        imageScale = MIN_WALLPAPER_IMAGE_SCALE,
        imageOffsetX = 0f,
        imageOffsetY = 0f,
    )
}

@Serializable
enum class ChatChromeStyle(val persistedValue: String) {
    FLAT_MINIMAL("flat_minimal"),
    LIQUID_GLASS("liquid_glass");

    companion object {
        fun fromPersistedValue(value: String?): ChatChromeStyle =
            entries.firstOrNull { it.persistedValue == value } ?: FLAT_MINIMAL
    }
}

@Serializable
enum class StartupConversationMode(val persistedValue: String) {
    LAST_CONVERSATION("last_conversation"),
    NEW_CONVERSATION("new_conversation");

    companion object {
        fun fromPersistedValue(value: String?): StartupConversationMode =
            entries.firstOrNull { it.persistedValue == value } ?: LAST_CONVERSATION
    }
}

@Serializable
enum class EmptyStateSuggestionMode(val persistedValue: String) {
    SMART("smart"),
    CUSTOM("custom"),
    HIDDEN("hidden");

    companion object {
        fun fromPersistedValue(value: String?): EmptyStateSuggestionMode =
            entries.firstOrNull { it.persistedValue == value } ?: HIDDEN
    }
}

@Serializable
data class CustomQuickPrompt(
    val id: String,
    val title: String,
    val prompt: String,
    val sendImmediately: Boolean = false,
)

@Serializable
data class AppearanceSettings(
    val themeMode: AppearanceThemeMode = AppearanceThemeMode.SYSTEM,
    val monetEnabled: Boolean = false,
    val paletteStyle: AppearancePaletteStyle = AppearancePaletteStyle.TONAL_SPOT,
    val accentColor: AppearanceAccentColor = AppearanceAccentColor.SYSTEM,
    val pureBlackEnabled: Boolean = false,
    val progressiveBlurEnabled: Boolean = true,
    val swipeDismissEnabled: Boolean = true,
    val predictiveBackEnabled: Boolean = true,
    val showMessageTimestamp: Boolean = false,
    val enterToSendEnabled: Boolean = false,
    val interfaceScale: Float = DEFAULT_INTERFACE_SCALE,
    val chatChromeStyle: ChatChromeStyle = ChatChromeStyle.FLAT_MINIMAL,
    val chatBackground: ChatBackgroundSettings = ChatBackgroundSettings(),
    val startupConversationMode: StartupConversationMode = StartupConversationMode.LAST_CONVERSATION,
    // 2.1.7 起默认极简留白（隐藏）；已手动改过的用户有持久化值，不覆盖。
    val emptyStateSuggestionMode: EmptyStateSuggestionMode = EmptyStateSuggestionMode.HIDDEN,
    val hideEmptyStateGreeting: Boolean = false,
    val customQuickPrompts: List<CustomQuickPrompt> = emptyList(),
    val appIconId: String = "default",
    val dailyTokenBudget: Long = 0L,
    /** Next 形象（对话页玩偶圆圈+胶囊+进度卡）开关，默认开。 */
    val dollEnabled: Boolean = true,
    /** 玩偶名字（2.1.8 长按玩偶/胶囊改名）：空=用助手名/角色名，非空时胶囊显示它。 */
    val dollName: String = "",
) {
    fun normalized(): AppearanceSettings = copy(
        interfaceScale = normalizeInterfaceScale(interfaceScale),
        chatBackground = chatBackground.normalized(),
        customQuickPrompts = customQuickPrompts
            .filter { it.title.isNotBlank() && it.prompt.isNotBlank() }
            .take(6),
        appIconId = appIconId.ifBlank { "default" },
        dailyTokenBudget = dailyTokenBudget.coerceAtLeast(0L),
        dollName = dollName.trim().take(12),
    )
}

@Serializable
enum class AppearanceThemeMode(val persistedValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceThemeMode =
            entries.firstOrNull { it.persistedValue == value } ?: SYSTEM
    }
}

@Serializable
enum class AppearancePaletteStyle(val persistedValue: String) {
    TONAL_SPOT("tonal_spot"),
    NEUTRAL("neutral"),
    VIBRANT("vibrant"),
    EXPRESSIVE("expressive"),
    RAINBOW("rainbow"),
    FRUIT_SALAD("fruit_salad"),
    MONOCHROME("monochrome"),
    FIDELITY("fidelity"),
    CONTENT("content"),
    CMF("cmf");

    companion object {
        fun fromPersistedValue(value: String?): AppearancePaletteStyle =
            entries.firstOrNull { it.persistedValue == value } ?: TONAL_SPOT
    }
}

@Serializable
enum class AppearanceAccentColor(val persistedValue: String) {
    SYSTEM("system"),
    BLUE("blue"),
    PURPLE("purple"),
    PINK("pink"),
    RED("red"),
    ORANGE("orange"),
    YELLOW("yellow"),
    GREEN("green"),
    TEAL("teal");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceAccentColor =
            entries.firstOrNull { it.persistedValue == value } ?: SYSTEM
    }
}

fun normalizeInterfaceScale(value: Float): Float =
    if (value.isFinite()) {
        val clamped = value.coerceIn(MIN_INTERFACE_SCALE, MAX_INTERFACE_SCALE)
        (clamped * 100f).roundToInt() / 100f
    } else {
        DEFAULT_INTERFACE_SCALE
    }
