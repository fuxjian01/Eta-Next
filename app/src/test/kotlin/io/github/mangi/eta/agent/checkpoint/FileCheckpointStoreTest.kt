package io.github.mangi.eta.agent.checkpoint

import io.github.mangi.eta.agent.terminal.files.FileToolDispatcher
import io.github.mangi.eta.agent.terminal.files.LocalFileToolBackend
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文件检查点契约：改前快照、一键回滚原样、新建回滚删除、超上限自动清理、钩子接工具链。
 */
class FileCheckpointStoreTest {

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    @Test
    fun snapshotAndRestoreLocalReturnsOriginal() {
        val root = tempDir("checkpoint-store")
        val work = tempDir("checkpoint-work")
        try {
            val target = File(work, "memo.txt").apply { writeText("original") }
            val checkpoint = FileCheckpointStore.snapshot(
                root = root,
                toolName = "write_file",
                environment = "android",
                identity = "user",
                path = target.absolutePath,
                existed = true,
                content = "original".toByteArray(),
                runId = "run-1",
                createdAt = 1_000L,
            )
            assertNotNull(checkpoint)
            target.writeText("broken")
            assertTrue(FileCheckpointStore.restoreLocal(root, checkpoint!!.id))
            assertEquals("original", target.readText())
        } finally {
            root.deleteRecursively()
            work.deleteRecursively()
        }
    }

    @Test
    fun restoreNewFileCheckpointDeletesFile() {
        val root = tempDir("checkpoint-new")
        val work = tempDir("checkpoint-new-work")
        try {
            val target = File(work, "new.txt").apply { writeText("created by agent") }
            val checkpoint = FileCheckpointStore.snapshot(
                root = root,
                toolName = "write_file",
                environment = "android",
                identity = "user",
                path = target.absolutePath,
                existed = false,
                content = null,
                createdAt = 1_000L,
            )!!
            assertTrue(checkpoint.restorable)
            assertTrue(FileCheckpointStore.restoreLocal(root, checkpoint.id))
            assertFalse(target.exists())
        } finally {
            root.deleteRecursively()
            work.deleteRecursively()
        }
    }

