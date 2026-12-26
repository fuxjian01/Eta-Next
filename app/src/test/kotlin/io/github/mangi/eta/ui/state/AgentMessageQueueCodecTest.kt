package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import io.github.mangi.eta.ui.model.PendingImageUi
import io.github.mangi.eta.ui.model.QueuedMessageStatus
import io.github.mangi.eta.ui.model.QueuedMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMessageQueueCodecTest {

    @Test
    fun roundTripPreservesOrderStatusImagesAndFiles() {
        val items = listOf(
            QueuedMessageUi(
                id = "s-1",
                content = "插话一条",
                status = QueuedMessageStatus.STEER_SENDING,
            ),
            QueuedMessageUi(
                id = "q-1",
                content = "排队一条",
                pendingImages = listOf(
                    PendingImageUi(
                        id = "img-1",
                        uri = "content://img/1",
                        dataUrl = "data:image/png;base64,abc",
                        mimeType = "image/png",
                    ),
                ),
                pendingFileReferences = listOf(
                    PendingFileReferenceUi(
                        id = "file-1",
                        reference = AgentFileReference(
                            displayName = "doc.txt",
                            absolutePath = "/sdcard/doc.txt",
                            kind = AgentFileReferenceKind.File,
                        ),
                    ),
                ),
            ),
        )

        val decoded = AgentMessageQueueCodec.decode(AgentMessageQueueCodec.encode(items))

        assertEquals(listOf("s-1", "q-1"), decoded.map { it.id })
        assertEquals(QueuedMessageStatus.STEER_SENDING, decoded[0].status)
        assertEquals("data:image/png;base64,abc", decoded[1].pendingImages.single().dataUrl)
        assertEquals("/sdcard/doc.txt", decoded[1].pendingFileReferences.single().reference.absolutePath)
    }

    @Test
    fun decodeToleratesCorruptAndDuplicateEntries() {
        assertTrue(AgentMessageQueueCodec.decode(null).isEmpty())
        assertTrue(AgentMessageQueueCodec.decode("not json").isEmpty())
        assertNull(AgentMessageQueueCodec.encode(emptyList()))

        val duplicated = """[{"id":"q-1","content":"一"},{"id":"q-1","content":"重复"},{"id":"","content":"无 id"}]"""
        val decoded = AgentMessageQueueCodec.decode(duplicated)
        assertEquals(listOf("q-1"), decoded.map { it.id })
        assertEquals("一", decoded.single().content)
    }

    @Test
    fun oversizedImageItemIsSkippedInsteadOfRestoringHalfMessage() {
        val huge = QueuedMessageUi(
            id = "q-huge",
            content = "大图",
            pendingImages = listOf(
                PendingImageUi(
                    id = "img-huge",
                    uri = "content://img/huge",
                    dataUrl = "data:image/png;base64," + "a".repeat(AgentMessageQueueCodec.MAX_ITEM_CHARS),
                    mimeType = "image/png",
                ),
            ),
        )
        val small = QueuedMessageUi(id = "q-small", content = "小条目")

        val decoded = AgentMessageQueueCodec.decode(
            AgentMessageQueueCodec.encode(listOf(huge, small)),
        )

        assertEquals(listOf("q-small"), decoded.map { it.id })
    }
}
