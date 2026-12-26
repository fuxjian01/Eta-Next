/*
 * Adapted from Maple Code (GPL-3.0), itself based on Eta (GPL-3.0).
 * See LICENSE and assets/licenses/GPL-3.0.txt. Package adapted to Next.
 */
package io.github.mangi.eta.ui.state

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.StringRes
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentInstaller
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallProgress
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallResult
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallStage
import io.github.mangi.eta.agent.terminal.linux.ApkAnalysisInstallProgress
import io.github.mangi.eta.agent.terminal.linux.ApkAnalysisInstallResult
import io.github.mangi.eta.agent.terminal.linux.ApkAnalysisInstallStage
import io.github.mangi.eta.agent.terminal.linux.DebianEnvironmentInstaller
import io.github.mangi.eta.agent.terminal.linux.DebianInstallProgress
import io.github.mangi.eta.agent.terminal.linux.DebianInstallResult
import io.github.mangi.eta.agent.terminal.linux.DebianInstallStage
import io.github.mangi.eta.agent.terminal.linux.InstallFailure
import io.github.mangi.eta.agent.terminal.linux.InstallLogSink
import io.github.mangi.eta.agent.terminal.linux.LinuxApkAnalysisInstaller
import io.github.mangi.eta.agent.terminal.linux.LinuxReaInstaller
import io.github.mangi.eta.agent.terminal.linux.ReaInstallResult
import io.github.mangi.eta.agent.terminal.linux.ReaInstallStage
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfile
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfileInstaller
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfiles
import io.github.mangi.eta.agent.terminal.linux.PackageProfileInstallProgress
import io.github.mangi.eta.agent.terminal.linux.PackageProfileInstallResult
import io.github.mangi.eta.agent.terminal.linux.PackageProfileInstallStage
import io.github.mangi.eta.agent.terminal.linux.linuxApkAnalysisReady
import io.github.mangi.eta.agent.terminal.linux.linuxReaReady
import io.github.mangi.eta.agent.terminal.linux.linuxPackageProfileReady
import io.github.mangi.eta.agent.terminal.linux.InstallerShellRunner
import io.github.mangi.eta.agent.terminal.linux.failure
import io.github.mangi.eta.agent.terminal.terminalEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import java.io.File
import java.net.URI

/**
 * 生产环境的安装器：把 `agent/terminal/linux` 的各安装器统一成 [DependencyInstaller]。
 * 每次探测和安装都按当时的发行版与执行方式取 rootfs，切换执行方式后不会沿用旧目录。
 */
