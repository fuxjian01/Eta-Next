package io.github.mangi.eta.agent.model

import org.json.JSONObject
import org.json.JSONTokener

/**
 * DSML 文本工具调用兜底解析（2.1.8）。
 *
 * DeepSeek 等模型偶尔不走结构化 tool_calls，而是把原生 DSML 标记当正文吐出：
 * `<|DSML|calls><|DSML|invoke name="observe_screen">…</|DSML|invoke></|DSML|calls>`，
 * 实测还有全角竖线与带空格的变体 `< | | DSML | | calls>`。此前这类原文直接泄漏进
 * 对话正文且工具不执行。这里统一真解析为工具调用并从正文剥离；解析不出调用时
 * 也只剥离标记，绝不把标记原文显示给用户。
 */
internal object DsmlToolCallParser {

    data class ParsedCall(val name: String, val argumentsJson: String)

    data class Parsed(
        val cleanText: String,
        val calls: List<ParsedCall>,
        val foundMarkup: Boolean,
    )

    // <|DSML|calls> / <｜｜DSML｜｜invoke name="x"> / < | | DSML | | parameter …> / </|DSML|invoke>
    private val TAG_REGEX = Regex(
        """<\s*(/?)\s*(?:[|｜]\s*){1,2}DSML\s*(?:[|｜]\s*){1,2}(calls|function_calls|tool_calls|invoke|parameter)\b([^>]*)>""",
        RegexOption.IGNORE_CASE,
    )

    // 其它 DSML 标签（如 result）不解析、只剥离，避免标记泄漏。
    private val ANY_DSML_TAG_REGEX = Regex(
        """<\s*/?\s*(?:[|｜]\s*){1,2}DSML\s*(?:[|｜]\s*){1,2}[A-Za-z_][\w-]*\b[^>]*>""",
        RegexOption.IGNORE_CASE,
    )

