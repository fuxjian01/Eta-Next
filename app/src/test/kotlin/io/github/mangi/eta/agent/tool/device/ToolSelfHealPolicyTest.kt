package io.github.mangi.eta.agent.tool.device

import io.github.mangi.eta.agent.device.GuiCoordinatePolicy
import io.github.mangi.eta.agent.device.ScrollAmount
import io.github.mangi.eta.agent.device.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSelfHealPolicyTest {

    // ---- 1. VIRTUAL_DISPLAY_REQUIRED 自动路由 ----

    @Test
    fun mutationRoutesToActiveVirtualDisplayWhenSessionRecordLost() {
        val routed = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = true,
            mutation = true,
            activeDisplayId = 0,
            virtualActive = true,
            virtualDisplayId = 7,
            materializingToMain = false,
        )
        assertEquals(7, routed.displayId)
        assertTrue(routed.selfHealed)
    }

    @Test
    fun staleVirtualRecordAdoptsCurrentVirtualDisplay() {
        val routed = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = true,
            mutation = false,
            activeDisplayId = 3,
            virtualActive = true,
            virtualDisplayId = 7,
            materializingToMain = false,
        )
        assertEquals(7, routed.displayId)
        assertTrue(routed.selfHealed)
    }

    @Test
    fun neverInventsVirtualDisplayAndNeverReroutesReadOnlyMainObservation() {
        // 虚拟屏不存在：保持主屏记录，交上层按死命令拦截，不发明目标。
        val noVirtual = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = true,
            mutation = true,
            activeDisplayId = 0,
            virtualActive = false,
            virtualDisplayId = 0,
            materializingToMain = false,
        )
        assertEquals(0, noVirtual.displayId)
        assertFalse(noVirtual.selfHealed)
        // 只读观察不因死命令改路由（仍可观察主屏 Next 自身）。
        val observe = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = true,
            mutation = false,
            activeDisplayId = 0,
            virtualActive = true,
            virtualDisplayId = 7,
            materializingToMain = false,
        )
        assertEquals(0, observe.displayId)
        assertFalse(observe.selfHealed)
        // 正在移交主屏时不接管。
        val materializing = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = true,
            mutation = true,
            activeDisplayId = 0,
            virtualActive = true,
            virtualDisplayId = 7,
            materializingToMain = true,
        )
        assertEquals(0, materializing.displayId)
        assertFalse(materializing.selfHealed)
        // 已记录当前虚拟屏：无自愈标记。
        val already = ToolSelfHealPolicy.routeMutationDisplay(
            forceVirtualDisplay = true,
            mutation = true,
            activeDisplayId = 7,
            virtualActive = true,
            virtualDisplayId = 7,
            materializingToMain = false,
        )
        assertEquals(7, already.displayId)
        assertFalse(already.selfHealed)
    }

    // ---- 2. STALE_CONTENT 重匹配 ----

    private fun node(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        bounds: GuiCoordinatePolicy.BoundsI =
            GuiCoordinatePolicy.BoundsI(100, 100, 300, 200),
        clickable: Boolean = true,
    ) = ToolSelfHealPolicy.NodeIdentity(
        index = index,
        text = text,
        desc = desc,
        viewId = viewId,
        bounds = bounds,
        clickable = clickable,
    )

    @Test
    fun staleCodesAreRecognized() {
        assertTrue(ToolSelfHealPolicy.isStaleContentCode("STALE_CONTENT"))
        assertTrue(ToolSelfHealPolicy.isStaleContentCode("STALE_NODE"))
        assertFalse(ToolSelfHealPolicy.isStaleContentCode("ACTION_OUTCOME_UNKNOWN"))
        assertFalse(ToolSelfHealPolicy.isStaleContentCode("NOT_SCROLLABLE"))
    }

    @Test
    fun rematchesByTextDescOrViewIdAfterContentChange() {
        val old = node(index = 2, text = "确认", viewId = "com.example:id/ok")
        val fresh = listOf(
            node(index = 0, text = "取消"),
            node(
                index = 5, text = "确认", viewId = "com.example:id/ok",
                bounds = GuiCoordinatePolicy.BoundsI(100, 400, 300, 500),
            ),
        )
        assertEquals(5, ToolSelfHealPolicy.rematchNode(old, fresh)?.index)
        // 无文本时按 viewId 唯一匹配。
        val iconOld = node(index = 1, desc = "", viewId = "com.example:id/search")
        val iconFresh = listOf(
            node(index = 3, viewId = "com.example:id/search"),
            node(index = 4, viewId = "com.example:id/more"),
        )
        assertEquals(3, ToolSelfHealPolicy.rematchNode(iconOld, iconFresh)?.index)
    }

    @Test
    fun rematchRefusesAmbiguousOrUnidentifiableTargets() {
        val old = node(index = 2, text = "删除")
        val ambiguous = listOf(
            node(
                index = 1, text = "删除",
                bounds = GuiCoordinatePolicy.BoundsI(0, 0, 200, 100),
            ),
            node(
                index = 9, text = "删除",
                bounds = GuiCoordinatePolicy.BoundsI(0, 1000, 200, 1100),
            ),
        )
        assertNull(ToolSelfHealPolicy.rematchNode(old, ambiguous))
        // 目标消失不盲点。
        assertNull(
            ToolSelfHealPolicy.rematchNode(old, listOf(node(index = 1, text = "取消"))),
        )
        // 无标签无 viewId 无法确认身份。
        assertNull(
            ToolSelfHealPolicy.rematchNode(node(index = 2), listOf(node(index = 2))),
        )
    }

    @Test
    fun rematchPrefersSmallerOfParentChildSameLabel() {
        val old = node(index = 2, text = "设置")
        val fresh = listOf(
            node(
                index = 1, text = "设置",
                bounds = GuiCoordinatePolicy.BoundsI(0, 0, 1080, 240),
            ),
            node(
                index = 2, text = "设置",
                bounds = GuiCoordinatePolicy.BoundsI(100, 60, 400, 180),
            ),
        )
        assertEquals(2, ToolSelfHealPolicy.rematchNode(old, fresh)?.index)
    }

    // ---- 3. 不可滚动坐标手势回退 ----

    @Test
    fun scrollFallbackSwipesWithinNodeBoundsOppositeContentDirection() {
        val gesture = ToolSelfHealPolicy.scrollFallbackGesture(
            nodeBounds = GuiCoordinatePolicy.BoundsI(100, 200, 500, 1000),
            screenWidth = 1080,
            screenHeight = 2400,
            direction = ScrollDirection.DOWN,
            amount = ScrollAmount.PAGE,
        )
        requireNotNull(gesture)
        assertEquals("node_bounds", gesture.regionSource)
        assertEquals(300, gesture.start.x)
        assertEquals(gesture.start.x, gesture.end.x)
        // down 显示下方内容：手指上滑。
        assertTrue(gesture.start.y > gesture.end.y)
        assertTrue(gesture.start.y in 200 until 1000)
        assertTrue(gesture.end.y in 200 until 1000)
    }

    @Test
    fun scrollFallbackUsesScreenCenterWhenNodeTooSmallOrMissing() {
        val small = ToolSelfHealPolicy.scrollFallbackGesture(
            nodeBounds = GuiCoordinatePolicy.BoundsI(100, 200, 500, 210),
            screenWidth = 1080,
            screenHeight = 2400,
            direction = ScrollDirection.DOWN,
            amount = ScrollAmount.PAGE,
        )
        requireNotNull(small)
        assertEquals("screen_center", small.regionSource)
        assertEquals(540, small.start.x)
        assertTrue(small.start.y > small.end.y)

        val horizontal = ToolSelfHealPolicy.scrollFallbackGesture(
            nodeBounds = null,
            screenWidth = 1080,
            screenHeight = 2400,
            direction = ScrollDirection.RIGHT,
            amount = ScrollAmount.SMALL,
        )
        requireNotNull(horizontal)
        assertEquals("screen_center", horizontal.regionSource)
        // right 显示右侧内容：手指左滑。
        assertTrue(horizontal.start.x > horizontal.end.x)

        assertNull(
            ToolSelfHealPolicy.scrollFallbackGesture(
                nodeBounds = null,
                screenWidth = 0,
                screenHeight = 0,
                direction = ScrollDirection.DOWN,
                amount = ScrollAmount.PAGE,
            ),
        )
    }

    // ---- 4. 通用失败分类、替代路径与重试上限 ----

    @Test
    fun classifyFailureCoversMainKindsWithRetryLimits() {
        val stale = ToolSelfHealPolicy.classifyFailure("tap_element", "STALE_CONTENT", "")
        assertEquals(ToolSelfHealPolicy.FailureKind.STALE_CONTENT, stale.kind)
        assertTrue(stale.retrySamePath)
        assertTrue(stale.alternativePath.contains("重新匹配"))

        val unknownOutcome =
            ToolSelfHealPolicy.classifyFailure("tap_element", "ACTION_OUTCOME_UNKNOWN", "")
        assertEquals(ToolSelfHealPolicy.FailureKind.OUTCOME_UNKNOWN, unknownOutcome.kind)
        assertFalse(unknownOutcome.retrySamePath)
        assertEquals(0, unknownOutcome.maxRetries)

        val blocked = ToolSelfHealPolicy.classifyFailure("terminal", "TOOL_DISABLED", "已关闭")
        assertEquals(ToolSelfHealPolicy.FailureKind.BLOCKED, blocked.kind)
        assertFalse(blocked.retrySamePath)
        assertTrue(blocked.alternativePath.contains("不要换工具绕过") ||
            blocked.checkFirst.contains("不要换工具绕过"))

        val invalid = ToolSelfHealPolicy.classifyFailure(
            "read_file", "INVALID_ARGUMENT", "path 参数格式不正确",
        )
        assertEquals(ToolSelfHealPolicy.FailureKind.INVALID_ARGUMENT, invalid.kind)
        assertTrue(invalid.alternativePath.contains("list_directory"))

        val notFound = ToolSelfHealPolicy.classifyFailure("read_file", "FILE_NOT_FOUND", "")
        assertEquals(ToolSelfHealPolicy.FailureKind.NOT_FOUND, notFound.kind)

        val timeout = ToolSelfHealPolicy.classifyFailure("terminal", "TIMEOUT", "命令超时")
        assertEquals(ToolSelfHealPolicy.FailureKind.TIMEOUT, timeout.kind)
        assertTrue(timeout.alternativePath.contains("stderr"))

        val transient = ToolSelfHealPolicy.classifyFailure("web_search", "HTTP_503", "503")
        assertEquals(ToolSelfHealPolicy.FailureKind.TRANSIENT, transient.kind)
        assertEquals(3, transient.maxRetries)

        val display = ToolSelfHealPolicy.classifyFailure("tap", "DISPLAY_UNAVAILABLE", "")
        assertEquals(ToolSelfHealPolicy.FailureKind.DISPLAY_LOST, display.kind)
        assertFalse(display.retrySamePath)
        assertTrue(display.alternativePath.contains("绝不改到主屏"))

        val unknown = ToolSelfHealPolicy.classifyFailure("custom_tool", "WEIRD", "boom")
        assertEquals(ToolSelfHealPolicy.FailureKind.UNKNOWN, unknown.kind)
        assertEquals(1, unknown.maxRetries)
        assertTrue(unknown.checkFirst.contains("日志"))
    }

    @Test
    fun classifyAppDirectManualFallbackNeverRetriesDirectOrMainScreen() {
        for (code in listOf("APP_DIRECT_PARTIAL", "APP_DIRECT_FALLBACK", "APP_DIRECT_FAILED")) {
            val advice = ToolSelfHealPolicy.classifyFailure("app_direct", code, "直达通道暂时不可用")
            assertFalse(code, advice.retrySamePath)
            assertEquals(code, 0, advice.maxRetries)
            assertTrue(code, advice.alternativePath.contains("不要重试 app_direct"))
            assertTrue(code, advice.alternativePath.contains("虚拟屏"))
            assertTrue(code, advice.alternativePath.contains("目标卡片"))
            assertTrue(code, advice.alternativePath.contains("绝不切主屏"))
        }
    }

    @Test
    fun retryLimitAndSignatureGateSamePathRetries() {
        val advice = ToolSelfHealPolicy.classifyFailure("terminal", "TIMEOUT", "")
        assertTrue(ToolSelfHealPolicy.shouldRetrySamePath(advice, attempt = 1))
        assertTrue(ToolSelfHealPolicy.shouldRetrySamePath(advice, attempt = 2))
        assertFalse(ToolSelfHealPolicy.shouldRetrySamePath(advice, attempt = 3))

        val blocked = ToolSelfHealPolicy.classifyFailure("terminal", "PERMISSION_DENIED", "")
        assertFalse(ToolSelfHealPolicy.shouldRetrySamePath(blocked, attempt = 1))

        assertEquals(
            ToolSelfHealPolicy.failureSignature("Terminal", advice, "timeout"),
            ToolSelfHealPolicy.failureSignature("terminal", advice, "TIMEOUT"),
        )
    }

    @Test
    fun skillSedimentHintOnlyAfterRepeatedFailures() {
        val advice = ToolSelfHealPolicy.classifyFailure("terminal", "TIMEOUT", "")
        assertNull(ToolSelfHealPolicy.skillSedimentHint("terminal", advice, totalCount = 2))
        val hint = ToolSelfHealPolicy.skillSedimentHint("terminal", advice, totalCount = 3)
        assertTrue(hint!!.contains("沉淀为技能"))
    }
}