internal class LinuxDependencyInstaller(
    context: Context,
    private val id: DependencyTargetId,
) : DependencyInstaller {
    private val context = context.applicationContext
    private val distribution: LinuxDistribution get() = id.distribution
    private val backend: LinuxExecutionBackend
        get() = LinuxEnvironmentSettingsRepository.backend(context, distribution)
    private val rootfs: File get() = LinuxEnvironmentPaths.rootfsDir(context, distribution)

    /** PRoot 的 guest 进程是 App 的子进程，没有前台执行资格时随 App 被回收；chroot 沿用原行为。 */
    override val requiresForeground: Boolean get() = backend == LinuxExecutionBackend.PROOT

    override fun probe(): DependencyProbe {
        val root = rootfs
        if (!id.target.availableOn(distribution)) return DependencyProbe.Missing
        val ready = when (id.target) {
            DependencyTarget.BASE -> LinuxEnvironmentPaths.rootfsReady(root.absolutePath)
            DependencyTarget.BASE_TOOLS -> when (distribution) {
                LinuxDistribution.ALPINE -> AlpineEnvironmentPaths.commonToolsReady(root.absolutePath)
                LinuxDistribution.DEBIAN -> DebianEnvironmentInstaller.commonToolsReadyAt(root)
            }
            DependencyTarget.APK_ANALYSIS -> runCatching { linuxApkAnalysisReady(root) }.getOrDefault(false)
            DependencyTarget.REA -> runCatching { linuxReaReady(root) }.getOrDefault(false)
            else -> runCatching { linuxPackageProfileReady(root, profileOf(id.target)) }.getOrDefault(false)
        }
        if (!ready) return DependencyProbe.Missing
        val version = when (id.target) {
            DependencyTarget.BASE, DependencyTarget.BASE_TOOLS -> readBaseVersion(root)
            DependencyTarget.REA -> LinuxReaInstaller.VERSION
            else -> null
        }
        return DependencyProbe.Ready(version)
    }

    override suspend fun install(
        log: InstallLogSink,
        onProgress: suspend (DependencyInstallProgress) -> Unit,
    ): DependencyInstallOutcome = when (id.target) {
        DependencyTarget.BASE -> when (distribution) {
            LinuxDistribution.ALPINE -> AlpineEnvironmentInstaller(context)
                .installBase(log) { progress -> progress.toDependency()?.let { onProgress(it) } }
                .toOutcome()
            LinuxDistribution.DEBIAN -> DebianEnvironmentInstaller(context)
                .installBase(log) { progress -> progress.toDependency()?.let { onProgress(it) } }
                .toOutcome()
        }
        DependencyTarget.BASE_TOOLS -> when (distribution) {
            LinuxDistribution.ALPINE -> AlpineEnvironmentInstaller(context)
                .installTools(log) { progress -> progress.toDependency()?.let { onProgress(it) } }
                .toOutcome()
            LinuxDistribution.DEBIAN -> DebianEnvironmentInstaller(context)
                .installTools(log) { progress -> progress.toDependency()?.let { onProgress(it) } }
                .toOutcome()
        }
        DependencyTarget.APK_ANALYSIS -> LinuxApkAnalysisInstaller(context, distribution)
            .install(log) { progress -> progress.toDependency()?.let { onProgress(it) } }
.toOutcome()
        DependencyTarget.REA -> when (val result = LinuxReaInstaller(context, distribution).install(log) { progress ->
            onProgress(DependencyInstallProgress(
                stage = progress.stage.toDependency(),
                downloadedBytes = progress.downloadedBytes,
                totalBytes = progress.totalBytes,
                item = if (progress.stage == ReaInstallStage.DOWNLOADING) "REA / JADX MCP" else null,
                extractedEntries = progress.extractedEntries,
            ))
        }) {
            ReaInstallResult.Installed -> DependencyInstallOutcome.Succeeded(LinuxReaInstaller.VERSION)
            is ReaInstallResult.Failed -> failed(result.stage.toDependency(), dependencyFailureReason(context, result.stage.toDependency(), null, null, result.cause, DependencyTarget.REA))
        }
        else -> if (!id.target.availableOn(distribution)) {
            failed(DependencyInstallStage.CHECKING, context.getString(id.target.unavailableReasonRes(distribution)))
        } else {
            LinuxPackageProfileInstaller(context, distribution, profileOf(id.target))
                .install(log) { progress -> progress.toDependency()?.let { onProgress(it) } }
                .toOutcome()
        }
    }

    /**
     * 真卸载：包管理器移除该目标的包、删受管目录与完成标记，成功后 probe 必为 Missing。
     * 基础环境卸载删整个环境目录；基础工具只删标记与可选包（bash/coreutils 等系统必需包保留，
     * 否则环境直接砖掉且无法重装）。共享依赖包（如 curl 同时在基础与网络组）卸载时
     * 包管理器若拒绝则如实失败进日志，不假装成功。
     */
    override suspend fun uninstall(
        log: InstallLogSink,
        onProgress: suspend (DependencyInstallProgress) -> Unit,
    ): DependencyInstallOutcome {
        onProgress(DependencyInstallProgress(DependencyInstallStage.CHECKING))
        if (id.target == DependencyTarget.BASE) {
            val dir = LinuxEnvironmentPaths.environmentDir(context, distribution)
            log.line("remove " + dir.absolutePath)
            val removed = withContext(Dispatchers.IO) {
                !dir.exists() || dir.deleteRecursively()
            }
            return if (removed && probe() is DependencyProbe.Missing) {
                DependencyInstallOutcome.Succeeded(null)
            } else {
                failed(
                    DependencyInstallStage.INSTALLING_PACKAGES,
                    context.getString(R.string.linux_uninstall_failed, context.getString(id.target.titleRes)),
                )
            }
        }
        if (!LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath)) {
            // 环境已不在：清掉残留标记即视为已卸载。
            return DependencyInstallOutcome.Succeeded(null)
        }
        onProgress(DependencyInstallProgress(DependencyInstallStage.INSTALLING_PACKAGES))
        val script = uninstallScript()
        val result = InstallerShellRunner.run(
            command = script,
            timeoutSeconds = 600L,
            environment = distribution.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
            log = log,
            logLabel = "uninstall " + id.target.slug,
        )
        return if (result.exitCode == 0) {
            DependencyInstallOutcome.Succeeded(null)
        } else {
            failed(
                DependencyInstallStage.INSTALLING_PACKAGES,
                dependencyFailureReason(
                    context,
                    DependencyInstallStage.INSTALLING_PACKAGES,
                    null,
                    null,
                    result.failure(600L),
                ),
            )
        }
    }

    private fun uninstallScript(): String {
        val removePackages: (List<String>) -> String = { packages ->
            if (packages.isEmpty()) {
                ""
            } else {
                when (distribution) {
                    LinuxDistribution.ALPINE -> "apk del " + packages.joinToString(" ") + "\n"
                    LinuxDistribution.DEBIAN ->
                        "export DEBIAN_FRONTEND=noninteractive\n" +
                            "apt-get remove -y " + packages.joinToString(" ") + "\n"
                }
            }
        }
        val body = when (id.target) {
            DependencyTarget.BASE -> ""
            DependencyTarget.BASE_TOOLS ->
                // 只移除非系统必需的可选包与标记；bash/coreutils/ca-certificates 等保留保环境可重装。
                removePackages(
                    when (distribution) {
                        LinuxDistribution.ALPINE -> listOf("fd", "ripgrep", "jq", "rsync", "sqlite", "zip", "zstd")
                        LinuxDistribution.DEBIAN -> listOf("fd-find", "ripgrep", "jq", "rsync", "sqlite3", "zip", "zstd")
                    },
                ) + "rm -f /" + AlpineEnvironmentPaths.COMMON_TOOLS_MARKER + "\n"
            DependencyTarget.APK_ANALYSIS ->
                "rm -rf /opt/eta/apk-analysis\n" +
                    "rm -f /" + AlpineEnvironmentPaths.APK_ANALYSIS_MARKER + "\n"
            DependencyTarget.REA ->
                "rm -rf /opt/next/rea /opt/next/rea.previous\nrm -f /usr/local/bin/rea\n"
            DependencyTarget.PYTHON ->
                "rm -rf /opt/eta/python /opt/eta/uv /opt/eta/uv-tools\n" +
                    "rm -f /usr/local/bin/uv /usr/local/bin/uvx /usr/local/bin/python /usr/local/bin/python3\n" +
                    "rm -f /" + profileOf(id.target).markerName + "\n"
            DependencyTarget.NODE -> {
                val profile = profileOf(id.target)
                removePackages(profile.spec(distribution).packages) +
                    "rm -rf /opt/eta/node\n" +
                    "rm -f /usr/local/bin/node /usr/local/bin/npm /usr/local/bin/npx\n" +
                    "rm -f /" + profile.markerName + "\n"
            }
            else -> {
                val profile = profileOf(id.target)
                removePackages(profile.spec(distribution).packages) +
                    "rm -f /" + profile.markerName + "\n"
            }
        }
        return "set -e\n" + body
    }

    /** 写进日志开头的一行：发行版、执行方式、目标，便于对照是哪一次、装到了哪里。 */
    override fun describe(): String = listOf(
        distribution.label(context),
        context.getString(
            when (backend) {
                LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot
                LinuxExecutionBackend.CHROOT -> R.string.capability_linux_chroot
            },
        ),
        context.getString(id.target.titleRes),
    ).joinToString(" · ")

    private fun AlpineInstallResult.toOutcome(): DependencyInstallOutcome = when (this) {
        AlpineInstallResult.AlreadyReady -> DependencyInstallOutcome.Succeeded(readBaseVersion(rootfs))
        is AlpineInstallResult.BaseInstalled -> DependencyInstallOutcome.Succeeded(version)
        is AlpineInstallResult.ToolsInstalled -> DependencyInstallOutcome.Succeeded(version)
        AlpineInstallResult.BaseNotInstalled -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_base_required))
        is AlpineInstallResult.UnsupportedAbi -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_unsupported_abi, abi))
        AlpineInstallResult.RootUnavailable -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_root_unavailable))
        AlpineInstallResult.BusyBoxUnavailable -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_busybox_unavailable))
        AlpineInstallResult.EnvironmentUnavailable -> failed(DependencyInstallStage.CHECKING, environmentUnavailableReason())
        is AlpineInstallResult.Failed -> failed(stage.toDependency(), dependencyFailureReason(context, stage.toDependency(), code, message, cause))
    }

    private fun DebianInstallResult.toOutcome(): DependencyInstallOutcome = when (this) {
        DebianInstallResult.AlreadyReady -> DependencyInstallOutcome.Succeeded(readBaseVersion(rootfs))
        is DebianInstallResult.BaseInstalled -> DependencyInstallOutcome.Succeeded(version)
        is DebianInstallResult.ToolsInstalled -> DependencyInstallOutcome.Succeeded(version)
        DebianInstallResult.BaseNotInstalled -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_base_required))
        is DebianInstallResult.UnsupportedAbi -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_unsupported_abi, abi))
        DebianInstallResult.RootUnavailable -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_root_unavailable))
        DebianInstallResult.BusyBoxUnavailable -> failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_busybox_unavailable))
        DebianInstallResult.EnvironmentUnavailable -> failed(DependencyInstallStage.CHECKING, environmentUnavailableReason())
        is DebianInstallResult.Failed -> failed(stage.toDependency(), dependencyFailureReason(context, stage.toDependency(), code, message, cause))
    }

    private fun PackageProfileInstallResult.toOutcome(): DependencyInstallOutcome = when (this) {
        PackageProfileInstallResult.AlreadyReady, PackageProfileInstallResult.Installed ->
            DependencyInstallOutcome.Succeeded(null)
        PackageProfileInstallResult.EnvironmentNotReady ->
            failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_base_required))
        is PackageProfileInstallResult.DependencyMissing -> failed(
            DependencyInstallStage.CHECKING,
            context.getString(
                R.string.linux_profile_dependency_missing,
                DependencyTarget.entries.firstOrNull { it.slug == profileId }
                    ?.let { context.getString(it.titleRes) }
                    ?: profileId,
            ),
        )
        PackageProfileInstallResult.Unsupported ->
            failed(DependencyInstallStage.CHECKING, context.getString(id.target.unavailableReasonRes(distribution)))
        is PackageProfileInstallResult.Failed ->
            failed(stage.toDependency(), dependencyFailureReason(context, stage.toDependency(), null, null, cause))
    }

    private fun ApkAnalysisInstallResult.toOutcome(): DependencyInstallOutcome = when (this) {
        ApkAnalysisInstallResult.AlreadyReady, ApkAnalysisInstallResult.Installed ->
            DependencyInstallOutcome.Succeeded(null)
        ApkAnalysisInstallResult.EnvironmentNotReady ->
            failed(DependencyInstallStage.CHECKING, context.getString(R.string.linux_base_required))
        is ApkAnalysisInstallResult.InsufficientSpace -> failed(
            DependencyInstallStage.CHECKING,
            context.getString(
                R.string.linux_insufficient_space,
                Formatter.formatShortFileSize(context, requiredBytes),
                Formatter.formatShortFileSize(context, availableBytes),
            ),
        )
        is ApkAnalysisInstallResult.Failed ->
            failed(stage.toDependency(), dependencyFailureReason(context, stage.toDependency(), null, null, cause))
    }

    private fun environmentUnavailableReason(): String = context.getString(
        if (backend == LinuxExecutionBackend.PROOT) {
            R.string.next_dependencies_reason_proot_missing
        } else {
            R.string.linux_environment_unavailable
        },
    )

    private fun failed(stage: DependencyInstallStage, reason: String) = DependencyInstallOutcome.Failed(stage, reason)

    private companion object {
        fun profileOf(target: DependencyTarget): LinuxPackageProfile = when (target) {
            DependencyTarget.PYTHON -> LinuxPackageProfiles.PYTHON
            DependencyTarget.NODE -> LinuxPackageProfiles.NODE
            DependencyTarget.SSH -> LinuxPackageProfiles.SSH
            DependencyTarget.DEVELOPMENT -> LinuxPackageProfiles.DEVELOPMENT
            DependencyTarget.GIT -> LinuxPackageProfiles.GIT
            DependencyTarget.NATIVE_TOOLS -> LinuxPackageProfiles.NATIVE_TOOLS
            DependencyTarget.ANDROID_BUILD -> LinuxPackageProfiles.ANDROID_BUILD
            DependencyTarget.BASE, DependencyTarget.BASE_TOOLS, DependencyTarget.APK_ANALYSIS, DependencyTarget.REA ->
                error("not a package profile: $target")
        }

        /** 基础环境的版本写在安装器的完成标记里（Alpine 3.24.1、Debian 13）。 */
        fun readBaseVersion(rootfs: File): String? = runCatching {
            File(rootfs, LinuxEnvironmentPaths.READY_MARKER).useLines { lines ->
                lines.firstOrNull { it.startsWith("version=") }?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }
}

private fun AlpineInstallStage.toDependency(): DependencyInstallStage = when (this) {
    AlpineInstallStage.CHECKING -> DependencyInstallStage.CHECKING
    AlpineInstallStage.DOWNLOADING -> DependencyInstallStage.DOWNLOADING
    AlpineInstallStage.EXTRACTING -> DependencyInstallStage.EXTRACTING
    AlpineInstallStage.INSTALLING_TOOLS, AlpineInstallStage.COMPLETE -> DependencyInstallStage.INSTALLING_PACKAGES
}

private fun DebianInstallStage.toDependency(): DependencyInstallStage = when (this) {
    DebianInstallStage.CHECKING -> DependencyInstallStage.CHECKING
    DebianInstallStage.DOWNLOADING -> DependencyInstallStage.DOWNLOADING
    DebianInstallStage.EXTRACTING -> DependencyInstallStage.EXTRACTING
    DebianInstallStage.INSTALLING_TOOLS, DebianInstallStage.COMPLETE -> DependencyInstallStage.INSTALLING_PACKAGES
}

private fun PackageProfileInstallStage.toDependency(): DependencyInstallStage = when (this) {
    PackageProfileInstallStage.CHECKING -> DependencyInstallStage.CHECKING
    PackageProfileInstallStage.DOWNLOADING -> DependencyInstallStage.DOWNLOADING
    PackageProfileInstallStage.INSTALLING, PackageProfileInstallStage.COMPLETE -> DependencyInstallStage.INSTALLING_PACKAGES
}

private fun ApkAnalysisInstallStage.toDependency(): DependencyInstallStage = when (this) {
    ApkAnalysisInstallStage.CHECKING -> DependencyInstallStage.CHECKING
    ApkAnalysisInstallStage.DOWNLOADING -> DependencyInstallStage.DOWNLOADING
    ApkAnalysisInstallStage.PREPARING -> DependencyInstallStage.PREPARING
    ApkAnalysisInstallStage.INSTALLING_JAVA -> DependencyInstallStage.INSTALLING_JAVA
    ApkAnalysisInstallStage.ACTIVATING -> DependencyInstallStage.ACTIVATING
    ApkAnalysisInstallStage.VERIFYING, ApkAnalysisInstallStage.COMPLETE -> DependencyInstallStage.VERIFYING
}

private fun ReaInstallStage.toDependency(): DependencyInstallStage = when (this) {
    ReaInstallStage.CHECKING -> DependencyInstallStage.CHECKING
    ReaInstallStage.DOWNLOADING -> DependencyInstallStage.DOWNLOADING
    ReaInstallStage.PREPARING -> DependencyInstallStage.PREPARING
    ReaInstallStage.INSTALLING_JAVA -> DependencyInstallStage.INSTALLING_JAVA
    ReaInstallStage.ACTIVATING -> DependencyInstallStage.ACTIVATING
    ReaInstallStage.VERIFYING -> DependencyInstallStage.VERIFYING
}

// 完成（COMPLETE）不作为进度上报：结果由返回值决定，避免界面在结果到达前先显示“完成”。
private fun AlpineInstallProgress.toDependency(): DependencyInstallProgress? =
    if (stage == AlpineInstallStage.COMPLETE) {
        null
    } else {
        DependencyInstallProgress(stage.toDependency(), downloadedBytes, totalBytes, extractedEntries = extractedEntries)
    }

private fun DebianInstallProgress.toDependency(): DependencyInstallProgress? =
    if (stage == DebianInstallStage.COMPLETE) {
        null
    } else {
        DependencyInstallProgress(stage.toDependency(), downloadedBytes, totalBytes, extractedEntries = extractedEntries)
    }

private fun PackageProfileInstallProgress.toDependency(): DependencyInstallProgress? =
    if (stage == PackageProfileInstallStage.COMPLETE) null else DependencyInstallProgress(stage.toDependency(), downloadedBytes, totalBytes)

private fun ApkAnalysisInstallProgress.toDependency(): DependencyInstallProgress? =
    if (stage == ApkAnalysisInstallStage.COMPLETE) {
        null
    } else {
        DependencyInstallProgress(stage.toDependency(), downloadedBytes, totalBytes, artifactName?.let(::apkArtifactLabel))
    }

/** 工具名是专有名词，不随语言变化。 */
private fun apkArtifactLabel(id: String): String = when (id) {
    "jadx" -> "JADX"
    "apktool" -> "Apktool"
    "apkeditor" -> "APKEditor"
    else -> id
}

@get:StringRes
internal val DependencyTarget.titleRes: Int
    get() = when (this) {
        DependencyTarget.BASE -> R.string.next_dependencies_target_base
        DependencyTarget.BASE_TOOLS -> R.string.next_dependencies_target_base_tools
        DependencyTarget.PYTHON -> R.string.linux_python_tools
        DependencyTarget.NODE -> R.string.linux_node_tools
        DependencyTarget.SSH -> R.string.linux_ssh_tools
        DependencyTarget.APK_ANALYSIS -> R.string.ui_apk_analysis_95ad17
        DependencyTarget.REA -> R.string.next_rea_title
        DependencyTarget.DEVELOPMENT -> R.string.next_dependencies_target_development
        DependencyTarget.GIT -> R.string.next_dependencies_target_git
        DependencyTarget.NATIVE_TOOLS -> R.string.next_dependencies_target_native
        DependencyTarget.ANDROID_BUILD -> R.string.next_dependencies_target_android_build
    }

/** 工具组的一句说明：列出会装上的命令，按发行版写真实的包。 */
@StringRes
internal fun DependencyTarget.packageSummaryRes(distribution: LinuxDistribution): Int? = when (this) {
    DependencyTarget.DEVELOPMENT -> R.string.next_dependencies_target_development_summary
    DependencyTarget.GIT -> R.string.next_dependencies_target_git_summary
    DependencyTarget.NATIVE_TOOLS -> R.string.next_dependencies_target_native_summary
    DependencyTarget.ANDROID_BUILD -> R.string.next_dependencies_target_android_build_summary
    else -> null
}

/** 目标在 [distribution] 上不可用的原因；可用的目标不会用到。 */
@StringRes
internal fun DependencyTarget.unavailableReasonRes(distribution: LinuxDistribution): Int = when {
    this == DependencyTarget.ANDROID_BUILD && distribution == LinuxDistribution.ALPINE ->
        R.string.next_dependencies_unavailable_android_build_alpine
    else -> R.string.next_dependencies_unavailable_generic
}

internal fun LinuxDistribution.label(context: Context): String = context.getString(
    when (this) {
        LinuxDistribution.ALPINE -> R.string.linux_distribution_alpine
        LinuxDistribution.DEBIAN -> R.string.linux_distribution_debian
    },
)

@StringRes
internal fun DependencyInstallStage.labelRes(): Int = when (this) {
    DependencyInstallStage.WAITING -> R.string.next_dependencies_stage_waiting
    DependencyInstallStage.CHECKING -> R.string.next_dependencies_stage_checking
    DependencyInstallStage.DOWNLOADING -> R.string.next_dependencies_stage_downloading
    DependencyInstallStage.EXTRACTING -> R.string.next_dependencies_stage_extracting
    DependencyInstallStage.INSTALLING_PACKAGES -> R.string.next_dependencies_stage_installing_packages
    DependencyInstallStage.PREPARING -> R.string.linux_apk_stage_preparing
    DependencyInstallStage.INSTALLING_JAVA -> R.string.next_dependencies_apk_stage_dependencies
    DependencyInstallStage.ACTIVATING -> R.string.next_dependencies_stage_activating
    DependencyInstallStage.VERIFYING -> R.string.next_dependencies_stage_verifying
}

/**
 * 失败原因：已知错误码给出对应说明，再接真实原因（状态码、退出码、空间数字）与命令输出的最后几行。
 * 只有什么事实都没有时才退回“某阶段失败”。
 */
internal fun dependencyFailureReason(
    context: Context,
    stage: DependencyInstallStage,
    code: String?,
    message: String?,
    cause: InstallFailure?,
    target: DependencyTarget? = null,
): String {
    val codeHeadline = code?.let { knownCode ->
        when (knownCode) {
            "APT_REPAIR_FAILED" -> R.string.linux_debian_repair_failed
            "INSTALL_TIMEOUT" -> R.string.linux_debian_install_timeout
            "PROOT_START_FAILED" -> R.string.next_dependencies_reason_proot_start
            "INSTALL_DIRECTORY_UNAVAILABLE" -> R.string.next_dependencies_reason_directory
            "STAGING_CLEANUP_FAILED" -> R.string.next_dependencies_reason_staging
            "ENVIRONMENT_ALREADY_EXISTS" -> R.string.next_dependencies_reason_exists
            "ENVIRONMENT_ACTIVATION_FAILED" -> R.string.next_dependencies_reason_activation
            "INSTALL_IO_FAILED" -> R.string.next_dependencies_reason_io
            "INVALID_ARCHIVE" -> R.string.next_dependencies_reason_archive
            else -> null
        }?.let { context.getString(it) }
    }
    // APK 分析的验证脚本用 81–96 区分是哪一个命令没通过（见 LinuxApkAnalysisInstaller）；
    // 只报退出码用户无从下手，这里把步骤与下一步一起写清，原始输出仍附在下面。
    val verifyStep = (cause as? InstallFailure.Exit)
        ?.takeIf { stage == DependencyInstallStage.VERIFYING }
        ?.let { if (target == DependencyTarget.REA) reaVerifyStepName(it.code) else apkVerifyStepName(it.code) }
    val causeLine = if (verifyStep != null && cause is InstallFailure.Exit) {
        context.getString(R.string.next_dependencies_reason_verify_step, verifyStep, cause.code)
    } else {
        cause?.let { describeInstallFailure(context, it) }
    }
    val tail = cause?.outputTailLines().orEmpty()
    val parts = listOfNotNull(
        codeHeadline,
        causeLine,
        message.takeIf { codeHeadline == null && causeLine == null },
    ) + tail
    return parts.filter { it.isNotBlank() }.distinct().joinToString("\n").ifBlank {
        context.getString(R.string.next_dependencies_reason_stage_failed, context.getString(stage.labelRes()))
    }
}

internal fun describeInstallFailure(context: Context, failure: InstallFailure): String = when (failure) {
    is InstallFailure.Http -> context.getString(R.string.next_dependencies_reason_http, failure.status, hostOf(failure.url))
    is InstallFailure.Network -> context.getString(R.string.next_dependencies_reason_network, hostOf(failure.url), failure.error)
    is InstallFailure.SizeMismatch -> context.getString(
        R.string.next_dependencies_reason_size,
        Formatter.formatShortFileSize(context, failure.receivedBytes),
        Formatter.formatShortFileSize(context, failure.expectedBytes),
    )
    is InstallFailure.ChecksumMismatch -> context.getString(R.string.next_dependencies_reason_checksum, hostOf(failure.url))
    is InstallFailure.AllSourcesFailed -> context.getString(
        R.string.next_dependencies_reason_all_sources,
        failure.attempts,
        describeInstallFailure(context, failure.last),
    )
    is InstallFailure.Exit -> context.getString(R.string.next_dependencies_reason_exit, failure.code)
    is InstallFailure.Timeout -> context.getString(R.string.next_dependencies_reason_timeout, failure.seconds.toInt())
    InstallFailure.StartFailed -> context.getString(R.string.next_dependencies_reason_start)
    is InstallFailure.NoSpace -> context.getString(
        R.string.linux_insufficient_space,
        Formatter.formatShortFileSize(context, failure.requiredBytes),
        Formatter.formatShortFileSize(context, failure.availableBytes),
    )
    is InstallFailure.Error -> failure.message
}

/** 与 LinuxReaInstaller 验证脚本退出码对应；82 是 REA 本体（含 Node 版本拦截），不是 JADX。 */
private fun reaVerifyStepName(code: Int): String? = when (code) {
    81 -> "Java (jdk.compiler)"
    82 -> "REA / Node.js version"
    83 -> "javac"
    84 -> "Node.js version (REA requires 22.x>=22.23.4, 24.x>=24.22.1, 26.12.1+)"
    else -> null
}

/** 与 LinuxApkAnalysisInstaller 验证脚本的自设退出码一一对应；工具名是专有名词，不随语言变化。 */
private fun apkVerifyStepName(code: Int): String? = when (code) {
    81 -> "Java"
    82 -> "JADX"
    83 -> "Apktool"
    84 -> "smali"
    85 -> "baksmali"
    86 -> "completion marker"
    87 -> "APKEditor"
    88 -> "cstool"
    89 -> "file_editor"
    90 -> "aapt / aapt2 / apksigner / zipalign / dexdump"
    91 -> "aapt2"
    92 -> "apksigner"
    93, 94, 95, 96 -> "zipalign"
    else -> null
}

private fun InstallFailure.outputTailLines(): List<String> = when (this) {
    is InstallFailure.Exit -> outputTail
    is InstallFailure.Timeout -> outputTail
    else -> emptyList()
}

private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url
