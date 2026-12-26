package io.github.mangi.eta.agent.plugin

import io.github.mangi.eta.agent.plugin.model.InstalledPluginRecord
import io.github.mangi.eta.agent.plugin.model.PluginManifest
import io.github.mangi.eta.agent.plugin.model.PluginSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置配对回归：插件详情页写入的界面位置开关（disabledSurfaces）、
 * 启停与熔断状态，必须被面板入口的运行时门控读取。
 */
class PluginSurfaceGateTest {
    private fun record(
        enabled: Boolean = true,
        disabledSurfaces: Set<String> = emptySet(),
        circuitBroken: Boolean = false,
    ) = InstalledPluginRecord(
        manifest = PluginManifest(
            schemaVersion = 1,
            id = "com.example.panel",
            name = "面板插件",
            description = "test",
            version = "1.0.0",
            author = "test",
            entry = "main.js",
        ),
        enabled = enabled,
        disabledSurfaces = disabledSurfaces,
        circuitBroken = circuitBroken,
    )

    @Test
    fun panelAllowedWhenEnabledAndSurfaceOn() {
        val rec = record()
        assertNull(rec.panelAccessError())
        assertTrue(rec.isSurfaceEnabled(PluginSurface.PANELS))
    }

    @Test
    fun panelBlockedWhenPanelsSurfaceDisabledInSettings() {
        // 设置页 setSurfaceEnabled(PANELS, false) 写入的正是这个 key。
        val rec = record(disabledSurfaces = setOf(PluginSurface.PANELS.key))
        assertEquals("panels", PluginSurface.PANELS.key)
        assertFalse(rec.isSurfaceEnabled(PluginSurface.PANELS))
        assertTrue(rec.panelAccessError()!!.contains("已关闭独立原生面板"))
        // 只关面板不应误伤消息菜单 surface。
        assertTrue(rec.isSurfaceEnabled(PluginSurface.MESSAGE_ACTIONS))
    }

    @Test
    fun panelBlockedWhenPluginDisabled() {
        val rec = record(enabled = false)
        assertFalse(rec.isSurfaceEnabled(PluginSurface.PANELS))
        assertTrue(rec.panelAccessError()!!.contains("已停用"))
    }

    @Test
    fun panelBlockedWhenCircuitBroken() {
        val rec = record(circuitBroken = true)
        assertFalse(rec.isSurfaceEnabled(PluginSurface.PANELS))
        assertFalse(rec.isSurfaceEnabled(PluginSurface.MESSAGE_ACTIONS))
        assertTrue(rec.panelAccessError()!!.contains("已熔断"))
    }
}
