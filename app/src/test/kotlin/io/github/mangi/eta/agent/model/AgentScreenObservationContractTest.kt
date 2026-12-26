package io.github.mangi.eta.agent.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentScreenObservationContractTest {
    @Test
    fun emptyArgumentsPreferUiTreeWithoutScreenshot() {
        val options = AgentScreenObservationContract.resolve(JSONObject())

        assertFalse(options.includeScreenshot)
        assertTrue(options.includeUiTree)
        assertEquals(60, options.maxNodes)
    }

    @Test
    fun explicitScreenshotKeepsUiTreeEnabledByDefault() {
        val options = AgentScreenObservationContract.resolve(
            JSONObject().put("include_screenshot", true),
        )

        assertTrue(options.includeScreenshot)
        assertTrue(options.includeUiTree)
        assertEquals(60, options.maxNodes)
    }

    @Test
    fun explicitArgumentsOverrideEveryDefault() {
        val options = AgentScreenObservationContract.resolve(
            JSONObject()
                .put("include_screenshot", true)
                .put("include_ui_tree", false)
                .put("max_nodes", 120),
        )

        assertTrue(options.includeScreenshot)
        assertFalse(options.includeUiTree)
        assertEquals(120, options.maxNodes)
    }

    @Test
    fun screenshotDefaultsShrinkAndCompressWithClamping() {
        val defaults = AgentScreenObservationContract.resolve(JSONObject())
        assertEquals(1_600, defaults.screenshotMaxLongEdge)
        assertEquals(82, defaults.screenshotQuality)
        assertFalse(defaults.forceScreenshot)

        val clamped = AgentScreenObservationContract.resolve(
            JSONObject()
                .put("screenshot_max_long_edge", 99_999)
                .put("screenshot_quality", 1)
                .put("force_screenshot", true),
        )
        assertEquals(2_560, clamped.screenshotMaxLongEdge)
        assertEquals(50, clamped.screenshotQuality)
        assertTrue(clamped.forceScreenshot)
    }

    @Test
    fun richUiTreeSuppressesNonForcedScreenshotOnly() {
        val base = AgentScreenObservationContract.Options(
            includeScreenshot = true,
            includeUiTree = true,
            maxNodes = 60,
        )
        assertTrue(
            AgentScreenObservationContract.shouldSuppressScreenshot(base, 12, 6),
        )
        // 节点稀疏、强制、zoom、未请求节点树时不抑制。
        assertFalse(
            AgentScreenObservationContract.shouldSuppressScreenshot(base, 11, 6),
        )
        assertFalse(
            AgentScreenObservationContract.shouldSuppressScreenshot(base, 30, 5),
        )
        assertFalse(
            AgentScreenObservationContract.shouldSuppressScreenshot(
                base.copy(forceScreenshot = true), 30, 20,
            ),
        )
        assertFalse(
            AgentScreenObservationContract.shouldSuppressScreenshot(
                base.copy(
                    zoomRegion = AgentScreenObservationContract.ZoomRegion(0, 0, 500, 500),
                ),
                30, 20,
            ),
        )
        assertFalse(
            AgentScreenObservationContract.shouldSuppressScreenshot(
                base.copy(includeUiTree = false), 30, 20,
            ),
        )
        assertFalse(
            AgentScreenObservationContract.shouldSuppressScreenshot(
                base.copy(includeScreenshot = false), 30, 20,
            ),
        )
    }
}
