package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import io.github.mangi.eta.agent.question.AgentUserQuestionToolCatalog
import io.github.mangi.eta.agent.question.UserQuestionItem
import io.github.mangi.eta.agent.question.UserQuestionOption
import io.github.mangi.eta.agent.question.UserQuestionPromptSpec
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentChatTimelineEntriesTest {

    @Test
    fun unchangedWorkProcessReusesPreviousEntry() {
        val thinking = ThinkingMessageUi(id = "think-1", content = "分析", isStreaming = false)
        val first = listOf(
            UserMessageUi(id = "user-1", content = "问题"),
            thinking,
            AgentMessageUi(id = "agent-1", content = "答", isStreaming = true),
        )
        val previous = first.toTimelineEntries()
        val next = listOf(
            first[0],
            thinking,
            AgentMessageUi(id = "agent-1", content = "答案", isStreaming = true),
        ).toTimelineEntries(previous)

        assertSame(previous[1], next[1])
    }

    @Test
    fun changedWorkProcessMemberCreatesNewEntry() {
        val first = listOf(ThinkingMessageUi(id = "think-1", content = "分析", isStreaming = true))
        val previous = first.toTimelineEntries()
        val next = listOf(
            ThinkingMessageUi(id = "think-1", content = "分析中", isStreaming = true),
        ).toTimelineEntries(previous)

        assertNotSame(previous[0], next[0])
    }

    @Test
    fun prependingTheStartOfAWorkProcessPreservesItsVisibleKey() {
        val partialThinking = ThinkingMessageUi("think-tail", "后续思考", isStreaming = false)
        val answer = AgentMessageUi("answer", "结果")
        val previous = listOf(partialThinking, answer).toTimelineEntries()
        val next = listOf(
            UserMessageUi("user", "问题"),
            ThinkingMessageUi("think-start", "起始思考", isStreaming = false),
            partialThinking,
            answer,
        ).toTimelineEntries(previous)

        assertEquals(previous[0].key, next[1].key)
        assertEquals(previous[1].key, next[2].key)
        assertEquals(2, (next[1] as AgentTimelineEntry.WorkProcess).messages.size)
    }

    @Test
    fun splittingAPreviouslyPrependedGroupDoesNotReuseItsKeyTwice() {
        val first = ThinkingMessageUi("think-first", "起始思考", isStreaming = false)
        val last = ThinkingMessageUi("think-last", "后续思考", isStreaming = false)
        val previous = listOf(first, last).toTimelineEntries(listOf(last).toTimelineEntries())

        val next = listOf(first, AgentMessageUi("answer", "中间结果"), last).toTimelineEntries(previous)

        assertEquals(next.size, next.map { it.key }.distinct().size)
    }

    @Test
    fun completedBlankThinkingIsExcludedFromTimelineAndWorkSummary() {
        val messages = listOf(
            UserMessageUi("user", "问题"),
            ThinkingMessageUi("think-valid", "分析过程", isStreaming = false),
            AgentMessageUi("answer", "最终回答"),
            ThinkingMessageUi("think-blank", " ", isStreaming = false),
        )

        val entries = messages.toTimelineEntries()
        assertEquals(3, entries.size)
        assertEquals(1, messages.workSummary().thinkingCount)
    }

    @Test
    fun loopGuardCardStaysOpenUntilGuardOptionChosen() {
        val spec = UserQuestionPromptSpec(
            promptId = "guard-test",
            title = "执行已暂停，请确认下一步",
            questions = listOf(
                UserQuestionItem(
                    id = "loop_guard_next_step",
                    question = "希望我怎么处理？",
                    multiSelect = false,
                    options = listOf(
                        UserQuestionOption("继续执行（再给 10 轮）", "继续"),
                        UserQuestionOption("仅汇总目前已发现的信息", "汇总"),
                        UserQuestionOption("停止当前任务", "停止"),
                    ),
                ),
            ),
        )
        val card = ToolActivityMessageUi(
            id = "guard-card",
            toolName = AgentUserQuestionToolCatalog.TOOL_NAME,
            status = ToolActivityStatusUi.Success,
            argumentsSummary = "",
            command = spec.encode(),
        )
        val trigger = UserMessageUi(id = "user-1", content = "做任务")
        // 熔断后无关续聊/自检下一句不能把确认卡折叠掉。
        assertTrue(
            resolveAnsweredQuestionMessageIds(
                listOf(trigger, card, UserMessageUi("user-2", "继续自检下一项")),
            ).isEmpty(),
        )
        // 真正点选守卫选项后才算已答。
        assertEquals(
            setOf("guard-card"),
            resolveAnsweredQuestionMessageIds(
                listOf(trigger, card, UserMessageUi("user-3", "我选择：A：继续执行（再给 10 轮）")),
            ),
        )
        // 普通提问沿用旧口径：后续用户消息即视为已越过。
        val normal = card.copy(
            id = "normal-card",
            command = spec.copy(promptId = "normal-test").encode(),
        )
        assertEquals(
            setOf("normal-card"),
            resolveAnsweredQuestionMessageIds(
                listOf(trigger, normal, UserMessageUi("user-4", "换个话题")),
            ),
        )
    }
}
