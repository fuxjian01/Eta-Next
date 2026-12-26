package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts

/*
 * Android 宿主路径与 Linux 路径的双向换算，是两个环境间路径对应关系的唯一来源。
 * 匹配优先级：共享文件夹 → 工作区 → 共享存储（chroot 另含 /sdcard 与 /data/local/tmp）→ rootfs 内部路径。
 * 只做词法换算，不访问磁盘，也不解析符号链接。
 */

private const val SHARED_STORAGE = "/storage/emulated/0"
private const val SDCARD = "/sdcard"
private const val STORAGE_SELF_PRIMARY = "/storage/self/primary"
private const val LOCAL_TMP = "/data/local/tmp"
private val MOUNTS_DIR = SharedFolderMounts.LINUX_MOUNTS_ROOT.removePrefix("${TerminalRuntime.LINUX_WORKSPACE_PATH}/")
private val LINUX_PSEUDO_ROOTS = listOf("/proc", "/sys", "/dev")

/**
 * 只存在于 Linux rootfs、Android 宿主没有同名目录的顶层路径。
 * 模型在 Linux 终端解压到 /tmp 后常忘记给文件工具传 environment=linux；
 * 这类路径出现时可无歧义判定它属于 Linux 命名空间。/etc、/dev、/proc、/sys、
 * /mnt、/data、/storage 两边都有，不在此列。
 */
internal val LINUX_ONLY_ROOTS = listOf(
    TerminalRuntime.LINUX_WORKSPACE_PATH, "/tmp", "/root", "/home", "/opt",
    "/usr", "/var", "/srv", "/bin", "/sbin", "/lib", "/lib64",
)

/** 路径是否无歧义属于 Linux 命名空间（词法判断，不访问磁盘）。 */
internal fun isLinuxOnlyPath(path: String): Boolean {
    val normalized = SharedFolderMounts.normalizeSourcePath(path) ?: return false
    return LINUX_ONLY_ROOTS.any(normalized::isWithin)
}

/** /data/data/<pkg>/... 是 /data/user/0/<pkg>/... 的符号链接别名，统一到后者再匹配。 */
private fun canonicalAndroidAlias(path: String): String =
    if (path.startsWith("/data/data/")) "/data/user/0/" + path.removePrefix("/data/data/") else path

/** Android 路径在 Linux 中的可见位置；不可见时返回 null（需配置共享文件夹）。 */
internal fun TerminalExecutionContext.linuxPathOf(androidPath: String): String? {
    val path = SharedFolderMounts.normalizeSourcePath(canonicalAndroidAlias(androidPath.trim())) ?: return null
    // rootfs 宿主目录本身就是 Linux 根目录，其下路径去掉 rootfs 前缀即 guest 路径。
    val rootfs = linuxRootfsPath?.let(SharedFolderMounts::normalizeSourcePath)
    if (rootfs != null && path.isWithin(rootfs)) {
        return path.removePrefix(rootfs).ifEmpty { "/" }
    }
    sharedMounts
        .mapNotNull { mount -> SharedFolderMounts.normalizeSourcePath(mount.sourcePath)?.let { it to mount.name } }
        .filter { (source, _) -> path.isWithin(source) }
        .maxByOrNull { (source, _) -> source.length }
        ?.let { (source, name) -> return "${SharedFolderMounts.LINUX_MOUNTS_ROOT}/$name${path.removePrefix(source)}" }
    val hostWorkspace = SharedFolderMounts.normalizeSourcePath(linuxHostWorkspacePath)
    if (hostWorkspace != null && path.isWithin(hostWorkspace)) {
        val suffix = path.removePrefix(hostWorkspace)
        // 宿主侧 mounts 子目录只是 chroot 挂载点，真实内容在各共享文件夹的源目录。
        if (suffix.removePrefix("/").isWithin(MOUNTS_DIR)) return null
        return linuxWorkspacePath + suffix
    }
    val chroot = linuxBackend == LinuxExecutionBackend.CHROOT
    return when {
        path.isWithin(SHARED_STORAGE) -> path.takeIf { sharedStorageVisible }
        path.isWithin(STORAGE_SELF_PRIMARY) ->
            (SHARED_STORAGE + path.removePrefix(STORAGE_SELF_PRIMARY)).takeIf { sharedStorageVisible }
        path.isWithin(SDCARD) -> if (chroot) path else (SHARED_STORAGE + path.removePrefix(SDCARD)).takeIf { sharedStorageVisible }
        chroot && !linuxRootfsPath.isNullOrBlank() && path.isWithin(LOCAL_TMP) -> path
        else -> null
    }
}

