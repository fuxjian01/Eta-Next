package io.github.mangi.eta.ui.components.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class SkillPickerPanelTest {
    @Test
    fun singleSkillInvokeText() {
        assertEquals("/ui-design ", skillInvokeText("ui-design"))
    }

    @Test
    fun pinnedSkillsSortFirstInPinOrder() {
        val items = listOf("a", "b", "c", "d")
        assertEquals(listOf("c", "a", "b", "d"), sortPinnedFirst(items, listOf("c", "a")) { it })
        assertEquals(items, sortPinnedFirst(items, emptyList()) { it })
        // 搜索/分类过滤后置顶仍优先
        assertEquals(listOf("d", "b"), sortPinnedFirst(listOf("b", "d"), listOf("d")) { it })
    }

    @Test
    fun pinnedToggleAndPersistenceEncodingRoundTrip() {
        // 右滑置顶写入 skill_picker/pinned 前的状态与编码：新置顶在最前，
        // 再次右滑取消，落盘字符串读回不丢、不重复。
        val pinned = togglePinnedSkillId(listOf("a"), "b")
        assertEquals(listOf("b", "a"), pinned)
        assertEquals("b,a", encodeSkillPickerIdList(pinned))
        assertEquals(pinned, decodeSkillPickerIdList(encodeSkillPickerIdList(pinned)))
        assertEquals(listOf("a"), togglePinnedSkillId(pinned, "b"))
        assertEquals(emptyList<String>(), decodeSkillPickerIdList(""))
        assertEquals(listOf("a", "b"), decodeSkillPickerIdList("a, b,a"))
    }

    @Test
    fun swipeDirectPinThresholdRubberBandAndSpring() {
        // 定版参数：右滑过 72dp 松手直接置顶/取消（不露按钮）、
        // 橡皮筋 0.45、回弹/重排弹簧 439 / 0.85。
        assertEquals(72f, SKILL_SWIPE_TRIGGER_THRESHOLD_DP, 0f)
        assertEquals(0.45f, SKILL_SWIPE_RUBBER_BAND_FACTOR, 0f)
        assertEquals(439f, SKILL_SWIPE_SPRING_STIFFNESS, 0f)
        assertEquals(0.85f, SKILL_SWIPE_SPRING_DAMPING_RATIO, 0f)

        val threshold = 72f
        // 阈值内 1:1 跟手，超过后超出部分只走 0.45 倍，左滑不动。
        assertEquals(0f, skillSwipeVisualOffsetPx(-20f, threshold), 0.001f)
        assertEquals(40f, skillSwipeVisualOffsetPx(40f, threshold), 0.001f)
        assertEquals(72f, skillSwipeVisualOffsetPx(72f, threshold), 0.001f)
        assertEquals(120.6f, skillSwipeVisualOffsetPx(180f, threshold), 0.001f)
        // 回弹中再次抓起时视觉位移能还原等效行程。
        assertEquals(180f, skillSwipeRawFromVisualPx(120.6f, threshold), 0.001f)
        assertEquals(40f, skillSwipeRawFromVisualPx(40f, threshold), 0.001f)
        assertEquals(0f, skillSwipeRawFromVisualPx(0f, threshold), 0.001f)

        // 松手触发：未过/刚到阈值回弹不触发，严格超过才置顶/取消。
        assertEquals(false, skillSwipeArmed(71f, threshold))
        assertEquals(false, skillSwipeArmed(72f, threshold))
        assertEquals(true, skillSwipeArmed(73f, threshold))
        assertEquals(false, skillSwipeArmed(-10f, threshold))
    }

    @Test
    fun multiSkillInvokeTextSeparatedByDunhao() {
        assertEquals(
            "/ui-design、/skill-creator、/next-doctor ",
            skillInvokeText(listOf("ui-design", "skill-creator", "next-doctor")),
        )
        assertEquals("", skillInvokeText(emptyList()))
    }
}
