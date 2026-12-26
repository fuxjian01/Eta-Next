package io.github.mangi.eta.agent.terminal.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildOrchestratorTest {
    @Test
    fun scriptRunsFullChainWithoutModel() {
        val script = BuildOrchestrator.script(BuildOrchestrator.Task(projectPath = "/workspace/demo"))
        assertTrue(script.contains("PREFLIGHT"))
        assertTrue(script.contains("assembleRelease"))
        assertTrue(script.contains("zipalign"))
        assertTrue(script.contains("apksigner verify"))
        assertTrue(script.contains("NEXT_BUILD_OK"))
        assertTrue(script.contains(".next-build-result.md"))
    }

    @Test
    fun dispositionStopsAfterLimit() {
        assertEquals(
            "fetch-dependencies-online",
            BuildOrchestrator.disposition(AndroidBuildChain.FailureKind.DEPENDENCY_MISSING, 0),
        )
        assertNull(BuildOrchestrator.disposition(AndroidBuildChain.FailureKind.DEPENDENCY_MISSING, 2))
        assertNull(BuildOrchestrator.disposition(AndroidBuildChain.FailureKind.OTHER, 1))
    }
}
