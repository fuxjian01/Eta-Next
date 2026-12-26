package io.github.mangi.eta.agent.device

import io.github.mangi.eta.agent.device.GuiCoordinatePolicy.BoundsI
import io.github.mangi.eta.agent.device.GuiCoordinatePolicy.NodeCandidate
import io.github.mangi.eta.agent.device.GuiCoordinatePolicy.PointI
import io.github.mangi.eta.agent.device.GuiCoordinatePolicy.TextMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuiCoordinatePolicyTest {

    // ---------- 坐标换算 ----------

    @Test
    fun normalizedEndpointsAndRounding() {
        assertEquals(PointI(0, 0), GuiCoordinatePolicy.normalizedToScreen(0, 0, 1440, 3200))
        assertEquals(PointI(1439, 3199), GuiCoordinatePolicy.normalizedToScreen(999, 999, 1440, 3200))
        // 500/999*1439 = 720.2 -> 720；四舍五入而非截断
        assertEquals(PointI(720, 1601), GuiCoordinatePolicy.normalizedToScreen(500, 500, 1440, 3200))
        // 1/999*1439 = 1.44 -> 1；2/999*1439 = 2.88 -> 3（截断会给 2，系统性偏左上）
        assertEquals(3, GuiCoordinatePolicy.normalizedToScreen(2, 0, 1440, 3200).x)
    }

    @Test
    fun screenToNormalizedRoundTrips() {
        val normalized = GuiCoordinatePolicy.screenToNormalized(720, 1600, 1440, 3200)
        val back = GuiCoordinatePolicy.normalizedToScreen(normalized.x, normalized.y, 1440, 3200)
        assertTrue(kotlin.math.abs(back.x - 720) <= 1)
        assertTrue(kotlin.math.abs(back.y - 1600) <= 2)
        assertEquals(PointI(999, 999), GuiCoordinatePolicy.screenToNormalized(1439, 3199, 1440, 3200))
    }

    @Test
    fun screenshotMappingAlignsPixelCenters() {
        // 截图为整屏一半尺寸：截图 (0,0) 中心对应屏幕约 (0.5,0.5) -> 1 或 0 附近，不系统性偏移
        val origin = GuiCoordinatePolicy.screenshotToScreen(0, 0, 720, 1600, 1440, 3200)
        assertEquals(PointI(1, 1), origin)
        val last = GuiCoordinatePolicy.screenshotToScreen(719, 1599, 720, 1600, 1440, 3200)
        assertEquals(PointI(1439, 3199), last)
        // 原尺寸截图恒等映射
        assertEquals(
            PointI(300, 700),
            GuiCoordinatePolicy.screenshotToScreen(300, 700, 1440, 3200, 1440, 3200),
        )
    }

    @Test
    fun zoomRegionConversionAndValidation() {
        val region = GuiCoordinatePolicy.zoomRegionToScreen(0, 750, 999, 999, 1440, 3200)
        assertEquals(BoundsI(0, 2402, 1440, 3200), region)
        // 放大图中心 -> 区域中心
        val center = GuiCoordinatePolicy.zoomToScreen(500, 500, region!!)
        assertEquals(PointI(720, 2801), center)
        // 太小/越界区域不合法
        assertNull(GuiCoordinatePolicy.zoomRegionToScreen(0, 0, 10, 10, 1440, 3200))
        assertNull(GuiCoordinatePolicy.zoomRegionToScreen(-1, 0, 999, 999, 1440, 3200))
        assertNull(GuiCoordinatePolicy.zoomRegionToScreen(0, 0, 1000, 999, 1440, 3200))
        // 反序角点自动纠正
        assertEquals(
            region,
            GuiCoordinatePolicy.zoomRegionToScreen(999, 999, 0, 750, 1440, 3200),
        )
    }

    @Test
    fun clippedCenterForPartiallyOffscreenNode() {
        // 列表底部半露出的行：bounds 下半在屏外，可见中心应在屏内
        val bounds = BoundsI(0, 3100, 1440, 3300)
        val visible = bounds.clippedTo(1440, 3200)!!
        assertEquals(PointI(720, 3150), visible.center)
        assertTrue(bounds.exceedsScreen(1440, 3200))
        assertNull(BoundsI(0, 3200, 1440, 3400).clippedTo(1440, 3200))
    }

    // ---------- 文本匹配 ----------

    private fun candidate(
        index: Int,
        text: String = "",
        desc: String = "",
        bounds: BoundsI = BoundsI(0, index * 200, 400, index * 200 + 120),
        clickable: Boolean = false,
        longClickable: Boolean = false,
        editable: Boolean = false,
        enabled: Boolean = true,
        hint: String = "",
    ) = NodeCandidate(
        index = index,
        text = text,
        desc = desc,
        hint = hint,
        bounds = bounds,
        clickable = clickable,
        longClickable = longClickable,
        editable = editable,
        enabled = enabled,
    )

    @Test
    fun textMatchPrefersExactClickableOverContains() {
        val nodes = listOf(
            candidate(0, text = "确定要删除吗？"),
            candidate(1, text = "确定", clickable = true),
            candidate(2, text = "取消", clickable = true),
        )
        val match = GuiCoordinatePolicy.matchByText(nodes, "确定") as TextMatch.Found
        assertEquals(1, match.candidate.index)
        assertEquals("exact", match.matchKind)
    }

    @Test
    fun textMatchUsesDescAndHintAndIgnoresCaseAndSpaces() {
        val nodes = listOf(
            candidate(0, desc = "Search Button", clickable = true),
            candidate(1, hint = "搜索联系人", editable = true),
        )
        val byDesc = GuiCoordinatePolicy.matchByText(nodes, "search  button") as TextMatch.Found
        assertEquals(0, byDesc.candidate.index)
        val byHint = GuiCoordinatePolicy.matchByText(nodes, "搜索") as TextMatch.Found
        assertEquals(1, byHint.candidate.index)
    }

    @Test
    fun textMatchAmbiguousSameLabelFarApart() {
        val nodes = listOf(
            candidate(0, text = "删除", clickable = true, bounds = BoundsI(0, 0, 300, 120)),
            candidate(1, text = "删除", clickable = true, bounds = BoundsI(0, 2000, 300, 2120)),
        )
        val match = GuiCoordinatePolicy.matchByText(nodes, "删除")
        assertTrue(match is TextMatch.Ambiguous)
        assertEquals(2, (match as TextMatch.Ambiguous).candidates.size)
    }

    @Test
    fun textMatchParentContainerVsChildTextPicksClickable() {
        val nodes = listOf(
            candidate(0, text = "设置", clickable = true, bounds = BoundsI(0, 0, 1440, 200)),
            candidate(1, text = "设置", bounds = BoundsI(100, 50, 400, 150)),
        )
        val match = GuiCoordinatePolicy.matchByText(nodes, "设置") as TextMatch.Found
        assertEquals(0, match.candidate.index)
    }

    @Test
    fun textMatchSkipsDisabledAndReportsNotFound() {
        val nodes = listOf(candidate(0, text = "提交", clickable = true, enabled = false))
        assertEquals(TextMatch.NotFound, GuiCoordinatePolicy.matchByText(nodes, "提交"))
        assertEquals(TextMatch.NotFound, GuiCoordinatePolicy.matchByText(nodes, "不存在"))
        assertEquals(TextMatch.NotFound, GuiCoordinatePolicy.matchByText(nodes, "  "))
    }

    // ---------- 坐标吸附 ----------

    @Test
    fun snapToSmallButtonCenter() {
        val button = candidate(
            3, text = "发送", clickable = true, bounds = BoundsI(1100, 2900, 1400, 3050),
        )
        val snap = GuiCoordinatePolicy.snapTarget(
            PointI(1120, 2920), listOf(button), 1440, 3200,
        )
        assertEquals(PointI(1250, 2975), snap!!.point)
        assertEquals(3, snap.candidate.index)
    }

    @Test
    fun snapPrefersSmallestContainingNode() {
        val card = candidate(0, clickable = true, bounds = BoundsI(0, 1000, 1440, 1400))
        val innerButton = candidate(
            1, text = "关注", clickable = true, bounds = BoundsI(1100, 1100, 1380, 1250),
        )
        val snap = GuiCoordinatePolicy.snapTarget(
            PointI(1200, 1180), listOf(card, innerButton), 1440, 3200,
        )
        assertEquals(1, snap!!.candidate.index)
    }

    @Test
    fun snapSkipsLargeContainerEditableAndNonClickable() {
        val map = candidate(0, clickable = true, bounds = BoundsI(0, 0, 1440, 2400))
        assertNull(GuiCoordinatePolicy.snapTarget(PointI(700, 1200), listOf(map), 1440, 3200))
        val input = candidate(
            1, editable = true, clickable = true, bounds = BoundsI(100, 100, 1300, 260),
        )
        assertNull(GuiCoordinatePolicy.snapTarget(PointI(200, 180), listOf(input), 1440, 3200))
        val label = candidate(2, text = "标题", bounds = BoundsI(100, 100, 600, 200))
        assertNull(GuiCoordinatePolicy.snapTarget(PointI(200, 150), listOf(label), 1440, 3200))
    }

    @Test
    fun snapAllowsFullWidthListRow() {
        val row = candidate(0, text = "聊天记录", clickable = true, bounds = BoundsI(0, 800, 1440, 980))
        val snap = GuiCoordinatePolicy.snapTarget(PointI(150, 900), listOf(row), 1440, 3200)
        assertEquals(PointI(720, 890), snap!!.point)
    }

    @Test
    fun snapLongPressRequiresLongClickable() {
        val node = candidate(0, clickable = true, bounds = BoundsI(100, 100, 500, 300))
        assertNull(
            GuiCoordinatePolicy.snapTarget(PointI(300, 200), listOf(node), 1440, 3200, longPress = true),
        )
        val longNode = node.copy(longClickable = true)
        assertEquals(
            PointI(300, 200),
            GuiCoordinatePolicy.snapTarget(
                PointI(150, 150), listOf(longNode), 1440, 3200, longPress = true,
            )!!.point,
        )
    }

    // ---------- 节点优选 ----------

    @Test
    fun selectionKeepsActionableNodesWhenTruncating() {
        val nodes = buildList {
            repeat(50) { add(candidate(it, text = "正文$it")) }
            add(candidate(50, text = "底部按钮", clickable = true))
            add(candidate(51, hint = "输入框", editable = true))
        }
        val selected = GuiCoordinatePolicy.selectCandidatePositions(nodes, limit = 10)
        assertEquals(10, selected.size)
        assertTrue(50 in selected)
        assertTrue(51 in selected)
        // 保持原始顺序
        assertEquals(selected.sorted(), selected)
    }

    @Test
    fun selectionNoTruncationReturnsAll() {
        val nodes = listOf(candidate(0, text = "a"), candidate(1, text = "b"))
        assertEquals(listOf(0, 1), GuiCoordinatePolicy.selectCandidatePositions(nodes, limit = 60))
    }
}
