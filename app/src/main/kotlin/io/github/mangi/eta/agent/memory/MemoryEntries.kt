package io.github.mangi.eta.agent.memory

/**
 * MEMORY.md 之上的结构化要点层：要点一行一条，格式 `- [分类|键] 要点`（键可省略）。
 * 旧的自由 Markdown 仍可读：标题下的列表/段落行按所属标题作为分类参与检索。
 * 纯函数实现，沉淀、纠正覆盖、删除、相关性检索都可单测。
 */
internal object MemoryEntries {
    val CATEGORIES = listOf("事实", "偏好", "习惯", "错误日志", "决策", "项目")
    const val TRACE_HEADING = "变更记录"
    const val MAX_ENTRY_CHARS = 240
    private const val MAX_TRACE_LINES = 50
    const val MAX_STANDING_ERROR_ENTRIES = 3
    private val ENTRY = Regex("""^\s*-\s*\[([^\]|]+)(?:\|([^\]]+))?]\s*(.+)$""")
    private val HEADING = Regex("""^(#{1,3})\s+(.+)$""")

    data class Entry(
        val category: String,
        val key: String,
        val text: String,
        val lineIndex: Int,
        val structured: Boolean,
    ) {
        fun render(): String {
            val tag = if (key.isBlank()) category else "$category|$key"
            return "- [$tag] ${text.take(MAX_ENTRY_CHARS)}"
        }
    }

    data class UpsertResult(val content: String, val superseded: Boolean, val changed: Boolean)
    data class RemoveResult(val content: String, val removed: Int)

    fun parse(content: String): List<Entry> {
        if (content.isBlank()) return emptyList()
        val entries = mutableListOf<Entry>()
        var section = ""
        content.split('\n').forEachIndexed { index, raw ->
            val line = raw.trim()
            val heading = HEADING.matchEntire(line)
            if (heading != null) {
                section = heading.groupValues[2].trim()
                return@forEachIndexed
            }
            if (line.isEmpty() || section == TRACE_HEADING) return@forEachIndexed
            val structured = ENTRY.matchEntire(raw)
            if (structured != null) {
                entries += Entry(
                    category = structured.groupValues[1].trim(),
                    key = structured.groupValues[2].trim(),
                    text = structured.groupValues[3].trim(),
                    lineIndex = index,
                    structured = true,
                )
            } else if (section.isNotEmpty()) {
                val text = line.removePrefix("- ").removePrefix("* ").trim()
                if (text.isNotEmpty()) {
                    entries += Entry(section, "", text, index, structured = false)
                }
            }
        }
        return entries
    }

    /**
     * 写入一条要点。同分类+同键（键非空）视为纠正：新值取代旧值，旧值记入变更记录留痕。
     * 无键时按文本去重。分类不在已知列表时原样保留（与旧结构协调，不强制迁移）。
     */
    fun upsert(
        content: String,
        category: String,
        key: String,
        text: String,
        date: String,
    ): UpsertResult {
        val cleanText = text.replace(Regex("\\s+"), " ").trim().take(MAX_ENTRY_CHARS)
        require(cleanText.isNotEmpty()) { "记忆要点不能为空" }
        val cleanCategory = category.trim().ifBlank { "事实" }
        val cleanKey = key.trim()
        val lines = if (content.isEmpty()) mutableListOf() else content.split('\n').toMutableList()
        val existing = parse(content).firstOrNull { entry ->
            entry.structured && entry.category == cleanCategory &&
                if (cleanKey.isNotEmpty()) entry.key == cleanKey else entry.text == cleanText
        }
        if (existing != null) {
            if (existing.text == cleanText) return UpsertResult(content, superseded = false, changed = false)
            lines[existing.lineIndex] = Entry(cleanCategory, cleanKey, cleanText, existing.lineIndex, true).render()
            appendTrace(lines, "- $date [$cleanCategory${if (cleanKey.isEmpty()) "" else "|$cleanKey"}] ${existing.text} → $cleanText")
            return UpsertResult(lines.joinToString("\n").trimEnd('\n') + "\n", superseded = true, changed = true)
        }
        insertUnderSection(lines, cleanCategory, Entry(cleanCategory, cleanKey, cleanText, -1, true).render())
        return UpsertResult(lines.joinToString("\n").trimEnd('\n') + "\n", superseded = false, changed = true)
    }

    /** 按分类+键精确删除，或按文本子串删除；返回删除条数。 */
    fun remove(content: String, category: String?, key: String?, query: String?): RemoveResult {
        val targets = parse(content).filter { entry ->
            when {
                !key.isNullOrBlank() ->
                    entry.key == key.trim() && (category.isNullOrBlank() || entry.category == category.trim())
                !query.isNullOrBlank() ->
                    entry.text.contains(query.trim(), ignoreCase = true) &&
                        (category.isNullOrBlank() || entry.category == category.trim())
                else -> false
            }
        }
        if (targets.isEmpty()) return RemoveResult(content, 0)
        val drop = targets.map { it.lineIndex }.toSet()
        val kept = content.split('\n').filterIndexed { index, _ -> index !in drop }
        return RemoveResult(kept.joinToString("\n").trimEnd('\n') + "\n", targets.size)
    }

