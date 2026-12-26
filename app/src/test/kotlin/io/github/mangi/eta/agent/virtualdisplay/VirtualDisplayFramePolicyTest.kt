package io.github.mangi.eta.agent.virtualdisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayFramePolicyTest {

    @Test
    fun decodeThrottledBeforeDecodeWhenCollapsed() {
        assertFalse(
            VirtualDisplayFramePolicy.shouldDecode(
                nowElapsedMs = 1_100L,
                lastDecodeAtElapsedMs = 1_000L,
                highFrequency = false,
                hasDecodedFrame = true,
                forceNextFrame = false,
            ),
        )
        assertTrue(
            VirtualDisplayFramePolicy.shouldDecode(
                nowElapsedMs = 1_160L,
                lastDecodeAtElapsedMs = 1_000L,
                highFrequency = false,
                hasDecodedFrame = true,
                forceNextFrame = false,
            ),
        )
    }

    @Test
    fun firstFrameAndForcedFrameBypassThrottle() {
        assertTrue(
            VirtualDisplayFramePolicy.shouldDecode(1_001L, 1_000L, false, hasDecodedFrame = false, forceNextFrame = false),
        )
        assertTrue(
            VirtualDisplayFramePolicy.shouldDecode(1_001L, 1_000L, false, hasDecodedFrame = true, forceNextFrame = true),
        )
    }

    @Test
    fun expandedDecodesAtHigherRateWithLargerPreview() {
        assertTrue(
            VirtualDisplayFramePolicy.shouldDecode(1_033L, 1_000L, highFrequency = true, hasDecodedFrame = true, forceNextFrame = false),
        )
        assertEquals(4096, VirtualDisplayFramePolicy.previewHeightPx(highFrequency = true))
        assertEquals(320, VirtualDisplayFramePolicy.previewHeightPx(highFrequency = false))
    }

    @Test
    fun creationRetryOnlyOnceAndNeverAfterExplicitRelease() {
        assertTrue(VirtualDisplayFramePolicy.shouldRetryCreation(1, 300L, "DISPLAY_NOT_USABLE"))
        assertFalse(VirtualDisplayFramePolicy.shouldRetryCreation(2, 300L, "DISPLAY_NOT_USABLE"))
        assertFalse(
            VirtualDisplayFramePolicy.shouldRetryCreation(
                1,
                300L,
                VirtualDisplayFailureCodes.SESSION_INVALIDATED,
            ),
        )
        // 桥接已等满超时不再叠加第二次等待。
        assertFalse(VirtualDisplayFramePolicy.shouldRetryCreation(1, 4_000L, "ROOT_BRIDGE_FAILED"))
    }
}