    @Test
    fun pruneByCountAndBytesKeepsNewest() {
        val root = tempDir("checkpoint-prune")
        try {
            repeat(6) { index ->
                FileCheckpointStore.snapshot(
                    root = root,
                    toolName = "edit_file",
                    environment = "android",
                    identity = "user",
                    path = "/tmp/file-$index.txt",
                    existed = true,
                    content = ByteArray(1_000) { index.toByte() },
                    createdAt = 1_000L + index,
                    maxCount = 3,
                    maxTotalBytes = 10L * 1024 * 1024,
                )
            }
            val listed = FileCheckpointStore.list(root)
            assertEquals(3, listed.size)
            assertEquals("/tmp/file-5.txt", listed.first().path)

            val removed = FileCheckpointStore.prune(
                root,
                maxCount = 500,
                maxTotalBytes = 1_500L,
            )
            assertTrue(removed.isNotEmpty())
            assertTrue(FileCheckpointStore.totalBytes(root) <= 1_500L ||
                FileCheckpointStore.list(root).size == 1)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun duplicateSnapshotForSameContentIsReused() {
        val root = tempDir("checkpoint-dup")
        try {
            val first = FileCheckpointStore.snapshot(
                root, "edit_file", "android", "user", "/tmp/a.txt",
                existed = true, content = "same".toByteArray(), createdAt = 1_000L,
            )!!
            val second = FileCheckpointStore.snapshot(
                root, "edit_file", "android", "user", "/tmp/a.txt",
                existed = true, content = "same".toByteArray(), createdAt = 2_000L,
            )!!
            assertEquals(first.id, second.id)
            assertEquals(1, FileCheckpointStore.list(root).size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun restoreRunRestoresEarliestStatePerFile() {
        val root = tempDir("checkpoint-run")
        val work = tempDir("checkpoint-run-work")
        try {
            val target = File(work, "code.kt").apply { writeText("v1") }
            FileCheckpointStore.snapshot(
                root, "edit_file", "android", "user", target.absolutePath,
                existed = true, content = "v1".toByteArray(),
                runId = "run-9", createdAt = 1_000L,
            )
            target.writeText("v2")
            FileCheckpointStore.snapshot(
                root, "edit_file", "android", "user", target.absolutePath,
                existed = true, content = "v2".toByteArray(),
                runId = "run-9", createdAt = 2_000L,
            )
            target.writeText("v3 broken")
            val restored = FileCheckpointStore.restoreRun(root, "run-9") { checkpoint, content ->
                FileCheckpointStore.restoreWith(root, checkpoint.id) { path, bytes ->
                    if (bytes == null) File(path).delete() else {
                        File(path).writeBytes(bytes)
                        true
                    }
                }
            }
            assertEquals(1, restored.size)
            assertEquals("v1", target.readText())
        } finally {
            root.deleteRecursively()
            work.deleteRecursively()
        }
    }

    @Test
    fun hookSnapshotsBeforeWriteAndEditThroughDispatcher() {
        val root = tempDir("checkpoint-hook-store")
        val work = tempDir("checkpoint-hook-work")
        try {
            val target = File(work, "note.txt").apply { writeText("before") }
            val backend = LocalFileToolBackend(work)
            val hook = FileCheckpointHook.create(
                root = root,
                runId = "run-hook",
                enabled = { true },
            )
            val written = JSONObject(
                FileToolDispatcher.executeDetailed(
                    backend,
                    "write_file",
                    JSONObject().put("path", "note.txt").put("content", "after"),
                    checkpointHook = hook,
                ).content,
            )
            assertTrue(written.toString(), written.getBoolean("ok"))
            val checkpointId = written.getString("checkpoint_id")
            assertEquals("after", target.readText())
            assertTrue(FileCheckpointStore.restoreLocal(root, checkpointId))
            assertEquals("before", target.readText())

            val edited = JSONObject(
                FileToolDispatcher.executeDetailed(
                    backend,
                    "edit_file",
                    JSONObject()
                        .put("path", "note.txt")
                        .put("old_text", "before")
                        .put("new_text", "edited"),
                    checkpointHook = hook,
                ).content,
            )
            assertTrue(edited.toString(), edited.getBoolean("ok"))
            assertEquals("edited", target.readText())
            assertTrue(
                FileCheckpointStore.restoreLocal(root, edited.getString("checkpoint_id")),
            )
            assertEquals("before", target.readText())

            // 新建文件也快照（existed=false），回滚删除。
            val created = JSONObject(
                FileToolDispatcher.executeDetailed(
                    backend,
                    "write_file",
                    JSONObject().put("path", "fresh.txt").put("content", "hi"),
                    checkpointHook = hook,
                ).content,
            )
            assertTrue(created.getBoolean("ok"))
            assertTrue(File(work, "fresh.txt").exists())
            assertTrue(
                FileCheckpointStore.restoreLocal(root, created.getString("checkpoint_id")),
            )
            assertFalse(File(work, "fresh.txt").exists())
        } finally {
            root.deleteRecursively()
            work.deleteRecursively()
        }
    }

    @Test
    fun disabledHookDoesNotSnapshot() {
        val root = tempDir("checkpoint-disabled")
        val work = tempDir("checkpoint-disabled-work")
        try {
            File(work, "a.txt").writeText("x")
            val backend = LocalFileToolBackend(work)
            val result = JSONObject(
                FileToolDispatcher.executeDetailed(
                    backend,
                    "write_file",
                    JSONObject().put("path", "a.txt").put("content", "y"),
                    checkpointHook = FileCheckpointHook.create(root, enabled = { false }),
                ).content,
            )
            assertTrue(result.getBoolean("ok"))
            assertFalse(result.has("checkpoint_id"))
            assertTrue(FileCheckpointStore.list(root).isEmpty())
        } finally {
            root.deleteRecursively()
            work.deleteRecursively()
        }
    }

    @Test
    fun settingsLimitsAreNormalized() {
        assertEquals(
            FileCheckpointSettings.MIN_MAX_COUNT,
            FileCheckpointSettings.normalizeMaxCount(1),
        )
        assertEquals(
            FileCheckpointSettings.MAX_MAX_COUNT,
            FileCheckpointSettings.normalizeMaxCount(99_999),
        )
        assertEquals(
            FileCheckpointSettings.MIN_MAX_TOTAL_MB,
            FileCheckpointSettings.normalizeMaxTotalMb(1),
        )
        assertEquals(
            FileCheckpointSettings.MAX_MAX_TOTAL_MB,
            FileCheckpointSettings.normalizeMaxTotalMb(99_999),
        )
    }
}
