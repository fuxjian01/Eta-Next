package io.github.mangi.eta.agent.terminal.files

import org.json.JSONArray
import org.json.JSONObject

/**
 * read_file 单次预算：按模型上下文窗口自适应，而不是固定 200 行 / 16 KiB。
 *
 * 旧设计（默认 200 行、硬上限 16_000 字节）意在给未知窗口的小模型留余量、避免单次
 * 工具结果挤占上下文；但对当前主流 128K–1M 窗口，一份约 1400 行的规范 md 要被截断
 * 7 次，每次续读还要重付一轮推理与工具往返，省下的 token 远小于多轮开销。
 *
 * 新预算取舍（字节是 token 的真正护栏，行数只是防短行文件一次倾倒太多行）：
 * - 窗口未知时按 128K 估（与 AgentMemoryContextBuilder 的保守基准一致）。
 * - 默认字节 = 窗口/2，夹在 [16_000, 96_000]：128K→64_000，256K→96_000（封顶），
 *   64K→32_000，32K 及以下→16_000（与旧上限持平，不回退）。
 *   64_000 字节中文约 2.1 万 token、英文约 1.6 万 token，占 128K 窗口约 13–17%；
 *   一次读长文件可接受，且模型可传更小 max_bytes、或先 outline/section 只读相关段。
 * - 默认行数 = 窗口/128，夹在 [400, 1_000]：128K 及以上→1_000 行，64K→500 行。
 * - 显式传 max_bytes/max_lines 时放宽到硬上限 128_000 字节 / 5_000 行（模型明确要求
 *   时不再被默认值二次截断），但仍有界，避免单次结果失控。
 */
internal object FileReadBudget {
    data class Budget(val defaultBytes: Int, val defaultLines: Int, val contextWindow: Int?)

    const val HARD_MAX_BYTES = 128_000
    const val HARD_MAX_LINES = 5_000
    private const val ASSUMED_CONTEXT_WINDOW = 128_000
    private const val MIN_DEFAULT_BYTES = 16_000
    private const val MAX_DEFAULT_BYTES = 96_000
    private const val MIN_DEFAULT_LINES = 400
    private const val MAX_DEFAULT_LINES = 1_000

    fun forContextWindow(contextWindow: Int?): Budget {
        val known = contextWindow?.takeIf { it > 0 }
        val window = known ?: ASSUMED_CONTEXT_WINDOW
        return Budget(
            defaultBytes = (window / 2).coerceIn(MIN_DEFAULT_BYTES, MAX_DEFAULT_BYTES),
            defaultLines = (window / 128).coerceIn(MIN_DEFAULT_LINES, MAX_DEFAULT_LINES),
            contextWindow = known,
        )
    }
}

internal data class FileHeading(
    val level: Int,
    val title: String,
    val line: Int,
    val offsetBytes: Long,
    /** 本节最后一行（含）；下一同级/更高级标题前一行，或文件末行。索引不完整时为已扫描末行。 */
    val endLine: Int,
    /** 本节结束字节位置（下一标题起点，或文件大小/已扫描位置）。 */
    val endOffsetBytes: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("level", level).put("title", title).put("line", line).put("end_line", endLine)
        .put("offset_bytes", offsetBytes).put("end_offset_bytes", endOffsetBytes)
}

internal data class FileKeywordMatch(val line: Int, val offsetBytes: Long, val preview: String) {
    fun toJson(): JSONObject = JSONObject().put("line", line).put("offset_bytes", offsetBytes).put("preview", preview)
}

/**
 * 文件行索引：总行数、Markdown 标题大纲、行起点偏移。
 * 只对不超过 [MAX_INDEX_BYTES] 的文件完整扫描；更大文件只扫前段（complete=false，
 * totalLines=null），普通分页读取不受影响。
 */
