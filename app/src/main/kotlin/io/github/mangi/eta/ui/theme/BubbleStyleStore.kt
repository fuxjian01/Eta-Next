package io.github.mangi.eta.ui.theme

import android.content.Context
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 气泡尖角形态（只借鉴主流 IM 的形状语言，不复制任何商标资产）：
 * - [TOP_END]：右上小尖角，指向头像一侧（微信 / QQ / LINE / WhatsApp 式）；
 * - [BOTTOM_END]：右下小尖角（Telegram 式）；
 * - [BOTTOM_HOOK]：右下弧形钩尾，从底边扫出（iMessage 式）；
 * - [NONE]：无尖角，靠不对称圆角区分方向（Signal / Discord 式）。
 */
internal enum class BubbleTail {
    NONE,
    TOP_END,
    BOTTOM_END,
    BOTTOM_HOOK,
}

/** 气泡填充渐变方向；[NONE] 为纯色。 */
internal enum class BubbleGradient {
    NONE,
    VERTICAL,
    DIAGONAL,
}

/**
 * 对话气泡款式（出站 / 用户气泡），共 8 款。
 *
 * 兼容约定：枚举名与 [id] 与旧版一一对应、永不改名，旧存储值直接映射到新设计，
 * 已选气泡不会丢失。映射关系：
 * - `wechat_green` 微信绿（保留原色 #95EC69）；
 * - `qq_blue` QQ 蓝、`telegram_blue` Telegram、`imessage_blue` iMessage 蓝；
 * - `imessage_gray`（原 iMessage 灰）→ Discord 紫；
 * - `line_green` LINE 绿、`whatsapp_green` WhatsApp 绿；
 * - `minimal_white`（原极简白）→ Signal 蓝。
 *
 * 每款都有深 / 浅两套配色（参考各家深色模式的出站气泡），文字与渐变两端
 * 的对比度均 ≥ 4.5:1（WCAG AA 正文），由 BubbleStyleTest 锁定。亮蓝系
 * （QQ / iMessage）因此比品牌原色略深一档，换取白字可读。
 */
