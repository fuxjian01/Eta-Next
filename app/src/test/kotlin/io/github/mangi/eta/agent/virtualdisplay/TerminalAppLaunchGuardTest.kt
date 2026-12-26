package io.github.mangi.eta.agent.virtualdisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalAppLaunchGuardTest {

    @Test
    fun blocksDirectAndCompoundAppLaunchCommands() {
        listOf(
            "am start -n com.example/.MainActivity",
            "am start --display 7 -n com.example/.MainActivity",
            "am start-activity -a android.intent.action.VIEW -d https://example.com",
            "cmd activity start -n com.example/.MainActivity",
            "monkey -p com.example -c android.intent.category.LAUNCHER 1",
            "cd /tmp && am start -n com.example/.MainActivity",
            "echo ready; monkey -p com.example 1",
            "su -c 'am start -n com.example/.MainActivity'",
            "sh -c \"cmd activity start -n com.example/.MainActivity\"",
            "/system/bin/am start -n com.example/.MainActivity",
            "FOO=1 am start -n com.example/.MainActivity",
            "echo \$(am start -n com.example/.MainActivity)",
        ).forEach { command ->
            assertEquals(command, true, TerminalAppLaunchGuard.inspect(command) != null)
        }
    }

    @Test
    fun blocksMainDisplayInputAndSystemPanel() {
        listOf(
            "input tap 500 500",
            "input -d 0 tap 500 500",
            "input keyevent 3",
            "input swipe 100 100 100 500",
            "cmd input tap 500 500",
            "cmd statusbar expand-notifications",
            "cmd statusbar expand-settings",
        ).forEach { command ->
            assertEquals(command, true, TerminalAppLaunchGuard.inspect(command) != null)
        }
        // 指定非零 display 的 input 作用于虚拟屏，放行。
        assertNull(TerminalAppLaunchGuard.inspect("input -d 7 tap 500 500"))
        assertNull(TerminalAppLaunchGuard.inspect("input -d 7 keyevent 4"))
    }

    @Test
    fun allowsNonLaunchCommandsAndQuotedMentions() {
        listOf(
            "am force-stop com.example",
            "am broadcast -a com.example.ACTION",
            "cmd activity top",
            "pm list packages",
            "dumpsys activity activities",
            "echo 'am start -n com.example/.MainActivity'",
            "grep -r \"monkey\" /workspace",
            "ls -la && cat README.md",
            "input",
        ).forEach { command ->
            assertNull(command, TerminalAppLaunchGuard.inspect(command))
        }
    }

    @Test
    fun rewritesSimpleInputToActiveVirtualDisplayOnly() {
        assertEquals(
            "input -d 7 swipe 100 900 100 300 300",
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay(
                "input swipe 100 900 100 300 300", 7,
            ),
        )
        assertEquals(
            "input -d 7 tap 500 500",
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay("input -d 0 tap 500 500", 7),
        )
        assertEquals(
            "cmd input -d 7 keyevent 4",
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay("cmd input keyevent 4", 7),
        )
        // 无虚拟屏、打开应用、复合命令、自由文本一律不改写（仍拦截）。
        assertNull(TerminalAppLaunchGuard.rewriteInputToVirtualDisplay("input tap 1 1", 0))
        assertNull(
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay(
                "am start -n com.example/.MainActivity", 7,
            ),
        )
        assertNull(
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay(
                "input tap 1 1; input tap 2 2", 7,
            ),
        )
        assertNull(
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay("input text hello", 7),
        )
        assertNull(
            TerminalAppLaunchGuard.rewriteInputToVirtualDisplay(
                "su -c 'input tap 1 1'", 7,
            ),
        )
    }
}
