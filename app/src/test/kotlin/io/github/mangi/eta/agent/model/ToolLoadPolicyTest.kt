package io.github.mangi.eta.agent.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLoadPolicyTest {
    private fun casual(prompt: String) = ToolLoadPolicy.isCasualChat(
        prompt = prompt,
        hasImages = false,
        historyHasToolCalls = false,
        commanderActive = false,
        roleplayActive = false,
    )

    @Test
    fun `闲聊走核心工具`() {
        assertTrue(casual("你好"))
        assertTrue(casual("今天心情不错，陪我聊聊"))
        assertTrue(casual("讲个笑话吧"))
    }

    @Test
    fun `任务全量加载`() {
        assertFalse(casual("帮我打开抖音"))
        assertFalse(casual("安装这个 apk"))
        assertFalse(casual("看看手机通知"))
        assertFalse(casual("x".repeat(200)))
    }

    @Test
    fun `分工开启时闲聊仍精简`() {
        assertTrue(
            ToolLoadPolicy.isCasualChat("你好", false, false, true, false),
        )
    }

    @Test
    fun `带图或历史工具调用全量`() {
        assertFalse(
            ToolLoadPolicy.isCasualChat("你好", true, false, false, false),
        )
        assertFalse(
            ToolLoadPolicy.isCasualChat("继续", false, true, false, false),
        )
    }
}