/**
 * Linux 路径对应的 Android 宿主路径。rootfs 内部路径（如 /root）换算为 rootfs 宿主目录，
 * chroot 下需 Root 身份访问；未配置的共享文件夹与伪文件系统返回 null。
 */
internal fun TerminalExecutionContext.androidPathOf(linuxPath: String): String? {
    if (linuxPath.trim() == "/") {
        return linuxRootfsPath?.let(SharedFolderMounts::normalizeSourcePath)
    }
    val path = SharedFolderMounts.normalizeSourcePath(linuxPath) ?: return null
    if (path.isWithin(SharedFolderMounts.LINUX_MOUNTS_ROOT)) {
        val rest = path.removePrefix(SharedFolderMounts.LINUX_MOUNTS_ROOT).removePrefix("/")
        val name = rest.substringBefore('/').takeIf { it.isNotEmpty() } ?: return null
        val source = sharedMounts.firstOrNull { it.name == name }
            ?.let { SharedFolderMounts.normalizeSourcePath(it.sourcePath) }
            ?: return null
        return source + rest.removePrefix(name)
    }
    if (path.isWithin(linuxWorkspacePath)) {
        val hostWorkspace = SharedFolderMounts.normalizeSourcePath(linuxHostWorkspacePath) ?: return null
        return hostWorkspace + path.removePrefix(linuxWorkspacePath)
    }
    val chroot = linuxBackend == LinuxExecutionBackend.CHROOT
    if (path.isWithin(SHARED_STORAGE) && sharedStorageVisible) return path
    if (path.isWithin(STORAGE_SELF_PRIMARY) && sharedStorageVisible) {
        return SHARED_STORAGE + path.removePrefix(STORAGE_SELF_PRIMARY)
    }
    if (chroot && (path.isWithin(SDCARD) || path.isWithin(LOCAL_TMP))) return path
    // PRoot 只 bind 了 /storage/emulated/0 本身，guest 里的 /sdcard 若指向共享存储，
    // 宿主对应位置是共享存储；未授予所有文件访问时 /sdcard 只是 rootfs 内的普通目录。
    if (!chroot && path.isWithin(SDCARD) && sharedStorageVisible) {
        return SHARED_STORAGE + path.removePrefix(SDCARD)
    }
    if (LINUX_PSEUDO_ROOTS.any(path::isWithin)) return null
    val rootfs = linuxRootfsPath?.takeIf { it.isNotBlank() } ?: return null
    return SharedFolderMounts.normalizeSourcePath(rootfs + path)
}

/** Linux 路径是否位于 rootfs 内部，即在 Android 侧没有共享入口、只能经 rootfs 宿主目录访问。 */
internal fun TerminalExecutionContext.isLinuxPrivatePath(linuxPath: String): Boolean {
    val path = SharedFolderMounts.normalizeSourcePath(linuxPath) ?: return false
    val androidPath = androidPathOf(path) ?: return false
    val rootfs = linuxRootfsPath?.let(SharedFolderMounts::normalizeSourcePath) ?: return false
    return androidPath.isWithin(rootfs)
}

/**
 * 文件工具一次调用的路径解析结果：实际执行环境与实际尝试的路径。
 * [autoSelectedLinux] 表示调用方未指定 environment、按 Linux 专有路径自动选了 Linux；
 * [translated] 表示路径已在两个命名空间之间换算；[note] 给报错信息补充换算说明。
 */
internal data class ToolPathResolution(
    val linux: Boolean,
    val path: String,
    val requestedPath: String,
    val autoSelectedLinux: Boolean = false,
    val translated: Boolean = false,
    val note: String? = null,
)

