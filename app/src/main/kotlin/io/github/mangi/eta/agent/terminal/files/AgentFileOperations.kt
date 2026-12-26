package io.github.mangi.eta.agent.terminal.files

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.NoSuchFileException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal class AgentFileOperations(
    private val backend: FileToolBackend,
    private val textReader: FileToolTextReader = FileToolTextReader(backend),
    contextWindow: Int? = null,
    private val readCache: FileReadCache = FileReadCache(),
) {
    private val readBudget = FileReadBudget.forContextWindow(contextWindow)

    fun statFile(path: String): String = fileToolOperation("stat_file") { base("stat_file").put("file", backend.stat(backend.resolve(path)).toJson()) }

    /**
     * 读取文本。默认预算按模型上下文自适应（见 FileReadBudget）；截断时返回总行数、
     * 已读范围与结构化 next_read 续读参数，模型不用猜。outline 只回标题大纲，
     * section 按章节标题、keyword 按关键词定位段落；同文件未变化时重复读同一范围
     * 回缓存提示（force_refresh 绕过）。旧参数 offset_bytes/start_line/max_bytes/
     * max_lines/expected_revision 语义不变。
     */
    fun readFile(
        path: String,
        offsetBytes: Long = 0,
        maxBytes: Int? = null,
        startLine: Int? = null,
        maxLines: Int? = null,
        expectedRevision: String? = null,
        outline: Boolean = false,
        section: String? = null,
        keyword: String? = null,
        contextLines: Int = 20,
        offsetLine: Int? = null,
        forceRefresh: Boolean = false,
    ): String = fileToolOperation("read_file") {
        require(offsetBytes >= 0 && (maxBytes == null || maxBytes > 0) && (maxLines == null || maxLines > 0))
        require(startLine == null || startLine > 0)
        require(startLine == null || offsetBytes == 0L || (offsetLine != null && offsetLine in 1..startLine))
        require(offsetLine == null || offsetLine > 0)
        require(offsetBytes != 0L || offsetLine == null || offsetLine == 1)
        require(contextLines in 0..200)
        val sectionQuery = section?.trim()?.takeIf(String::isNotEmpty)
        val keywordQuery = keyword?.trim()?.takeIf(String::isNotEmpty)
        val effectiveBytes = (maxBytes ?: readBudget.defaultBytes).coerceAtMost(FileReadBudget.HARD_MAX_BYTES)
        val effectiveLines = (maxLines ?: readBudget.defaultLines).coerceAtMost(FileReadBudget.HARD_MAX_LINES)
        val stat = regularFile(path, expectedRevision)
        val cacheKey = cacheKey(stat.path)
        val signature = if (outline) {
            "outline"
        } else {
            listOf(
                if (sectionQuery != null) "section" else if (keywordQuery != null) "keyword" else "read",
                offsetBytes, offsetLine, startLine, effectiveBytes, effectiveLines,
                sectionQuery?.lowercase(), keywordQuery?.lowercase(), contextLines,
            ).joinToString("|")
        }
        val cachedEntry = readCache.validEntry(cacheKey, stat.revision, stat.sizeBytes)
        if (!forceRefresh && cachedEntry != null &&
            (signature in cachedEntry.signatures || rangeCovered(cachedEntry, offsetBytes, startLine, effectiveBytes, effectiveLines, stat.sizeBytes, outline, sectionQuery, keywordQuery))
        ) {
            return@fileToolOperation cachedResponse(stat, cachedEntry)
        }
        val entry = readCache.entryFor(cacheKey, stat.revision, stat.sizeBytes)
        when {
            outline -> outlineResponse(stat, entry, cacheKey, signature)
            sectionQuery != null -> sectionResponse(stat, entry, cacheKey, signature, sectionQuery, effectiveBytes, effectiveLines)
            keywordQuery != null -> keywordResponse(stat, entry, cacheKey, signature, keywordQuery, contextLines, effectiveBytes, effectiveLines, maxLines != null)
            else -> plainRead(stat, entry, cacheKey, signature, offsetBytes, offsetLine, startLine, effectiveBytes, effectiveLines)
        }
    }

    private fun plainRead(
        stat: FileToolStat,
        entry: FileReadCache.Entry,
        cacheKey: String,
        signature: String,
        offsetBytes: Long,
        offsetLine: Int?,
        startLine: Int?,
        effectiveBytes: Int,
        effectiveLines: Int,
    ): JSONObject {
        var offset = offsetBytes
        var line: Int? = offsetLine ?: if (offset == 0L) 1 else null
        if (startLine != null && (line == null || line < startLine)) {
            val index = indexFor(stat, entry, required = false)
            val indexedOffset = index?.offsetOfLine(startLine)
            when {
                indexedOffset != null -> { offset = indexedOffset; line = startLine }
                index != null && index.complete && index.totalLines != null && startLine > index.totalLines -> {
                    // 目标行在文件末尾之后：明确告知总行数，不让模型反复试探。
                    verifyUnchanged(stat)
                    return base("read_file").put("path", stat.path).put("revision", stat.revision)
                        .put("size_bytes", stat.sizeBytes).put("total_lines", index.totalLines)
                        .put("content", "").put("bytes_read", 0).put("offset_bytes", stat.sizeBytes)
                        .put("next_offset_bytes", stat.sizeBytes).put("start_line", JSONObject.NULL)
                        .put("end_line", JSONObject.NULL).put("next_line", JSONObject.NULL).put("line_count", 0)
                        .put("remaining_lines", 0).put("remaining_bytes", 0)
                        .put("start_line_reached", false).put("truncated", false).put("stop_reason", "eof")
                        .put("hint", "start_line 超过总行数 ${index.totalLines}，文件无此行")
                }
                else -> {
                    // 无索引（大文件/非纯文本尾部）：从最近检查点或给定 offset 向前扫描定位。
                    val anchor = index?.checkpointAtOrBefore(startLine)
                    if (anchor != null && anchor.second > offset) { offset = anchor.second; line = anchor.first }
                    if (line == null) line = 1
                    var scanBytes = 0L
                    while (line!! < startLine && offset < stat.sizeBytes && MAX_LINE_SCAN_BYTES - scanBytes >= 4) {
                        val chunk = textReader.read(stat, offset, minOf(65_536L, MAX_LINE_SCAN_BYTES - scanBytes).toInt())
                        var consumedChars = 0
                        while (consumedChars < chunk.text.length && line < startLine) {
                            val newline = chunk.text.indexOf('\n', consumedChars)
                            if (newline < 0) { consumedChars = chunk.text.length; break }
                            consumedChars = newline + 1
                            line++
                        }
                        val consumed = chunk.text.substring(0, consumedChars).toByteArray(Charsets.UTF_8).size
                        offset += consumed
                        scanBytes += consumed
                        if (consumed == 0) break
                    }
                    if (line < startLine && offset < stat.sizeBytes) {
                        verifyUnchanged(stat)
                        return base("read_file").put("path", stat.path).put("revision", stat.revision)
                            .put("size_bytes", stat.sizeBytes)
                            .put("content", "").put("bytes_read", 0).put("offset_bytes", offsetBytes)
                            .put("next_offset_bytes", offset).put("next_line", line)
                            .put("start_line_reached", false).put("truncated", true).put("stop_reason", "scan_limit")
                            .put("next_read", JSONObject()
                                .put("offset_bytes", offset).put("offset_line", line)
                                .put("start_line", startLine).put("expected_revision", stat.revision))
                            .put("hint", "定位扫描达上限；按 next_read 原样续调（offset_bytes+offset_line+start_line）继续定位，不要从头重试")
                    }
                }
            }
        }
        return readRange(stat, entry, cacheKey, signature, offset, line, effectiveBytes, effectiveLines, stat.sizeBytes)
            .put("start_line_reached", startLine == null || (line != null && line >= startLine))
    }

    private fun outlineResponse(
        stat: FileToolStat,
        entry: FileReadCache.Entry,
        cacheKey: String,
        signature: String,
    ): JSONObject {
        val index = indexFor(stat, entry, required = true)
            ?: throw FileToolException("INDEX_UNAVAILABLE", "无法为该文件建立大纲索引")
        verifyUnchanged(stat)
        readCache.record(cacheKey, entry, signature, range = null)
        val headingsTruncated = index.headings.size >= FileIndex.MAX_HEADINGS
        return base("read_file").put("path", stat.path).put("revision", stat.revision)
            .put("size_bytes", stat.sizeBytes)
            .put("total_lines", index.totalLines ?: JSONObject.NULL)
            .put("mode", "outline").put("content", "").put("bytes_read", 0).put("line_count", 0)
            .put("offset_bytes", 0).put("next_offset_bytes", 0)
            .put("headings", index.outlineJson(FileIndex.MAX_HEADINGS))
            .put("heading_count", index.headings.size)
            .put("index_complete", index.complete)
            .put("truncated", headingsTruncated || !index.complete)
            .put("stop_reason", if (index.complete && !headingsTruncated) "outline" else "index_limit")
            .put("hint", "按章节读：read_file(section=\"<标题>\")；整段读：start_line=<line>；关键词定位：keyword=\"<词>\"")
    }

    private fun sectionResponse(
        stat: FileToolStat,
        entry: FileReadCache.Entry,
        cacheKey: String,
        signature: String,
        query: String,
        effectiveBytes: Int,
        effectiveLines: Int,
    ): JSONObject {
        val index = indexFor(stat, entry, required = true)
            ?: throw FileToolException("INDEX_UNAVAILABLE", "无法为该文件建立章节索引")
        val normalized = query.trimStart('#').trim()
        val exact = index.headings.filter { it.title.equals(normalized, ignoreCase = true) }
        val candidates = exact.ifEmpty { index.headings.filter { it.title.contains(normalized, ignoreCase = true) } }
        val heading = candidates.firstOrNull()
        if (heading == null) {
            verifyUnchanged(stat)
            return base("read_file").put("ok", false).put("path", stat.path).put("revision", stat.revision)
                .put("code", "SECTION_NOT_FOUND")
                .put("message", "未找到章节「$normalized」；从 outline 标题中选一个原样传 section")
                .put("size_bytes", stat.sizeBytes)
                .put("total_lines", index.totalLines ?: JSONObject.NULL)
                .put("headings", index.outlineJson(200)).put("heading_count", index.headings.size)
                .put("index_complete", index.complete)
        }
        val sectionLines = (heading.endLine - heading.line + 1).coerceAtLeast(1)
        val result = readRange(
            stat, entry, cacheKey, signature,
            offset = heading.offsetBytes, knownStartLine = heading.line,
            effectiveBytes = effectiveBytes,
            effectiveLines = minOf(effectiveLines, sectionLines),
            scopeEndOffset = heading.endOffsetBytes,
        )
        result.put("mode", "section")
            .put("section", heading.toJson())
            .put("matched_headings", candidates.size)
        if (candidates.size > 1) {
            val alternatives = JSONArray()
            candidates.drop(1).take(20).forEach { alternatives.put(it.toJson()) }
            result.put("other_matches", alternatives)
            val priorHint = result.optString("hint")
            result.put("hint", (priorHint + " 多个章节匹配，已读第一个；读其它章节传更完整的标题，或用 start_line=<line>").trim())
        }
        return result
    }

    private fun keywordResponse(
        stat: FileToolStat,
        entry: FileReadCache.Entry,
        cacheKey: String,
        signature: String,
        keyword: String,
        contextLines: Int,
        effectiveBytes: Int,
        effectiveLines: Int,
        explicitMaxLines: Boolean,
    ): JSONObject {
        val (index, scanner) = scanIndex(stat, entry, keyword)
        verifyUnchanged(stat)
        val first = scanner.matches.firstOrNull()
        if (first == null) {
            readCache.record(cacheKey, entry, signature, range = null)
            return base("read_file").put("path", stat.path).put("revision", stat.revision)
                .put("size_bytes", stat.sizeBytes)
                .put("total_lines", index.totalLines ?: JSONObject.NULL)
                .put("mode", "keyword").put("keyword", keyword)
                .put("content", "").put("bytes_read", 0).put("line_count", 0)
                .put("offset_bytes", 0).put("next_offset_bytes", 0)
                .put("matches", JSONArray()).put("match_count", 0)
                .put("index_complete", index.complete)
                .put("truncated", !index.complete).put("stop_reason", "no_match")
                .put("hint", "未命中；可先 outline=true 看大纲，或换关键词")
        }
        val windowStartLine = (first.line - contextLines).coerceAtLeast(1)
        var actualWindowStartLine = windowStartLine
        val windowOffset = index.offsetOfLine(windowStartLine)
            ?: index.checkpointAtOrBefore(windowStartLine)?.let { anchor ->
                scanForwardToLine(stat, anchor.second, anchor.first, windowStartLine)
            }
            ?: first.offsetBytes.also { actualWindowStartLine = first.line }
        val windowLines = if (explicitMaxLines) effectiveLines else minOf(effectiveLines, contextLines * 2 + 1)
        val result = readRange(
            stat, entry, cacheKey, signature,
            offset = windowOffset, knownStartLine = actualWindowStartLine,
            effectiveBytes = effectiveBytes, effectiveLines = windowLines,
            scopeEndOffset = stat.sizeBytes, knownIndex = index,
        )
        val matches = JSONArray()
        scanner.matches.forEach { matches.put(it.toJson()) }
        result.put("mode", "keyword").put("keyword", keyword)
            .put("matches", matches).put("match_count", scanner.matchCount)
            .put("matches_truncated", scanner.matchCount > scanner.matches.size)
        if (scanner.matchCount > 1) {
            val priorHint = result.optString("hint")
            result.put("hint", (priorHint + " 已读首个命中附近段落；其它命中用 start_line=<matches 中的 line> 读取").trim())
        }
        return result
    }

    /** 从已知行起点向前扫描到目标行，返回其字节偏移；达扫描上限返回 null。 */
    private fun scanForwardToLine(stat: FileToolStat, fromOffset: Long, fromLine: Int, targetLine: Int): Long? {
        var offset = fromOffset
        var line = fromLine
        var scanBytes = 0L
        while (line < targetLine && offset < stat.sizeBytes && MAX_LINE_SCAN_BYTES - scanBytes >= 4) {
            val chunk = textReader.read(stat, offset, minOf(65_536L, MAX_LINE_SCAN_BYTES - scanBytes).toInt())
            var consumedChars = 0
            while (consumedChars < chunk.text.length && line < targetLine) {
                val newline = chunk.text.indexOf('\n', consumedChars)
                if (newline < 0) { consumedChars = chunk.text.length; break }
                consumedChars = newline + 1
                line++
            }
            val consumed = chunk.text.substring(0, consumedChars).toByteArray(Charsets.UTF_8).size
            offset += consumed
            scanBytes += consumed
            if (consumed == 0) break
        }
        return if (line >= targetLine) offset else null
    }

    /**
     * 读 [offset, scopeEndOffset) 内至多 effectiveLines 行 / effectiveBytes 字节，
     * 并补齐续读元信息：总行数、已读行范围、剩余量与结构化 next_read。
     */
    private fun readRange(
        stat: FileToolStat,
        entry: FileReadCache.Entry,
        cacheKey: String,
        signature: String,
        offset: Long,
        knownStartLine: Int?,
        effectiveBytes: Int,
        effectiveLines: Int,
        scopeEndOffset: Long,
        knownIndex: FileIndex? = null,
    ): JSONObject {
        val scopeRemaining = (scopeEndOffset - offset).coerceAtLeast(0)
        val readLimit = minOf(effectiveBytes.toLong(), scopeRemaining).toInt()
        val chunkText = if (readLimit <= 0) "" else textReader.read(stat, offset, readLimit).text
        var end = chunkText.length
        var newlineCount = 0
        for (index in chunkText.indices) {
            if (chunkText[index] == '\n') {
                newlineCount++
                if (newlineCount == effectiveLines) { end = index + 1; break }
            }
        }
        val content = chunkText.substring(0, end)
        val consumed = content.toByteArray(Charsets.UTF_8).size
        val nextOffset = offset + consumed
        val truncated = nextOffset < scopeEndOffset
        val newlines = content.count { it == '\n' }
        val lineCount = newlines + if (content.isNotEmpty() && !content.endsWith('\n')) 1 else 0
        // 截断或中段续读时补总行数/起始行：索引已缓存则零成本，否则扫一次并缓存供后续续读复用。
        val index = knownIndex ?: entry.index
            ?: if (truncated || offset > 0) indexFor(stat, entry, required = false) else null
        val startLine = knownStartLine ?: index?.lineAtOffset(offset) ?: if (offset == 0L) 1 else null
        val endLine = if (startLine != null && lineCount > 0) startLine + lineCount - 1 else null
        val nextLine = startLine?.plus(newlines)
        val totalLines = index?.totalLines
            ?: if (!truncated && scopeEndOffset == stat.sizeBytes && startLine != null) {
                if (lineCount == 0) startLine - 1 else endLine
            } else {
                null
            }
        verifyUnchanged(stat)
        readCache.record(cacheKey, entry, signature, FileReadRange(offset, nextOffset, startLine, endLine, nextLine))
        val result = base("read_file").put("path", stat.path).put("revision", stat.revision)
            .put("size_bytes", stat.sizeBytes)
            .put("total_lines", totalLines ?: JSONObject.NULL)
            .put("offset_bytes", offset).put("bytes_read", consumed)
            .put("next_offset_bytes", nextOffset).put("content", content)
            .put("start_line", startLine ?: JSONObject.NULL)
            .put("end_line", endLine ?: JSONObject.NULL)
            .put("next_line", nextLine ?: JSONObject.NULL)
            .put("line_count", lineCount)
            .put("remaining_bytes", (stat.sizeBytes - nextOffset).coerceAtLeast(0))
            .put("remaining_lines", when {
                totalLines == null -> JSONObject.NULL
                nextLine == null -> JSONObject.NULL
                nextOffset >= stat.sizeBytes -> 0
                else -> (totalLines - nextLine + 1).coerceAtLeast(0)
            })
            .put("line_truncated", truncated && content.isNotEmpty() && !content.endsWith('\n'))
            .put("truncated", truncated)
            .put("stop_reason", when {
                !truncated && scopeEndOffset < stat.sizeBytes -> "section_end"
                !truncated -> "eof"
                end < chunkText.length -> "line_limit"
                else -> "byte_limit"
            })
            .put("read_budget", JSONObject()
                .put("max_bytes", effectiveBytes).put("max_lines", effectiveLines)
                .put("context_window", readBudget.contextWindow ?: JSONObject.NULL))
        if (truncated) {
            result.put("next_read", JSONObject()
                .put("offset_bytes", nextOffset)
                .put("start_line", nextLine ?: JSONObject.NULL)
                .put("expected_revision", stat.revision))
            result.put("hint", "续读：原样传 next_read 的 offset_bytes 与 expected_revision（不要自行推算）；" +
                "长文档也可先 outline=true 看大纲，再用 section/keyword 只读相关段")
            if (index != null && index.headings.isNotEmpty() && isMarkdown(stat.path)) {
                result.put("outline", index.outlineJson(200))
                    .put("heading_count", index.headings.size)
                    .put("outline_truncated", index.headings.size > 200)
            }
        }
        return result
    }

    private fun cachedResponse(stat: FileToolStat, entry: FileReadCache.Entry): JSONObject {
        val furthest = entry.ranges.maxByOrNull { it.endOffset }
        val ranges = JSONArray()
        entry.ranges.takeLast(16).forEach { ranges.put(it.toJson()) }
        val result = base("read_file").put("path", stat.path).put("revision", stat.revision)
            .put("size_bytes", stat.sizeBytes)
            .put("total_lines", entry.index?.totalLines ?: furthest?.takeIf { it.endOffset >= stat.sizeBytes }?.endLine ?: JSONObject.NULL)
            .put("cached", true).put("content", "").put("bytes_read", 0).put("line_count", 0)
            .put("offset_bytes", furthest?.startOffset ?: 0)
            .put("next_offset_bytes", furthest?.endOffset ?: 0)
            .put("start_line", furthest?.startLine ?: JSONObject.NULL)
            .put("end_line", furthest?.endLine ?: JSONObject.NULL)
            .put("next_line", furthest?.nextLine ?: JSONObject.NULL)
            .put("already_read_ranges", ranges)
            .put("remaining_bytes", (stat.sizeBytes - (furthest?.endOffset ?: 0)).coerceAtLeast(0))
            .put("start_line_reached", true)
            .put("truncated", furthest != null && furthest.endOffset < stat.sizeBytes)
            .put("stop_reason", "cached")
            .put("hint", "文件未变化且该范围本次运行已读过，正文见先前工具结果，未重复发送以省 token；" +
                "若上下文已压缩、确实需要正文，传 force_refresh=true 重读")
        if (furthest != null && furthest.endOffset < stat.sizeBytes) {
            result.put("next_read", JSONObject()
                .put("offset_bytes", furthest.endOffset)
                .put("expected_revision", stat.revision))
        }
        return result
    }

    /** 请求范围已被先前返回范围覆盖（正文模型已见过）时可走缓存；大纲/章节/关键词只认精确签名。 */
    private fun rangeCovered(
        entry: FileReadCache.Entry,
        offsetBytes: Long,
        startLine: Int?,
        effectiveBytes: Int,
        effectiveLines: Int,
        sizeBytes: Long,
        outline: Boolean,
        section: String?,
        keyword: String?,
    ): Boolean {
        if (outline || section != null || keyword != null || entry.ranges.isEmpty()) return false
        if (startLine != null) {
            val wantedEndLine = startLine + effectiveLines - 1
            return entry.ranges.any { range ->
                val from = range.startLine ?: return@any false
                val to = range.endLine ?: return@any false
                from <= startLine && (to >= wantedEndLine || range.endOffset >= sizeBytes)
            }
        }
        val wantedEnd = minOf(sizeBytes, offsetBytes + effectiveBytes)
        return entry.ranges.any { it.startOffset <= offsetBytes && it.endOffset >= wantedEnd }
    }

    private fun indexFor(stat: FileToolStat, entry: FileReadCache.Entry, required: Boolean): FileIndex? {
        entry.index?.let { return it }
        return try {
            scanIndex(stat, entry, keyword = null).first
        } catch (error: FileToolException) {
            // 普通分页读不应因文件尾部二进制/非法 UTF-8 而失败：索引只是元信息增强。
            if (required) throw error
            null
        }
    }

    /** 扫描文件前段建索引（上限 FileIndex.MAX_INDEX_BYTES），结果写入缓存条目复用。 */
    private fun scanIndex(stat: FileToolStat, entry: FileReadCache.Entry, keyword: String?): Pair<FileIndex, FileIndexScanner> {
        val scanner = FileIndexScanner(keyword)
        val scanLimit = minOf(stat.sizeBytes, FileIndex.MAX_INDEX_BYTES)
        var offset = 0L
        while (offset < scanLimit) {
            backend.checkActive()
            val chunk = try {
                textReader.read(stat, offset, minOf(131_072L, scanLimit - offset).toInt())
            } catch (error: FileToolException) {
                // 扫描上限恰好切在多字节字符中间：按已扫描部分建不完整索引即可。
                if (error.code == "READ_LIMIT_TOO_SMALL" && offset > 0) break
                throw error
            }
            scanner.feed(chunk.text)
            val consumed = chunk.text.toByteArray(Charsets.UTF_8).size
            if (consumed == 0) break
            offset += consumed
        }
        val index = scanner.finish(stat.sizeBytes, offset)
        entry.index = index
        return index to scanner
    }

    private fun isMarkdown(path: String): Boolean {
        val lower = path.lowercase()
        return lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".mdx")
    }

    private fun cacheKey(path: String): String = "${backend.environment}|${backend.identity}|$path"

    fun listDirectory(
        path: String,
        showHidden: Boolean = false,
        limit: Int = 80,
        offset: Int = 0,
        expectedRevision: String? = null,
    ): String = fileToolOperation("list_directory") {
        require(limit > 0 && offset >= 0)
        val resolved = backend.resolve(path)
        val page = backend.list(resolved, offset, limit.coerceAtMost(200), expectedRevision)
        val entries = JSONArray()
        val result = base("list_directory").put("path", resolved).put("revision", page.revision)
            .put("entries", entries).put("offset", offset).put("next_offset", page.nextOffset)
            .put("truncated", false).put("has_more", false).put("stop_reason", "output_limit")
        // 先保留最长状态字段的空间，分页必须停在尚未发布的条目前，不能截断完整 JSON。
        var outputChars = result.toString().length
        if (outputChars > MAX_DIRECTORY_JSON_CHARS) throw FileToolException("FILE_OUTPUT_LIMIT", "目录路径和元数据超过输出预算")
        var consumed = 0
        var outputLimited = false
        for (entry in page.entries) {
            backend.checkActive()
            if (!showHidden && entry.name.startsWith('.')) { consumed++; continue }
            val item = entry.toJson()
            val cost = item.toString().length + if (entries.length() == 0) 0 else 1
            if (outputChars + cost > MAX_DIRECTORY_JSON_CHARS) {
                if (entries.length() == 0) throw FileToolException("FILE_OUTPUT_LIMIT", "单个目录条目超过输出预算")
                outputLimited = true
                break
            }
            entries.put(item)
            outputChars += cost
            consumed++
        }
        val hasMore = page.hasMore || consumed < page.entries.size
        val nextOffset = if (consumed == page.entries.size) page.nextOffset else offset + consumed
        result.put("next_offset", nextOffset).put("truncated", hasMore).put("has_more", hasMore)
            .put("stop_reason", when { !hasMore -> "eof"; outputLimited -> "output_limit"; else -> "entry_limit" })
    }

    fun writeFile(path: String, content: String, append: Boolean = false, expectedRevision: String? = null): String =
        fileToolOperation("write_file") {
            val bytes = encodeBounded(content)
            val result = backend.write(backend.resolve(path), bytes, append, expectedRevision)
            readCache.invalidate(cacheKey(result.stat.path))
            base("write_file").put("path", result.stat.path).put("revision", result.stat.revision)
                .put("mode", if (append) "append" else "overwrite").put("bytes_written", bytes.size)
                .put("size_bytes", result.stat.sizeBytes).put("atomic", result.atomic)
        }

    fun editFile(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
        expectedRevision: String? = null,
    ): String = editFileDetailed(path, oldText, newText, replaceAll, expectedRevision).content

    fun editFileDetailed(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
        expectedRevision: String? = null,
    ): FileToolExecutionResult {
        var activityPayload: FileActivityPayload? = null
        val content = fileToolOperation("edit_file") {
            if (oldText.isEmpty()) throw FileToolException("EMPTY_MATCH", "old_text 不能为空；创建文件请使用 write_file")
            encodeBounded(oldText)
            encodeBounded(newText)
            val stat = regularFile(path, expectedRevision)
            if (stat.sizeBytes > MAX_EDIT_BYTES) throw FileToolException("FILE_TOO_LARGE", "精确编辑仅支持不超过 512 KiB 的文本文件")
            val buffer = ByteArrayOutputStream(stat.sizeBytes.toInt())
            var offset = 0L
            while (offset < stat.sizeBytes) {
                val chunk = textReader.read(stat, offset, minOf(65_536L, stat.sizeBytes - offset).toInt())
                val bytes = chunk.text.toByteArray(Charsets.UTF_8)
                buffer.write(bytes)
                offset += chunk.bytesConsumed
            }
            val originalBytes = buffer.toByteArray()
            val original = originalBytes.toString(Charsets.UTF_8)
            var count = 0
            var position = 0
            while (true) {
                backend.checkActive()
                val found = original.indexOf(oldText, position)
                if (found < 0) break
                count++
                if (!replaceAll && count > 1) throw FileToolException("AMBIGUOUS_MATCH", "old_text 命中多处，请提供更多上下文或明确 replace_all=true")
                position = found + oldText.length
            }
            if (count == 0) throw FileToolException("MATCH_NOT_FOUND", "未找到 old_text，文件未修改；请重新读取并使用原文")
            val estimatedChars = original.length.toLong() + count.toLong() * (newText.length - oldText.length)
            if (estimatedChars > MAX_EDIT_BYTES) throw FileToolException("CONTENT_TOO_LARGE", "替换后的文本超过编辑大小限制")
            val replacement = encodeBounded(original.replace(oldText, newText))
            verifyUnchanged(stat)
            val sha256 = MessageDigest.getInstance("SHA-256").digest(originalBytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val result = backend.write(stat.path, replacement, append = false, expectedRevision = stat.revision, expectedSha256 = sha256)
            readCache.invalidate(cacheKey(result.stat.path))
            val json = base("edit_file").put("path", result.stat.path).put("revision", result.stat.revision)
                .put("replacements", count).put("bytes_written", replacement.size).put("atomic", result.atomic)
            val diff = FileActivityDiff.computeEditDiff(original, oldText, newText, replaceAll)
            activityPayload = FileActivityPayload.fromEditResult(json, diff)
            json
        }
        return FileToolExecutionResult(content = content, activityPayload = activityPayload)
    }

    fun globFiles(path: String, pattern: String, limit: Int = 80, cursor: String? = null, includeHidden: Boolean = false): String =
        FileToolSearch(backend).glob(path, pattern, limit, cursor, includeHidden)

    fun grepFiles(
        path: String,
        query: String,
        glob: String = "**/*",
        limit: Int = 50,
        cursor: String? = null,
        includeHidden: Boolean = false,
        caseSensitive: Boolean = true,
    ): String = FileToolSearch(backend).grep(path, query, glob, limit, cursor, includeHidden, caseSensitive)

    private fun regularFile(path: String, expectedRevision: String?): FileToolStat {
        val stat = backend.stat(backend.resolve(path))
        if (stat.kind != FileToolKind.FILE) throw FileToolException("NOT_REGULAR_FILE", "目标不是普通文件")
        if (expectedRevision != null && stat.revision != expectedRevision) throw FileToolException("FILE_CHANGED", "文件已变化，请重新读取")
        return stat
    }

    private fun verifyUnchanged(stat: FileToolStat) {
        if (backend.stat(stat.path).revision != stat.revision) throw FileToolException("FILE_CHANGED", "文件在操作期间已变化，请重试")
    }

    private fun encodeBounded(content: String): ByteArray {
        if (content.length > MAX_EDIT_BYTES) throw FileToolException("CONTENT_TOO_LARGE", "文本超过 512 KiB 大小限制")
        if (!Charsets.UTF_8.newEncoder().canEncode(content)) throw FileToolException("NOT_UTF8_TEXT", "文本包含无效 Unicode 字符")
        return content.toByteArray(Charsets.UTF_8).also {
            if (it.size > MAX_EDIT_BYTES) throw FileToolException("CONTENT_TOO_LARGE", "文本超过 512 KiB 大小限制")
        }
    }

    private fun base(tool: String): JSONObject = JSONObject().put("ok", true).put("tool", tool)
        .put("environment", backend.environment).put("identity", backend.identity)

    private companion object {
        const val MAX_EDIT_BYTES = 512 * 1024
        const val MAX_LINE_SCAN_BYTES = 1024 * 1024
        const val MAX_DIRECTORY_JSON_CHARS = 16_000
    }
}

internal fun FileToolStat.toJson(): JSONObject = JSONObject().put("path", path).put("name", name)
    .put("kind", kind.wireName).put("size_bytes", sizeBytes).put("revision", revision)

internal inline fun fileToolOperation(tool: String, block: () -> JSONObject): String = try {
    block().toString()
} catch (error: FileToolException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", error.code).put("message", error.message).toString()
} catch (_: NoSuchFileException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_NOT_FOUND").put("message", "文件或目录不存在").toString()
} catch (_: AccessDeniedException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_ACCESS_DENIED").put("message", "文件访问未授权").toString()
} catch (_: SecurityException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_ACCESS_DENIED").put("message", "文件访问未授权").toString()
} catch (_: IllegalArgumentException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "INVALID_ARGUMENT").put("message", "文件工具参数无效").toString()
} catch (_: IOException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_IO_ERROR").put("message", "文件读写失败，请检查当前授权和文件状态").toString()
}
