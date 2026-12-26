package io.github.mangi.eta.agent.virtualdisplay

import android.content.SharedPreferences
import io.github.mangi.eta.config.Prefs
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class VirtualDisplayRetentionPolicyTest {

    @Test
    fun remainingCountsFromSessionEnd() {
        val endedAt = 1_000_000L
        assertEquals(
            5 * 60_000L,
            VirtualDisplayRetentionPolicy.remainingMs(endedAt, endedAt, keepMinutes = 5),
        )
        assertEquals(
            4 * 60_000L,
            VirtualDisplayRetentionPolicy.remainingMs(endedAt, endedAt + 60_000L, keepMinutes = 5),
        )
        // 改小到已超时 / 设定 0：立即关闭。
        assertEquals(
            0L,
            VirtualDisplayRetentionPolicy.remainingMs(endedAt, endedAt + 6 * 60_000L, keepMinutes = 5),
        )
        assertEquals(
            0L,
            VirtualDisplayRetentionPolicy.remainingMs(endedAt, endedAt, keepMinutes = 0),
        )
        assertEquals(
            8 * 60 * 60_000L,
            VirtualDisplayRetentionPolicy.remainingMs(endedAt, endedAt, keepMinutes = 480),
        )
    }

    @Test
    fun keepMinutesSnapsToDropdownOptions() {
        assertEquals(0, Prefs.virtualDisplayKeepMinutes(null))
        assertEquals(0, Prefs.virtualDisplayKeepMinutes(intPreferences(0)))
        assertEquals(
            Prefs.Keys.VIRTUAL_DISPLAY_KEEP_PERMANENT,
            Prefs.virtualDisplayKeepMinutes(intPreferences(-1)),
        )
        assertEquals(5, Prefs.virtualDisplayKeepMinutes(intPreferences(5)))
        assertEquals(15, Prefs.virtualDisplayKeepMinutes(intPreferences(12)))
        assertEquals(60, Prefs.virtualDisplayKeepMinutes(intPreferences(50)))
        assertEquals(480, Prefs.virtualDisplayKeepMinutes(intPreferences(10_000)))
        assertEquals(0, Prefs.virtualDisplayKeepMinutes(intPreferences(-7)))
    }

    private fun intPreferences(value: Int): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getInt" -> {
                    val key = arguments?.get(0) as String
                    if (key == Prefs.Keys.AGENT_VIRTUAL_DISPLAY_KEEP_MINUTES) value else arguments[1]
                }
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "IntSharedPreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
}