internal class FileIndex(
    val totalLines: Int?,
    val scannedBytes: Long,
    val complete: Boolean,
    val headings: List<FileHeading>,
    private val lineOffsets: LongArray?,
    private val checkpoints: List<Pair<Int, Long>>,
) {
    /** 1 起始行号的字节起点；索引未覆盖时返回 null。 */
    fun offsetOfLine(line: Int): Long? {
        if (line < 1) return null
        lineOffsets?.let { return if (line <= it.size) it[line - 1] else null }
        return checkpoints.lastOrNull { it.first == line }?.second
    }

    /** offset 所在行号（行起点 <= offset 的最大行）；无逐行偏移表时返回 null。 */
    fun lineAtOffset(offset: Long): Int? {
        val offsets = lineOffsets ?: return null
        if (offsets.isEmpty()) return null
        var low = 0
        var high = offsets.size - 1
        var found = 0
        while (low <= high) {
            val mid = (low + high) / 2
            if (offsets[mid] <= offset) { found = mid; low = mid + 1 } else high = mid - 1
        }
        return found + 1
    }

    /** offsetOfLine 的近似锚点：不超过目标行的最近检查点（行号, 字节起点）。 */
    fun checkpointAtOrBefore(line: Int): Pair<Int, Long>? =
        checkpoints.lastOrNull { it.first <= line }

    fun outlineJson(limit: Int): JSONArray {
        val array = JSONArray()
        headings.take(limit).forEach { array.put(it.toJson()) }
        return array
    }

    companion object {
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        const val MAX_HEADINGS = 1_000
        const val MAX_LINE_OFFSETS = 262_144
        const val CHECKPOINT_EVERY_LINES = 256
    }
}

/**
 * 增量扫描器：逐块喂入文本，跨块拼行，统计总行数、ATX 标题（跳过围栏代码块内）、
 * 行起点与可选关键词命中。单行只保留前若干字符做标题/关键词判定，长行不撑爆内存。
 */
internal class FileIndexScanner(private val keyword: String? = null) {
    private val lineBuffer = StringBuilder()
    private var lineTruncated = false
    private var lineNumber = 1
    private var lineStartOffset = 0L
    private var nextOffset = 0L
    private var newlineCount = 0
    private var sawAnyText = false
    private var inFence = false
    private var fenceMarker = ""
    private val rawHeadings = mutableListOf<Triple<Int, String, Pair<Int, Long>>>()
    private val lineOffsets = mutableListOf<Long>()
    private var lineOffsetsDropped = false
    private val checkpoints = mutableListOf<Pair<Int, Long>>()
    val matches = mutableListOf<FileKeywordMatch>()
    var matchCount = 0
        private set

    private val lineCollectLimit = if (keyword == null) 1_024 else 8_192

    init {
        recordLineStart(1, 0L)
    }

    fun feed(text: String) {
        if (text.isEmpty()) return
        sawAnyText = true
        var index = 0
        while (index < text.length) {
            val newline = text.indexOf('\n', index)
            val segmentEnd = if (newline < 0) text.length else newline
            appendToLine(text, index, segmentEnd)
            // 逐字符推进字节偏移：段内字符的 UTF-8 长度即字节数。
            nextOffset += text.substring(index, segmentEnd).toByteArray(Charsets.UTF_8).size
            if (newline < 0) break
            finishLine()
            nextOffset += 1 // '\n'
            newlineCount++
            lineNumber++
            lineStartOffset = nextOffset
            recordLineStart(lineNumber, lineStartOffset)
            index = newline + 1
        }
    }

    private fun appendToLine(text: String, from: Int, to: Int) {
        val room = lineCollectLimit - lineBuffer.length
        if (room <= 0) {
            if (to > from) lineTruncated = true
            return
        }
        val take = minOf(room, to - from)
        lineBuffer.append(text, from, from + take)
        if (take < to - from) lineTruncated = true
    }

    private fun recordLineStart(line: Int, offset: Long) {
        if ((line - 1) % FileIndex.CHECKPOINT_EVERY_LINES == 0) checkpoints += line to offset
        if (!lineOffsetsDropped) {
            if (lineOffsets.size >= FileIndex.MAX_LINE_OFFSETS) {
                lineOffsetsDropped = true
                lineOffsets.clear()
            } else {
                lineOffsets += offset
            }
        }
    }

    private fun finishLine() {
        val raw = lineBuffer.toString().removeSuffix("\r")
        lineBuffer.setLength(0)
        val truncated = lineTruncated
        lineTruncated = false
        if (keyword != null && raw.contains(keyword, ignoreCase = true)) {
            matchCount++
            if (matches.size < MAX_MATCHES_KEPT) {
                matches += FileKeywordMatch(lineNumber, lineStartOffset, raw.trim().take(160))
            }
        }
        if (truncated) return
        val fence = FENCE.matchEntire(raw.trimEnd())
        if (fence != null) {
            val marker = fence.groupValues[1]
            if (!inFence) {
                inFence = true
                fenceMarker = marker.take(3)
            } else if (marker.startsWith(fenceMarker)) {
                inFence = false
                fenceMarker = ""
            }
            return
        }
        if (inFence) return
        val heading = HEADING.matchEntire(raw.trimEnd()) ?: return
        if (rawHeadings.size < FileIndex.MAX_HEADINGS) {
            rawHeadings += Triple(heading.groupValues[1].length, heading.groupValues[2].trim(), lineNumber to lineStartOffset)
        }
    }

