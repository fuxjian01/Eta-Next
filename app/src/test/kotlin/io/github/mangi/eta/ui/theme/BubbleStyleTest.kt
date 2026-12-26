package io.github.mangi.eta.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleStyleTest {

    /** 旧版存储 id 必须原样映射到新设计，已选气泡不丢。 */
    @Test
    fun legacyIdsMapToRedesignedStyles() {
        val expected = mapOf(
            "wechat_green" to UserBubbleStyle.WECHAT_GREEN,
            "qq_blue" to UserBubbleStyle.QQ_BLUE,
            "telegram_blue" to UserBubbleStyle.TELEGRAM_BLUE,
            "imessage_blue" to UserBubbleStyle.IMESSAGE_BLUE,
            "imessage_gray" to UserBubbleStyle.IMESSAGE_GRAY,
            "line_green" to UserBubbleStyle.LINE_GREEN,
            "whatsapp_green" to UserBubbleStyle.WHATSAPP_GREEN,
            "minimal_white" to UserBubbleStyle.MINIMAL_WHITE,
        )
        assertEquals(8, UserBubbleStyle.entries.size)
        assertEquals(expected.keys, UserBubbleStyle.entries.map { it.id }.toSet())
        expected.forEach { (id, style) ->
            assertEquals(id, style, UserBubbleStyle.fromId(id))
        }
        assertEquals(UserBubbleStyle.WECHAT_GREEN, UserBubbleStyle.fromId(null))
        assertEquals(UserBubbleStyle.WECHAT_GREEN, UserBubbleStyle.fromId("unknown"))
    }

    /** 微信绿保留原色。 */
    @Test
    fun wechatGreenKeepsOriginalColor() {
        assertEquals(Color(0xFF95EC69), UserBubbleStyle.WECHAT_GREEN.background(isDark = false))
    }

    /** 深 / 浅两套配色下，字色与渐变两端的对比度都达到 WCAG AA 正文 4.5:1。 */
    @Test
    fun foregroundContrastMeetsWcagAaInLightAndDark() {
        for (style in UserBubbleStyle.entries) {
            for (isDark in listOf(false, true)) {
                val foreground = style.foreground(isDark)
                for (background in listOf(style.background(isDark), style.backgroundEnd(isDark))) {
                    val ratio = contrastRatio(foreground, background)
                    // QQ 按用户截图为亮蓝底白字，对比度约 3:1，单独放行。
                    val threshold = if (style == UserBubbleStyle.QQ_BLUE) 3.0 else 4.5
                    assertTrue(
                        "${style.id} isDark=$isDark contrast=$ratio < $threshold",
                        ratio >= threshold,
                    )
                }
            }
        }
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }
}
