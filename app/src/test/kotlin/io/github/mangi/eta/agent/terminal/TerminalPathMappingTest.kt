package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPathMappingTest {
    private val mounts = listOf(
        SharedFolderMount(name = "code", sourcePath = "/storage/emulated/0/Code"),
        SharedFolderMount(name = "app", sourcePath = "/storage/emulated/0/Code/app"),
    )
    private val chroot = TerminalExecutionContext(
        linuxEnvironment = TerminalEnvironment.DEBIAN,
        linuxRootfsPath = "/data/user/0/eta/files/terminal/debian/rootfs",
        userWorkspacePath = "/data/user/0/eta/files/terminal-user/workspace",
        sharedMounts = mounts,
        publicStorageGranted = false,
    )
    private val proot = chroot.copy(linuxRootfsPath = "/data/user/0/eta/files/terminal-user/proot/debian/rootfs")

    @Test fun androidPathsMapIntoLinuxWithMostSpecificSharedFolderFirst() {
        assertEquals("/workspace/mounts/app/src", chroot.linuxPathOf("/storage/emulated/0/Code/app/src"))
        assertEquals("/workspace/mounts/code/other", chroot.linuxPathOf("/storage/emulated/0/Code/other"))
        assertEquals("/workspace/repo", chroot.linuxPathOf("/data/local/tmp/eta/repo/"))
        assertEquals("/sdcard/Download", chroot.linuxPathOf("/sdcard/Download"))
        assertEquals("/data/local/tmp/tools", chroot.linuxPathOf("/data/local/tmp/tools"))
        assertNull(chroot.linuxPathOf("/data/data/com.example"))
    }

    @Test fun hostMountPointsAreNeverTreatedAsSharedContent() {
        // chroot 宿主工作区下的 mounts 只是空挂载点，真实内容在共享文件夹源目录。
        assertNull(chroot.linuxPathOf("/data/local/tmp/eta/mounts/code"))
        assertEquals("/workspace/mountsfile", chroot.linuxPathOf("/data/local/tmp/eta/mountsfile"))
    }

    @Test fun linuxPathsMapBackToAndroid() {
        assertEquals("/storage/emulated/0/Code/app/src", chroot.androidPathOf("/workspace/mounts/app/src"))
        assertNull(chroot.androidPathOf("/workspace/mounts/unknown"))
        assertNull(chroot.androidPathOf("/workspace/mounts"))
        assertEquals("/data/local/tmp/eta/repo", chroot.androidPathOf("/workspace/repo"))
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/root/app", chroot.androidPathOf("/root/app"))
        assertTrue(chroot.isLinuxPrivatePath("/root/app"))
        assertFalse(chroot.isLinuxPrivatePath("/workspace/repo"))
        assertNull(chroot.androidPathOf("/proc/self"))
    }

    @Test fun prootWorkspaceAndStorageFollowPermissions() {
        assertEquals("/data/user/0/eta/files/terminal-user/workspace/repo", proot.androidPathOf("/workspace/repo"))
        assertEquals("/workspace/repo", proot.linuxPathOf("/data/user/0/eta/files/terminal-user/workspace/repo"))
        assertNull(proot.copy(sharedMounts = emptyList()).linuxPathOf("/sdcard/Download"))
        val granted = proot.copy(sharedMounts = emptyList(), publicStorageGranted = true)
        assertEquals("/storage/emulated/0/Download", granted.linuxPathOf("/sdcard/Download"))
        assertEquals("/storage/emulated/0/Download", granted.androidPathOf("/storage/emulated/0/Download"))
    }

    @Test fun linuxPrivatePathsMapToRootfsHostDirectory() {
        // 模型在 Linux 终端把附件解压到 /tmp 后，文件工具必须能找到同一文件。
        assertEquals(
            "/data/user/0/eta/files/terminal/debian/rootfs/tmp/agent_spec/Agent使用规范_1.2.md",
            chroot.androidPathOf("/tmp/agent_spec/Agent使用规范_1.2.md"),
        )
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/opt/tool/bin", chroot.androidPathOf("/opt/tool/bin"))
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/root", chroot.androidPathOf("/root"))
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/home/user/文件.txt", chroot.androidPathOf("/home/user/文件.txt"))
        assertTrue(chroot.isLinuxPrivatePath("/tmp/agent_spec"))
        assertTrue(isLinuxOnlyPath("/tmp/agent_spec"))
        assertTrue(isLinuxOnlyPath("/root/.bashrc"))
        assertFalse(isLinuxOnlyPath("/storage/emulated/0/Download"))
        assertFalse(isLinuxOnlyPath("/etc/hosts"))
        assertFalse(isLinuxOnlyPath("/data/local/tmp/eta"))
    }

    @Test fun rootfsHostPathMapsBackToGuestPath() {
        assertEquals("/tmp/agent_spec/a.md", chroot.linuxPathOf("/data/user/0/eta/files/terminal/debian/rootfs/tmp/agent_spec/a.md"))
        assertEquals("/root/app", chroot.linuxPathOf("/data/data/eta/files/terminal/debian/rootfs/root/app"))
        assertEquals("/", chroot.linuxPathOf("/data/user/0/eta/files/terminal/debian/rootfs"))
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs", chroot.androidPathOf("/"))
    }

    @Test fun sharedStorageMapsBothWays() {
        val granted = proot.copy(sharedMounts = emptyList(), publicStorageGranted = true)
        assertEquals("/storage/emulated/0/Download/报告.zip", granted.linuxPathOf("/storage/emulated/0/Download/报告.zip"))
        assertEquals("/storage/emulated/0/Download/报告.zip", granted.androidPathOf("/storage/emulated/0/Download/报告.zip"))
        assertEquals("/storage/emulated/0/Download", granted.androidPathOf("/sdcard/Download"))
        assertEquals("/storage/emulated/0/Download", granted.androidPathOf("/storage/self/primary/Download"))
        assertEquals("/storage/emulated/0/Download", granted.linuxPathOf("/storage/self/primary/Download"))
        assertEquals("/sdcard/Download", chroot.androidPathOf("/sdcard/Download"))
        assertEquals("/storage/emulated/0/Download", chroot.linuxPathOf("/storage/emulated/0/Download"))
    }

    @Test fun omittedEnvironmentAutoSelectsLinuxForLinuxOnlyPaths() {
        val resolved = chroot.resolveToolPath(
            requestedPath = "/tmp/agent_spec/Agent使用规范_1.2.md",
            environmentExplicit = false,
            requestedLinux = false,
        )
        assertTrue(resolved.linux)
        assertTrue(resolved.autoSelectedLinux)
        assertEquals("/tmp/agent_spec/Agent使用规范_1.2.md", resolved.path)

        val android = chroot.resolveToolPath("/storage/emulated/0/Download/a.zip", false, false)
        assertFalse(android.linux)
        assertFalse(android.autoSelectedLinux)
    }

    @Test fun explicitAndroidTranslatesLinuxPathToRootfsHost() {
        val resolved = chroot.resolveToolPath("/tmp/agent_spec/a.md", environmentExplicit = true, requestedLinux = false)
        assertFalse(resolved.linux)
        assertTrue(resolved.translated)
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/tmp/agent_spec/a.md", resolved.path)
    }

    @Test fun explicitLinuxTranslatesAndroidHostPaths() {
        // PRoot：附件导入路径在 Linux 中是 /workspace/imports/...
        val imported = proot.resolveToolPath(
            "/data/user/0/eta/files/terminal-user/workspace/imports/uuid/Agent使用规范_1.2_1205_053637.zip",
            environmentExplicit = true,
            requestedLinux = true,
        )
        assertTrue(imported.linux)
        assertTrue(imported.translated)
        assertEquals("/workspace/imports/uuid/Agent使用规范_1.2_1205_053637.zip", imported.path)

        // chroot：工作区宿主目录换算为 /workspace，私有 imports 未挂载则保留原路径并说明。
        val workspace = chroot.resolveToolPath("/data/local/tmp/eta/repo/a.md", true, true)
        assertEquals("/workspace/repo/a.md", workspace.path)
        val unmounted = chroot.resolveToolPath(
            "/data/user/0/eta/files/terminal-user/workspace/imports/uuid/a.zip", true, true,
        )
        assertEquals("/data/user/0/eta/files/terminal-user/workspace/imports/uuid/a.zip", unmounted.path)
        assertTrue(unmounted.note!!.contains("未挂载"))
    }

    @Test fun explicitIdentityMismatchKeepsAndroidAndTranslates() {
        // chroot 的 Linux 身份是 root；显式 identity=user 时不切换环境，换算宿主路径访问。
        val resolved = chroot.resolveToolPath(
            "/tmp/a.md", environmentExplicit = false, requestedLinux = false,
            identityExplicit = true, requestedIdentity = "user",
        )
        assertFalse(resolved.linux)
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/tmp/a.md", resolved.path)
    }

    @Test fun linuxNotReadyDoesNotAutoSelectLinux() {
        val resolved = chroot.resolveToolPath(
            "/root/private", environmentExplicit = false, requestedLinux = false, linuxReady = false,
        )
        assertFalse(resolved.linux)
        assertFalse(resolved.autoSelectedLinux)
    }

    @Test fun cwdTranslatesBetweenNamespaces() {
        assertEquals("/workspace/repo", chroot.translateCwd("/data/local/tmp/eta/repo", linux = true))
        assertEquals("/tmp/agent_spec", chroot.translateCwd("/tmp/agent_spec", linux = true))
        assertEquals(
            "/data/user/0/eta/files/terminal/debian/rootfs/tmp/agent_spec",
            chroot.translateCwd("/tmp/agent_spec", linux = false),
        )
        assertEquals("/etc", chroot.translateCwd("/etc", linux = true))
        assertEquals("relative/dir", chroot.translateCwd("relative/dir", linux = true))
        assertNull(chroot.translateCwd(null, linux = true))
    }
}
