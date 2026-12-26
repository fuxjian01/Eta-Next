package io.github.mangi.eta.ui.screens.providers

import io.github.mangi.eta.ui.components.ModelSpeedState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteModelImportSpeedTest {
    @Test
    fun failedModelsAreHiddenAndNotSelectable() {
        val failed = ModelSpeedState.Failed("超时")
        assertTrue(isRemoteImportModelHidden(failed, showFailed = false))
        assertFalse(isRemoteImportModelHidden(failed, showFailed = true))
        assertFalse(isRemoteImportModelSelectable(failed))
    }

    @Test
    fun successPendingAndUntestedStayVisibleAndSelectable() {
        listOf(null, ModelSpeedState.Pending, ModelSpeedState.Running, ModelSpeedState.Success(800), ModelSpeedState.Cancelled)
            .forEach { state ->
                assertFalse(isRemoteImportModelHidden(state, showFailed = false))
                assertTrue(isRemoteImportModelSelectable(state))
            }
    }
}