    /**
     * [fileSizeBytes] 为文件总大小，[scannedBytes] 为实际扫描字节数（< 总大小即索引不完整）。
     * 末行无换行时也要计入总行数与标题判定。
     */
    fun finish(fileSizeBytes: Long, scannedBytes: Long): FileIndex {
        val complete = scannedBytes >= fileSizeBytes
        val hasPartialLastLine = sawAnyText && lineBuffer.isNotEmpty()
        if (hasPartialLastLine) finishLine()
        val totalLines = when {
            !complete -> null
            fileSizeBytes == 0L -> 0
            else -> newlineCount + if (hasPartialLastLine) 1 else 0
        }
        val lastScannedLine = if (hasPartialLastLine) lineNumber else (lineNumber - 1).coerceAtLeast(0)
        val headings = rawHeadings.mapIndexed { index, (level, title, at) ->
            val next = (index + 1 until rawHeadings.size)
                .firstOrNull { rawHeadings[it].first <= level }
                ?.let { rawHeadings[it] }
            FileHeading(
                level = level,
                title = title,
                line = at.first,
                offsetBytes = at.second,
                endLine = next?.let { it.third.first - 1 } ?: (totalLines ?: lastScannedLine),
                endOffsetBytes = next?.third?.second ?: scannedBytes,
            )
        }
        // 逐行偏移表只保留真实行（去掉文件以换行结尾时多记的下一行起点）。
        val offsets = if (lineOffsetsDropped) {
            null
        } else {
            val keep = when {
                totalLines != null -> minOf(totalLines, lineOffsets.size)
                else -> minOf(lastScannedLine, lineOffsets.size)
            }
            LongArray(keep) { lineOffsets[it] }
        }
        return FileIndex(totalLines, scannedBytes, complete, headings, offsets, checkpoints.toList())
    }

    private companion object {
        const val MAX_MATCHES_KEPT = 50
        val HEADING = Regex("""^(#{1,6})\s+(.+?)\s*#*\s*$""")
        val FENCE = Regex("""^\s{0,3}(`{3,}|~{3,}).*$""")
    }
}

/** 一次成功返回给模型的内容范围，用于同文件重复读判定。 */
internal data class FileReadRange(
    val startOffset: Long,
    val endOffset: Long,
    val startLine: Int?,
    val endLine: Int?,
    val nextLine: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("start_offset_bytes", startOffset).put("end_offset_bytes", endOffset)
        .put("start_line", startLine ?: JSONObject.NULL).put("end_line", endLine ?: JSONObject.NULL)
}

/**
 * 单次运行内的读缓存：文件未变化（revision 含 mtime/size/fileKey，另比 size）时，
 * 重复读同一范围不再重发正文，只回已读范围与续读位置，省 token；
 * 模型上下文已压缩、确实需要正文时传 force_refresh=true 绕过。
 * 作用域为一次运行（由终端控制器持有），不跨会话，避免新会话误以为读过。
 */
internal class FileReadCache {
    internal class Entry(val revision: String, val sizeBytes: Long) {
        var index: FileIndex? = null
        val ranges = mutableListOf<FileReadRange>()
        val signatures = mutableSetOf<String>()
    }

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Entry>): Boolean = size > MAX_ENTRIES
    }

    /** revision/size 与缓存一致才返回条目；不一致即失效并移除。 */
    @Synchronized
    fun validEntry(key: String, revision: String, sizeBytes: Long): Entry? {
        val entry = entries[key] ?: return null
        if (entry.revision != revision || entry.sizeBytes != sizeBytes) {
            entries.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    fun entryFor(key: String, revision: String, sizeBytes: Long): Entry =
        validEntry(key, revision, sizeBytes) ?: Entry(revision, sizeBytes).also { entries[key] = it }

    @Synchronized
    fun invalidate(key: String) {
        entries.remove(key)
    }

    @Synchronized
    fun record(key: String, entry: Entry, signature: String, range: FileReadRange?) {
        entry.signatures += signature
        if (range != null && range.endOffset > range.startOffset) {
            entry.ranges += range
            while (entry.ranges.size > MAX_RANGES) entry.ranges.removeAt(0)
        }
        entries[key] = entry
    }

    private companion object {
        const val MAX_ENTRIES = 16
        const val MAX_RANGES = 64
    }
}