    private val ATTR_REGEX = Regex("""([A-Za-z_][\w-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val TOOL_NAME_REGEX = Regex("""[A-Za-z_][A-Za-z0-9_.\-]*""")
    private val EXCESS_NEWLINES_REGEX = Regex("""\n{3,}""")

    private data class Tag(
        val range: IntRange,
        val closing: Boolean,
        val kind: String,
        val attrs: String,
    )

    private fun tagsIn(text: String): List<Tag> = TAG_REGEX.findAll(text).map { match ->
        Tag(
            range = match.range,
            closing = match.groupValues[1] == "/",
            kind = match.groupValues[2].lowercase(),
            attrs = match.groupValues[3],
        )
    }.toList()

    fun containsMarkup(text: String): Boolean = ANY_DSML_TAG_REGEX.containsMatchIn(text)

    /** 只剥离 DSML 标记与整块内容，保留块外正文；无标记时原样返回。 */
    fun strip(text: String): String = parse(text).cleanText

    fun parse(text: String): Parsed {
        if (!containsMarkup(text)) return Parsed(text, emptyList(), foundMarkup = false)
        val tags = tagsIn(text)
        return Parsed(
            cleanText = removeMarkupRegions(text, tags),
            calls = extractCalls(text, tags),
            foundMarkup = true,
        )
    }

    private fun extractCalls(text: String, tags: List<Tag>): List<ParsedCall> {
        val calls = mutableListOf<ParsedCall>()
        var index = 0
        while (index < tags.size) {
            val tag = tags[index]
            if (tag.closing || tag.kind != "invoke") {
                index += 1
                continue
            }
            val name = parseAttrs(tag.attrs)["name"]?.trim().orEmpty()
            // invoke 区域：到配对的 </invoke>，缺失时到 </calls> 或文末（截断也尽量抢救已闭合参数）。
            var endTagIndex = tags.size
            var regionEnd = text.length
            for (j in index + 1 until tags.size) {
                val candidate = tags[j]
                if (candidate.closing && (candidate.kind == "invoke" || candidate.kind in CALLS_KINDS)) {
                    endTagIndex = j
                    regionEnd = candidate.range.first
                    break
                }
                if (!candidate.closing && candidate.kind == "invoke") {
                    endTagIndex = j
                    regionEnd = candidate.range.first
                    break
                }
            }
            if (TOOL_NAME_REGEX.matches(name)) {
                val arguments = JSONObject()
                var p = index + 1
                while (p < endTagIndex) {
                    val paramTag = tags[p]
                    if (paramTag.closing || paramTag.kind != "parameter") {
                        p += 1
                        continue
                    }
                    val paramAttrs = parseAttrs(paramTag.attrs)
                    val paramName = paramAttrs["name"]?.trim().orEmpty()
                    val closeTag = (p + 1 until endTagIndex)
                        .firstOrNull { tags[it].closing && tags[it].kind == "parameter" }
                        ?.let { tags[it] }
                    // 参数未闭合（截断）时丢弃该参数，不拿半截值执行。
                    if (paramName.isNotEmpty() && closeTag != null) {
                        val rawValue = text.substring(paramTag.range.last + 1, closeTag.range.first)
                        arguments.put(paramName, convertValue(rawValue, paramAttrs["string"]))
                    }
                    p += 1
                }
                calls += ParsedCall(name = name, argumentsJson = arguments.toString())
            }
            index = if (endTagIndex > index) endTagIndex else index + 1
            if (regionEnd >= text.length) break
        }
        return calls
    }

    private fun removeMarkupRegions(text: String, tags: List<Tag>): String {
        val kept = StringBuilder()
        var cursor = 0
        var regionKind: String? = null
        for (tag in tags) {
            val active = regionKind
            if (active == null) {
                kept.append(text, cursor, tag.range.first)
                if (!tag.closing) {
                    // calls/invoke/parameter 整块（含内容）都剥离；游离闭合标签只剥标签本身。
                    regionKind = tag.kind
                }
                cursor = tag.range.last + 1
            } else if (tag.closing && (tag.kind == active || (active in CALLS_KINDS && tag.kind in CALLS_KINDS))) {
                regionKind = null
                cursor = tag.range.last + 1
            }
            // 区域内的嵌套标签与内容一律不保留。
        }
        if (regionKind == null && cursor < text.length) {
            kept.append(text, cursor, text.length)
        }
        // 未闭合区域延伸到文末（上方不追加尾巴），残余未知 DSML 标签再扫一遍。
        return ANY_DSML_TAG_REGEX.replace(kept.toString(), "")
            .replace(EXCESS_NEWLINES_REGEX, "\n\n")
            .trim()
    }

    private fun parseAttrs(raw: String): Map<String, String> =
        ATTR_REGEX.findAll(raw).associate { match ->
            match.groupValues[1].lowercase() to
                match.groupValues.drop(2).firstOrNull { it.isNotEmpty() }.orEmpty()
        }

    private fun convertValue(raw: String, stringAttr: String?): Any {
        val value = unescapeXml(raw).trim()
        if (stringAttr.equals("true", ignoreCase = true)) return value
        if (value.isEmpty()) return ""
        // string="false" 或未标注：按 JSON 字面量解析（数字/布尔/null/对象/数组/带引号字符串），
        // 解析不通才当普通字符串，兼容模型把裸文本塞进非 string 参数的情况。
        val parsed = runCatching { JSONTokener(value).nextValue() }.getOrNull()
        return when (parsed) {
            null, JSONObject.NULL -> if (value == "null") JSONObject.NULL else value
            is JSONObject, is org.json.JSONArray, is Number, is Boolean, is String -> parsed
            else -> value
        }
    }

    private fun unescapeXml(raw: String): String =
        raw.replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace(Regex("""&#(\d+);""")) { match ->
                match.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: match.value
            }
            .replace("&amp;", "&")

    private val CALLS_KINDS = setOf("calls", "function_calls", "tool_calls")
    internal val CALLS_KINDS_SET: Set<String> get() = CALLS_KINDS

    internal data class TagMatch(val range: IntRange, val closing: Boolean, val kind: String)

    internal fun firstTagMatch(text: String): TagMatch? {
        val known = TAG_REGEX.find(text)?.let { match ->
            TagMatch(
                range = match.range,
                closing = match.groupValues[1] == "/",
                kind = match.groupValues[2].lowercase(),
            )
        }
        // 未知 DSML 标签只剥标签本身，不进入整块扣留；与已知标签按出现顺序取先者。
        val unknown = ANY_DSML_TAG_REGEX.find(text)
            ?.takeIf { known == null || it.range.first < known.range.first }
            ?.let { match -> TagMatch(range = match.range, closing = true, kind = "") }
        return unknown ?: known
    }

