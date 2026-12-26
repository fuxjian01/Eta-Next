package io.github.mangi.eta.agent.terminal.files

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** read_file 自适应预算、截断元信息、大纲/章节/关键词与重复读缓存。 */
class FileReadOptimizationTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun operations(contextWindow: Int? = null): AgentFileOperations =
        AgentFileOperations(LocalFileToolBackend(temporary.root), contextWindow = contextWindow)

    @Test fun budgetScalesWithContextWindow() {
        assertEquals(64_000, FileReadBudget.forContextWindow(null).defaultBytes)
        assertEquals(1_000, FileReadBudget.forContextWindow(null).defaultLines)
        assertEquals(16_000, FileReadBudget.forContextWindow(32_000).defaultBytes)
        assertEquals(400, FileReadBudget.forContextWindow(32_000).defaultLines)
        assertEquals(32_000, FileReadBudget.forContextWindow(64_000).defaultBytes)
        assertEquals(500, FileReadBudget.forContextWindow(64_000).defaultLines)
        assertEquals(96_000, FileReadBudget.forContextWindow(256_000).defaultBytes)
        assertEquals(1_000, FileReadBudget.forContextWindow(256_000).defaultLines)
        assertEquals(96_000, FileReadBudget.forContextWindow(1_000_000).defaultBytes)
    }

    @Test fun defaultReadCoversThousandLinesWithContinuationMetadata() {
        val file = temporary.newFile("spec.md").apply {
            writeText("# 规范\n" + (2..1_400).joinToString("\n") { "第${it}行内容" } + "\n")
        }
        val operations = operations()
        val first = JSONObject(operations.readFile(file.name))
        assertTrue(first.toString(), first.getBoolean("ok"))
        assertTrue(first.getBoolean("truncated"))
        assertEquals("line_limit", first.getString("stop_reason"))
        assertEquals(1_400, first.getInt("total_lines"))
        assertEquals(1, first.getInt("start_line"))
        assertEquals(1_000, first.getInt("end_line"))
        assertEquals(1_000, first.getInt("line_count"))
        assertEquals(1_001, first.getInt("next_line"))
        assertEquals(400, first.getInt("remaining_lines"))
        assertTrue(first.getLong("remaining_bytes") > 0)
        // 截断的 md 附带大纲，模型可改走 section 而不是逐段续读。
        assertEquals(1, first.getJSONArray("outline").length())
        val nextRead = first.getJSONObject("next_read")
        assertEquals(first.getLong("next_offset_bytes"), nextRead.getLong("offset_bytes"))
        assertEquals(1_001, nextRead.getInt("start_line"))
        val second = JSONObject(operations.readFile(
            file.name,
            offsetBytes = nextRead.getLong("offset_bytes"),
            expectedRevision = nextRead.getString("expected_revision"),
        ))
        assertFalse(second.getBoolean("truncated"))
        assertEquals(1_400, second.getInt("total_lines"))
        assertEquals(1_001, second.getInt("start_line"))
        assertEquals(1_400, second.getInt("end_line"))
        assertEquals(0, second.getInt("remaining_lines"))
        assertEquals(file.readText(), first.getString("content") + second.getString("content"))
    }

    @Test fun smallContextWindowKeepsConservativeDefault() {
        val file = temporary.newFile("lines.txt").apply {
            writeText((1..1_400).joinToString("\n") { "line-$it" } + "\n")
        }
        val result = JSONObject(operations(contextWindow = 32_000).readFile(file.name))
        assertEquals(400, result.getInt("line_count"))
        assertEquals(1_400, result.getInt("total_lines"))
        assertEquals(32_000, result.getJSONObject("read_budget").getInt("context_window"))
    }

    @Test fun explicitLimitsAreHonoredUpToHardCap() {
        val file = temporary.newFile("many.txt").apply { writeText("x\n".repeat(3_000)) }
        val result = JSONObject(operations().readFile(file.name, maxLines = 5_000, maxBytes = 262_144))
        assertFalse(result.getBoolean("truncated"))
        assertEquals(3_000, result.getInt("line_count"))
        assertEquals(3_000, result.getInt("total_lines"))
    }

    @Test fun outlineParsesHeadingsSkippingFencedCode() {
        val file = temporary.newFile("doc.md").apply {
            writeText(
                "# 总标题\n引言\n## 第一章\n正文\n```\n# 不是标题\n```\n" +
                    "## 第二章\n内容一\n### 小节\n内容二\n# 附录\n尾",
            )
        }
        val result = JSONObject(operations().readFile(file.name, outline = true))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertEquals("", result.getString("content"))
        assertEquals(13, result.getInt("total_lines"))
        val headings = result.getJSONArray("headings")
        assertEquals(5, headings.length())
        assertEquals("总标题", headings.getJSONObject(0).getString("title"))
        assertEquals(1, headings.getJSONObject(0).getInt("line"))
        assertEquals(11, headings.getJSONObject(0).getInt("end_line"))
        assertEquals("第一章", headings.getJSONObject(1).getString("title"))
        assertEquals(7, headings.getJSONObject(1).getInt("end_line"))
        assertEquals("小节", headings.getJSONObject(3).getString("title"))
        assertEquals(3, headings.getJSONObject(3).getInt("level"))
        assertEquals("附录", headings.getJSONObject(4).getString("title"))
        assertEquals(13, headings.getJSONObject(4).getInt("end_line"))
    }

    @Test fun sectionReadsOnlyThatSectionAndMissingSectionReturnsOutline() {
        val file = temporary.newFile("doc.md").apply {
            writeText("# 甲\n甲正文\n## 乙节\n乙一\n乙二\n## 丙节\n丙正文\n")
        }
        val operations = operations()
        val section = JSONObject(operations.readFile(file.name, section = "乙节"))
        assertTrue(section.toString(), section.getBoolean("ok"))
        assertEquals("## 乙节\n乙一\n乙二\n", section.getString("content"))
        assertEquals("section_end", section.getString("stop_reason"))
        assertFalse(section.getBoolean("truncated"))
        assertEquals(3, section.getInt("start_line"))
        assertEquals(5, section.getInt("end_line"))
        assertEquals(7, section.getInt("total_lines"))
        // 包含匹配 + 带 # 前缀也可定位。
        val byContains = JSONObject(operations.readFile(file.name, section = "## 丙", forceRefresh = true))
        assertEquals("## 丙节\n丙正文\n", byContains.getString("content"))
        val missing = JSONObject(operations.readFile(file.name, section = "不存在"))
        assertFalse(missing.getBoolean("ok"))
        assertEquals("SECTION_NOT_FOUND", missing.getString("code"))
        assertEquals(3, missing.getJSONArray("headings").length())
    }

    @Test fun keywordLocatesFirstMatchWindowAndListsAllMatches() {
        val lines = (1..100).map { if (it == 30 || it == 80) "第${it}行含目标词" else "第${it}行普通" }
        val file = temporary.newFile("note.txt").apply { writeText(lines.joinToString("\n") + "\n") }
        val result = JSONObject(operations().readFile(file.name, keyword = "目标词", contextLines = 2))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertEquals(2, result.getInt("match_count"))
        val matches = result.getJSONArray("matches")
        assertEquals(30, matches.getJSONObject(0).getInt("line"))
        assertEquals(80, matches.getJSONObject(1).getInt("line"))
        assertEquals(28, result.getInt("start_line"))
        assertEquals(32, result.getInt("end_line"))
        assertTrue(result.getString("content").contains("第30行含目标词"))
        assertFalse(result.getString("content").contains("第80行"))
        val noMatch = JSONObject(operations().readFile(file.name, keyword = "不存在的词"))
        assertTrue(noMatch.getBoolean("ok"))
        assertEquals(0, noMatch.getInt("match_count"))
        assertEquals("", noMatch.getString("content"))
    }

    @Test fun repeatReadReturnsCachedHintAndForceRefreshBypasses() {
        val file = temporary.newFile("a.txt").apply { writeText("一\n二\n三\n") }
        val operations = operations()
        val first = JSONObject(operations.readFile(file.name))
        assertEquals("一\n二\n三\n", first.getString("content"))
        val repeat = JSONObject(operations.readFile(file.name))
        assertTrue(repeat.toString(), repeat.getBoolean("cached"))
        assertEquals("", repeat.getString("content"))
        assertEquals(1, repeat.getJSONArray("already_read_ranges").length())
        assertEquals(3, repeat.getInt("total_lines"))
        val refreshed = JSONObject(operations.readFile(file.name, forceRefresh = true))
        assertFalse(refreshed.optBoolean("cached", false))
        assertEquals("一\n二\n三\n", refreshed.getString("content"))
    }

    @Test fun subsetReadIsCoveredByEarlierLargerRead() {
        val file = temporary.newFile("a.txt").apply {
            writeText((1..50).joinToString("\n") { "line-$it" } + "\n")
        }
        val operations = operations()
        JSONObject(operations.readFile(file.name, startLine = 1, maxLines = 10))
        val subset = JSONObject(operations.readFile(file.name, startLine = 1, maxLines = 5))
        assertTrue(subset.toString(), subset.optBoolean("cached", false))
        // 未覆盖的范围正常返回正文。
        val beyond = JSONObject(operations.readFile(file.name, startLine = 20, maxLines = 5))
        assertFalse(beyond.optBoolean("cached", false))
        assertTrue(beyond.getString("content").startsWith("line-20"))
    }

    @Test fun cacheInvalidatesWhenFileChanges() {
        val file = temporary.newFile("a.txt").apply { writeText("旧内容\n") }
        val operations = operations()
        assertEquals("旧内容\n", JSONObject(operations.readFile(file.name)).getString("content"))
        file.writeText("新内容更长一些\n")
        Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(file.lastModified() + 10_000))
        val afterChange = JSONObject(operations.readFile(file.name))
        assertFalse(afterChange.optBoolean("cached", false))
        assertEquals("新内容更长一些\n", afterChange.getString("content"))
        // 经工具自身写入也失效。
        JSONObject(operations.writeFile(file.name, "工具写入\n"))
        val afterWrite = JSONObject(operations.readFile(file.name))
        assertFalse(afterWrite.optBoolean("cached", false))
        assertEquals("工具写入\n", afterWrite.getString("content"))
    }

    @Test fun startLineBeyondEndReportsTotalLines() {
        val file = temporary.newFile("a.txt").apply { writeText("一\n二\n") }
        val result = JSONObject(operations().readFile(file.name, startLine = 99))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertFalse(result.getBoolean("start_line_reached"))
        assertFalse(result.getBoolean("truncated"))
        assertEquals(2, result.getInt("total_lines"))
        assertEquals("", result.getString("content"))
    }

    @Test fun scannerHandlesChunkBoundariesAndByteOffsets() {
        val scanner = FileIndexScanner()
        val text = "# 标题\n中文行\n## 第二节\n尾行无换行"
        // 逐字喂入，模拟任意块边界。
        text.forEach { scanner.feed(it.toString()) }
        val index = scanner.finish(text.toByteArray(Charsets.UTF_8).size.toLong(), text.toByteArray(Charsets.UTF_8).size.toLong())
        assertEquals(4, index.totalLines)
        assertEquals(2, index.headings.size)
        assertEquals(0L, index.headings[0].offsetBytes)
        val expectedSecondOffset = "# 标题\n中文行\n".toByteArray(Charsets.UTF_8).size.toLong()
        assertEquals(expectedSecondOffset, index.headings[1].offsetBytes)
        assertEquals(expectedSecondOffset, index.offsetOfLine(3))
        assertEquals(3, index.lineAtOffset(expectedSecondOffset + 1))
        assertEquals(4, index.headings[0].endLine)
    }

    @Test fun dispatcherPassesNewReadParameters() {
        val file = temporary.newFile("doc.md").apply { writeText("# 甲\n正文\n## 乙\n乙文\n") }
        val backend = LocalFileToolBackend(temporary.root)
        val outline = JSONObject(FileToolDispatcher.execute(
            backend, "read_file",
            JSONObject().put("path", file.name).put("outline", true),
        ))
        assertTrue(outline.toString(), outline.getBoolean("ok"))
        assertEquals(2, outline.getJSONArray("headings").length())
        val section = JSONObject(FileToolDispatcher.execute(
            backend, "read_file",
            JSONObject().put("path", file.name).put("section", "乙"),
        ))
        assertEquals("## 乙\n乙文\n", section.getString("content"))
    }

    @Test fun truncatedMdContinuationViaStartLineUsesIndex() {
        val file = File(temporary.root, "big.md").apply {
            writeText((1..2_500).joinToString("\n") { if (it % 500 == 1) "## 章节$it" else "正文$it" } + "\n")
        }
        val operations = operations()
        val tail = JSONObject(operations.readFile(file.name, startLine = 2_401))
        assertEquals(2_401, tail.getInt("start_line"))
        assertEquals(2_500, tail.getInt("end_line"))
        assertEquals(2_500, tail.getInt("total_lines"))
        assertFalse(tail.getBoolean("truncated"))
    }
}
