package io.github.mangi.eta.agent.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DsmlToolCallParserTest {

    @Test
    fun parsesSpacedVariantFromScreenshot() {
        val text = """
            < | | DSML | | calls>
            < | | DSML | | invoke name="observe_screen">
            < | | DSML | | parameter name="include_screenshot" string="false">false</ | | DSML | | parameter>
            < | | DSML | | parameter name="max_nodes" string="false">60</ | | DSML | | parameter>
            </ | | DSML | | invoke>
            </ | | DSML | | calls>
        """.trimIndent()
        val parsed = DsmlToolCallParser.parse(text)
        assertTrue(parsed.foundMarkup)
        assertEquals("", parsed.cleanText)
        assertEquals(1, parsed.calls.size)
        assertEquals("observe_screen", parsed.calls[0].name)
        val args = JSONObject(parsed.calls[0].argumentsJson)
        assertEquals(false, args.getBoolean("include_screenshot"))
        assertEquals(60, args.getInt("max_nodes"))
    }

    @Test
    fun parsesFullWidthAndCompactVariantsWithTypedParams() {
        val text = "我先看一下屏幕。" +
            "<｜｜DSML｜｜calls><｜｜DSML｜｜invoke name=\"type_text\">" +
            "<｜｜DSML｜｜parameter name=\"text\" string=\"true\">123</｜｜DSML｜｜parameter>" +
            "<｜｜DSML｜｜parameter name=\"submit\" string=\"false\">true</｜｜DSML｜｜parameter>" +
            "<｜｜DSML｜｜parameter name=\"options\" string=\"false\">{\"a\":1}</｜｜DSML｜｜parameter>" +
            "</｜｜DSML｜｜invoke></｜｜DSML｜｜calls>稍等。"
        val parsed = DsmlToolCallParser.parse(text)
        assertEquals("我先看一下屏幕。稍等。", parsed.cleanText)
        val args = JSONObject(parsed.calls.single().argumentsJson)
        // string="true" 时数字样文本保持字符串。
        assertEquals("123", args.getString("text"))
        assertEquals(true, args.getBoolean("submit"))
        assertEquals(1, args.getJSONObject("options").getInt("a"))

        val compact = DsmlToolCallParser.parse(
            "<|DSML|calls><|DSML|invoke name=\"tap\">" +
                "<|DSML|parameter name=\"x\" string=\"false\">500</|DSML|parameter>" +
                "</|DSML|invoke></|DSML|calls>",
        )
        assertEquals("tap", compact.calls.single().name)
        assertEquals(500, JSONObject(compact.calls.single().argumentsJson).getInt("x"))
    }

    @Test
    fun malformedMarkupIsStrippedWithoutLeaking() {
        val unclosed = DsmlToolCallParser.parse("前文<|DSML|calls><|DSML|invoke name=\"tap\">半截")
        assertTrue(unclosed.foundMarkup)
        assertEquals("前文", unclosed.cleanText)
        assertFalse(unclosed.cleanText.contains("DSML"))

        val unknownTag = DsmlToolCallParser.parse("结果<|DSML|result>ok</|DSML|result>完成")
        assertFalse(unknownTag.cleanText.contains("DSML"))
        assertTrue(unknownTag.calls.isEmpty())

        val plain = DsmlToolCallParser.parse("普通正文 a < b，聊聊 DSML 格式")
        assertFalse(plain.foundMarkup)
        assertEquals("普通正文 a < b，聊聊 DSML 格式", plain.cleanText)
    }

    @Test
    fun streamFilterHoldsDsmlAcrossChunks() {
        val filter = DsmlStreamFilter()
        val chunks = listOf(
            "好的，我先观察。",
            "< | | DS",
            "ML | | calls>< | | DSML | | invoke name=\"observe_screen\">",
            "< | | DSML | | parameter name=\"max_nodes\" string=\"false\">60",
            "</ | | DSML | | parameter></ | | DSML | | invoke></ | | DSML | | calls>",
            "观察中",
        )
        val emitted = chunks.joinToString("") { filter.feed(it) } + filter.finishBlock()
        assertEquals("好的，我先观察。观察中", emitted)
        assertFalse(emitted.contains("DSML"))
    }

    @Test
    fun streamFilterKeepsNormalAngleBracketText() {
        val filter = DsmlStreamFilter()
        val emitted = listOf("a < b 且 ", "<div>标签</div>", " 完成<")
            .joinToString("") { filter.feed(it) } + filter.finishBlock()
        assertEquals("a < b 且 <div>标签</div> 完成<", emitted)
    }

    @Test
    fun streamFilterDropsUnclosedDsmlAtBlockEnd() {
        val filter = DsmlStreamFilter()
        val emitted = filter.feed("前文<|DSML|calls><|DSML|invoke name=\"tap\">") +
            filter.feed("半截参数") + filter.finishBlock()
        assertEquals("前文", emitted)
    }
}
