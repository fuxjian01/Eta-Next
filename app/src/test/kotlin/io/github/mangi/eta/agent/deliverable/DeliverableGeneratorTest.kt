package io.github.mangi.eta.agent.deliverable

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeliverableGeneratorTest {

    private fun request(
        format: DeliverableFormat,
        title: String = "周报",
        content: String = "# 周报\n\n本周完成 **交付** 功能。\n\n- 文档\n- 表格\n\n| 项目 | 状态 |\n| --- | --- |\n| 文档 | 完成 |",
        rows: List<List<String>> = emptyList(),
    ) = DeliverableGenerator.Request(format, title, content, rows)

    private fun zipEntries(bytes: ByteArray): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                entry = zip.nextEntry
            }
        }
        return entries
    }

    @Test
    fun markdownAndTextContainTitleAndBody() {
        val md = DeliverableGenerator.generate(request(DeliverableFormat.Markdown, content = "正文内容"))
            .toString(Charsets.UTF_8)
        assertTrue(md.startsWith("# 周报"))
        assertTrue(md.contains("正文内容"))

        val txt = DeliverableGenerator.generate(request(DeliverableFormat.Text))
            .toString(Charsets.UTF_8)
        assertTrue(txt.contains("本周完成 交付 功能"))
        assertTrue(!txt.contains("**"))
        assertTrue(txt.contains("项目\t状态"))
    }

    @Test
    fun docxIsValidOpenXmlZipWithEscapedContent() {
        val bytes = DeliverableGenerator.generate(
            request(DeliverableFormat.Word, content = "# 标题 & <测试>\n\n正文 **粗体** 与 `代码`。\n\n| 列 | 值 |\n| --- | --- |\n| 甲 | 1 |"),
        )
        assertEquals('P'.code.toByte(), bytes[0])
        assertEquals('K'.code.toByte(), bytes[1])
        val entries = zipEntries(bytes)
        assertTrue(entries.keys.containsAll(listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml")))
        val document = entries.getValue("word/document.xml")
        assertTrue(document.contains("标题 &amp; &lt;测试&gt;"))
        assertTrue(document.contains("<w:b/>"))
        assertTrue(document.contains("<w:tbl>"))
        assertTrue(entries.getValue("[Content_Types].xml").contains("wordprocessingml.document.main"))
    }

    @Test
    fun xlsxIsValidOpenXmlZipWithNumbersFormulaAndHeader() {
        val bytes = DeliverableGenerator.generate(
            request(
                DeliverableFormat.Excel,
                title = "预算表",
                content = "",
                rows = listOf(
                    listOf("项目", "金额"),
                    listOf("餐饮", "120.5"),
                    listOf("交通", "80"),
                    listOf("合计", "=SUM(B2:B3)"),
                ),
            ),
        )
        val entries = zipEntries(bytes)
        assertTrue(
            entries.keys.containsAll(
                listOf("[Content_Types].xml", "xl/workbook.xml", "xl/worksheets/sheet1.xml", "xl/styles.xml"),
            ),
        )
        val sheet = entries.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheet.contains("<v>120.5</v>"))
        assertTrue(sheet.contains("<f>SUM(B2:B3)</f>"))
        assertTrue(sheet.contains("项目"))
        assertTrue(sheet.contains("autoFilter"))
        assertTrue(entries.getValue("xl/workbook.xml").contains("预算表"))
    }

    @Test
    fun csvHasBomAndQuotingAndParsesMarkdownTable() {
        val bytes = DeliverableGenerator.generate(
            request(
                DeliverableFormat.Csv,
                content = "",
                rows = listOf(listOf("名称", "备注"), listOf("甲,乙", "他说\"好\"")),
            ),
        )
        assertEquals(0xEF.toByte(), bytes[0])
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.contains("\"甲,乙\""))
        assertTrue(text.contains("\"他说\"\"好\"\"\""))

        val fromMarkdown = DeliverableGenerator.generate(request(DeliverableFormat.Csv))
            .toString(Charsets.UTF_8)
        assertTrue(fromMarkdown.contains("项目,状态"))
        assertTrue(fromMarkdown.contains("文档,完成"))
    }

    @Test
    fun htmlWrapsMarkdownAndPassesThroughFullPage() {
        val wrapped = DeliverableGenerator.generate(request(DeliverableFormat.Html))
            .toString(Charsets.UTF_8)
        assertTrue(wrapped.startsWith("<!DOCTYPE html>"))
        assertTrue(wrapped.contains("<title>周报</title>"))
        assertTrue(wrapped.contains("<strong>交付</strong>"))
        assertTrue(wrapped.contains("<table>"))

        val full = "<!DOCTYPE html><html><body><h1>落地页</h1></body></html>"
        val passthrough = DeliverableGenerator.generate(
            request(DeliverableFormat.Html, content = full),
        ).toString(Charsets.UTF_8)
        assertTrue(passthrough.contains("<h1>落地页</h1>"))
    }

    @Test
    fun pdfHasPdfHeaderAndMultiplePagesForLongContent() {
        val longContent = (1..120).joinToString("\n\n") { "第 $it 段：这是用于分页的中文正文内容，验证 PDF 本地渲染与自动分页。" }
        val bytes = DeliverableGenerator.generate(
            request(DeliverableFormat.Pdf, content = longContent),
        )
        assertTrue(bytes.size > 1024)
        assertEquals("%PDF", bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII))
    }

    @Test
    fun emptyContentAndOversizeAreRejected() {
        try {
            DeliverableGenerator.generate(request(DeliverableFormat.Word, content = "  "))
            fail("空正文应拒绝")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("content"))
        }
        try {
            DeliverableGenerator.generate(
                request(DeliverableFormat.Markdown, content = "x".repeat(DeliverableGenerator.MAX_CONTENT_CHARS + 1)),
            )
            fail("超长内容应拒绝")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("过长"))
        }
    }

    @Test
    fun fileNameSanitizationAndPayloadRoundTrip() {
        assertEquals("报告.docx", DeliverableToolExecutor.resolveFileName("报告.pdf", "标题", "docx"))
        // 非法文件名字符逐个替换为空格（/ → 空格、: → 空格）。
        assertEquals("a b c.xlsx", DeliverableToolExecutor.resolveFileName("a/b:c", "标题", "xlsx"))
        assertEquals("2026.12 报告.pdf", DeliverableToolExecutor.resolveFileName("", "2026.12 报告", "pdf"))
        assertEquals("交付文件.md", DeliverableToolExecutor.resolveFileName("", "", "md"))

        val payload = DeliverablePayload(
            format = "xlsx",
            title = "预算表",
            fileName = "预算表.xlsx",
            displayPath = "Download/Next/预算表.xlsx",
            uri = "content://media/external/downloads/1",
            mimeType = DeliverableFormat.Excel.mimeType,
            bytes = 2048,
        )
        assertEquals(payload, DeliverablePayload.decode(payload.encode()))
        assertEquals("2.0 KB", DeliverablePayload.formatByteSize(2048))

        val initial = DeliverablePayload.initialFromArguments(
            """{"format":"pdf","title":"报告","content":"正文"}""",
        )
        assertEquals("pdf", initial?.format)
        assertEquals("报告", initial?.title)
    }

    @Test
    fun catalogPublishesSingleTool() {
        val tools = JSONArray().also(DeliverableToolCatalog::appendTo)
        assertEquals(1, tools.length())
        assertEquals(
            DeliverableToolCatalog.TOOL_NAME,
            tools.getJSONObject(0).getJSONObject("function").getString("name"),
        )
    }
}
