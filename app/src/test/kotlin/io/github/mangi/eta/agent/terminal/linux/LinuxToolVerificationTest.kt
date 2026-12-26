package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.ui.state.DependencyTarget
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxToolVerificationTest {
    @Test
    fun everyRetainedToolHasSmokeCommand() {
        DependencyTarget.entries.forEach { target ->
            assertTrue(target.slug, LinuxToolVerification.smokeCommand(target.slug) != null)
        }
    }
}
