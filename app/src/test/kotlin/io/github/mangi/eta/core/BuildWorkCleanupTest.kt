package io.github.mangi.eta.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildWorkCleanupTest {

    @Test
    fun `deletes known build dirs and keeps user files`() {
        val root = Files.createTempDirectory("bw-root").toFile()
        try {
            val buildwork = File(root, "buildwork/next103").apply { mkdirs() }
            File(buildwork, "a.txt").writeText("x")
            val keep = File(root, "我的文件").apply { mkdirs() }
            File(keep, "b.txt").writeText("y")
            val sameNameFile = File(root, "build-work").apply { writeText("user") }

            val deleted = BuildWorkCleanup.cleanup(listOf(root))

            assertFalse(File(root, "buildwork").exists())
            assertTrue(File(keep, "b.txt").exists())
            assertTrue("同名普通文件不动", sameNameFile.exists())
            assertTrue(deleted.any { it.endsWith("buildwork") })
        } finally {
            root.deleteRecursively()
        }
    }
}
