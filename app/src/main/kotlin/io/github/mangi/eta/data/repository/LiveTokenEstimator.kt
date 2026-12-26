package io.github.mangi.eta.data.repository

/**
 * 流式 token 实时估算（2.0.6）：供应商 usage 要等一轮结束才回，胶囊此前整轮不动。
 * 按已收到字符加权估算：中文约 0.75 token/字，ASCII 约 0.25 token/字符（约 4 字符 1 token），
 * 其他字符 0.5。思考、正文、工具参数都计入输出侧；本轮结束账本真值落盘后自动校准替换。
 */
internal object LiveTokenEstimator {
    fun estimate(text: String): Long {
        if (text.isEmpty()) return 0L
        var score = 0.0
        for (ch in text) {
            score += when {
                ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF -> 0.75
                ch.code < 128 -> 0.25
                else -> 0.5
            }
        }
        return score.toLong().coerceAtLeast(1L)
    }

    fun estimateAll(texts: Iterable<String>): Long = texts.sumOf(::estimate)
}
