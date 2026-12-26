package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.ui.model.AgentChatUiState
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import io.github.mangi.eta.ui.model.PendingImageUi
import io.github.mangi.eta.ui.model.QueuedMessageStatus
import io.github.mangi.eta.ui.model.QueuedMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMessageQueueReducerTest {

    @Test
    fun enqueueAppendsInOrderAndClearsCurrentDraft() {
        val image = PendingImageUi(id = "img-1", uri = "file:///1.jpg", dataUrl = "data:image/jpeg;base64,1", mimeType = "image/jpeg")
        val initial = baseState(
            isStreaming = true,
            input = "草稿",
            images = listOf(image),
        )

        val firstState = AgentMessageQueueReducer.enqueue(
            state = initial,
            item = QueuedMessageUi(id = "q-1", content = "第一条", pendingImages = listOf(image)),
        )
        val secondState = AgentMessageQueueReducer.enqueue(
            state = firstState,
            item = QueuedMessageUi(id = "q-2", content = "第二条"),
        )

        assertEquals("", secondState.input)
        assertTrue(secondState.pendingImages.isEmpty())
        assertEquals(listOf("q-1", "q-2"), secondState.queuedMessages.map { it.id })
    }

    @Test
    fun enqueueDeduplicatesSameId() {
        val initial = baseState(isStreaming = true)
        val item = QueuedMessageUi(
            id = "q-1",
            content = "插话",
            status = QueuedMessageStatus.STEER_SENDING,
        )
        val once = AgentMessageQueueReducer.enqueue(initial, item)
        val twice = AgentMessageQueueReducer.enqueue(once, item)

        assertEquals(listOf("q-1"), twice.queuedMessages.map { it.id })
    }

    @Test
    fun multipleSteersStayInFlightInSubmissionOrder() {
        val state = baseState(isStreaming = true).let {
            val s1 = AgentMessageQueueReducer.enqueue(it, QueuedMessageUi(id = "q-1", content = "普通排队"))
            val s2 = AgentMessageQueueReducer.enqueue(
                s1,
                QueuedMessageUi(id = "q-2", content = "第一次插话", status = QueuedMessageStatus.STEER_SENDING),
            )
            AgentMessageQueueReducer.enqueue(
                s2,
                QueuedMessageUi(id = "q-3", content = "第二次插话", status = QueuedMessageStatus.STEER_SENDING),
            )
        }

        // 保持提交顺序，多条插话同时在途，后一条不把前一条降回排队。
        assertEquals(listOf("q-1", "q-2", "q-3"), state.queuedMessages.map { it.id })
        assertEquals(
            listOf(
                QueuedMessageStatus.QUEUED,
                QueuedMessageStatus.STEER_SENDING,
                QueuedMessageStatus.STEER_SENDING,
            ),
            state.queuedMessages.map { it.status },
        )
    }

    @Test
    fun promoteToInterruptMarksInPlaceWhenStreamingAndPopsImmediatelyWhenIdle() {
        val queued = listOf(
            QueuedMessageUi(id = "q-1", content = "第一条"),
            QueuedMessageUi(id = "q-2", content = "第二条"),
        )
        val streamingState = baseState(isStreaming = true).copy(queuedMessages = queued)
        val (promotedStreaming, promotedItem) = AgentMessageQueueReducer.promoteToInterrupt(streamingState, "q-2")
        assertNotNull(promotedItem)
        assertEquals(listOf("q-1", "q-2"), promotedStreaming.queuedMessages.map { it.id })
        assertEquals(QueuedMessageStatus.STEER_SENDING, promotedStreaming.queuedMessages[1].status)

        // 已在发送中：不重复提交。
        val (unchanged, duplicate) = AgentMessageQueueReducer.promoteToInterrupt(promotedStreaming, "q-2")
        assertNull(duplicate)
        assertEquals(promotedStreaming.queuedMessages, unchanged.queuedMessages)

        val idleState = baseState(isStreaming = false).copy(queuedMessages = queued)
        val (afterIdlePop, poppedItem) = AgentMessageQueueReducer.promoteToInterrupt(idleState, "q-2")
        assertNotNull(poppedItem)
        assertEquals(QueuedMessageStatus.QUEUED, poppedItem!!.status)
        assertEquals(listOf("q-1"), afterIdlePop.queuedMessages.map { it.id })
    }

    @Test
    fun rejectedSteerDemotesToQueueHeadWithoutLosingOrder() {
        val state = baseState(isStreaming = true).copy(
            queuedMessages = listOf(
                QueuedMessageUi(id = "q-1", content = "排队一"),
                QueuedMessageUi(id = "s-1", content = "插话一", status = QueuedMessageStatus.STEER_SENDING),
                QueuedMessageUi(id = "s-2", content = "插话二", status = QueuedMessageStatus.STEER_SENDING),
                QueuedMessageUi(id = "q-2", content = "排队二"),
            ),
        )

        val demoted = AgentMessageQueueReducer.demoteSteerToQueueHead(state, "s-1")

        // 被拒插话退到排队队首（仍在途的 s-2 之后），不丢失、不越过在途插话。
        assertEquals(listOf("s-2", "s-1", "q-1", "q-2"), demoted.queuedMessages.map { it.id })
        assertEquals(QueuedMessageStatus.QUEUED, demoted.queuedMessages[1].status)
    }

    @Test
    fun sendingSteerCannotBeRecalledOrRemovedButAcceptedRemovalWorks() {
        val state = baseState(isStreaming = true).copy(
            queuedMessages = listOf(
                QueuedMessageUi(id = "s-1", content = "插话", status = QueuedMessageStatus.STEER_SENDING),
            ),
        )

        assertNull(AgentMessageQueueReducer.recallToDraft(state, "", "s-1"))
        assertEquals(state.queuedMessages, AgentMessageQueueReducer.remove(state, "s-1").queuedMessages)

        val accepted = AgentMessageQueueReducer.removeAcceptedSteer(state, "s-1")
        assertTrue(accepted.queuedMessages.isEmpty())
        // 重复确认无副作用。
        assertTrue(AgentMessageQueueReducer.removeAcceptedSteer(accepted, "s-1").queuedMessages.isEmpty())
    }

    @Test
    fun recallToDraftMergesWithUnsentTextAndAttachmentsAndBumpsSyncVersion() {
        val existingImage = PendingImageUi(id = "img-1", uri = "u1", dataUrl = "d1", mimeType = "image/png")
        val queuedImage = PendingImageUi(id = "img-2", uri = "u2", dataUrl = "d2", mimeType = "image/png")
        val queuedFile = PendingFileReferenceUi(
            id = "file-1",
            reference = AgentFileReference(
                displayName = "doc.txt",
                absolutePath = "/sdcard/doc.txt",
                kind = AgentFileReferenceKind.File,
            ),
        )
        val state = baseState(
            isStreaming = true,
            input = "",
            images = listOf(existingImage),
        ).copy(
            queuedMessages = listOf(
                QueuedMessageUi(
                    id = "q-1",
                    content = "撤回的内容",
                    pendingImages = listOf(existingImage, queuedImage),
                    pendingFileReferences = listOf(queuedFile),
                ),
                QueuedMessageUi(id = "q-2", content = "保留的内容"),
            ),
        )

        val recalled = AgentMessageQueueReducer.recallToDraft(
            state = state,
            currentInputText = "正在敲的半句话",
            id = "q-1",
        )
        assertNotNull(recalled)
        assertEquals("正在敲的半句话\n撤回的内容", recalled!!.input)
        assertEquals(listOf("img-1", "img-2"), recalled.pendingImages.map { it.id })
        assertEquals(listOf("file-1"), recalled.pendingFileReferences.map { it.id })
        assertEquals(listOf("q-2"), recalled.queuedMessages.map { it.id })
        assertEquals(state.inputSyncVersion + 1, recalled.inputSyncVersion)
    }

    @Test
    fun pollNextToSendAfterRunRespectsUserStopExceptForInFlightSteer() {
        val normalQueue = listOf(
            QueuedMessageUi(id = "q-1", content = "第一条"),
            QueuedMessageUi(id = "q-2", content = "第二条"),
        )
        val state = baseState(isStreaming = false).copy(queuedMessages = normalQueue)

        // 用户主动点击停止按钮：排队保留，不自动发出
        val (stoppedState, stoppedNext) = AgentMessageQueueReducer.pollNextToSendAfterRun(
            state = state,
            stoppedByUser = true,
        )
        assertNull(stoppedNext)
        assertEquals(2, stoppedState.queuedMessages.size)

        // 自然完成：自动弹出队首第 1 条
        val (completedState, completedNext) = AgentMessageQueueReducer.pollNextToSendAfterRun(
            state = state,
            stoppedByUser = false,
        )
        assertEquals("q-1", completedNext?.id)
        assertEquals(listOf("q-2"), completedState.queuedMessages.map { it.id })

        // 在途插话未确认就收尾：即使因取消结束，也优先弹出作为新一轮发出，不丢失
        val steerState = state.copy(
            queuedMessages = listOf(
                QueuedMessageUi(id = "q-1", content = "第一条"),
                QueuedMessageUi(id = "s-1", content = "立即插话", status = QueuedMessageStatus.STEER_SENDING),
            ),
        )
        val (afterSteerState, steerNext) = AgentMessageQueueReducer.pollNextToSendAfterRun(
            state = steerState,
            stoppedByUser = true,
        )
        assertEquals("s-1", steerNext?.id)
        assertEquals(QueuedMessageStatus.QUEUED, steerNext!!.status)
        assertEquals(listOf("q-1"), afterSteerState.queuedMessages.map { it.id })
    }

    @Test
    fun promoteToQueueHeadEnqueueAtHeadAndClearFlagsPreserveQueue() {
        val initial = baseState(isStreaming = true).copy(
            queuedMessages = listOf(
                QueuedMessageUi(id = "q-1", content = "第一条"),
                QueuedMessageUi(id = "s-1", content = "插话", status = QueuedMessageStatus.STEER_SENDING),
            ),
        )
        val cleared = AgentMessageQueueReducer.clearInterruptFlags(initial)
        assertFalse(cleared.queuedMessages.any { it.immediateInterrupt })

        val promotedHead = AgentMessageQueueReducer.promoteToQueueHead(cleared, "s-1")
        assertEquals(listOf("s-1", "q-1"), promotedHead.queuedMessages.map { it.id })

        val enqueuedHead = AgentMessageQueueReducer.enqueueAtHead(
            state = promotedHead.copy(input = "带图插话"),
            item = QueuedMessageUi(
                id = "q-3",
                content = "带图插话",
                status = QueuedMessageStatus.STEER_SENDING,
            ),
        )
        assertEquals("", enqueuedHead.input)
        assertEquals(listOf("q-3", "s-1", "q-1"), enqueuedHead.queuedMessages.map { it.id })
        assertEquals(QueuedMessageStatus.QUEUED, enqueuedHead.queuedMessages.first().status)
    }

    @Test
    fun mergeRestoredDeduplicatesAndDemotesInFlightSteerToQueued() {
        val state = baseState(isStreaming = false).copy(
            queuedMessages = listOf(QueuedMessageUi(id = "q-new", content = "新排队")),
        )
        val restored = listOf(
            QueuedMessageUi(id = "s-old", content = "旧插话", status = QueuedMessageStatus.STEER_SENDING),
            QueuedMessageUi(id = "q-new", content = "重复条目"),
            QueuedMessageUi(id = "q-old", content = "旧排队"),
        )

        val merged = AgentMessageQueueReducer.mergeRestored(state, restored)

        assertEquals(listOf("s-old", "q-old", "q-new"), merged.queuedMessages.map { it.id })
        assertTrue(merged.queuedMessages.none { it.immediateInterrupt })
        assertEquals("新排队", merged.queuedMessages.last().content)
    }

    private fun baseState(
        isStreaming: Boolean,
        input: String = "",
        images: List<PendingImageUi> = emptyList(),
    ) = AgentChatUiState(
        messages = emptyList(),
        input = input,
        isStreaming = isStreaming,
        thinkingEnabled = true,
        pendingImages = images,
    )
}