    /**
     * 按相关性挑选要点并限量：与本轮问题相关的优先，其次核心记忆与习惯/偏好常驻要点及最近错误日志（绕开已知失败路径），
     * 总长度不超过 budgetChars。只返回要点行，不返回聊天原文。
     */
    /** 自动整理去重（1.7.6）：同分类+同键只留最后一条，同文本只留第一条。 */
    fun dedup(content: String): Pair<String, Int> {
        val entries = parse(content).filter { it.structured }
        if (entries.size < 2) return content to 0
        val removeLines = mutableSetOf<Int>()
        val byKey = entries.filter { it.key.isNotBlank() }
            .groupBy { it.category + "|" + it.key }
        byKey.values.forEach { group ->
            if (group.size > 1) {
                group.dropLast(1).forEach { removeLines += it.lineIndex }
            }
        }
        val seenText = mutableSetOf<String>()
        entries.forEach { entry ->
            if (entry.lineIndex in removeLines) return@forEach
            val normalized = entry.text.replace(Regex("\\s+"), "").lowercase()
            if (!seenText.add(normalized)) removeLines += entry.lineIndex
        }
        if (removeLines.isEmpty()) return content to 0
        val lines = content.split('\n').filterIndexed { index, _ ->
            index !in removeLines
        }
        return lines.joinToString("\n").trimEnd('\n') + "\n" to removeLines.size
    }

    fun retrieve(content: String, query: String, budgetChars: Int): List<Entry> {
        if (budgetChars <= 0) return emptyList()
        val entries = parse(content)
        if (entries.isEmpty()) return emptyList()
        val terms = terms(query)
        val scored = entries.map { entry -> entry to score(entry, terms) }
        val relevant = scored.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Entry, Int>> { it.second }.thenByDescending { it.first.lineIndex })
            .map { it.first }
        // 常驻注入：核心/习惯/偏好全量候选；错误日志只带最近几条，
        // 让下次任务先绕开已知失败路径，又不让旧教训挤占相关要点预算。
        val standing = entries.filter {
            it.category == "核心记忆" || it.category == "习惯" || it.category == "偏好"
        }.sortedByDescending { it.lineIndex } +
            entries.filter { it.category == "错误日志" }
                .sortedByDescending { it.lineIndex }
                .take(MAX_STANDING_ERROR_ENTRIES)
        val selected = mutableListOf<Entry>()
        val seen = mutableSetOf<Int>()
        var used = 0
        for (entry in relevant + standing) {
            if (!seen.add(entry.lineIndex)) continue
            val cost = entry.render().length + 1
            if (used + cost > budgetChars) continue
            selected += entry
            used += cost
        }
        return selected
    }

    fun score(entry: Entry, terms: Set<String>): Int {
        if (terms.isEmpty()) return 0
        val haystack = "${entry.category} ${entry.key} ${entry.text}".lowercase()
        return terms.count { term -> haystack.contains(term) }
    }

    /** 中文按二元组、英文按词切分，供相关性匹配。 */
    fun terms(text: String): Set<String> {
        val result = mutableSetOf<String>()
        val lower = text.lowercase()
        Regex("[a-z0-9_]{2,}").findAll(lower).forEach { result += it.value }
        Regex("[\\u4e00-\\u9fff]+").findAll(lower).forEach { match ->
            val run = match.value
            if (run.length == 1) result += run
            for (i in 0 until run.length - 1) result += run.substring(i, i + 2)
        }
        return result
    }

    private fun insertUnderSection(lines: MutableList<String>, category: String, rendered: String) {
        val headingIndex = lines.indexOfFirst { line ->
            HEADING.matchEntire(line.trim())?.groupValues?.get(2)?.trim() == category
        }
        if (headingIndex < 0) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines += ""
            lines += "## $category"
            lines += rendered
            return
        }
        var insertAt = headingIndex + 1
        while (insertAt < lines.size && HEADING.matchEntire(lines[insertAt].trim()) == null) insertAt++
        while (insertAt > headingIndex + 1 && lines[insertAt - 1].isBlank()) insertAt--
        lines.add(insertAt, rendered)
    }

    private fun appendTrace(lines: MutableList<String>, trace: String) {
        insertUnderSection(lines, TRACE_HEADING, trace)
        // 变更记录只留最近若干条，避免无限膨胀。
        val headingIndex = lines.indexOfFirst { line ->
            HEADING.matchEntire(line.trim())?.groupValues?.get(2)?.trim() == TRACE_HEADING
        }
        if (headingIndex < 0) return
        val traceIndexes = mutableListOf<Int>()
        var i = headingIndex + 1
        while (i < lines.size && HEADING.matchEntire(lines[i].trim()) == null) {
            if (lines[i].isNotBlank()) traceIndexes += i
            i++
        }
        val excess = traceIndexes.size - MAX_TRACE_LINES
        if (excess > 0) {
            traceIndexes.take(excess).sortedDescending().forEach { lines.removeAt(it) }
        }
    }
}
