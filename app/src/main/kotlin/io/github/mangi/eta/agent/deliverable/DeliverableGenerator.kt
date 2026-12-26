package io.github.mangi.eta.agent.deliverable

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 本地文件生成：零新增依赖。
 * - docx/xlsx：手拼 OpenXML（zip + XML），日常够用（标题/段落/列表/表格/粗体），非桌面级排版；
 * - pdf：Android 原生 [PdfDocument] + Canvas 系统字体，中文不缺字；
 * - md/txt/csv/html：直写（html 支持完整页面原样落盘或 Markdown-lite 转简单网页）。
 */
internal object DeliverableGenerator {
    const val MAX_CONTENT_CHARS = 300_000
    const val MAX_ROWS = 10_000
    const val MAX_COLUMNS = 64
    const val MAX_CELL_CHARS = 10_000

    data class Request(
        val format: DeliverableFormat,
        val title: String,
        val content: String,
        val rows: List<List<String>> = emptyList(),
    )

    fun generate(request: Request): ByteArray {
        require(request.content.length <= MAX_CONTENT_CHARS) {
            "内容过长（上限 $MAX_CONTENT_CHARS 字），请拆分后分多次生成"
        }
        return when (request.format) {
            DeliverableFormat.Markdown -> markdownText(request).toByteArray(Charsets.UTF_8)
            DeliverableFormat.Text -> plainText(request).toByteArray(Charsets.UTF_8)
            DeliverableFormat.Html -> htmlText(request).toByteArray(Charsets.UTF_8)
            DeliverableFormat.Csv -> csvBytes(effectiveRows(request))
            DeliverableFormat.Excel -> xlsxBytes(request.title, effectiveRows(request))
            DeliverableFormat.Word -> docxBytes(request)
            DeliverableFormat.Pdf -> pdfBytes(request)
            DeliverableFormat.Image -> error("图片交付走复制已生成图片，不在此生成")
        }
    }

    /** 表格数据：优先显式 rows；否则从 content 的 Markdown 表格 / TSV / CSV 行解析。 */
    fun effectiveRows(request: Request): List<List<String>> {
        val source = request.rows.ifEmpty { parseRowsFromContent(request.content) }
        require(source.isNotEmpty()) { "表格为空：请传 rows，或在 content 里给 Markdown 表格" }
        require(source.size <= MAX_ROWS) { "表格行数过多（上限 $MAX_ROWS 行）" }
        return source.map { row ->
            require(row.size <= MAX_COLUMNS) { "表格列数过多（上限 $MAX_COLUMNS 列）" }
            row.map { it.take(MAX_CELL_CHARS) }
        }
    }

    fun parseRowsFromContent(content: String): List<List<String>> {
        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val tableLines = lines.filter { it.startsWith("|") && it.endsWith("|") && it.length > 1 }
        if (tableLines.size >= 2) {
            return tableLines
                .filterNot { line -> line.replace("|", "").replace("-", "").replace(":", "").isBlank() }
                .map { line -> line.trim('|').split('|').map { stripInline(it.trim()) } }
        }
        if (lines.any { it.contains('\t') }) return lines.map { it.split('\t') }
        if (lines.any { it.contains(',') }) return lines.map { parseCsvLine(it) }
        return lines.map { listOf(it) }
    }

