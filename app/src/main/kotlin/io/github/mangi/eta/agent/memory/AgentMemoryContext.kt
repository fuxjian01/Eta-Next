package io.github.mangi.eta.agent.memory

import io.github.mangi.eta.data.repository.AgentMemorySnapshot

internal data class AgentMemoryContext(
    val enabled: Boolean,
    val revision: String,
    val byteSize: Int,
    val coreContent: String,
    val coreTruncated: Boolean,
    val headingIndex: String,
    val coreBudgetChars: Int,
) {
    companion object {
        val DISABLED = AgentMemoryContext(
            enabled = false,
            revision = "",
            byteSize = 0,
            coreContent = "",
            coreTruncated = false,
            headingIndex = "",
            coreBudgetChars = 0,
        )
    }
}

internal object AgentMemoryContextBuilder {
    /**
     * 单轮自动注入的要点上限（字符）：约几百 token，只注入与本轮相关的要点，
     * 不全量塞入。用户可在记忆设置里调整，运行时读取设置值传入。
     */
    const val DEFAULT_INJECT_BUDGET_CHARS = 900
    const val MIN_INJECT_BUDGET_CHARS = 300
    const val MAX_INJECT_BUDGET_CHARS = 2_400

    fun empty(contextWindow: Int?): AgentMemoryContext = build(
        snapshot = AgentMemorySnapshot(
            content = "",
            revision = EMPTY_SHA256,
            byteSize = 0,
            lineCount = 0,
        ),
        contextWindow = contextWindow,
    )

    fun build(
        snapshot: AgentMemorySnapshot,
        contextWindow: Int?,
        query: String = "",
        budgetChars: Int = DEFAULT_INJECT_BUDGET_CHARS,
    ): AgentMemoryContext {
        // 设置层已把用户预算钳在 MIN..MAX；角色记忆旧路径可传更大预算，故此处只防负数。
        val budget = budgetChars.coerceAtLeast(0)
        val selected = MemoryEntries.retrieve(snapshot.content, query, budget)
        val totalEntries = MemoryEntries.parse(snapshot.content).size
        val headings = snapshot.content.lineSequence()
            .filter { line -> HEADING.matches(line.trimEnd()) }
            .joinToString("\n")
            .take(MAX_HEADING_INDEX_CHARS)
        return AgentMemoryContext(
            enabled = true,
            revision = snapshot.revision,
            byteSize = snapshot.byteSize,
            coreContent = selected.joinToString("\n") { it.render() },
            coreTruncated = selected.size < totalEntries,
            headingIndex = headings,
            coreBudgetChars = budget,
        )
    }

    /** 角色记忆等旧路径的预算：按上下文窗口比例，行为与此前一致。 */
    fun coreBudgetChars(contextWindow: Int?): Int {
        val resolvedWindow = contextWindow?.takeIf { it > 0 } ?: DEFAULT_CONTEXT_WINDOW
        return (resolvedWindow / CONTEXT_WINDOW_DIVISOR)
            .coerceIn(MIN_CORE_CHARS, MAX_CORE_CHARS)
    }

    private val HEADING = Regex("^#{1,2}\\s+.+$")
    /** 窗口未知时用于按比例分配记忆、世界书等注入预算的保守基准，不参与压缩判定。 */
    const val DEFAULT_CONTEXT_WINDOW = 128_000
    private const val CONTEXT_WINDOW_DIVISOR = 16
    private const val MIN_CORE_CHARS = 4_000
    private const val MAX_CORE_CHARS = 32_000
    private const val MAX_HEADING_INDEX_CHARS = 240
    private const val EMPTY_SHA256 =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
}
