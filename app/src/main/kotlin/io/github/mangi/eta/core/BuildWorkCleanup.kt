package io.github.mangi.eta.core

import java.io.File
import java.nio.file.Files

/**
 * 构建工作目录残留清理（用户 2026-12-20 定版）：
 * Next Agent 在手机上构建时解压到共享存储的 buildwork 等目录，
 * 用完必须自动删除，成功、失败、取消都要清，手机不留残留。
 *
 * 只删确切命名的已知构建临时目录，绝不扩大到用户其他文件；
 * 符号链接只删链接本身，不跟随删除目标。
 */
object BuildWorkCleanup {

    /** 共享存储根下已知的构建临时目录名（确切匹配，不做模糊删除）。 */
    internal val KNOWN_DIR_NAMES = listOf(
        "buildwork",
        ".buildwork",
        "build-work",
        "next-buildwork",
    )

    private val SHARED_ROOTS = listOf("/storage/emulated/0", "/sdcard")

    /** 后台清理，不阻塞启动/任务收尾；失败静默，下次启动再清。 */
    fun cleanupAsync() {
        Thread({
            runCatching { cleanup() }
        }, "next-buildwork-cleanup").apply { isDaemon = true }.start()
    }

    /** 同步清理，返回实际删掉的路径（单测与日志用）。 */
    internal fun cleanup(roots: List<File> = SHARED_ROOTS.map(::File)): List<String> {
        val deleted = mutableListOf<String>()
        // /sdcard 与 /storage/emulated/0 是同一目录，按规范路径去重避免重复处理。
        val seen = mutableSetOf<String>()
        for (root in roots) {
            for (name in KNOWN_DIR_NAMES) {
                val target = File(root, name)
                val key = runCatching { target.canonicalPath }.getOrElse { target.absolutePath }
                if (!seen.add(key)) continue
                if (deleteTarget(target)) deleted += target.absolutePath
            }
        }
        return deleted
    }

    private fun deleteTarget(target: File): Boolean {
        return runCatching {
            if (Files.isSymbolicLink(target.toPath())) {
                Files.deleteIfExists(target.toPath())
            } else if (target.isDirectory) {
                target.deleteRecursively()
            } else if (target.exists()) {
                // 同名普通文件不是构建目录，不动用户文件。
                false
            } else {
                false
            }
        }.getOrDefault(false)
    }
}
