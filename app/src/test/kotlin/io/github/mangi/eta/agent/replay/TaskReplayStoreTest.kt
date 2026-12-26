package io.github.mangi.eta.agent.replay

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务回放存储契约：落盘可读回、按工具消息定位、超上限自动清理旧回放。
 */
class TaskReplayStoreTest {

    private fun tempRoot(): File =
        Files.createTempDirectory("task-replay-test").toFile()

    private fun frame(
        id: String,
        timestampMs: Long,
        toolMessageId: String = "",
        sensitive: Boolean = false,
    ): TaskReplayFrame = TaskReplayFrame(
        id = id,
        toolName = "observe_screen",
        label = "观察屏幕",
        detail = "com.example.app",
        timestampMs = timestampMs,
        toolMessageId = toolMessageId,
        sensitiveSkipped = sensitive,
        success = true,
    )

    @Test
    fun appendAndLoadForToolMessageRoundTrips() {
        val root = tempRoot()
        try {
            TaskReplayStore.appendFrame(
                root = root,
                runId = "run-1",
                conversationId = "conv-1",
                frame = frame("f1", 1_000L, toolMessageId = "run-1-tool-1-call-1"),
                imageBytes = byteArrayOf(1, 2, 3),
            )
            TaskReplayStore.appendFrame(
                root = root,
                runId = "run-1",
                conversationId = "conv-1",
                frame = frame("f2", 2_000L, toolMessageId = "run-1-tool-2-call-2"),
            )

            val loaded = TaskReplayStore.loadForToolMessage(root, "run-1-tool-2-call-2")
            assertNotNull(loaded)
            assertEquals("run-1", loaded!!.timeline.runId)
            assertEquals("conv-1", loaded.timeline.conversationId)
            assertEquals(listOf("f1", "f2"), loaded.timeline.frames.map { it.id })
            val image = loaded.imageFile(loaded.timeline.frames.first())
            assertNotNull(image)
            assertEquals(3L, image!!.length())
            assertNull(TaskReplayStore.loadForToolMessage(root, "no-such-message"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sensitiveFrameNeverStoresImage() {
        val root = tempRoot()
        try {
            val timeline = TaskReplayStore.appendFrame(
                root = root,
                runId = "run-sensitive",
                conversationId = "conv-1",
                frame = frame("f1", 1_000L, sensitive = true),
                imageBytes = byteArrayOf(9, 9, 9),
            )
            assertNotNull(timeline)
            assertNull(timeline!!.frames.single().imageFile)
            assertTrue(timeline.frames.single().sensitiveSkipped)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pruneByCountDeletesOldestRunsFirst() {
        val root = tempRoot()
        try {
            for (index in 1..5) {
                TaskReplayStore.appendFrame(
                    root = root,
                    runId = "run-$index",
                    conversationId = "conv-1",
                    frame = frame("f$index", index * 1_000L),
                    imageBytes = ByteArray(16),
                )
            }
            val deleted = TaskReplayStore.prune(
                root = root,
                maxRuns = 3,
                maxTotalBytes = Long.MAX_VALUE,
            )
            assertEquals(listOf("run-1", "run-2"), deleted)
            assertNull(TaskReplayStore.loadRun(root, "run-1"))
            assertNotNull(TaskReplayStore.loadRun(root, "run-5"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pruneByBytesKeepsCurrentRun() {
        val root = tempRoot()
        try {
            for (index in 1..4) {
                TaskReplayStore.appendFrame(
                    root = root,
                    runId = "run-$index",
                    conversationId = "conv-1",
                    frame = frame("f$index", index * 1_000L),
                    imageBytes = ByteArray(4_096),
                )
            }
            // 上限只够留一个任务：旧的删光，正在写入的当前任务保留。
            val deleted = TaskReplayStore.prune(
                root = root,
                maxRuns = 100,
                maxTotalBytes = 5_000L,
                keepRunId = "run-4",
            )
            assertEquals(listOf("run-1", "run-2", "run-3"), deleted)
            assertNotNull(TaskReplayStore.loadRun(root, "run-4"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun prunePlanIsOldestFirstAndNeverDeletesKeptRun() {
        val runs = listOf(
            TaskReplayPolicy.RunMeta("run-new", updatedAt = 300L, bytes = 900L),
            TaskReplayPolicy.RunMeta("run-old", updatedAt = 100L, bytes = 900L),
            TaskReplayPolicy.RunMeta("run-mid", updatedAt = 200L, bytes = 900L),
        )
        assertEquals(
            listOf("run-old", "run-mid"),
            TaskReplayPolicy.prunePlan(runs, maxRuns = 1, maxTotalBytes = Long.MAX_VALUE),
        )
        assertEquals(
            listOf("run-mid", "run-new"),
            TaskReplayPolicy.prunePlan(
                runs,
                maxRuns = 1,
                maxTotalBytes = Long.MAX_VALUE,
                keepRunId = "run-old",
            ),
        )
        assertTrue(
            TaskReplayPolicy.prunePlan(runs, maxRuns = 3, maxTotalBytes = 2_700L).isEmpty(),
        )
    }

    @Test
    fun timelineCodecRoundTripsAndRejectsGarbage() {
        val timeline = TaskReplayTimeline(
            runId = "run-1",
            conversationId = "conv-1",
            createdAt = 1L,
            updatedAt = 2L,
            frames = listOf(frame("f1", 1_000L)),
        )
        assertEquals(timeline, TaskReplayTimeline.decode(timeline.encode()))
        assertNull(TaskReplayTimeline.decode("not json"))
        assertNull(TaskReplayTimeline.decode(""))
        assertNull(TaskReplayTimeline.decode(null))
    }

    @Test
    fun summaryOnlyKeepsWhitelistedFields() {
        val summary = TaskReplaySummary.summarize(
            """{"ok":true,"package_name":"com.example.app","secret":"do-not-store"}""",
        )
        assertEquals(true, summary.success)
        assertTrue(summary.detail.contains("com.example.app"))
        assertTrue(!summary.detail.contains("do-not-store"))
    }
}
