package io.github.mangi.eta.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTokenEstimatorTest {
    @Test
    fun estimatesByScript() {
        assertEquals(0L, LiveTokenEstimator.estimate(""))
        assertTrue(LiveTokenEstimator.estimate("你好世界你好世界") in 4L..8L)
        assertTrue(LiveTokenEstimator.estimate("hello world hello") in 3L..6L)
    }

    @Test
    fun mergeAddsEstimateAndFlags() {
        val merged = TokenUsageRepository.mergeLiveSessionUsage(
            ledger = CapsuleTokenUsage(conversationOutputTokens = 100L),
            liveInputTokens = 50L,
            liveOutputTokens = 100L,
            streamingEstimatedTokens = 40L,
        )
        assertEquals(140L, merged.conversationOutputTokens)
        assertTrue(merged.estimated)
    }
}
