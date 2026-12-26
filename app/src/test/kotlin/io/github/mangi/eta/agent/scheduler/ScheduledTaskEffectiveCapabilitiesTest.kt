package io.github.mangi.eta.agent.scheduler

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.ScheduledCapabilityKind
import io.github.mangi.eta.data.model.ScheduledCapabilitySource
import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskCapabilities
import io.github.mangi.eta.data.model.ScheduledTaskEffectiveCapabilities
import io.github.mangi.eta.data.model.ScheduledTaskPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledTaskEffectiveCapabilitiesTest {

    @Test
    fun modelConfigTerminalDefaultMatchesPrefsGlobalDefault() {
        val config = AgentModelClient.ModelConfig(
            baseUrl = "https://example.com/v1",
            apiKey = "test-key",
            model = "test-model",
            systemPrompt = "",
        )
        assertTrue(Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_TERMINAL_TOOLS))
        assertEquals(
            Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_TERMINAL_TOOLS),
            config.terminalTools,
        )
        assertTrue(config.terminalTools)
    }

    @Test
    fun presetsEnableTerminalTools() {
        listOf("evening_briefing", "morning_digest", "web_watcher", "weekly_review").forEach { id ->
            val preset = ScheduledTaskPresets.find(id)
            assertTrue("preset $id missing", preset != null)
            assertTrue("preset $id terminalTools", preset!!.capabilities.terminalTools)
        }
    }

    @Test
    fun presetTaskKeepsTerminalWhenGlobalOnAndLosesItWhenGlobalOff() {
        val preset = ScheduledTaskPresets.find("evening_briefing")!!
        val task = ScheduledTask(
            id = preset.id,
            name = "晚报",
            prompt = "整理晚报",
            capabilities = preset.capabilities,
        )
        val base = AgentModelClient.ModelConfig(
            baseUrl = "https://example.com/v1",
            apiKey = "test-key",
            model = "test-model",
            systemPrompt = "",
        )
        fun resolve(globalTerminal: Boolean) = ScheduledTaskRunner.applyTaskPolicyToModelConfig(
            base = base,
            task = task,
            globalThinkingEnabled = true,
            globalBrowserTools = true,
            globalTerminalTools = globalTerminal,
            globalDeviceDirectTools = true,
            globalDeviceSensitiveReadTools = true,
            globalDeviceSensitiveActionTools = true,
            globalSubagentTools = true,
        )
        assertTrue(resolve(globalTerminal = true).terminalTools)
        assertFalse(resolve(globalTerminal = false).terminalTools)
    }

    @Test
    fun matrixIntersectsTaskAndGlobalWithSourceLabels() {
        val rows = ScheduledTaskEffectiveCapabilities.resolve(
            task = ScheduledTaskCapabilities(
                browserTools = false,
                deviceReadTools = true,
                deviceActionTools = false,
                terminalTools = true,
                mcpTools = true,
                guiTools = false,
            ),
            globalBrowserTools = true,
            globalTerminalTools = false,
            globalDeviceSensitiveReadTools = true,
            globalDeviceSensitiveActionTools = false,
        ).associateBy { it.kind }

        assertEquals(
            listOf(
                ScheduledCapabilityKind.TERMINAL,
                ScheduledCapabilityKind.BROWSER,
                ScheduledCapabilityKind.DEVICE_READ,
                ScheduledCapabilityKind.DEVICE_ACTION,
                ScheduledCapabilityKind.MCP,
                ScheduledCapabilityKind.GUI,
            ),
            rows.keys.toList(),
        )

        // 任务开、全局关：生效关，来源标注全局关（原预设写死 false 的镜像情形）。
        rows.getValue(ScheduledCapabilityKind.TERMINAL).let {
            assertTrue(it.taskEnabled)
            assertEquals(false, it.globalEnabled)
            assertFalse(it.effectiveEnabled)
            assertEquals(ScheduledCapabilitySource.GLOBAL_OFF, it.source)
        }
        // 任务关、全局开：生效关，来源标注任务关。
        rows.getValue(ScheduledCapabilityKind.BROWSER).let {
            assertFalse(it.taskEnabled)
            assertEquals(true, it.globalEnabled)
            assertFalse(it.effectiveEnabled)
            assertEquals(ScheduledCapabilitySource.TASK_OFF, it.source)
        }
        // 双开：生效开。
        rows.getValue(ScheduledCapabilityKind.DEVICE_READ).let {
            assertTrue(it.effectiveEnabled)
            assertEquals(ScheduledCapabilitySource.TASK_AND_GLOBAL_ON, it.source)
        }
        // 双关：生效关。
        rows.getValue(ScheduledCapabilityKind.DEVICE_ACTION).let {
            assertFalse(it.effectiveEnabled)
            assertEquals(ScheduledCapabilitySource.TASK_AND_GLOBAL_OFF, it.source)
        }
        // MCP / GUI 无全局总开关：只看任务开关，globalEnabled 为 null。
        rows.getValue(ScheduledCapabilityKind.MCP).let {
            assertNull(it.globalEnabled)
            assertTrue(it.effectiveEnabled)
            assertEquals(ScheduledCapabilitySource.TASK_ONLY_ON, it.source)
        }
        rows.getValue(ScheduledCapabilityKind.GUI).let {
            assertNull(it.globalEnabled)
            assertFalse(it.effectiveEnabled)
            assertEquals(ScheduledCapabilitySource.TASK_ONLY_OFF, it.source)
        }
    }

    @Test
    fun matrixAllOnExceptGuiByDefault() {
        val rows = ScheduledTaskEffectiveCapabilities.resolve(
            task = ScheduledTaskCapabilities(),
            globalBrowserTools = true,
            globalTerminalTools = true,
            globalDeviceSensitiveReadTools = true,
            globalDeviceSensitiveActionTools = true,
        ).associateBy { it.kind }
        assertTrue(rows.getValue(ScheduledCapabilityKind.TERMINAL).effectiveEnabled)
        assertTrue(rows.getValue(ScheduledCapabilityKind.BROWSER).effectiveEnabled)
        assertTrue(rows.getValue(ScheduledCapabilityKind.DEVICE_READ).effectiveEnabled)
        // 默认任务 deviceActionTools=false、guiTools=false，仍为生效关。
        assertFalse(rows.getValue(ScheduledCapabilityKind.DEVICE_ACTION).effectiveEnabled)
        assertTrue(rows.getValue(ScheduledCapabilityKind.MCP).effectiveEnabled)
        assertFalse(rows.getValue(ScheduledCapabilityKind.GUI).effectiveEnabled)
    }
}
