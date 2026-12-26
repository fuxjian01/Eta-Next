package io.github.mangi.eta.agent.terminal

import android.content.Context
import java.io.File
import org.json.JSONObject
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfiles
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.linux.linuxApkAnalysisReady
import io.github.mangi.eta.agent.terminal.linux.linuxPackageProfileReady
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository

/** 同一次运行固定目录和 Linux 环境；Android 默认身份根据已确认的授权选择。 */
internal data class TerminalExecutionContext(
    val linuxEnvironment: TerminalEnvironment,
    val linuxRootfsPath: String?,
    val userWorkspacePath: String = TerminalRuntime.userWorkspacePath,
    val sharedMounts: List<SharedFolderMount> = emptyList(),
    val projectAndroidCwd: String? = null,
    val projectLinuxCwd: String? = null,
    /** 所有文件访问权限；null 表示按当前系统授权实时判断，只在换算 PRoot 共享存储路径时读取。 */
    val publicStorageGranted: Boolean? = null,
) {
    init {
        require(linuxEnvironment.isLinux)
    }

    val linuxBackend: LinuxExecutionBackend
        get() = LinuxEnvironmentPaths.backendOf(linuxRootfsPath)

    val linuxIdentity: String
        get() = if (linuxBackend == LinuxExecutionBackend.PROOT) "user" else "root"

    val linuxWorkspacePath: String
        get() = TerminalRuntime.LINUX_WORKSPACE_PATH

    /** Linux 中能否看到宿主共享存储：chroot 始终挂载，PRoot 仅在授予所有文件访问权限后挂载。 */
    val sharedStorageVisible: Boolean
        get() = linuxBackend == LinuxExecutionBackend.CHROOT || (publicStorageGranted ?: TerminalRuntime.publicStorageGranted)

    val effectiveLinuxCwd: String
        get() = projectLinuxCwd?.takeIf { it.isNotBlank() } ?: linuxWorkspacePath

    /** Linux /workspace 绑定的宿主物理目录：chroot 为 Root 工作区，PRoot 或未配置 Linux 时为 App 私有工作区。 */
    val linuxHostWorkspacePath: String
        get() = if (linuxBackend == LinuxExecutionBackend.CHROOT && !linuxRootfsPath.isNullOrBlank()) {
            TerminalRuntime.ROOT_WORKSPACE_PATH
        } else {
            userWorkspacePath
        }

    /**
     * Android Shell 的默认工作区。Root 身份与 Linux /workspace 共用同一物理目录，
     * 两个环境始终看到同一份文件；App 身份无权访问 Root 工作区，只能使用私有工作区。
     */
    fun androidWorkspaceFor(identity: String): String =
        if (identity == "root") linuxHostWorkspacePath else userWorkspacePath

    fun androidCwdFor(identity: String): String =
        projectAndroidCwd?.takeIf { it.isNotBlank() } ?: androidWorkspaceFor(identity)

    val linuxReady: Boolean
        get() = LinuxEnvironmentPaths.rootfsReady(linuxRootfsPath)

    val linuxCommonToolsReady: Boolean
        get() = AlpineEnvironmentPaths.commonToolsReady(linuxRootfsPath)

    val linuxInstalledProfiles: List<String>
        get() {
            if (!linuxReady || linuxRootfsPath.isNullOrBlank()) return emptyList()
            val rootfs = File(linuxRootfsPath)
            return buildList {
                LinuxPackageProfiles.ALL.forEach { profile ->
                    if (linuxPackageProfileReady(rootfs, profile)) add(profile.id)
                }
                if (linuxApkAnalysisReady(rootfs)) add(APK_ANALYSIS_PROFILE_ID)
            }
        }

    fun identityFor(environment: TerminalEnvironment, rootAvailable: Boolean): String =
        if (environment.isLinux) linuxIdentity else if (rootAvailable) "root" else "user"

    fun description(rootAvailable: Boolean): String = buildString {
        val androidIdentity = identityFor(TerminalEnvironment.ANDROID, rootAvailable)
        val androidCwd = androidCwdFor(androidIdentity)
        append("本次运行的命令和文件工具共用默认执行上下文。")
        append("environment=linux 使用已选择的 ")
        append(linuxEnvironment.wireName)
        append("，backend=")
        append(linuxBackend.wireName)
        append("，identity=")
        append(linuxIdentity)
        append("，ready=")
        append(linuxReady)
        append("，common_tools=")
        append(linuxCommonToolsReady)
        append("，profiles=")
        append(linuxInstalledProfiles.ifEmpty { listOf("none") }.joinToString("/"))
        append("，默认 cwd=")
        append(JSONObject.quote(effectiveLinuxCwd))
        if (!projectLinuxCwd.isNullOrBlank()) append("（项目目录）")
        append("。environment=android（工具默认）identity=")
        append(androidIdentity)
        append("，默认 cwd=")
        append(JSONObject.quote(androidCwd))
        if (!projectAndroidCwd.isNullOrBlank()) append("（项目目录）")
        append("；已授权 Root 时直接使用 Root，未确认授权时使用 App 身份，identity=user 可显式选择普通身份。\n")
        append("工作区：Linux ")
        append(JSONObject.quote(linuxWorkspacePath))
        append(" 与 Android ")
        append(JSONObject.quote(linuxHostWorkspacePath))
        append(" 是同一物理文件夹（bind mount，双向实时同步）")
        if (linuxHostWorkspacePath != userWorkspacePath) {
            append("，Android 侧需 Root 身份访问；identity=user 的默认目录是 App 私有工作区 ")
            append(JSONObject.quote(userWorkspacePath))
            append("，与工作区不互通")
        }
        append("。")
        if (sharedMounts.isEmpty()) {
            append("当前未配置共享文件夹（/workspace/mounts 仅在配置后出现）。")
        } else {
            append("共享文件夹（Linux 挂载点 <-> Android 源目录，同一物理文件夹，Android 侧请使用源目录）：")
            append(
                sharedMounts.joinToString("，") { mount ->
                    "${JSONObject.quote("${SharedFolderMounts.LINUX_MOUNTS_ROOT}/${mount.name}")} <-> ${JSONObject.quote(mount.sourcePath)}"
                },
            )
            append("。")
        }
        if (linuxBackend == LinuxExecutionBackend.CHROOT) {
            append("chroot 下宿主 \"/storage/emulated/0\"（及符号链接 \"/sdcard\"）与 \"/data/local/tmp\" 已挂载至 Linux 同路径。")
        } else {
            append("PRoot 下若已授予所有文件访问权限，宿主 \"/storage/emulated/0\" 也会挂载至 Linux 同路径。")
        }
        append("Linux 专有路径（/tmp、/root、/home、/opt、/usr、/var、/workspace 等）只在 Linux 内存在，")
        append("Android 宿主没有同名目录：在 Linux 终端解压或生成的文件（例如 /tmp 下）要用文件工具读取时传 environment=\"linux\"；")
        append("文件工具省略 environment 时会按这类路径自动选 Linux，显式 environment=\"android\" 时会自动换算到 rootfs 宿主路径，")
        append("显式 environment=\"linux\" 收到 Android 宿主路径（工作区宿主目录、共享文件夹源目录、/storage/emulated/0、/sdcard）时也会自动换算。")
        append("终端 command 字符串内的路径不会被改写，必须自己写目标环境内的路径；只有 cwd 参数会换算。")
        append("用户附件给出的路径是 Android 宿主路径：导入副本位于 ")
        append(JSONObject.quote("$userWorkspacePath/imports"))
        if (linuxBackend == LinuxExecutionBackend.CHROOT) {
            append("，该私有目录未挂载进 chroot Linux，Linux 终端里不存在这个路径；")
            append("要在 Linux 中解压/处理附件，先用 environment=\"android\" 把附件复制到工作区宿主目录 ")
            append(JSONObject.quote(linuxHostWorkspacePath))
            append(" 或共享存储，再在 Linux 中用 /workspace 或 /storage/emulated/0 下的对应路径操作。")
        } else {
            append("，在 Linux 中对应 \"/workspace/imports\"（同一物理文件夹），Linux 终端里请用 /workspace/imports 下的路径，不要用 Android 宿主路径。")
        }
        append("解压附件优先解到 /workspace 下（双侧同一文件），解到 /tmp 的文件只能在 Linux 内访问。")
        append("中文文件名全程按 UTF-8 传递；若 zip 条目是 GBK 编码且解压后文件名乱码，改用 unzip -O GBK（或 python zipfile 指定编码）重新解压，不要拿乱码名去读文件。")
    }

    companion object {
        private const val APK_ANALYSIS_PROFILE_ID = "apk_analysis"

        fun capture(context: Context): TerminalExecutionContext {
            val appContext = context.applicationContext
            val environment = LinuxEnvironmentSettingsRepository.current(appContext).terminalEnvironment
            return TerminalExecutionContext(
                linuxEnvironment = environment,
                linuxRootfsPath = LinuxEnvironmentPaths.rootfsDir(
                    appContext,
                    checkNotNull(environment.linuxDistribution),
                ).absolutePath,
                sharedMounts = SharedFolderMounts.current(),
            )
        }
    }
}