    private fun parseCsvLine(line: String): List<String> {
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { current.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { cells += current.toString(); current.clear() }
                else -> current.append(c)
            }
            i++
        }
        cells += current.toString()
        return cells
    }

    // ── 文本类 ──────────────────────────────────────────────────────────────

    private fun markdownText(request: Request): String {
        val body = request.content.trim()
        require(body.isNotEmpty()) { "content 不能为空" }
        val title = request.title.trim()
        return if (title.isNotEmpty() && !body.startsWith("#")) "# $title\n\n$body\n" else "$body\n"
    }

    private fun plainText(request: Request): String {
        val body = request.content.trim()
        require(body.isNotEmpty()) { "content 不能为空" }
        val title = request.title.trim()
        val plain = parseBlocks(body).joinToString("\n\n") { block ->
            when (block) {
                is Block.Heading -> block.text
                is Block.Paragraph -> stripInline(block.text)
                is Block.ListItem -> "· ${stripInline(block.text)}"
                is Block.Quote -> stripInline(block.text)
                is Block.Code -> block.text
                is Block.Table -> block.rows.joinToString("\n") { it.joinToString("\t") }
                Block.Rule -> "———"
            }
        }
        return if (title.isNotEmpty() && !plain.startsWith(title)) "$title\n\n$plain\n" else "$plain\n"
    }

    private fun csvBytes(rows: List<List<String>>): ByteArray {
        val text = rows.joinToString("\r\n") { row ->
            row.joinToString(",") { cell ->
                if (cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                    "\"" + cell.replace("\"", "\"\"") + "\""
                } else {
                    cell
                }
            }
        }
        // UTF-8 BOM：Excel/WPS 打开中文不乱码。
        return byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
    }

    private fun htmlText(request: Request): String {
        val body = request.content.trim()
        require(body.isNotEmpty()) { "content 不能为空" }
        val lower = body.lowercase(Locale.ROOT)
        if (lower.startsWith("<!doctype") || lower.startsWith("<html")) return body + "\n"
        val title = escapeHtml(request.title.trim().ifEmpty { "网页" })
        val inner = parseBlocks(body).joinToString("\n") { block ->
            when (block) {
                is Block.Heading -> "<h${block.level}>${inlineHtml(block.text)}</h${block.level}>"
                is Block.Paragraph -> "<p>${inlineHtml(block.text)}</p>"
                is Block.ListItem -> "<ul><li>${inlineHtml(block.text)}</li></ul>"
                is Block.Quote -> "<blockquote>${inlineHtml(block.text)}</blockquote>"
                is Block.Code -> "<pre><code>${escapeHtml(block.text)}</code></pre>"
                is Block.Table -> buildString {
                    append("<table>")
                    block.rows.forEachIndexed { index, row ->
                        append("<tr>")
                        row.forEach { cell ->
                            val tag = if (index == 0) "th" else "td"
                            append("<$tag>${inlineHtml(cell)}</$tag>")
                        }
                        append("</tr>")
                    }
                    append("</table>")
                }
                Block.Rule -> "<hr>"
            }
        }
        return """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>$title</title>
<style>
body{font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;line-height:1.7;margin:0;padding:24px 20px;color:#1a1a1a;background:#fff}
main{max-width:760px;margin:0 auto}h1{font-size:26px}h2{font-size:21px}h3{font-size:17px}
table{border-collapse:collapse;width:100%;margin:12px 0}th,td{border:1px solid #ddd;padding:8px 10px;text-align:left}
th{background:#f5f5f5}pre{background:#f5f5f5;padding:12px;overflow:auto;border-radius:8px}
blockquote{border-left:3px solid #ddd;margin:12px 0;padding:2px 14px;color:#555}
@media(prefers-color-scheme:dark){body{background:#121212;color:#eee}th{background:#222}th,td{border-color:#333}pre{background:#1e1e1e}}
</style>
</head>
<body><main>
$inner
</main></body>
</html>
"""
    }

    // ── Markdown-lite 块解析（docx/pdf/html/txt 共用） ─────────────────────

    internal sealed interface Block {
        data class Heading(val level: Int, val text: String) : Block
        data class Paragraph(val text: String) : Block
        data class ListItem(val text: String, val ordered: Boolean = false) : Block
        data class Quote(val text: String) : Block
        data class Code(val text: String) : Block
        data class Table(val rows: List<List<String>>) : Block
        data object Rule : Block
    }

    internal fun parseBlocks(content: String): List<Block> {
        val blocks = mutableListOf<Block>()
        val lines = content.lines()
        var i = 0
        val paragraph = StringBuilder()
        fun flushParagraph() {
            val text = paragraph.toString().trim()
            if (text.isNotEmpty()) blocks += Block.Paragraph(text)
            paragraph.clear()
        }
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.startsWith("```") -> {
                    flushParagraph()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        code.appendLine(lines[i]); i++
                    }
                    blocks += Block.Code(code.toString().trimEnd())
                }
                trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.length > 1 -> {
                    flushParagraph()
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size) {
                        val rowLine = lines[i].trim()
                        if (!(rowLine.startsWith("|") && rowLine.endsWith("|"))) break
                        if (rowLine.replace("|", "").replace("-", "").replace(":", "").isNotBlank()) {
                            rows += rowLine.trim('|').split('|').map { it.trim() }
                        }
                        i++
                    }
                    if (rows.isNotEmpty()) blocks += Block.Table(rows)
                    continue
                }
                trimmed.matches(Regex("#{1,6}\\s+.*")) -> {
                    flushParagraph()
                    val level = trimmed.takeWhile { it == '#' }.length.coerceAtMost(3)
                    blocks += Block.Heading(level, trimmed.dropWhile { it == '#' }.trim())
                }
                trimmed.matches(Regex("([-*_])\\1{2,}")) -> { flushParagraph(); blocks += Block.Rule }
                trimmed.startsWith("> ") || trimmed == ">" -> {
                    flushParagraph(); blocks += Block.Quote(trimmed.removePrefix(">").trim())
                }
                trimmed.matches(Regex("[-*+]\\s+.*")) -> {
                    flushParagraph(); blocks += Block.ListItem(trimmed.drop(2).trim())
                }
                trimmed.matches(Regex("\\d+[.)]\\s+.*")) -> {
                    flushParagraph()
                    blocks += Block.ListItem(trimmed.replaceFirst(Regex("\\d+[.)]\\s+"), ""), ordered = true)
                }
                trimmed.isEmpty() -> flushParagraph()
                else -> {
                    if (paragraph.isNotEmpty()) paragraph.append(' ')
                    paragraph.append(trimmed)
                }
            }
            i++
        }
        flushParagraph()
        return blocks
    }

    internal fun stripInline(text: String): String = text
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        .replace(Regex("__(.+?)__"), "$1")
        .replace(Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)"), "$1")
        .replace(Regex("`([^`]+)`"), "$1")
        .replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")

    private fun inlineHtml(text: String): String = escapeHtml(text)
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "<strong>$1</strong>")
        .replace(Regex("`([^`]+)`"), "<code>$1</code>")
        .replace(Regex("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)"), "<a href=\"$2\">$1</a>")

    internal fun escapeHtml(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")

    internal fun escapeXml(text: String): String = text
        .filter { it == '\t' || it == '\n' || it == '\r' || it.code >= 0x20 }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    // ── DOCX（OpenXML zip） ─────────────────────────────────────────────────

    private fun docxBytes(request: Request): ByteArray {
        val body = request.content.trim()
        require(body.isNotEmpty()) { "content 不能为空" }
        val blocks = parseBlocks(body).toMutableList()
        val title = request.title.trim()
        if (title.isNotEmpty() && blocks.firstOrNull().let { it !is Block.Heading || it.text != title }) {
            blocks.add(0, Block.Heading(1, title))
        }
        val document = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>")
            blocks.forEach { block ->
                when (block) {
                    is Block.Heading -> append(docxParagraph(block.text, headingLevel = block.level))
                    is Block.Paragraph -> append(docxParagraph(block.text))
                    is Block.ListItem -> append(docxParagraph("• ${block.text}", indent = true))
                    is Block.Quote -> append(docxParagraph(block.text, indent = true, italic = true))
                    is Block.Code -> block.text.lines().forEach { append(docxParagraph(it, monospace = true)) }
                    is Block.Table -> append(docxTable(block.rows))
                    Block.Rule -> append(docxParagraph("———"))
                }
            }
            append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>")
            append("<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\"/></w:sectPr>")
            append("</w:body></w:document>")
        }
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:rPr><w:sz w:val="24"/><w:szCs w:val="24"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="360" w:after="160"/></w:pPr><w:rPr><w:b/><w:sz w:val="36"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="300" w:after="120"/></w:pPr><w:rPr><w:b/><w:sz w:val="30"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="240" w:after="100"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/></w:rPr></w:style>
</w:styles>"""
        return zipBytes(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
            "word/_rels/document.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
            "word/document.xml" to document,
            "word/styles.xml" to styles,
        )
    }

    private fun docxParagraph(
        text: String,
        headingLevel: Int = 0,
        indent: Boolean = false,
        italic: Boolean = false,
        monospace: Boolean = false,
    ): String = buildString {
        append("<w:p><w:pPr>")
        if (headingLevel > 0) append("<w:pStyle w:val=\"Heading$headingLevel\"/>")
        if (indent) append("<w:ind w:left=\"420\"/>")
        append("<w:spacing w:after=\"120\" w:line=\"360\" w:lineRule=\"auto\"/></w:pPr>")
        append(docxRuns(text, bold = headingLevel > 0, italic = italic, monospace = monospace))
        append("</w:p>")
    }

    /** 粗体 **…** 与行内代码 `…` 转 run，其余去标记。 */
    private fun docxRuns(text: String, bold: Boolean = false, italic: Boolean = false, monospace: Boolean = false): String {
        val pattern = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")
        val out = StringBuilder()
        var last = 0
        fun run(value: String, runBold: Boolean, runMono: Boolean) {
            if (value.isEmpty()) return
            out.append("<w:r><w:rPr>")
            if (runBold) out.append("<w:b/>")
            if (italic) out.append("<w:i/>")
            if (runMono) out.append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/>")
            out.append("</w:rPr><w:t xml:space=\"preserve\">").append(escapeXml(value)).append("</w:t></w:r>")
        }
        pattern.findAll(text).forEach { match ->
            run(stripInline(text.substring(last, match.range.first)), bold, monospace)
            val boldText = match.groups[1]?.value
            if (boldText != null) run(boldText, true, monospace) else run(match.groups[2]?.value.orEmpty(), bold, true)
            last = match.range.last + 1
        }
        run(stripInline(text.substring(last)), bold, monospace)
        return out.toString()
    }

    private fun docxTable(rows: List<List<String>>): String = buildString {
        append("<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>")
        listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach {
            append("<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>")
        }
        append("</w:tblBorders></w:tblPr>")
        rows.forEachIndexed { index, row ->
            append("<w:tr>")
            row.forEach { cell ->
                append("<w:tc>")
                if (index == 0) append("<w:tcPr><w:shd w:fill=\"F2F2F2\"/></w:tcPr>")
                append("<w:p>").append(docxRuns(cell, bold = index == 0)).append("</w:p></w:tc>")
            }
            append("</w:tr>")
        }
        append("</w:tbl>")
    }

    // ── XLSX（OpenXML zip） ─────────────────────────────────────────────────

    private fun xlsxBytes(title: String, rows: List<List<String>>): ByteArray {
        val sheetName = title.trim().replace(Regex("[\\\\/?*\\[\\]:]"), " ").take(31).ifBlank { "Sheet1" }
        val columnCount = rows.maxOf { it.size }
        val widths = (0 until columnCount).map { col ->
            val maxLen = rows.maxOf { row -> row.getOrNull(col)?.length ?: 0 }
            (maxLen * 2 + 4).coerceIn(10, 48)
        }
        val sheet = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
            append("<sheetViews><sheetView workbookViewId=\"0\">")
            if (rows.size > 1) append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>")
            append("</sheetView></sheetViews><cols>")
            widths.forEachIndexed { index, width ->
                append("<col min=\"${index + 1}\" max=\"${index + 1}\" width=\"$width\" customWidth=\"1\"/>")
            }
            append("</cols><sheetData>")
            rows.forEachIndexed { rowIndex, row ->
                append("<row r=\"${rowIndex + 1}\">")
                row.forEachIndexed { colIndex, raw ->
                    val ref = columnName(colIndex) + (rowIndex + 1)
                    val cell = raw.trim()
                    val style = if (rowIndex == 0) " s=\"1\"" else ""
                    when {
                        cell.startsWith("=") && cell.length > 1 ->
                            append("<c r=\"$ref\"$style><f>${escapeXml(cell.drop(1))}</f></c>")
                        cell.matches(Regex("-?\\d+(\\.\\d+)?")) ->
                            append("<c r=\"$ref\"$style><v>$cell</v></c>")
                        else ->
                            append("<c r=\"$ref\"$style t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                                .append(escapeXml(raw)).append("</t></is></c>")
                    }
                }
                append("</row>")
            }
            append("</sheetData>")
            if (rows.size > 1 && columnCount > 0) {
                append("<autoFilter ref=\"A1:${columnName(columnCount - 1)}${rows.size}\"/>")
            }
            append("</worksheet>")
        }
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs></styleSheet>"""
        return zipBytes(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${escapeXml(sheetName)}" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to sheet,
            "xl/styles.xml" to styles,
        )
    }

    private fun columnName(index: Int): String {
        var value = index + 1
        val name = StringBuilder()
        while (value > 0) {
            val remainder = (value - 1) % 26
            name.insert(0, ('A' + remainder))
            value = (value - 1) / 26
        }
        return name.toString()
    }

    private fun zipBytes(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // ── PDF（PdfDocument + Canvas，A4） ─────────────────────────────────────

    private fun pdfBytes(request: Request): ByteArray = try {
        pdfBytesWithDocument(request)
    } catch (failure: IllegalStateException) {
        // 部分运行环境（如单元测试的 Robolectric native runtime）没有
        // PdfDocument 原生实现，构造出的 document 已关闭，startPage 抛
        // "document is closed!"。退回纯 JVM 最小 PDF，交付不整体失败；
        // 真机仍走 PdfDocument，中文排版能力不受影响。
        if (failure.message?.contains("document is closed") == true) {
            fallbackPdfBytes(request)
        } else {
            throw failure
        }
    }

    private fun pdfBytesWithDocument(request: Request): ByteArray {
        val body = request.content.trim()
        require(body.isNotEmpty()) { "content 不能为空" }
        val blocks = parseBlocks(body).toMutableList()
        val title = request.title.trim()
        if (title.isNotEmpty() && blocks.firstOrNull().let { it !is Block.Heading || it.text != title }) {
            blocks.add(0, Block.Heading(1, title))
        }
        val pageWidth = 595
        val pageHeight = 842
        val margin = 48f
        val contentWidth = pageWidth - margin * 2
        val document = PdfDocument()
        try {
            var pageNumber = 1
            var page = document.startPage(
                PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create(),
            )
            var y = margin
            fun newPage() {
                document.finishPage(page)
                pageNumber++
                page = document.startPage(
                    PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create(),
                )
                y = margin
            }
            fun drawWrapped(text: String, paint: Paint, lineHeight: Float, indent: Float = 0f) {
                val width = contentWidth - indent
                var rest = text
                if (rest.isEmpty()) rest = " "
                while (rest.isNotEmpty()) {
                    if (y + lineHeight > pageHeight - margin) newPage()
                    val count = paint.breakText(rest, true, width, null).coerceAtLeast(1)
                    val line = rest.substring(0, count)
                    page.canvas.drawText(line, margin + indent, y + paint.textSize, paint)
                    y += lineHeight
                    rest = rest.substring(count).trimStart()
                }
            }
            fun paint(size: Float, bold: Boolean = false, monospace: Boolean = false): Paint = Paint().apply {
                isAntiAlias = true
                textSize = size
                typeface = when {
                    monospace -> Typeface.MONOSPACE
                    bold -> Typeface.DEFAULT_BOLD
                    else -> Typeface.DEFAULT
                }
                color = 0xFF1A1A1A.toInt()
            }
            blocks.forEach { block ->
                when (block) {
                    is Block.Heading -> {
                        y += if (block.level == 1) 10f else 8f
                        val size = when (block.level) { 1 -> 20f; 2 -> 16f; else -> 13.5f }
                        drawWrapped(stripInline(block.text), paint(size, bold = true), size * 1.45f)
                        y += 4f
                    }
                    is Block.Paragraph -> {
                        drawWrapped(stripInline(block.text), paint(11.5f), 17.5f)
                        y += 6f
                    }
                    is Block.ListItem -> drawWrapped("• ${stripInline(block.text)}", paint(11.5f), 17.5f, indent = 14f)
                    is Block.Quote -> {
                        drawWrapped(stripInline(block.text), paint(11.5f), 17.5f, indent = 16f)
                        y += 6f
                    }
                    is Block.Code -> {
                        block.text.lines().forEach { drawWrapped(it, paint(10f, monospace = true), 14f, indent = 8f) }
                        y += 6f
                    }
                    is Block.Table -> {
                        block.rows.forEachIndexed { index, row ->
                            drawWrapped(
                                row.joinToString("  |  ") { stripInline(it) },
                                paint(10.5f, bold = index == 0),
                                15.5f,
                            )
                        }
                        y += 6f
                    }
                    Block.Rule -> {
                        if (y + 14f > pageHeight - margin) newPage()
                        val linePaint = Paint().apply { color = 0xFFCCCCCC.toInt(); strokeWidth = 0.8f }
                        page.canvas.drawLine(margin, y + 6f, pageWidth - margin, y + 6f, linePaint)
                        y += 14f
                    }
                }
            }
            document.finishPage(page)
            val out = ByteArrayOutputStream()
            document.writeTo(out)
            return out.toByteArray()
        } finally {
            document.close()
        }
    }

    /**
     * 纯 JVM 最小 PDF 兜底：PdfDocument 不可用时仍产出可打开的 A4 文档。
     * 内置 Helvetica 只覆盖 WinAnsi，非 ASCII 字符以 ? 代替；正常真机不会
     * 走到这里（PdfDocument + 系统字体才是完整实现）。
     */
    private fun fallbackPdfBytes(request: Request): ByteArray {
        val body = request.content.trim()
        require(body.isNotEmpty()) { "content 不能为空" }
        val blocks = parseBlocks(body).toMutableList()
        val title = request.title.trim()
        if (title.isNotEmpty() && blocks.firstOrNull().let { it !is Block.Heading || it.text != title }) {
            blocks.add(0, Block.Heading(1, title))
        }
        val lines = mutableListOf<String>()
        fun addWrapped(text: String, width: Int = 52) {
            val plain = stripInline(text).ifBlank { " " }
            plain.chunked(width).forEach { lines += it }
            lines += ""
        }
        blocks.forEach { block ->
            when (block) {
                is Block.Heading -> addWrapped(block.text)
                is Block.Paragraph -> addWrapped(block.text)
                is Block.ListItem -> addWrapped("• ${block.text}")
                is Block.Quote -> addWrapped("> ${block.text}")
                is Block.Code -> block.text.lines().forEach { addWrapped(it, 64) }
                is Block.Table -> block.rows.forEach { addWrapped(it.joinToString("  |  ")) }
                Block.Rule -> lines += ""
            }
        }
        val pageChunks = lines.ifEmpty { listOf(" ") }.chunked(46)
        val pageObjectNumbers = pageChunks.indices.map { 4 + it * 2 }
        val objectCount = 3 + pageChunks.size * 2
        val offsets = IntArray(objectCount + 1)
        val out = StringBuilder()
        fun ascii(text: String): String = buildString {
            text.forEach { ch -> append(if (ch.code in 32..126) ch else '?') }
        }
        fun escaped(text: String): String = ascii(text)
            .replace("\\", "\\\\")
            .replace("(", "\\(")
            .replace(")", "\\)")
        fun startObject(number: Int) {
            offsets[number] = out.length
            out.append(number).append(" 0 obj\n")
        }
        out.append("%PDF-1.4\n")
        startObject(1)
        out.append("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        startObject(2)
        out.append(
            "<< /Type /Pages /Kids [${pageObjectNumbers.joinToString(" ") { "$it 0 R" }}]" +
                " /Count ${pageChunks.size} >>\nendobj\n",
        )
        startObject(3)
        out.append(
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica" +
                " /Encoding /WinAnsiEncoding >>\nendobj\n",
        )
        pageChunks.forEachIndexed { index, pageLines ->
            val pageObject = 4 + index * 2
            val contentObject = pageObject + 1
            startObject(pageObject)
            out.append(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842]" +
                    " /Resources << /Font << /F1 3 0 R >> >>" +
                    " /Contents $contentObject 0 R >>\nendobj\n",
            )
            val content = buildString {
                append("BT\n/F1 11 Tf\n48 794 Td\n14 TL\n")
                pageLines.forEach { line -> append("(${escaped(line)}) Tj\nT*\n") }
                append("ET\n")
            }
            startObject(contentObject)
            out.append("<< /Length ${content.length} >>\nstream\n")
            out.append(content)
            out.append("endstream\nendobj\n")
        }
        val xrefOffset = out.length
        out.append("xref\n0 ${objectCount + 1}\n")
        out.append("0000000000 65535 f \n")
        for (number in 1..objectCount) {
            out.append(String.format(Locale.US, "%010d 00000 n \n", offsets[number]))
        }
        out.append("trailer\n<< /Size ${objectCount + 1} /Root 1 0 R >>\n")
        out.append("startxref\n$xrefOffset\n%%EOF\n")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }
}
