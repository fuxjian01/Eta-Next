package io.github.mangi.eta.agent.memory

/**
 * 自动沉淀：从用户原话中保守提炼要点（不存聊天原文），供运行时在每轮结束后写入。
 * 只认明确信号（记住/以后/称呼/纠正等），拿不准就不记；疑似秘密一律不记。
 */
internal object MemorySediment {
    data class Point(val category: String, val key: String, val text: String)

    private val SECRET_HINT = Regex("密码|验证码|密钥|令牌|token|api[_ ]?key|secret", RegexOption.IGNORE_CASE)
    private const val MAX_POINT_CHARS = 120

    fun extract(prompt: String): List<Point> {
        val text = prompt.trim()
        if (text.isEmpty() || text.length > 2_000 || SECRET_HINT.containsMatchIn(text)) return emptyList()
        val points = mutableListOf<Point>()

        Regex("(?:称呼我为|叫我|喊我)([^，。；;,.\\s]{1,20})").find(text)?.let {
            points += Point("偏好", "称呼", "称呼用户为${it.groupValues[1]}")
        }
        Regex("(?:我的名字是|我叫)([^，。；;,.\\s]{1,20})").find(text)?.let {
            points += Point("事实", "姓名", "用户姓名是${it.groupValues[1]}")
        }
        Regex("记住[:：]?\\s*([^。；;\\n]{2,120})").find(text)?.let { match ->
            val clause = clean(match.groupValues[1])
            if (clause.length >= 2) {
                val category = when {
                    clause.contains("喜欢") || clause.contains("不喜欢") || clause.contains("偏好") -> "偏好"
                    clause.contains("以后") || clause.contains("习惯") -> "习惯"
                    else -> "事实"
                }
                points += Point(category, "", clause)
            }
        }
        Regex("以后(?:都|请|要|不要|别)?\\s*([^。；;\\n]{2,120})").find(text)?.let { match ->
            val clause = clean(match.groupValues[1])
            if (clause.length >= 2 && points.none { it.text == clause }) {
                points += Point("习惯", "", "以后$clause")
            }
        }
        Regex("不要再([^。；;\\n]{2,120})").find(text)?.let { match ->
            val clause = clean(match.groupValues[1])
            if (clause.length >= 2) points += Point("习惯", "", "不要再$clause")
        }
        // 用户纠正：沉淀为习惯，后续同类任务自动避开旧做法。
        Regex("(?:不对|错了|不是这样|应该是|改成)[:：，,]?\\s*([^。；;\\n]{4,120})").find(text)?.let { match ->
            val clause = clean(match.groupValues[1])
            if (clause.length >= 4 && points.none { it.text.contains(clause) }) {
                points += Point("习惯", "", "用户纠正：$clause")
            }
        }
        return points.distinctBy { it.category to it.text }
    }

    /** 任务失败自动记录：同类错误同键覆盖并累加次数，不堆重复条目。 */
    fun failurePoint(taskGist: String, errorSummary: String, previousText: String?): Point {
        val count = previousText?.let { Regex("×(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0
        val gist = clean(taskGist).take(60)
        val error = clean(errorSummary).take(80)
        val key = error.take(40).ifBlank { "未知错误" }
        return Point(
            category = "错误日志",
            key = key,
            text = "任务「$gist」失败：$error（×${count + 1}），同类任务先避开此路径",
        )
    }


    /**
     * 工具失败经验（自愈闭环）：只记工具名/错误码/分类/替代路径，不记参数与报错原文，
     * 避免把密钥、聊天内容写进记忆。同工具+同错误码同键覆盖并累加次数，
     * 下次任务注入错误日志时模型先绕开旧路径。返回要点与累计次数（供技能沉淀提示判定）。
     */
    fun toolFailurePoint(
        toolName: String,
        code: String,
        kindLabel: String,
        alternativePath: String,
        previousText: String?,
    ): Pair<Point, Int> {
        val count = (previousText?.let {
            Regex("×(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()
        } ?: 0) + 1
        val tool = clean(toolName).take(40).ifBlank { "未知工具" }
        val cleanCode = clean(code).take(40).ifBlank { "NO_CODE" }
        val alternative = clean(alternativePath).take(100)
        return Point(
            category = "错误日志",
            key = "$tool:$cleanCode",
            text = "工具 $tool 曾失败（$cleanCode/$kindLabel，×$count）；下次先：$alternative",
        ) to count
    }

    private fun clean(raw: String): String =
        raw.replace(Regex("\\s+"), " ").trim().trim('，', ',', '。', '；', ';', ' ').take(MAX_POINT_CHARS)
}
