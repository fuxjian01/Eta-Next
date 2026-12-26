package io.github.mangi.eta.ui.components.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallDetailSheetTest {
    @Test
    fun chunkingPreservesTextAndBoundsChunkSize() {
        val text = (1..500).joinToString("\n") { "line-$it " + "x".repeat(40) }
        val chunks = chunkToolDetailText(text, maxChunkChars = 1_000)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 1_000 })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun chunkingHardCutsSingleLongLineAndHandlesEmpty() {
        val text = "a".repeat(7_500)
        val chunks = chunkToolDetailText(text, maxChunkChars = 3_000)
        assertEquals(listOf(3_000, 3_000, 1_500), chunks.map { it.length })
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunkToolDetailText("").isEmpty())
        assertEquals(listOf("short"), chunkToolDetailText("short"))
    }

    @Test
    fun subSecondDurationShowsMilliseconds() {
        assertEquals("0 ms", formatToolDetailDuration(0L))
        assertEquals("350 ms", formatToolDetailDuration(350L))
        assertEquals("0 ms", formatToolDetailDuration(-5L))
    }
}
