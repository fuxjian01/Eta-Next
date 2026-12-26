package io.github.mangi.eta.agent.device

/**
 * 点击组合第 4 级：节点读不到时 root 补读窗口层级。
 *
 * 解析 `dumpsys window windows`，只提取窗口标题/包名/displayId/bounds，
 * 不伪造节点树。虚拟屏（displayId>0）时只返回该 display 的窗口，
 * 绝不把主屏窗口冒充虚拟屏内容；解析不到 display 归属时宁可返回空。
 * 纯逻辑，可单测；dumpsys 输出格式随 Android/ROM 版本变化，解析保持宽容。
 */
internal object RootWindowSupplementParser {

    data class WindowInfo(
        val title: String,
        val packageName: String,
        val displayId: Int?,
        /** "[l,t][r,b]" 原样保留；解析不到为空串。 */
        val bounds: String,
    )

    data class Supplement(
        val focusedPackage: String,
        val windows: List<WindowInfo>,
    )

    fun parse(output: String, displayId: Int, maxWindows: Int = 12): Supplement {
        val focused = FocusedWindowParser.parse(output)?.packageName.orEmpty()
        val windows = mutableListOf<WindowInfo>()
        var title: String? = null
        var windowDisplayId: Int? = null
        var bounds = ""

        fun flush() {
            val currentTitle = title ?: return
            windows += WindowInfo(
                title = currentTitle,
                packageName = currentTitle.substringBefore('/').takeIf {
                    '/' in currentTitle && PACKAGE_NAME.matches(it)
                }.orEmpty(),
                displayId = windowDisplayId,
                bounds = bounds,
            )
            title = null
            windowDisplayId = null
            bounds = ""
        }

        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            val header = WINDOW_HEADER.find(line)
            if (header != null) {
                flush()
                title = header.groupValues[1].trim()
                continue
            }
            if (title == null) continue
            if (windowDisplayId == null) {
                DISPLAY_ID.find(line)?.let {
                    windowDisplayId = it.groupValues[1].toIntOrNull()
                }
            }
            if (bounds.isEmpty()) {
                FRAME.find(line)?.let { bounds = it.groupValues[1] }
            }
        }
        flush()

        val scoped = if (displayId > 0) {
            windows.filter { it.displayId == displayId }
        } else {
            windows.filter { it.displayId == null || it.displayId == 0 }
                .ifEmpty { windows }
        }
        return Supplement(
            focusedPackage = focused,
            windows = scoped.take(maxWindows.coerceAtLeast(1)),
        )
    }

    // Window #3 Window{1a2b3c u0 com.example/com.example.MainActivity}:
    private val WINDOW_HEADER = Regex("""Window #\d+ Window\{[0-9a-fA-F]+ u\d+ ([^}]+)\}:""")
    private val DISPLAY_ID = Regex("""mDisplayId=(\d+)""")
    private val FRAME = Regex("""(?:mFrame|frame)=(\[-?\d+,-?\d+\]\[-?\d+,-?\d+\])""")
    private val PACKAGE_NAME = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
}