    /**
     * 判断 [suffix] 是否可能是尚未收全的 DSML 标签开头（流式分片在标签中间断开）。
     * 普通文本如 `<div`、`a < b` 不是前缀，不会被扣留。
     */
    internal fun isPossibleTagPrefix(suffix: String): Boolean {
        if (!suffix.startsWith("<") || suffix.contains('>') || suffix.length > MAX_TAG_PREFIX_CHARS) {
            return false
        }
        var i = 1
        while (i < suffix.length && suffix[i].isWhitespace()) i += 1
        if (i < suffix.length && suffix[i] == '/') {
            i += 1
            while (i < suffix.length && suffix[i].isWhitespace()) i += 1
        }
        var pipes = 0
        while (i < suffix.length && (suffix[i] == '|' || suffix[i] == '｜')) {
            pipes += 1
            i += 1
            while (i < suffix.length && suffix[i].isWhitespace()) i += 1
        }
        if (i >= suffix.length) return true
        if (pipes == 0) return false
        val rest = suffix.substring(i)
        if ("DSML".startsWith(rest.uppercase())) return true
        if (!rest.uppercase().startsWith("DSML")) return false
        var j = i + 4
        while (j < suffix.length && suffix[j].isWhitespace()) j += 1
        var tailPipes = 0
        while (j < suffix.length && (suffix[j] == '|' || suffix[j] == '｜')) {
            tailPipes += 1
            j += 1
            while (j < suffix.length && suffix[j].isWhitespace()) j += 1
        }
        if (j >= suffix.length) return true
        if (tailPipes == 0) return false
        // 标签名（可未收全）+ 可选属性，属性里不含 '>'（上方已排除）。
        return TAG_TAIL_PREFIX_REGEX.matches(suffix.substring(j))
    }

    private val TAG_TAIL_PREFIX_REGEX = Regex("""[A-Za-z_][\w-]*(\s[^>]*)?""")
    private const val MAX_TAG_PREFIX_CHARS = 512
}

/**
 * 流式正文过滤：DSML 块在分片到达时就扣住不外发，避免原文先闪进对话再被终局解析抹掉。
 * 块外正文照常流式输出；仅扣留「可能是 DSML 标签开头」的尾巴，等下一分片确认。
 */
internal class DsmlStreamFilter {
    private val pending = StringBuilder()
    private var regionKind: String? = null

    fun reset() {
        pending.setLength(0)
        regionKind = null
    }

    fun feed(delta: String): String {
        if (delta.isEmpty()) return ""
        var buffer = pending.toString() + delta
        pending.setLength(0)
        val emitted = StringBuilder()
        while (buffer.isNotEmpty()) {
            val active = regionKind
            if (active != null) {
                val close = findRegionClose(buffer, active)
                if (close == null) {
                    // 整段都在 DSML 块内：只留可能是闭合标签开头的尾巴，其余丢弃。
                    holdPossiblePrefix(buffer)
                    return emitted.toString()
                }
                buffer = buffer.substring(close.last + 1)
                regionKind = null
                continue
            }
            val tagMatch = DsmlToolCallParser.firstTagMatch(buffer)
            if (tagMatch != null) {
                emitted.append(buffer, 0, tagMatch.range.first)
                if (!tagMatch.closing) regionKind = tagMatch.kind
                buffer = buffer.substring(tagMatch.range.last + 1)
                continue
            }
            val holdFrom = holdStartIndex(buffer)
            if (holdFrom >= 0) {
                emitted.append(buffer, 0, holdFrom)
                pending.append(buffer.substring(holdFrom))
            } else {
                emitted.append(buffer)
            }
            return emitted.toString()
        }
        return emitted.toString()
    }

    /** 文本块结束：扣留的普通尾巴补发，DSML 残片（块内或半个标签）直接丢弃不泄漏。 */
    fun finishBlock(): String {
        val held = pending.toString()
        val wasInRegion = regionKind != null
        reset()
        if (wasInRegion || held.isEmpty()) return ""
        val looksLikeDsmlFragment = held.contains('|') || held.contains('｜') ||
            held.uppercase().contains("DS")
        return if (looksLikeDsmlFragment) "" else held
    }

    private fun holdPossiblePrefix(buffer: String) {
        val holdFrom = holdStartIndex(buffer)
        if (holdFrom >= 0) pending.append(buffer.substring(holdFrom))
    }

    private fun holdStartIndex(buffer: String): Int {
        var index = buffer.indexOf('<')
        while (index >= 0) {
            if (DsmlToolCallParser.isPossibleTagPrefix(buffer.substring(index))) return index
            index = buffer.indexOf('<', index + 1)
        }
        return -1
    }

    private fun findRegionClose(buffer: String, activeKind: String): IntRange? {
        var searchFrom = 0
        while (searchFrom < buffer.length) {
            val match = DsmlToolCallParser.firstTagMatch(buffer.substring(searchFrom)) ?: return null
            val start = searchFrom + match.range.first
            val end = searchFrom + match.range.last
            if (match.closing && (match.kind == activeKind ||
                    (activeKind in DsmlToolCallParser.CALLS_KINDS_SET && match.kind in DsmlToolCallParser.CALLS_KINDS_SET))
            ) {
                return start..end
            }
            searchFrom = end + 1
        }
        return null
    }
}
