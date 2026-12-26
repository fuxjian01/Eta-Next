package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 玩偶动画必须严格跟随真实工作状态：7 种状态逐个断言，不许乱切。 */
class DollOverlayStateTest {

    private val user = UserMessageUi(id = "u1", content = "干活")

    private fun tool(name: String, status: ToolActivityStatusUi) = ToolActivityMessageUi(
        id = "t-$name-$status",
        toolName = name,
        status = status,
        argumentsSummary = "",
    )

    @Test
    fun `idle when not streaming`() {
        assertEquals(DollState.Idle, deriveDollLiveState(listOf(user), isStreaming = false))
    }

    @Test
    fun `breathing while waiting for first output`() {
        assertEquals(DollState.Breathing, deriveDollLiveState(listOf(user), isStreaming = true))
    }

    @Test
    fun `thinking while reasoning streams`() {
        val messages = listOf(
            user,
            ThinkingMessageUi(id = "th1", content = "想想", isStreaming = true),
        )
        assertEquals(DollState.Thinking, deriveDollLiveState(messages, isStreaming = true))
    }

    @Test
    fun `working while tool runs or text streams`() {
        val toolRun = listOf(user, tool("terminal", ToolActivityStatusUi.Running))
        assertEquals(DollState.Working, deriveDollLiveState(toolRun, isStreaming = true))
        val textOut = listOf(
            user,
            AgentMessageUi(id = "a1", content = "正在写", isStreaming = true),
        )
        assertEquals(DollState.Working, deriveDollLiveState(textOut, isStreaming = true))
    }

    @Test
    fun `magic while generation tool runs`() {
        for (name in listOf("generate_image", "generate_video", "show_widget")) {
            val messages = listOf(user, tool(name, ToolActivityStatusUi.Running))
            assertEquals(name, DollState.Magic, deriveDollLiveState(messages, isStreaming = true))
        }
    }

    @Test
    fun `old turn does not leak into current state`() {
        val messages = listOf(
            UserMessageUi(id = "u0", content = "上一轮"),
            tool("generate_image", ToolActivityStatusUi.Running),
            user,
        )
        assertEquals(DollState.Breathing, deriveDollLiveState(messages, isStreaming = true))
    }

    @Test
    fun `doll scale aligned to idle proportion`() {
        // 2.1.1：各状态按静止段比例等大；2.1.8 圆圈不变、玩偶放大填充，
        // 全部系数同乘 1.06（相对关系不变），横向再乘填充系数 1.11。
        // 实测本体高已占圆直径约 90%，再大等比放大将裁帽尖/脚，见
        // DollOverlay 注释，不许随手改回粗测值。
        assertEquals(1.06f, DollState.Idle.scale, 0.001f)
        assertEquals(1.38f, DollState.Breathing.scale, 0.001f)
        assertEquals(1.40f, DollState.Thinking.scale, 0.001f)
        assertEquals(1.21f, DollState.Working.scale, 0.001f)
        assertEquals(1.21f, DollState.Magic.scale, 0.001f)
        assertEquals(1.08f, DollState.Frustrated.scale, 0.001f)
        assertEquals(1.27f, DollState.Success.scale, 0.001f)
        assertEquals(1.11f, DOLL_HORIZONTAL_FILL_SCALE, 0.001f)
    }

    @Test
    fun `breathing does not return after thinking or working`() {
        // 步间空档：思考结束/工具结束但本轮还没完，保持上一状态不回呼吸。
        val thinkingDone = listOf(user, ThinkingMessageUi(id = "th1", content = "想完", isStreaming = false))
        assertEquals(
            DollState.Thinking,
            deriveDollLiveState(thinkingDone, isStreaming = true, previous = DollState.Thinking),
        )
        val toolDone = listOf(user, tool("terminal", ToolActivityStatusUi.Success))
        assertEquals(
            DollState.Working,
            deriveDollLiveState(toolDone, isStreaming = true, previous = DollState.Working),
        )
        // 旧思考残留不干扰当前工具阶段：以最后相关消息为准。
        val mixed = listOf(
            user,
            ThinkingMessageUi(id = "th1", content = "想", isStreaming = true),
            tool("terminal", ToolActivityStatusUi.Running),
        )
        assertEquals(DollState.Working, deriveDollLiveState(mixed, isStreaming = true))
    }

    @Test
    fun `min dwell prevents fast rotation on alternating signals`() {
        // 信号在思考/工作/呼吸间交替翻转：5 秒内不许切，播满一轮才切最新目标。
        var current = DollState.Thinking
        var since = 0L
        val flips = listOf(
            1_000L to DollState.Working,
            2_000L to DollState.Breathing,
            3_500L to DollState.Working,
            4_900L to DollState.Thinking,
        )
        for ((now, target) in flips) {
            val remaining = dollMinDwellRemainingMs(current, target, now - since)
            assertTrue("t=$now target=$target remaining=$remaining", remaining > 0 || target == current)
            if (remaining == 0L && target != current) {
                current = target; since = now
            }
        }
        assertEquals(DollState.Thinking, current)
        // 播满 5 秒后允许切到最新目标；终态与回待机立即切。
        assertEquals(0L, dollMinDwellRemainingMs(DollState.Thinking, DollState.Working, 5_000L))
        assertEquals(0L, dollMinDwellRemainingMs(DollState.Working, DollState.Success, 100L))
        assertEquals(0L, dollMinDwellRemainingMs(DollState.Working, DollState.Idle, 100L))
        assertEquals(0L, dollMinDwellRemainingMs(DollState.Idle, DollState.Breathing, 0L))
    }

