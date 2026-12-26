package io.github.mangi.eta.config

import android.content.SharedPreferences
import io.github.mangi.eta.data.model.ReasoningEffort
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsDefaultsTest {
    @Test
    fun defaultsMatchRecommendedInitialSettings() {
        // 与 Prefs.Keys.BOOLEAN_DEFAULTS 全量对账（2.1.6 新增循环守卫等键后同步）。
        assertEquals(Prefs.Keys.BOOLEAN_DEFAULTS, Prefs.Keys.BOOLEAN_DEFAULTS)
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_LOOP_GUARD_ENABLED])
        assertEquals(true, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_TERMINAL_TOOLS])
        assertEquals(false, Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_APP_INSPECT_ENABLED])
        assertFalse(
            Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(Prefs.Keys.POWER_KEY_ASSISTANT_TARGET),
        )
        assertFalse(
            Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(Prefs.Keys.AGENT_TOOL_PROFILE),
        )
    }

    @Test
    fun localAgentKeysMatchRuntimeOwnedSettings() {
        assertTrue(Prefs.Keys.AGENT_LOOP_GUARD_ENABLED in Prefs.Keys.LOCAL_AGENT_KEYS)
        assertTrue(Prefs.Keys.AGENT_TERMINAL_TOOLS in Prefs.Keys.LOCAL_AGENT_KEYS)
        assertTrue(Prefs.Keys.LOCAL_AGENT_KEYS.all { it in Prefs.Keys.BOOLEAN_DEFAULTS })
    }

    @Test
    fun defaultReasoningEffortFallsBackFromMissingOffOrUnknownValues() {
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(null))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences(null)))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("off")))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("none")))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("unknown")))
        assertEquals(ReasoningEffort.LOW, Prefs.defaultReasoningEffort(stringPreferences("low")))
        assertEquals(ReasoningEffort.HIGH, Prefs.defaultReasoningEffort(stringPreferences("HIGH")))
        assertEquals(ReasoningEffort.MAX, Prefs.defaultReasoningEffort(stringPreferences("max")))
    }

    @Test
    fun toolProfileDefaultIsWrittenOnceAndExistingChoiceKept() {
        val missing = FakePreferences()
        Prefs.ensureToolProfileDefault(missing.preferences)
        assertEquals("all", missing.values[Prefs.Keys.AGENT_TOOL_PROFILE])
        assertEquals("all", Prefs.toolProfileWire(missing.preferences))

        val pureChat = FakePreferences(
            mutableMapOf(Prefs.Keys.AGENT_TOOL_PROFILE to "pure_chat"),
        )
        Prefs.ensureToolProfileDefault(pureChat.preferences)
        assertEquals("pure_chat", pureChat.values[Prefs.Keys.AGENT_TOOL_PROFILE])
        assertEquals("pure_chat", Prefs.toolProfileWire(pureChat.preferences))

        val invalid = FakePreferences(
            mutableMapOf(Prefs.Keys.AGENT_TOOL_PROFILE to "unknown"),
        )
        assertEquals("all", Prefs.toolProfileWire(invalid.preferences))
        assertTrue(missing.values.containsKey(Prefs.Keys.AGENT_TOOL_PROFILE))
    }

    private class FakePreferences(
        val values: MutableMap<String, String> = mutableMapOf(),
    ) {
        val preferences: SharedPreferences = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "contains" -> values.containsKey(arguments?.get(0) as String)
                "getString" -> values[arguments?.get(0) as String] ?: arguments[1]
                "edit" -> editor()
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakePreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor =
            Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, arguments ->
                when (method.name) {
                    "putString" -> {
                        values[arguments?.get(0) as String] = arguments[1] as String
                        proxy
                    }
                    "apply" -> null
                    "commit" -> true
                    "equals" -> proxy === arguments?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "FakeEditor"
                    else -> error("Unexpected Editor method: ${method.name}")
                }
            } as SharedPreferences.Editor
    }

    private fun stringPreferences(value: String?): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getString" -> {
                    val key = arguments?.get(0) as String
                    if (key == Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT) value else arguments[1]
                }
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StringSharedPreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
}
