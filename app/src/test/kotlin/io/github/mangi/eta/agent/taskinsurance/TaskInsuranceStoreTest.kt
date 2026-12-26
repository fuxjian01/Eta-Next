package io.github.mangi.eta.agent.taskinsurance

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务保险契约：检查点序列化往返、落盘恢复、续跑意图识别与过期清理。
 */
class TaskInsuranceStoreTest {

    private fun tempRoot(): File =
        Files.createTempDirectory("task-insurance-test").toFile()

    private fun checkpoint(
        conversationId: String = "conv-1",
        updatedAt: Long = 2_000L,
    ): TaskInsuranceCheckpoint = TaskInsuranceCheckpoint(
        conversationId = conversationId,
        runId = "run-1",
        goal = "在虚拟屏打开设置并关闭蓝牙",
        completedSteps = listOf("打开应用：com.android.settings", "观察屏幕"),
        contextSummary = "已进入设置首页",
        lastError = "",
        status = TaskInsuranceStatus.STOPPED,
        toolCount = 3,
        createdAt = 1_000L,
        updatedAt = updatedAt,
    )

    @Test
    fun checkpointCodecRoundTrips() {
        val original = checkpoint()
        assertEquals(original, TaskInsuranceCheckpoint.decode(original.encode()))
        assertNull(TaskInsuranceCheckpoint.decode("not json"))
        assertNull(TaskInsuranceCheckpoint.decode(""))
        assertNull(TaskInsuranceCheckpoint.decode(null))
    }

    @Test
    fun saveLoadAndClearRoundTrips() {
        val root = tempRoot()
        try {
            assertTrue(TaskInsuranceStore.save(root, checkpoint()))
            val loaded = TaskInsuranceStore.load(root, "conv-1")
            assertNotNull(loaded)
            assertEquals("在虚拟屏打开设置并关闭蓝牙", loaded!!.goal)
            assertEquals(2, loaded.completedSteps.size)
            assertEquals(TaskInsuranceStatus.STOPPED, loaded.status)
            assertNull(TaskInsuranceStore.load(root, "conv-other"))

            TaskInsuranceStore.clear(root, "conv-1")
            assertNull(TaskInsuranceStore.load(root, "conv-1"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun completedStepsAccumulateAndCap() {
        var current = checkpoint().copy(completedSteps = emptyList(), toolCount = 0)
        repeat(TaskInsuranceCheckpoint.MAX_STEPS + 5) { index ->
            current = current.withCompletedStep("步骤 $index", now = 3_000L + index)
        }
        assertEquals(TaskInsuranceCheckpoint.MAX_STEPS, current.completedSteps.size)
        assertEquals("步骤 5", current.completedSteps.first())
        assertEquals(TaskInsuranceCheckpoint.MAX_STEPS + 5, current.toolCount)
        // 连续重复步骤不重复记。
        val deduped = current.withCompletedStep(current.completedSteps.last(), now = 9_999L)
        assertEquals(current.completedSteps, deduped.completedSteps)
    }

    @Test
    fun resumePromptCarriesGoalStepsAndNoReplayRule() {
        val prompt = checkpoint().resumePrompt()
        assertTrue(prompt.contains("在虚拟屏打开设置并关闭蓝牙"))
        assertTrue(prompt.contains("打开应用：com.android.settings"))
        assertTrue(prompt.contains("不要重复执行"))
        assertTrue(prompt.contains("重新观察"))
    }

    @Test
    fun continueIntentMatchesShortPhrasesOnly() {
        assertTrue(TaskInsuranceContinueIntent.isContinue("继续"))
        assertTrue(TaskInsuranceContinueIntent.isContinue("继续。"))
        assertTrue(TaskInsuranceContinueIntent.isContinue("接着做"))
        assertTrue(TaskInsuranceContinueIntent.isContinue("继续刚才的任务"))
        assertTrue(TaskInsuranceContinueIntent.isContinue("Continue"))
        assertTrue(TaskInsuranceContinueIntent.isContinue("resume"))
        assertFalse(TaskInsuranceContinueIntent.isContinue(""))
        assertFalse(TaskInsuranceContinueIntent.isContinue("帮我写一首诗"))
        assertFalse(
            TaskInsuranceContinueIntent.isContinue(
                "继续帮我把这份很长很长的报告从头到尾重新写一遍并加上图表和参考文献",
            ),
        )
    }

    @Test
    fun pruneDeletesExpiredCheckpoints() {
        val root = tempRoot()
        try {
            val dayMs = 24L * 60L * 60L * 1000L
            val savedAt = 100L * dayMs
            TaskInsuranceStore.save(
                root,
                checkpoint(conversationId = "conv-old", updatedAt = savedAt),
            )
            TaskInsuranceStore.save(
                root,
                checkpoint(conversationId = "conv-new", updatedAt = savedAt + 40L * dayMs),
            )
            // 保存新检查点时已顺带清理过期旧检查点。
            assertNull(TaskInsuranceStore.load(root, "conv-old"))
            assertNotNull(TaskInsuranceStore.load(root, "conv-new"))
            val deleted = TaskInsuranceStore.prune(root, now = savedAt + 80L * dayMs)
            assertEquals(1, deleted)
            assertNull(TaskInsuranceStore.load(root, "conv-new"))
        } finally {
            root.deleteRecursively()
        }
    }
}