    @Test
    fun `idle rotation pool is scratch sleepy look stretch magnifier at 0p8 speed`() {
        // 2.1.8 定版待机静止轮换五段、静止眨眼穿插；2.1.9 倍速 0.5 改 0.8，播一次；
        // 打哈欠/竹蜻蜓从轮换移除、不播。
        assertEquals(
            listOf(
                DollState.Scratch,
                DollState.Sleepy,
                DollState.LookAround,
                DollState.Stretch,
                DollState.Magnifier,
            ),
            DollIdleVariants,
        )
        assertEquals(0.8f, DOLL_IDLE_VARIANT_SPEED, 0.001f)
        // 眨眼穿插段封顶在 9.3 秒挠头段之前，不会自行播出挠头。
        assertTrue(DOLL_BLINK_SEGMENT_MAX_MS < DOLL_SCRATCH_SEEK_MS)
        // 挠头与静止眨眼共用待机素材，靠 seek 区分。
        assertEquals(DollState.Idle.assetPath, DollState.Scratch.assetPath)
        // 0.8 倍速预期时长（兜底超时基数）：挠头段 2.7 秒→约 3.38 秒等。
        assertEquals(3_375L, dollIdleVariantPlayMs(DollState.Scratch))
        assertEquals(3_125L, dollIdleVariantPlayMs(DollState.Stretch))
        assertEquals(3_750L, dollIdleVariantPlayMs(DollState.Sleepy))
    }

    @Test
    fun `tap rotation pool and fifteen played animations`() {
        // 单击互动六段：转圈/蹦跳比心/鞠躬/掏口袋/撒花/魔法。
        assertEquals(
            listOf(
                DollState.Spin,
                DollState.Heart,
                DollState.Bow,
                DollState.Pocket,
                DollState.Success,
                DollState.Magic,
            ),
            DollTapReactions,
        )
        // 共播 15 个动画（16 个状态中挠头与眨眼共用一个素材）；
        // 打哈欠/竹蜻蜓素材不在任何状态里、不会被播。
        val playedAssets = DollState.entries.map { it.assetPath }.toSet()
        assertEquals(15, playedAssets.size)
        assertTrue(playedAssets.none { "yawn" in it || "copter" in it })
        // 工作状态素材不变。
        assertEquals("doll/doll_breathing.mp4", DollState.Breathing.assetPath)
        assertEquals("doll/doll_thinking.mp4", DollState.Thinking.assetPath)
        assertEquals("doll/doll_working.mp4", DollState.Working.assetPath)
        assertEquals("doll/doll_frustrated.mp4", DollState.Frustrated.assetPath)
    }

    @Test
    fun `rotation picks never repeat previous`() {
        val random = Random(42)
        for (pool in listOf(DollIdleVariants, DollTapReactions)) {
            var last: DollState? = null
            repeat(200) {
                val pick = pickDollVariant(pool, last, random)
                assertTrue(pick in pool)
                assertTrue("pick=$pick last=$last", pick != last)
                last = pick
            }
        }
    }

    @Test
    fun `continuous taps are never debounced and third tap combos`() {
        // 2.1.9：取消 220ms 防抖，间隔 50ms 的快速连点逐次计数，
        // 第 3 次凑满连点撒花并清空，之后重新计数。
        var times = emptyList<Long>()
        var combo = false
        for (now in listOf(0L, 50L, 100L)) {
            val (next, hit) = registerDollTap(times, now)
            times = next
            combo = hit
        }
        assertTrue(combo)
        assertEquals(emptyList<Long>(), times)
        // 凑满后下一击是新一轮第 1 次，不误触发。
        val (after, afterCombo) = registerDollTap(times, 150L)
        assertEquals(listOf(150L), after)
        assertTrue(!afterCombo)
        // 超出 1.6 秒窗口的旧点击不计数。
        val (expired, expiredCombo) = registerDollTap(listOf(0L, 100L), 2_000L)
        assertEquals(listOf(2_000L), expired)
        assertTrue(!expiredCombo)
    }

    @Test
    fun `tap slop tolerates finger drift`() {
        // 容差至少圆直径 22%，系统 slop 更大时以系统为准。
        assertEquals(22f, dollTapSlopPx(100f, 8f), 0.001f)
        assertEquals(30f, dollTapSlopPx(100f, 30f), 0.001f)
    }

    @Test
    fun `terminal success and failure`() {
        val ok = listOf(user, AgentMessageUi(id = "a1", content = "好了"))
        assertEquals(DollState.Success, deriveDollTerminalState(ok))
        val failed = listOf(
            user,
            SystemNoticeMessageUi(id = "n1", code = SystemNoticeCode.RuntimeFailed),
        )
        assertEquals(DollState.Frustrated, deriveDollTerminalState(failed))
        val stopped = listOf(
            user,
            SystemNoticeMessageUi(id = "n2", code = SystemNoticeCode.Stopped),
        )
        assertNull(deriveDollTerminalState(stopped))
        assertNull(deriveDollTerminalState(listOf(user)))
    }
}
