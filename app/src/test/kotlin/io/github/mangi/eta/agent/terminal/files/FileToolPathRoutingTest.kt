package io.github.mangi.eta.agent.terminal.files

import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import io.github.mangi.eta.agent.terminal.RootShellTerminalController
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths

/**
 * 回归：附件 zip 在 Linux 终端解压到 /tmp 后，文件工具读同一路径频繁报
 * “文件不存在或当前身份无法访问”。根因是文件工具默认 environment=android，
 * 在 Android 命名空间里找 Linux 专有路径。
 */
class FileToolPathRoutingTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun chrootContext(): Pair<TerminalExecutionContext, File> {
        val rootfs = File(temporary.root, "terminal/debian/rootfs").apply { mkdirs() }
        File(rootfs, LinuxEnvironmentPaths.READY_MARKER).writeText("ready")
        val workspace = File(temporary.root, "terminal-user/workspace").apply { mkdirs() }
        val context = TerminalExecutionContext(
            linuxEnvironment = TerminalEnvironment.DEBIAN,
            linuxRootfsPath = rootfs.path,
            userWorkspacePath = workspace.path,
            publicStorageGranted = true,
        )
        return context to rootfs
    }

    @Test fun attachmentZipExtractedToLinuxTmpIsReadableByFileTool() {
        val (context, rootfs) = chrootContext()
        // 附件导入副本（Android 宿主路径，中文文件名）→ 解压到 Linux /tmp/agent_spec。
        val imports = File(context.userWorkspacePath, "imports/uuid").apply { mkdirs() }
        val zip = File(imports, "Agent使用规范_1.2_1205_053637.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("Agent使用规范_1.2.md"))
            out.write("# Agent 使用规范\n中文正文".toByteArray(Charsets.UTF_8))
            out.closeEntry()
        }
        val extractedDir = File(rootfs, "tmp/agent_spec").apply { mkdirs() }
        ZipInputStream(zip.inputStream()).use { input ->
            var entry = input.nextEntry
            while (entry != null) {
                File(extractedDir, entry.name).outputStream().use { input.copyTo(it) }
                entry = input.nextEntry
            }
        }

        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { false }, executionContext = context)
        try {
            // 显式 android + Linux 路径：自动换算到 rootfs 宿主路径读取。
            val explicitAndroid = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", "/tmp/agent_spec/Agent使用规范_1.2.md")
                .put("environment", "android")
                .put("identity", "user")))
            assertTrue(explicitAndroid.toString(), explicitAndroid.getBoolean("ok"))
            assertTrue(explicitAndroid.getString("content").contains("中文正文"))
            assertEquals("/tmp/agent_spec/Agent使用规范_1.2.md", explicitAndroid.getString("path_translated_from"))

            // 省略 environment、显式 identity=user（与 chroot Linux 身份不一致）：
            // 不切换环境，同样换算宿主路径，而不是在 Android 里找 /tmp。
            val omittedEnvironment = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", "/tmp/agent_spec/Agent使用规范_1.2.md")
                .put("identity", "user")))
            assertTrue(omittedEnvironment.toString(), omittedEnvironment.getBoolean("ok"))
            // 同一运行内重复读同一文件走读缓存（正文不重发省 token），
            // 首次已返回正文；此处接受缓存命中或正文两种结果。
            assertTrue(
                omittedEnvironment.toString(),
                omittedEnvironment.optBoolean("cached", false) ||
                    omittedEnvironment.getString("content").contains("中文正文"),
            )
        } finally {
            controller.closeAll()
        }
    }

    @Test fun omittedEnvironmentRoutesLinuxTmpToLinux() {
        val (context, rootfs) = chrootContext()
        File(rootfs, "tmp").mkdirs()
        File(rootfs, "tmp/note.md").writeText("linux tmp")
        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { true }, executionContext = context)
        try {
            // 省略 environment 与 identity：应自动选 linux/root 执行；
            // 宿主机上 chroot 无法真正运行，结果可能失败，但必须能看出路由到了 linux，
            // 而不是在 android 命名空间报文件不存在。
            val result = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", "/tmp/note.md")))
            assertEquals(result.toString(), "linux", result.optString("environment_auto_selected"))
            assertEquals("/tmp/note.md", result.optString("requested_path"))
        } finally {
            controller.closeAll()
        }
    }

    @Test fun notFoundErrorReportsAttemptedPathAndEquivalents() {
        val (context, rootfs) = chrootContext()
        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { false }, executionContext = context)
        try {
            val result = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", "/tmp/agent_spec/不存在.md")
                .put("environment", "android")
                .put("identity", "user")))
            assertEquals(result.toString(), "FILE_NOT_FOUND", result.getString("code"))
            assertEquals("/tmp/agent_spec/不存在.md", result.getString("requested_path"))
            assertEquals(File(rootfs, "tmp/agent_spec/不存在.md").path, result.getString("attempted_path"))
            assertEquals("android", result.getString("environment"))
            assertEquals("user", result.getString("identity"))
            assertTrue(result.getString("message").contains("实际尝试"))
            assertTrue(result.getString("message").contains(result.getString("attempted_path")))
        } finally {
            controller.closeAll()
        }
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
