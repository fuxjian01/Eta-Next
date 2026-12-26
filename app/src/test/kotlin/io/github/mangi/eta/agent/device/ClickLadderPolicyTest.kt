package io.github.mangi.eta.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickLadderPolicyTest {

    private fun ranks(levels: List<ClickLadderPolicy.Level>) = levels.map { it.rank }

    @Test
    fun fullCapabilitiesPlanInFixedFiveLevelOrder() {
        val plan = ClickLadderPolicy.plan(
            ClickLadderPolicy.Capabilities(
                hasDeepLink = true,
                hasNodeTarget = true,
                nodeActionable = true,
                hasNodeBounds = true,
                rootAvailable = true,
                nodeTreeReadable = false,
                screenshotAvailable = true,
            ),
        )
        assertEquals(listOf(1, 2, 3, 4, 5), ranks(plan))
    }

    @Test
    fun planFiltersUnavailableLevelsButNeverReorders() {
        // 无深链、节点不可发动作但有 bounds、节点树可读（不需 root 补读）。
        assertEquals(
            listOf(3, 5),
            ranks(
                ClickLadderPolicy.plan(
                    ClickLadderPolicy.Capabilities(
                        hasNodeTarget = true,
                        nodeActionable = false,
                        hasNodeBounds = true,
                        rootAvailable = true,
                        nodeTreeReadable = true,
                    ),
                ),
            ),
        )
        // 节点全无、root 可用：深链 -> root 补读 -> 截图兜底。
        assertEquals(
            listOf(1, 4, 5),
            ranks(
                ClickLadderPolicy.plan(
                    ClickLadderPolicy.Capabilities(
                        hasDeepLink = true,
                        rootAvailable = true,
                        nodeTreeReadable = false,
                    ),
                ),
            ),
        )
        // 无 root 时不出现第4级；无截图时不出现第5级。
        assertEquals(
            listOf(2, 3),
            ranks(
                ClickLadderPolicy.plan(
                    ClickLadderPolicy.Capabilities(
                        hasNodeTarget = true,
                        nodeActionable = true,
                        hasNodeBounds = true,
                        rootAvailable = false,
                        nodeTreeReadable = false,
                        screenshotAvailable = false,
                    ),
                ),
            ),
        )
    }

    @Test
    fun nextLevelDegradesOneStepAtATime() {
        val caps = ClickLadderPolicy.Capabilities(
            hasDeepLink = true,
            hasNodeTarget = true,
            nodeActionable = true,
            hasNodeBounds = true,
            rootAvailable = true,
            nodeTreeReadable = false,
        )
        assertEquals(
            ClickLadderPolicy.Level.NODE_ACTION,
            ClickLadderPolicy.nextLevel(ClickLadderPolicy.Level.DEEP_LINK, caps),
        )
        assertEquals(
            ClickLadderPolicy.Level.COORDINATE_INJECTION,
            ClickLadderPolicy.nextLevel(ClickLadderPolicy.Level.NODE_ACTION, caps),
        )
        assertEquals(
            ClickLadderPolicy.Level.ROOT_SUPPLEMENT,
            ClickLadderPolicy.nextLevel(ClickLadderPolicy.Level.COORDINATE_INJECTION, caps),
        )
        assertEquals(
            ClickLadderPolicy.Level.SCREENSHOT_FALLBACK,
            ClickLadderPolicy.nextLevel(ClickLadderPolicy.Level.ROOT_SUPPLEMENT, caps),
        )
        assertNull(
            ClickLadderPolicy.nextLevel(ClickLadderPolicy.Level.SCREENSHOT_FALLBACK, caps),
        )
    }

    @Test
    fun onlyNotExecutedFailuresMayAutoDegrade() {
        listOf(
            "STALE_CONTENT", "STALE_NODE", "STALE_ACTION_TARGET", "IDENTITY_CHANGED",
            "GESTURE_NOT_DISPATCHED", "SERVICE_RECONNECTED", "SERVICE_TIMEOUT",
            "TEXT_NOT_FOUND", "INVALID_NODE_BOUNDS",
        ).forEach { assertTrue(it, ClickLadderPolicy.mayAutoDegrade(it)) }

        // 结果未知绝不重放；歧义/参数错误/死命令阻断不降级、不改走主屏。
        listOf(
            "ACTION_OUTCOME_UNKNOWN", "AMBIGUOUS_TEXT_MATCH", "INVALID_ARGUMENT",
            "VIRTUAL_DISPLAY_REQUIRED", "VIRTUAL_DISPLAY_CREATE_FAILED",
            "ACTION_FAILED", "ACCESSIBILITY_UNAVAILABLE", "",
        ).forEach { assertFalse(it, ClickLadderPolicy.mayAutoDegrade(it)) }
    }

    @Test
    fun oldBoundsRetryOnlyWhenActionNeverDispatched() {
        assertTrue(ClickLadderPolicy.mayRetryWithOldBounds("GESTURE_NOT_DISPATCHED"))
        assertTrue(ClickLadderPolicy.mayRetryWithOldBounds("SERVICE_RECONNECTED"))
        // 界面已变时旧 bounds 不可信，必须先重观察重匹配。
        assertFalse(ClickLadderPolicy.mayRetryWithOldBounds("STALE_CONTENT"))
        assertFalse(ClickLadderPolicy.mayRetryWithOldBounds("TEXT_NOT_FOUND"))
        assertFalse(ClickLadderPolicy.mayRetryWithOldBounds("ACTION_OUTCOME_UNKNOWN"))
    }

    @Test
    fun keepAliveOnlyForVirtualForegroundAppWithRoot() {
        assertTrue(
            ClickLadderPolicy.shouldKeepAlive(
                virtualDisplay = true,
                rootAvailable = true,
                packageName = "com.example.app",
                ownPackage = "io.github.mangi.eta",
            ),
        )
        assertFalse(
            ClickLadderPolicy.shouldKeepAlive(false, true, "com.example.app", "io.github.mangi.eta"),
        )
        assertFalse(
            ClickLadderPolicy.shouldKeepAlive(true, false, "com.example.app", "io.github.mangi.eta"),
        )
        assertFalse(
            ClickLadderPolicy.shouldKeepAlive(true, true, "io.github.mangi.eta", "io.github.mangi.eta"),
        )
        assertFalse(
            ClickLadderPolicy.shouldKeepAlive(true, true, "com.android.systemui", "io.github.mangi.eta"),
        )
        assertFalse(
            ClickLadderPolicy.shouldKeepAlive(true, true, "bad;rm -rf", "io.github.mangi.eta"),
        )
    }

    @Test
    fun keepAliveCommandsAreQuotedAndRejectInvalidInput() {
        val commands = ClickLadderPolicy.keepAliveCommands("com.example.app", userId = 0)
        assertEquals(4, commands.size)
        assertTrue(commands.all { "'com.example.app'" in it })
        assertTrue(commands.any { "deviceidle whitelist" in it })
        assertTrue(commands.any { "RUN_ANY_IN_BACKGROUND allow" in it })
        assertTrue(ClickLadderPolicy.keepAliveCommands("bad;id", 0).isEmpty())
        assertTrue(ClickLadderPolicy.keepAliveCommands("com.example.app", -1).isEmpty())
    }
}