internal enum class UserBubbleStyle(
    val id: String,
    val label: String,
    private val lightBackground: Color,
    private val lightForeground: Color,
    private val darkBackground: Color,
    private val darkForeground: Color,
    /** 主圆角。 */
    val corner: Dp,
    /** 尖角侧 / 方向侧小圆角。 */
    val smallCorner: Dp = corner,
    val tail: BubbleTail = BubbleTail.NONE,
    private val lightBackgroundEnd: Color? = null,
    private val darkBackgroundEnd: Color? = null,
    private val gradient: BubbleGradient = BubbleGradient.NONE,
    private val lightBorder: Color? = null,
    private val darkBorder: Color? = null,
) {
    /** 微信：小圆角 + 右上尖角，保留微信绿；深色下压暗一档不刺眼。 */
    WECHAT_GREEN(
        id = "wechat_green",
        label = "微信绿",
        lightBackground = Color(0xFF95EC69),
        lightForeground = Color(0xFF111111),
        darkBackground = Color(0xFF57B96A),
        darkForeground = Color(0xFF0B1F12),
        corner = 6.dp,
        smallCorner = 3.dp,
        tail = BubbleTail.TOP_END,
    ),

    /** QQ（按用户截图）：纯色亮蓝气泡 + 白字，无尖角；对方为白气泡（见 AgentMessageBlock）。 */
    QQ_BLUE(
        id = "qq_blue",
        label = "QQ 蓝",
        lightBackground = Color(0xFF0099FF),
        lightForeground = Color(0xFFFFFFFF),
        darkBackground = Color(0xFF0088E6),
        darkForeground = Color(0xFFFFFFFF),
        corner = 14.dp,
        smallCorner = 14.dp,
        tail = BubbleTail.NONE,
    ),

    /**
     * Telegram：15dp 圆角 + 右下尖角。浅色是其标志性的淡绿出站气泡，
     * 深色切到深蓝灰底 + 白字，和蓝色系几款拉开区分。
     */
    TELEGRAM_BLUE(
        id = "telegram_blue",
        label = "Telegram",
        lightBackground = Color(0xFFEAF8D8),
        lightForeground = Color(0xFF12240F),
        darkBackground = Color(0xFF2B5278),
        darkForeground = Color(0xFFFFFFFF),
        corner = 15.dp,
        smallCorner = 5.dp,
        tail = BubbleTail.BOTTOM_END,
        lightBackgroundEnd = Color(0xFFDFF3C2),
        darkBackgroundEnd = Color(0xFF23476B),
        gradient = BubbleGradient.DIAGONAL,
        lightBorder = Color(0x14000000),
        darkBorder = Color(0x1FFFFFFF),
    ),

    /** iMessage：20dp 大圆角 + 右下弧形钩尾，竖向蓝渐变。 */
    IMESSAGE_BLUE(
        id = "imessage_blue",
        label = "iMessage 蓝",
        lightBackground = Color(0xFF0071E3),
        lightForeground = Color(0xFFFFFFFF),
        darkBackground = Color(0xFF0071E3),
        darkForeground = Color(0xFFFFFFFF),
        corner = 20.dp,
        smallCorner = 6.dp,
        tail = BubbleTail.BOTTOM_HOOK,
        lightBackgroundEnd = Color(0xFF0B5ED7),
        darkBackgroundEnd = Color(0xFF0055CC),
        gradient = BubbleGradient.VERTICAL,
    ),

    /** Discord（原 iMessage 灰槽位）：偏方的 10dp 圆角、无尖角，紫蓝对角渐变。 */
    IMESSAGE_GRAY(
        id = "imessage_gray",
        label = "Discord 紫",
        lightBackground = Color(0xFF5865F2),
        lightForeground = Color(0xFFFFFFFF),
        darkBackground = Color(0xFF4E5BD6),
        darkForeground = Color(0xFFFFFFFF),
        corner = 10.dp,
        smallCorner = 10.dp,
        tail = BubbleTail.NONE,
        lightBackgroundEnd = Color(0xFF4752C4),
        darkBackgroundEnd = Color(0xFF3E48B8),
        gradient = BubbleGradient.DIAGONAL,
    ),

    /** LINE：14dp 圆角 + 右上尖角，品牌绿配深字（白字在该绿上对比度不足）。 */
    LINE_GREEN(
        id = "line_green",
        label = "LINE 绿",
        lightBackground = Color(0xFF06C755),
        lightForeground = Color(0xFF04170C),
        darkBackground = Color(0xFF05A847),
        darkForeground = Color(0xFF04170C),
        corner = 14.dp,
        smallCorner = 5.dp,
        tail = BubbleTail.TOP_END,
        lightBackgroundEnd = Color(0xFF05B34D),
        darkBackgroundEnd = Color(0xFF04963F),
        gradient = BubbleGradient.DIAGONAL,
    ),

    /** WhatsApp：7dp 小圆角 + 右上尖角，浅绿底深字；深色切深绿底白字。 */
    WHATSAPP_GREEN(
        id = "whatsapp_green",
        label = "WhatsApp 绿",
        lightBackground = Color(0xFFD9FDD3),
        lightForeground = Color(0xFF111B21),
        darkBackground = Color(0xFF005C4B),
        darkForeground = Color(0xFFFFFFFF),
        corner = 7.dp,
        smallCorner = 2.dp,
        tail = BubbleTail.TOP_END,
        lightBorder = Color(0x12000000),
        darkBorder = Color(0x1FFFFFFF),
    ),

    /** Signal（原极简白槽位）：18dp 大圆角、无尖角，右下小圆角表方向，蓝渐变。 */
    MINIMAL_WHITE(
        id = "minimal_white",
        label = "Signal 蓝",
        lightBackground = Color(0xFF2C6BED),
        lightForeground = Color(0xFFFFFFFF),
        darkBackground = Color(0xFF2C6BED),
        darkForeground = Color(0xFFFFFFFF),
        corner = 18.dp,
        smallCorner = 4.dp,
        tail = BubbleTail.NONE,
        lightBackgroundEnd = Color(0xFF2459C4),
        darkBackgroundEnd = Color(0xFF1F4FA8),
        gradient = BubbleGradient.DIAGONAL,
    );

    val hasTail: Boolean get() = tail != BubbleTail.NONE

    fun background(isDark: Boolean): Color = if (isDark) darkBackground else lightBackground

    fun foreground(isDark: Boolean): Color = if (isDark) darkForeground else lightForeground

    /** 渐变末端色；纯色款返回与 [background] 相同，便于颜色动画统一插值。 */
    fun backgroundEnd(isDark: Boolean): Color =
        (if (isDark) darkBackgroundEnd else lightBackgroundEnd) ?: background(isDark)

    fun borderColor(isDark: Boolean): Color? = if (isDark) darkBorder else lightBorder

    fun fillBrush(isDark: Boolean): Brush =
        fillBrush(background(isDark), backgroundEnd(isDark))

    /** 用给定起止色按本款渐变方向生成画刷，供切换款式时做颜色过渡动画。 */
    fun fillBrush(start: Color, end: Color): Brush = when (gradient) {
        BubbleGradient.NONE -> SolidColor(start)
        BubbleGradient.VERTICAL -> Brush.verticalGradient(listOf(start, end))
        BubbleGradient.DIAGONAL -> Brush.linearGradient(
            colors = listOf(start, end),
            start = Offset.Zero,
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
    }

    /**
     * 生成气泡轮廓：一条连续描边路径（圆角 + 尖角一体），
     * 这样描边 / 阴影不会在尖角根部留下内部接缝。
     * 尖角占右侧固定 7dp 宽度，正文靠调用方内边距避让，不会被裁切。
     */
    fun shape(density: Density): Shape = GenericShape { size, _ ->
        val tailWidth = with(density) { if (hasTail) 7.dp.toPx() else 0f }
        val bodyWidth = (size.width - tailWidth).coerceAtLeast(1f)
        val maxRadius = minOf(bodyWidth, size.height) / 2f
        val big = with(density) { corner.toPx() }.coerceAtMost(maxRadius)
        val small = with(density) { smallCorner.toPx() }.coerceAtMost(maxRadius)
        val topStart = big
        val topEnd = if (tail == BubbleTail.TOP_END) small else big
        val bottomStart = big
        // 右上尖角款右下保持大圆角；右下尖角 / 钩尾款右下收小；
        // 无尖角款（Signal）也用小圆角收右下表方向，Discord 四角一致。
        val bottomEnd = when (tail) {
            BubbleTail.TOP_END -> big
            BubbleTail.BOTTOM_END, BubbleTail.BOTTOM_HOOK -> small
            BubbleTail.NONE -> if (smallCorner == corner) big else small
        }

        addPath(
            Path().apply {
                // 顶边 + 右上角
                moveTo(topStart, 0f)
                lineTo(bodyWidth - topEnd, 0f)
                arcTo(
                    rect = Rect(bodyWidth - 2 * topEnd, 0f, bodyWidth, 2 * topEnd),
                    startAngleDegrees = -90f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                when (tail) {
                    BubbleTail.TOP_END -> {
                        val baseTop = topEnd + with(density) { 1.dp.toPx() }
                        val tipY = baseTop + with(density) { 3.dp.toPx() }
                        val baseBottom = (baseTop + with(density) { 9.dp.toPx() })
                            .coerceAtMost(size.height - bottomEnd)
                        lineTo(bodyWidth, baseTop)
                        quadraticBezierTo(
                            bodyWidth + tailWidth * 0.55f, baseTop + with(density) { 0.5.dp.toPx() },
                            size.width, tipY,
                        )
                        quadraticBezierTo(
                            bodyWidth + tailWidth * 0.35f, baseBottom - with(density) { 1.dp.toPx() },
                            bodyWidth, baseBottom,
                        )
                        lineTo(bodyWidth, size.height - bottomEnd)
                    }
                    BubbleTail.BOTTOM_END -> {
                        val baseTop = (size.height - with(density) { 12.dp.toPx() })
                            .coerceAtLeast(topEnd)
                        val tipY = size.height - with(density) { 2.5.dp.toPx() }
                        lineTo(bodyWidth, baseTop)
                        quadraticBezierTo(
                            bodyWidth + tailWidth * 0.45f, baseTop + with(density) { 4.dp.toPx() },
                            size.width, tipY,
                        )
                        quadraticBezierTo(
                            bodyWidth + tailWidth * 0.3f, size.height - with(density) { 0.5.dp.toPx() },
                            bodyWidth, size.height - bottomEnd,
                        )
                    }
                    BubbleTail.BOTTOM_HOOK -> {
                        val hookTop = (size.height - with(density) { 15.dp.toPx() })
                            .coerceAtLeast(topEnd)
                        val tipY = size.height - with(density) { 1.dp.toPx() }
                        val hookFoot = (bodyWidth - with(density) { 11.dp.toPx() })
                            .coerceAtLeast(bottomStart)
                        lineTo(bodyWidth, hookTop)
                        // 外侧弧线扫到钩尖
                        quadraticBezierTo(
                            bodyWidth + tailWidth * 0.25f, size.height - with(density) { 5.dp.toPx() },
                            size.width, tipY,
                        )
                        // 内侧凹弧回到底边，形成 iMessage 式钩尾
                        quadraticBezierTo(
                            bodyWidth - with(density) { 2.dp.toPx() }, size.height,
                            hookFoot, size.height,
                        )
                    }
                    BubbleTail.NONE -> lineTo(bodyWidth, size.height - bottomEnd)
                }
                if (tail != BubbleTail.BOTTOM_HOOK) {
                    // 右下角
                    arcTo(
                        rect = Rect(
                            bodyWidth - 2 * bottomEnd,
                            size.height - 2 * bottomEnd,
                            bodyWidth,
                            size.height,
                        ),
                        startAngleDegrees = 0f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                }
                // 底边 + 左下角 + 左边 + 左上角
                lineTo(bottomStart, size.height)
                arcTo(
                    rect = Rect(0f, size.height - 2 * bottomStart, 2 * bottomStart, size.height),
                    startAngleDegrees = 90f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                lineTo(0f, topStart)
                arcTo(
                    rect = Rect(0f, 0f, 2 * topStart, 2 * topStart),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                close()
            },
        )
    }

    companion object {
        fun fromId(value: String?): UserBubbleStyle =
            entries.firstOrNull { it.id == value } ?: WECHAT_GREEN
    }
}

internal object BubbleStyleStore {
    private const val FILE = "next_bubble_style"
    private const val KEY = "user_bubble_style"
    @Volatile private var preferences: android.content.SharedPreferences? = null
    private val state = MutableStateFlow(UserBubbleStyle.WECHAT_GREEN)
    val style: StateFlow<UserBubbleStyle> = state.asStateFlow()

    fun init(context: Context) {
        if (preferences != null) return
        synchronized(this) {
            if (preferences != null) return
            val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            state.value = UserBubbleStyle.fromId(prefs.getString(KEY, null))
            preferences = prefs
        }
    }

    fun current(context: Context): UserBubbleStyle {
        init(context)
        return state.value
    }

    /** 备份恢复直接改写偏好文件后调用：重读内存状态。 */
    fun reload(context: Context) {
        synchronized(this) {
            val prefs = context.applicationContext
                .getSharedPreferences(FILE, Context.MODE_PRIVATE)
            preferences = prefs
            state.value = UserBubbleStyle.fromId(prefs.getString(KEY, null))
        }
    }

    fun select(context: Context, style: UserBubbleStyle) {
        init(context)
        preferences?.edit()?.putString(KEY, style.id)?.apply()
        state.value = style
    }
}
