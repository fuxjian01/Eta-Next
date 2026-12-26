package io.github.mangi.eta.agent.memory

import io.github.mangi.eta.data.repository.AgentMemorySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryContextBuilderTest {
    @Test
    fun coreBudgetTracksWindowWithSafeUnknownFallback() {
        assertEquals(8_000, AgentMemoryContextBuilder.coreBudgetChars(null))
        assertEquals(8_000, AgentMemoryContextBuilder.coreBudgetChars(128_000))
        assertEquals(16_000, AgentMemoryContextBuilder.coreBudgetChars(256_000))
        assertEquals(32_000, AgentMemoryContextBuilder.coreBudgetChars(1_000_000))
        assertEquals(4_000, AgentMemoryContextBuilder.coreBudgetChars(16_000))
    }

    @Test
    fun injectsRelevantAndStandingPointsWithinBudget() {
        val content = "# 核心记忆\n- 长期偏好简短回复\n# 详细背景\n- 不应自动注入的细节"
        val context = AgentMemoryContextBuilder.build(snapshot(content), 128_000, query = "回复风格")

        assertTrue(context.coreContent.contains("长期偏好简短回复"))
        assertFalse(context.coreContent.contains("不应自动注入"))
        assertTrue(context.coreContent.length <= AgentMemoryContextBuilder.DEFAULT_INJECT_BUDGET_CHARS)
        assertTrue(context.headingIndex.length <= 240)
        assertTrue(context.coreTruncated)
    }

    @Test
    fun oversizedMemoryIsLimitedWithoutDroppingRevision() {
        val content = "# 核心记忆\n" + (1..200).joinToString("\n") { "- 要点$it " + "a".repeat(50) }
        val snapshot = snapshot(content)
        val context = AgentMemoryContextBuilder.build(snapshot, null)

        assertTrue(context.coreContent.length <= AgentMemoryContextBuilder.DEFAULT_INJECT_BUDGET_CHARS)
        assertEquals(AgentMemoryContextBuilder.DEFAULT_INJECT_BUDGET_CHARS, context.coreBudgetChars)
        assertTrue(context.coreTruncated)
        assertEquals(snapshot.revision, context.revision)
    }

    @Test
    fun detailsWithoutCoreHeadingAreIndexedButNotAutomaticallyInjected() {
        val context = AgentMemoryContextBuilder.build(
            snapshot("# 项目\n只应按需读取的细节"),
            256_000,
        )

        assertEquals("", context.coreContent)
        assertEquals("# 项目", context.headingIndex)
        assertTrue(context.coreTruncated)
    }

    private fun snapshot(content: String): AgentMemorySnapshot = AgentMemorySnapshot(
        content = content,
        revision = "a".repeat(64),
        byteSize = content.toByteArray(Charsets.UTF_8).size,
        lineCount = content.lines().size,
    )
}