/**
 * 把模型给出的路径解析到实际执行环境，避免两种命名空间混用时直接报“文件不存在”：
 * - 未指定 environment 且路径是 Linux 专有路径（/tmp、/root、/workspace 等）→ 自动按 Linux 执行，
 *   身份随之取 Linux 后端身份；若调用方显式指定了与 Linux 后端不兼容的 identity，
 *   则不切换环境，改把路径换算为 rootfs 宿主路径在 Android 侧以该身份访问。
 * - 显式 environment=android 但路径是 Linux 专有路径 → 换算为 rootfs 宿主路径。
 * - 显式 environment=linux 但路径是 Android 宿主路径（附件导入路径、工作区宿主目录、
 *   rootfs 宿主目录、/sdcard 等）→ 换算为 Linux 内可见路径；不可见时保留原路径并在
 *   [ToolPathResolution.note] 说明原因，供报错时提示先复制到工作区/共享存储。
 * 相对路径与 ~/ 路径不做判定，沿用所选（或默认）环境。
 */
internal fun TerminalExecutionContext.resolveToolPath(
    requestedPath: String,
    environmentExplicit: Boolean,
    requestedLinux: Boolean,
    identityExplicit: Boolean = false,
    requestedIdentity: String? = null,
    linuxReady: Boolean = true,
): ToolPathResolution {
    val path = requestedPath
    if (!path.startsWith('/')) return ToolPathResolution(requestedLinux, path, path)
    if (isLinuxOnlyPath(path)) {
        return when {
            requestedLinux -> ToolPathResolution(linux = true, path = path, requestedPath = path)
            environmentExplicit || !linuxReady -> {
                val host = androidPathOf(path)
                if (host != null) {
                    ToolPathResolution(
                        linux = false, path = host, requestedPath = path, translated = true,
                        note = "Linux 路径已换算为 Android 宿主路径 $host",
                    )
                } else {
                    ToolPathResolution(
                        linux = false, path = path, requestedPath = path,
                        note = "该路径属于 Linux 环境，但 Linux 环境尚未安装，无法换算；请先在设置中安装 Linux 环境",
                    )
                }
            }
            identityExplicit && requestedIdentity != null && requestedIdentity != linuxIdentity -> {
                val host = androidPathOf(path)
                if (host != null) {
                    ToolPathResolution(
                        linux = false, path = host, requestedPath = path, translated = true,
                        note = "Linux 路径已换算为 Android 宿主路径 $host，以显式 identity=$requestedIdentity 访问",
                    )
                } else {
                    ToolPathResolution(linux = true, path = path, requestedPath = path, autoSelectedLinux = true)
                }
            }
            else -> ToolPathResolution(
                linux = true, path = path, requestedPath = path, autoSelectedLinux = true,
                note = "未指定 environment，按 Linux 专有路径自动使用 environment=linux",
            )
        }
    }
    if (requestedLinux) {
        val guest = linuxPathOf(path)
        return when {
            guest == null -> ToolPathResolution(
                linux = true, path = path, requestedPath = path,
                // /etc 等两边都有的路径在 Linux 内按 guest 路径解释，不预设它是宿主路径。
                note = if (path.startsWith("/data/") || path.startsWith("/storage/") || path.startsWith("/sdcard")) {
                    "该 Android 宿主路径未挂载到 Linux 环境（不在工作区、共享文件夹与共享存储内），" +
                        "Linux 内不存在同名文件；请改用 environment=android，或先把文件复制到工作区/共享存储再在 Linux 中操作"
                } else {
                    null
                },
            )
            guest != SharedFolderMounts.normalizeSourcePath(path) -> ToolPathResolution(
                linux = true, path = guest, requestedPath = path, translated = true,
                note = "Android 宿主路径已换算为 Linux 路径 $guest",
            )
            else -> ToolPathResolution(linux = true, path = path, requestedPath = path)
        }
    }
    return ToolPathResolution(linux = false, path = path, requestedPath = path)
}

/**
 * 把 cwd 换算到目标环境；无法换算时原样返回（/etc 等两边都有的路径按目标环境解释，
 * 真正不存在时由 cd/文件操作如实报错）。相对路径与 ~/ 原样返回，空白返回 null。
 */
internal fun TerminalExecutionContext.translateCwd(cwd: String?, linux: Boolean): String? {
    val raw = cwd?.takeIf { it.isNotBlank() } ?: return null
    if (!raw.startsWith('/')) return raw
    return if (linux) {
        if (isLinuxOnlyPath(raw)) raw else linuxPathOf(raw) ?: raw
    } else {
        if (isLinuxOnlyPath(raw)) androidPathOf(raw) ?: raw else raw
    }
}

private fun String.isWithin(base: String): Boolean = this == base || startsWith("$base/")
