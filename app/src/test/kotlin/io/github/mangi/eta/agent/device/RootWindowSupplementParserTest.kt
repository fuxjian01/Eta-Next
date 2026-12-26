package io.github.mangi.eta.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootWindowSupplementParserTest {

    private val dump = """
        WINDOW MANAGER WINDOWS (dumpsys window windows)
        Window #1 Window{aaa111 u0 com.example.main/com.example.main.HomeActivity}:
          mDisplayId=0
          mAttrs={(0,0)(fillxfill) sim={adjust=pan} ty=BASE_APPLICATION fmt=TRANSLUCENT}
          Frames: parent=[0,0][1080,2400] display=[0,0][1080,2400] frame=[0,0][1080,2400]
        Window #0 Window{bbb222 u0 com.example.virtual/com.example.virtual.DetailActivity}:
          mDisplayId=7
          mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION}
          Frames: parent=[0,0][1080,2400] display=[0,0][1080,2400] frame=[0,120][1080,2280]
        mCurrentFocus=Window{bbb222 u0 com.example.virtual/com.example.virtual.DetailActivity}
    """.trimIndent()

    @Test
    fun virtualDisplayOnlyReturnsItsOwnWindows() {
        val supplement = RootWindowSupplementParser.parse(dump, displayId = 7)
        assertEquals("com.example.virtual", supplement.focusedPackage)
        assertEquals(1, supplement.windows.size)
        val window = supplement.windows.single()
        assertEquals("com.example.virtual", window.packageName)
        assertEquals(7, window.displayId)
        assertEquals("[0,120][1080,2280]", window.bounds)
    }

    @Test
    fun unknownVirtualDisplayReturnsNoMainWindows() {
        // 绝不把主屏窗口冒充虚拟屏内容。
        val supplement = RootWindowSupplementParser.parse(dump, displayId = 9)
        assertTrue(supplement.windows.isEmpty())
    }

    @Test
    fun mainDisplayReturnsMainWindowsAndToleratesGarbage() {
        val supplement = RootWindowSupplementParser.parse(dump, displayId = 0)
        assertEquals(listOf("com.example.main"), supplement.windows.map { it.packageName })

        val empty = RootWindowSupplementParser.parse("not a dump", displayId = 7)
        assertTrue(empty.windows.isEmpty())
        assertEquals("", empty.focusedPackage)
    }
}
