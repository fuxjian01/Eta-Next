package io.github.mangi.eta.agent.terminal.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidBuildChainTest {
    @Test
    fun versionPairing() {
        assertEquals(8, AndroidBuildChain.recommendedGradleMajor("8.9.3"))
        assertEquals(21, AndroidBuildChain.recommendedJdkMajor("8.9.3"))
        assertEquals(9, AndroidBuildChain.recommendedGradleMajor("9.5.2"))
        assertEquals(25, AndroidBuildChain.recommendedJdkMajor("9.5.2"))
    }

    @Test
    fun failureClassificationAndStopLoss() {
        assertEquals(
            AndroidBuildChain.FailureKind.MOUNT,
            AndroidBuildChain.classifyFailure("Failed to create directory daemon Mount point not found"),
        )
        assertEquals(
            AndroidBuildChain.FailureKind.VERSION_MISMATCH,
            AndroidBuildChain.classifyFailure("InternalProblems removed in Gradle 9.6.0"),
        )
        assertFalse(AndroidBuildChain.shouldStopRoute(1))
        assertTrue(AndroidBuildChain.shouldStopRoute(2))
    }

    @Test
    fun preflightListsMissingItems() {
        val script = AndroidBuildChain.preflightScript()
        assertTrue(script.contains("mountinfo"))
        assertTrue(script.contains("MISSING="))
        assertTrue(script.contains(AndroidBuildChain.AAPT2))
        assertTrue(AndroidBuildChain.INCREMENTAL_ARGS.contains("--build-cache"))
    }
}
