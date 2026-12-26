package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.agent.tool.requiredText
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.terminal.files.FileToolDispatcher
import io.github.mangi.eta.agent.terminal.files.FileToolException
import io.github.mangi.eta.agent.terminal.files.LocalFileToolBackend
import io.github.mangi.eta.agent.terminal.files.ShellFileToolBackend
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import io.github.mangi.eta.agent.virtualdisplay.TerminalAppLaunchGuard
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.config.Prefs

internal class RootShellTerminalController(
    private val logger: AgentLogger,
    linuxRootfsPath: String? = null,
    linuxRootfsPathProvider: ((TerminalEnvironment) -> String?)? = null,
    private val processSupervisor: ShellProcessSupervisor = ShellProcessSupervisor(),
    private val detachedSupervisor: DetachedTaskSupervisor? = null,
    private val backgroundJobs: BackgroundTerminalJobs? = null,
    private val linuxSharedMountsProvider: () -> List<SharedFolderMount> = { emptyList() },
    selectedLinuxEnvironmentProvider: () -> TerminalEnvironment = {
        TerminalEnvironment.ALPINE
    },
    private val rootAvailable: () -> Boolean = { TerminalRuntime.rootAvailable },
    executionContext: TerminalExecutionContext? = null,
    private val forceVirtualDisplayLaunch: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_FORCE_VIRTUAL_DISPLAY_LAUNCH)
    },
    /** 当前活跃虚拟屏 id（无/正在移交主屏为 null），供 input 命令自愈路由。 */
    private val activeVirtualDisplayId: () -> Int? = {
        VirtualDisplayController.snapshots.value
            .takeIf { it.active && !it.materializingToMain && it.displayId > 0 }
            ?.displayId
    },
    /** 当前模型上下文窗口（token），用于 read_file 自适应预算；未知为 null。 */
    private val contextWindow: Int? = null,
    /** 文件检查点快照根目录（filesDir/file_checkpoints）；null 时不快照。 */
    private val fileCheckpointRoot: File? = null,
    /** 本轮 runId，快照归组用（整批回滚）。 */
    private val fileCheckpointRunId: String = "",
) : AutoCloseable {
    /** 单次运行内的文件读缓存/索引，随控制器生命周期，不跨会话。 */
    private val fileReadCache = io.github.mangi.eta.agent.terminal.files.FileReadCache()
    private companion object {
        const val USER_STORAGE = "/storage/emulated/0"
        const val MAX_TIMEOUT_SECONDS = 180
        const val MAX_OUTPUT_CHARS = 16_000
        const val MAX_COMMAND_OUTPUT_BYTES = 256 * 1024
    }

    private val sessions = linkedMapOf<String, TerminalSession>()
    private val cleanupStarted = AtomicBoolean(false)
    val executionContext: TerminalExecutionContext = executionContext ?: run {
        val linuxEnvironment = selectedLinuxEnvironmentProvider()
        TerminalExecutionContext(
            linuxEnvironment = linuxEnvironment,
            linuxRootfsPath = if (linuxRootfsPathProvider != null) {
                linuxRootfsPathProvider(linuxEnvironment)
            } else {
                linuxRootfsPath
            },
        )
    }

    fun executeTool(name: String, args: JSONObject): String {
        // 死命令终端侧强制：exec/后台任务/守护任务提交的命令先过启动动词拦截，
        // 覆盖会话 exec 与延迟执行，避免 am start/monkey/input 主屏点击绕过 launch_app 路由。
        val command = when (name) {
            "terminal" -> args.optString("command")
            "terminal_job", "terminal_daemon" ->
                if (args.optString("action").equals("start", ignoreCase = true)) {
                    args.optString("command")
                } else {
                    ""
                }
            else -> ""
        }
        var effectiveArgs = args
        var routedDisplayId: Int? = null
        if (command.isNotBlank() && forceVirtualDisplayLaunch()) {
            TerminalAppLaunchGuard.inspect(command)?.let { blocked ->
                // 自愈：简单 input 变更命令在虚拟屏活跃时自动补 -d 路由到虚拟屏，
                // 不报错、更不放行主屏；打开应用类命令仍拦截改走 launch_app。
                val virtualId = activeVirtualDisplayId()
                val rewritten = virtualId?.let {
                    TerminalAppLaunchGuard.rewriteInputToVirtualDisplay(command, it)
                }
                if (rewritten == null) {
                    logger.warn("Agent terminal action=blocked_launch verb=${blocked.verb}")
                    return JSONObject()
                        .put("ok", false)
                        .put("tool", name)
                        .put("code", "VIRTUAL_DISPLAY_REQUIRED")
                        .put(
                            "message",
                            "「打开应用强制走虚拟屏」开启中：终端命令 ${blocked.verb} 会在物理主屏打开/操作应用，已拦截未执行。" +
                                "打开应用请改用 launch_app，打开链接/deep link 请改用 open_uri（均自动走虚拟屏）；" +
                                "虚拟屏内点击请用 GUI 工具，不要用终端 input/am/monkey 切主屏",
                        )
                        .put("blocked_verb", blocked.verb)
                        .put("forced_virtual_display", true)
                        .toString()
                }
                logger.info(
                    "Agent terminal action=self_heal_route verb=${blocked.verb} " +
                        "display=$virtualId",
                )
                effectiveArgs = JSONObject(args.toString()).put("command", rewritten)
                routedDisplayId = virtualId
            }
        }
        val result = when (name) {
            "terminal" -> terminal(effectiveArgs)
            "terminal_job" -> terminalJob(effectiveArgs)
            "terminal_daemon" -> terminalDaemon(effectiveArgs)
            else -> errorJson("UNKNOWN_TOOL", "未知终端工具：$name")
        }
        val routed = routedDisplayId ?: return result
        return runCatching {
            JSONObject(result)
                .put("self_healed", true)
                .put("routed_to_virtual_display", true)
                .put("display_id", routed)
                .toString()
        }.getOrDefault(result)
    }

    private fun terminal(args: JSONObject): String = when (args.optString("action", "exec").lowercase()) {
        "open" -> openSession(
            identity = args.optString("identity"),
            cwd = args.optString("cwd").ifBlank { null },
            environment = args.optString("environment", "android"),
        )
        "exec" -> execInTerminal(
            command = args.requiredText("command"),
            cwd = args.optString("cwd").ifBlank { null },
            timeoutMs = args.optInt("timeout_ms", 30_000),
            identity = args.optString("identity"),
            environment = args.optString("environment", "android"),
            mergeStderr = args.optBoolean("merge_stderr", false),
            sessionId = args.optString("session_id").ifBlank { null },
        )
        "close" -> closeTerminal(args.optString("session_id"))
        else -> errorJson("UNSUPPORTED_TERMINAL_ACTION", "terminal action 仅支持 exec/open/close")
    }

    private fun terminalJob(args: JSONObject): String {
        val jobs = backgroundJobs ?: return errorJson("BACKGROUND_UNAVAILABLE", "后台命令宿主不可用")
        return when (args.optString("action").lowercase()) {
            "start" -> {
                if (processSupervisor.isClosing) return errorJson("TERMINAL_CLOSED", "当前运行已结束，不能再启动任务")
                val launcher = detachedSupervisor ?: return errorJson("BACKGROUND_UNAVAILABLE", "后台进程宿主不可用")
                val environment = normalizeEnvironment(args.optString("environment", "android"))
                val identity = normalizeIdentity(args.optString("identity").ifBlank { defaultIdentity(environment) })
                environmentPreflight(identity, environment)?.let { return it }
                val cwd = normalizeCwd(args.optString("cwd").ifBlank { null }, environment, identity)
                val command = args.requiredText("command")
                if (command.isBlank()) return errorJson("INVALID_ARGUMENT", "command 不能为空")
                jobs.start(launcher, command, cwd, identity, environment,
                    args.optString("description", "后台命令"), args.optLong("timeout_ms", 600_000))
            }
            "list" -> jobs.list(args.optBoolean("active_only", true))
            "read" -> jobs.read(args.requiredText("job_id"), args.optInt("max_bytes", 16_000))
            "wait" -> jobs.waitFor(args.requiredText("job_id"), args.optLong("wait_ms", 30_000)) { processSupervisor.isClosing }
            "stop" -> jobs.stop(args.requiredText("job_id"))
            else -> errorJson("UNSUPPORTED_TERMINAL_ACTION", "terminal_job action 仅支持 start/list/read/wait/stop")
        }
    }

    private fun terminalDaemon(args: JSONObject): String = when (args.optString("action").lowercase()) {
        "start" -> daemonStart(
            command = args.requiredText("command"),
            cwd = args.optString("cwd").ifBlank { null },
            identity = args.optString("identity"),
            environment = args.optString("environment", "android"),
        )
        "list" -> daemonList()
        "logs" -> daemonLogs(args.optString("task_id"))
        "stop" -> daemonStop(args.optString("task_id"))
        else -> errorJson("UNSUPPORTED_TERMINAL_ACTION", "terminal_daemon action 仅支持 start/list/logs/stop")
    }

    private fun openSession(identity: String, cwd: String?, environment: String): String {
        val normalizedEnvironment = normalizeEnvironment(environment)
        val normalizedIdentity = normalizeIdentity(identity.ifBlank { defaultIdentity(normalizedEnvironment) })
        val sessionRootfs = rootfsPathFor(normalizedEnvironment)
        environmentPreflight(normalizedIdentity, normalizedEnvironment, sessionRootfs)?.let { return it }
        val safeCwd = normalizeCwd(cwd, normalizedEnvironment, normalizedIdentity)
        val id = "term_" + UUID.randomUUID().toString().take(8)
        val process = startSessionProcess(normalizedIdentity, normalizedEnvironment, sessionRootfs)
            ?: return errorJson(
                "PROCESS_START_FAILED",
                "无法启动 ${normalizedEnvironment.wireName}/$normalizedIdentity terminal session",
            )
        val stdout = ByteArrayOutputCollector()
        val stderr = ByteArrayOutputCollector()
        val session = TerminalSession(
            id = id,
            identity = normalizedIdentity,
            environment = normalizedEnvironment,
            rootfsPath = sessionRootfs,
            cwd = safeCwd,
            createdAt = System.currentTimeMillis(),
            process = process,
            stdout = stdout,
            stderr = stderr
        )
        session.stdoutThread = thread(name = "agent-terminal-session-stdout-$id", isDaemon = true) {
            process.inputStream.use { input -> stdout.readFrom(input) }
        }
        session.stderrThread = thread(name = "agent-terminal-session-stderr-$id", isDaemon = true) {
            process.errorStream.use { input -> stderr.readFrom(input) }
        }
        session.waiterThread = thread(name = "agent-terminal-session-waiter-$id", isDaemon = true) {
            runCatching { process.waitFor() }
            processSupervisor.retireExitedProcess(process)
        }
        if (!processSupervisor.transferActiveProcess(process) {
                synchronized(sessions) { sessions[id] = session }
            }
        ) {
            processSupervisor.terminateProcessTree(process)
            return errorJson("TERMINAL_CLOSED", "terminal controller 已关闭")
        }

        val mkdirDefault = if (shouldAutoCreateDir(safeCwd, normalizedEnvironment, normalizedIdentity)) "mkdir -p ${shellQuote(safeCwd)} && " else ""
        val probeMarker = TerminalExecutionProbe.marker()
        val setup = "${mkdirDefault}cd ${shellQuote(safeCwd)} && export TERM=dumb NO_COLOR=1 && {\n${TerminalExecutionProbe.script(probeMarker)}\n}"
        val setupResult = runSessionCommand(session, setup, timeoutMs = 5_000)
        if (setupResult.exitCode != 0 || setupResult.timedOut) {
            closeSession(id)
            return errorJson("SESSION_OPEN_FAILED", setupResult.stderr.ifBlank { "exit=${setupResult.exitCode}" })
        }
        session.cwd = setupResult.cwd ?: safeCwd
        session.runtime = TerminalExecutionProbe.extract(setupResult.stdout, probeMarker, normalizedIdentity, normalizedEnvironment).runtime
        session.stdout.clear()
        session.stderr.clear()
        return JSONObject()
            .put("ok", true)
            .put("tool", "terminal")
            .put("action", "open")
            .put("session_id", id)
            .put("identity", normalizedIdentity)
            .put("environment", normalizedEnvironment.wireName)
            .put("cwd", session.cwd)
            .put("runtime", session.runtime ?: JSONObject.NULL)
            .put("status", "open")
            .toString()
    }

    private fun execInTerminal(
        command: String,
        cwd: String?,
        timeoutMs: Int,
        identity: String,
        environment: String,
        mergeStderr: Boolean,
        sessionId: String?,
    ): String {
        val session = sessionId?.takeIf { it.isNotBlank() }?.let { id ->
            synchronized(sessions) { sessions[id] }
                ?: return errorJson("SESSION_NOT_FOUND", "未找到 terminal session：$id")
        }
        val effectiveEnvironment = session?.environment ?: normalizeEnvironment(environment)
        val effectiveIdentity = session?.identity ?: normalizeIdentity(identity.ifBlank { defaultIdentity(effectiveEnvironment) })
        environmentPreflight(effectiveIdentity, effectiveEnvironment, session?.rootfsPath ?: rootfsPathFor(effectiveEnvironment))?.let { return it }
        if (session != null) {
            return execInSession(
                session = session,
                command = command,
                timeoutMs = timeoutMs,
                mergeStderr = mergeStderr
            )
        }
        return runCommand(
            command = command,
            cwd = cwd,
            timeoutSeconds = ((timeoutMs.coerceIn(1, MAX_TIMEOUT_SECONDS * 1000) + 999) / 1000)
                .coerceIn(1, MAX_TIMEOUT_SECONDS),
            identity = effectiveIdentity,
            environment = effectiveEnvironment,
            mergeStderr = mergeStderr,
        )
    }

    private fun daemonStart(
        command: String,
        cwd: String?,
        identity: String,
        environment: String,
    ): String {
        val supervisor = detachedSupervisor
            ?: return errorJson("DAEMON_UNAVAILABLE", "守护任务宿主不可用")
        val trimmed = command.trim()
        if (trimmed.isBlank()) return errorJson("INVALID_ARGUMENT", "command 不能为空")
        val normalizedEnvironment = normalizeEnvironment(environment)
        val normalizedIdentity = normalizeIdentity(identity.ifBlank { defaultIdentity(normalizedEnvironment) })
        environmentPreflight(normalizedIdentity, normalizedEnvironment)?.let { return it }
        val safeCwd = normalizeCwd(cwd, normalizedEnvironment, normalizedIdentity)
        return when (val result = supervisor.start(trimmed, safeCwd, normalizedIdentity, normalizedEnvironment)) {
            is DaemonStartResult.Started -> JSONObject()
                .put("ok", true)
                .put("tool", "terminal_daemon")
                .put("action", "start")
                .put("task_id", result.task.id)
                .put("pid", result.task.pid)
                .put("identity", result.task.identity)
                .put("environment", result.task.environment.wireName)
                .put("cwd", result.task.cwd)
                .toString()
            is DaemonStartResult.Failed -> errorJson(result.code, result.message)
        }
    }

    private fun daemonList(): String {
        val supervisor = detachedSupervisor
            ?: return errorJson("DAEMON_UNAVAILABLE", "守护任务宿主不可用")
        val statuses = supervisor.list().filterNot { it.task.commandTask }
        val tasks = JSONArray()
        statuses.forEach { status ->
            tasks.put(
                JSONObject()
                    .put("task_id", status.task.id)
                    .put("pid", status.task.pid)
                    .put("running", status.running)
                    .put("command", status.task.command)
                    .put("cwd", status.task.cwd)
                    .put("identity", status.task.identity)
                    .put("environment", status.task.environment.wireName)
                    .put("started_at", status.task.startedAt)
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("tool", "terminal_daemon")
            .put("action", "list")
            .put("task_count", statuses.size)
            .put("running_count", statuses.count { it.running })
            .put("tasks", tasks)
            .toString()
    }

    private fun daemonLogs(taskId: String): String {
        val supervisor = detachedSupervisor
            ?: return errorJson("DAEMON_UNAVAILABLE", "守护任务宿主不可用")
        if (taskId.isBlank()) return errorJson("INVALID_ARGUMENT", "task_id 不能为空")
        val result = supervisor.readLogs(taskId)
        if (!result.ok) {
            return errorJson(result.code.ifBlank { "LOGS_UNAVAILABLE" }, result.message)
        }
        return JSONObject()
            .put("ok", true)
            .put("tool", "terminal_daemon")
            .put("action", "logs")
            .put("task_id", taskId)
            .put("log", result.text.truncateForJson())
            .put("log_truncated", result.truncated || result.text.length > MAX_OUTPUT_CHARS)
            .toString()
    }

    private fun daemonStop(taskId: String): String {
        val supervisor = detachedSupervisor
            ?: return errorJson("DAEMON_UNAVAILABLE", "守护任务宿主不可用")
        if (taskId.isBlank()) return errorJson("INVALID_ARGUMENT", "task_id 不能为空")
        val task = supervisor.findTask(taskId) ?: return errorJson("TASK_NOT_FOUND", "未找到守护任务：$taskId")
        if (task.identity == "root" && !rootAvailable()) return errorJson("ROOT_REQUIRED", "Root 授权不可用")
        if (!supervisor.stop(taskId)) {
            return errorJson("DAEMON_STOP_FAILED", "守护任务停止失败，请重试")
        }
        return JSONObject()
            .put("ok", true)
            .put("tool", "terminal_daemon")
            .put("action", "stop")
            .put("task_id", taskId)
            .toString()
    }

    private fun closeTerminal(sessionId: String): String {
        if (sessionId.isBlank()) return errorJson("INVALID_ARGUMENT", "关闭会话需要 session_id")
        if (!closeSession(sessionId)) return errorJson("SESSION_NOT_FOUND", "未找到 terminal session：$sessionId")
        return JSONObject()
            .put("ok", true)
            .put("tool", "terminal")
            .put("action", "close")
            .put("session_id", sessionId)
            .put("closed_session", true)
            .toString()
    }

    override fun close() {
        closeAll()
    }

    /** 取消热路径只封闭新进程接纳；进程树终止和 reader/waiter 回收在后台完成。 */
    fun interruptAll() {
        beginClosing()
        if (cleanupStarted.compareAndSet(false, true)) {
            thread(name = "agent-terminal-cleanup", isDaemon = true) {
                closeAllInternal()
            }
        }
    }

    fun closeAll() {
        beginClosing()
        cleanupStarted.set(true)
        closeAllInternal()
    }

    private fun beginClosing() {
        processSupervisor.beginClosing()
        synchronized(sessions) {
            sessions.values.forEach { session -> session.closed = true }
        }
    }

    private fun closeAllInternal() {
        val sessionIds = synchronized(sessions) { sessions.keys.toList() }
        sessionIds.forEach(::closeSession)

        val remainingProcesses = processSupervisor.takeRemainingProcesses()
        remainingProcesses.forEach { process ->
            processSupervisor.terminateAndReap(process)
            processSupervisor.unregisterProcess(process)
        }
    }

    private fun closeSession(id: String): Boolean {
        val session = synchronized(sessions) { sessions.remove(id) } ?: return false
        session.closed = true
        runCatching { session.process.outputStream.close() }
        processSupervisor.terminateAndReap(session.process)
        runCatching { session.stdoutThread.join(500) }
        runCatching { session.stderrThread.join(500) }
        runCatching { session.waiterThread.join(500) }
        processSupervisor.unregisterProcess(session.process)
        return true
    }

    private fun execInSession(
        session: TerminalSession,
        command: String,
        timeoutMs: Int,
        mergeStderr: Boolean
    ): String {
        val trimmed = command.trim()
        if (trimmed.isBlank()) return errorJson("INVALID_ARGUMENT", "command 不能为空")
        val timeout = timeoutMs.coerceIn(1_000, MAX_TIMEOUT_SECONDS * 1000)
        val result = runSessionCommand(session, trimmed, timeout)
        val outcome = when {
            result.timedOut -> "timed_out"
            result.exitCode == 0 -> "succeeded"
            else -> "failed"
        }
        val logMessage =
            "Agent terminal action=exec outcome=$outcome session=true " +
                "identity=${session.identity} environment=${session.environment.wireName} " +
                "timeoutMs=$timeout commandChars=${trimmed.length} " +
                "exitCode=${result.exitCode}"
        if (result.exitCode == 0) {
            logger.info(logMessage)
        } else {
            logger.warn(logMessage)
        }
        if (result.cwd != null) session.cwd = result.cwd
        if (result.timedOut) {
            closeSession(session.id)
        }
        val rawStdout = if (mergeStderr && result.stderr.isNotBlank()) {
            result.stdout + "\n[stderr]\n" + result.stderr
        } else {
            result.stdout
        }
        val stdout = rawStdout.truncateForJson()
        val stderr = if (mergeStderr) "" else result.stderr.truncateForJson()
        return JSONObject()
            .put("ok", result.exitCode == 0)
            .put("tool", "terminal")
            .put("action", "exec")
            .put("session_id", session.id)
            .put("identity", session.identity)
            .put("environment", session.environment.wireName)
            .put("cwd", session.cwd)
            .put("runtime", session.runtime ?: JSONObject.NULL)
            .put("status", when { result.timedOut -> "timed_out"; session.closed -> "cancelled"; result.exitCode == 0 -> "exited"; else -> "failed" })
            .put("exit_code", result.exitCode)
            .put("timed_out", result.timedOut)
            .put("stdout", stdout)
            .put("stderr", stderr)
            .put("stdout_truncated", rawStdout.length > MAX_OUTPUT_CHARS)
            .put("stderr_truncated", !mergeStderr && result.stderr.length > MAX_OUTPUT_CHARS)
            .put("output_truncated", rawStdout.length > MAX_OUTPUT_CHARS || (!mergeStderr && result.stderr.length > MAX_OUTPUT_CHARS))
            .put("session_closed", result.timedOut || session.closed)
            .toString()
    }

    private fun runSessionCommand(
        session: TerminalSession,
        command: String,
        timeoutMs: Int
    ): SessionCommandResult {
        synchronized(session.lock) {
            if (session.closed || !session.process.isAlive) {
                return SessionCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "terminal session 已关闭",
                    cwd = session.cwd,
                    timedOut = false
                )
            }
            val marker = SessionStatusProtocol.newMarker()
            val stdoutStart = session.stdout.text().length
            val stderrStart = session.stderr.text().length
            val commandBlock = buildString {
                append(command)
                append('\n')
                append(SessionStatusProtocol.statusCommand(marker))
                append('\n')
            }
            runCatching {
                session.process.outputStream.write(commandBlock.toByteArray(Charsets.UTF_8))
                session.process.outputStream.flush()
            }.getOrElse {
                session.closed = true
                return SessionCommandResult(
                    exitCode = -1,
                    stdout = session.stdout.text().drop(stdoutStart).trimEnd(),
                    stderr = it.message ?: it.javaClass.simpleName,
                    cwd = session.cwd,
                    timedOut = false
                )
            }

            val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_000, MAX_TIMEOUT_SECONDS * 1000)
            while (System.currentTimeMillis() < deadline) {
                val stdoutDelta = session.stdout.text().drop(stdoutStart)
                if (session.closed || !session.process.isAlive) {
                    return SessionCommandResult(
                        exitCode = -1,
                        stdout = stdoutDelta.trimEnd(),
                        stderr = session.stderr.text().drop(stderrStart).ifBlank { "terminal session 已关闭" }.trimEnd(),
                        cwd = session.cwd,
                        timedOut = false
                    )
                }
                val status = stdoutDelta.lineSequence()
                    .firstOrNull { SessionStatusProtocol.isStatusLine(it, marker) }
                    ?.let { SessionStatusProtocol.parseStatusLine(it, marker) }
                if (status != null) {
                    val exitCode = status.exitCode
                    val cwd = status.cwd ?: session.cwd
                    val cleanedStdout = stdoutDelta
                        .lineSequence()
                        .filterNot { SessionStatusProtocol.isStatusLine(it, marker) }
                        .joinToString("\n")
                        .trimEnd()
                    val stderrDelta = session.stderr.text().drop(stderrStart).trimEnd()
                    session.stdout.clear()
                    session.stderr.clear()
                    return SessionCommandResult(
                        exitCode = exitCode,
                        stdout = cleanedStdout,
                        stderr = stderrDelta,
                        cwd = cwd,
                        timedOut = false
                    )
                }
                Thread.sleep(50)
            }

            session.closed = true
            processSupervisor.terminateProcessTree(session.process)
            return SessionCommandResult(
                exitCode = -2,
                stdout = session.stdout.text().drop(stdoutStart).trimEnd(),
                stderr = session.stderr.text().drop(stderrStart).ifBlank { "命令执行超时" }.trimEnd(),
                cwd = session.cwd,
                timedOut = true
            )
        }
    }

    private fun runCommand(
        command: String,
        cwd: String?,
        timeoutSeconds: Int,
        identity: String,
        environment: TerminalEnvironment,
        mergeStderr: Boolean,
    ): String {
        val trimmed = command.trim()
        if (trimmed.isBlank()) return errorJson("INVALID_ARGUMENT", "command 不能为空")
        val normalizedIdentity = normalizeIdentity(identity)
        environmentPreflight(normalizedIdentity, environment)?.let { return it }
        val safeCwd = normalizeCwd(cwd, environment, normalizedIdentity)
        val timeout = timeoutSeconds.coerceIn(1, MAX_TIMEOUT_SECONDS)
        val setup = if (shouldAutoCreateDir(safeCwd, environment, normalizedIdentity)) "mkdir -p ${shellQuote(safeCwd)} && " else ""
        val probeMarker = TerminalExecutionProbe.marker()
        val fullCommand = "${setup}cd ${shellQuote(safeCwd)} && export TERM=dumb NO_COLOR=1 && {\n${TerminalExecutionProbe.script(probeMarker)}\n$trimmed\n}"
        val result = runText(
            identity = normalizedIdentity,
            command = fullCommand,
            timeoutSeconds = timeout.toLong(),
            environment = environment,
        )
        val outcome = when (result.exitCode) {
            0 -> "succeeded"
            -2 -> "timed_out"
            else -> "failed"
        }
        val logMessage =
            "Agent terminal action=exec outcome=$outcome identity=$normalizedIdentity " +
                "environment=${environment.wireName} " +
                "timeoutSeconds=$timeout commandChars=${trimmed.length} exitCode=${result.exitCode}"
        if (result.exitCode == 0) {
            logger.info(logMessage)
        } else {
            logger.warn(logMessage)
        }
        val observation = TerminalExecutionProbe.extract(result.output, probeMarker, normalizedIdentity, environment)
        val rawStdout = if (mergeStderr && result.stderr.isNotBlank()) {
            observation.text + "\n[stderr]\n" + result.stderr
        } else {
            observation.text
        }
        val stdout = rawStdout.truncateForJson()
        val stderr = if (mergeStderr) "" else result.stderr.truncateForJson()
        return JSONObject()
            .put("ok", result.exitCode == 0)
            .put("tool", "terminal")
            .put("action", "exec")
            .put("identity", normalizedIdentity)
            .put("environment", environment.wireName)
            .put("cwd", safeCwd)
            .put("runtime", observation.runtime ?: JSONObject.NULL)
            .put("status", when { processSupervisor.isClosing -> "cancelled"; result.exitCode == -2 -> "timed_out"; result.exitCode == 0 -> "exited"; else -> "failed" })
            .put("exit_code", result.exitCode)
            .put("timed_out", result.exitCode == -2)
            .put("stdout", stdout)
            .put("stderr", stderr)
            .put("stdout_truncated", result.outputTruncated || rawStdout.length > MAX_OUTPUT_CHARS || (mergeStderr && result.stderrTruncated))
            .put("stderr_truncated", !mergeStderr && (result.stderrTruncated || result.stderr.length > MAX_OUTPUT_CHARS))
            .put("output_truncated", result.outputTruncated || result.stderrTruncated || rawStdout.length > MAX_OUTPUT_CHARS || result.stderr.length > MAX_OUTPUT_CHARS)
            .toString()
    }

    fun fileTool(name: String, args: JSONObject): String =
        fileToolResult(name, args).content

    fun fileToolResult(name: String, args: JSONObject): AgentModelClient.ToolResult {
        // 先按路径所属命名空间解析实际环境：模型常在 Linux 终端解压到 /tmp 后
        // 忘记给 read_file 传 environment=linux，或把附件的 Android 宿主路径
        // 直接传给 environment=linux。混用时自动换算，而不是报“文件不存在”。
        var resolution: ToolPathResolution? = null
        var effectiveIdentity: String? = null
        return try {
            val environmentExplicit = args.optString("environment").isNotBlank()
            val requestedEnvironment = normalizeEnvironment(args.optString("environment", "android"))
            val identityExplicit = args.optString("identity").isNotBlank()
            val requestedIdentity = args.optString("identity").takeIf(String::isNotBlank)?.let(::normalizeIdentity)
            val mapping = mappingContext()
            val pathArg = args.optString("path")
            val cwdArg = args.optString("cwd")
            // path 为相对路径或省略时，环境由绝对 cwd 决定（如 cwd=/tmp/x 而 path=文件.md）。
            val resolved = if (!pathArg.startsWith('/') && cwdArg.startsWith('/')) {
                val cwdResolution = mapping.resolveToolPath(
                    requestedPath = cwdArg,
                    environmentExplicit = environmentExplicit,
                    requestedLinux = requestedEnvironment.isLinux,
                    identityExplicit = identityExplicit,
                    requestedIdentity = requestedIdentity,
                    linuxReady = mapping.linuxReady,
                )
                ToolPathResolution(
                    linux = cwdResolution.linux,
                    path = pathArg,
                    requestedPath = pathArg,
                    autoSelectedLinux = cwdResolution.autoSelectedLinux,
                    note = cwdResolution.note,
                )
            } else {
                mapping.resolveToolPath(
                    requestedPath = pathArg,
                    environmentExplicit = environmentExplicit,
                    requestedLinux = requestedEnvironment.isLinux,
                    identityExplicit = identityExplicit,
                    requestedIdentity = requestedIdentity,
                    linuxReady = mapping.linuxReady,
                )
            }
            resolution = resolved
            val environment = if (resolved.linux) executionContext.linuxEnvironment else TerminalEnvironment.ANDROID
            val rootfsPath = rootfsPathFor(environment)
            val identity = (requestedIdentity ?: defaultIdentity(environment)).also { effectiveIdentity = it }
            environmentPreflight(identity, environment, rootfsPath)?.let {
                return AgentModelClient.ToolResult(enrichFileToolResult(it, resolved, identity, mapping))
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            fun checkActive() {
                if (processSupervisor.isClosing) throw FileToolException("CANCELLED", "文件操作已取消")
                if (identity == "root" && !rootAvailable()) throw FileToolException("ROOT_REQUIRED", "Root 授权已不可用")
                if (System.nanoTime() >= deadline) throw FileToolException("FILE_TIMEOUT", "文件操作达到时间预算，请缩小范围")
            }
            val cwd = normalizeCwd(
                mapping.translateCwd(args.optString("cwd").takeIf(String::isNotEmpty), resolved.linux),
                environment,
                identity,
            )
            val backend = if (environment == TerminalEnvironment.ANDROID && identity == "user") {
                LocalFileToolBackend(
                    workspace = File(cwd),
                    home = File(executionContext.userWorkspacePath),
                    isCancelled = { checkActive(); false },
                )
            } else {
                val mounts = sharedMountsFor(environment)
                ShellFileToolBackend(
                    environment = if (environment.isLinux) "linux" else "android",
                    identity = identity,
                    cwd = cwd,
                    home = if (environment.isLinux) "/root" else USER_STORAGE,
                    ensureActive = ::checkActive,
                ) { command, input, outputLimit ->
                    checkActive()
                    runOneShotShell(
                        processSupervisor = processSupervisor,
                        identity = identity,
                        command = command,
                        timeoutSeconds = ((deadline - System.nanoTime()) / 1_000_000_000L + 1).coerceIn(1, 20),
                        stdin = input,
                        environment = environment,
                        linuxRootfsPath = rootfsPath,
                        linuxSharedMounts = mounts,
                        maxOutputBytes = outputLimit,
                    )
                }
            }
            val effectiveArgs = if (pathArg.startsWith('/') && resolved.path != resolved.requestedPath) {
                JSONObject(args.toString()).put("path", resolved.path)
            } else {
                args
            }
            val detailed = FileToolDispatcher.executeDetailed(
                backend,
                name,
                effectiveArgs,
                contextWindow,
                fileReadCache,
                // 文件检查点（1.3.2）：write_file/edit_file 改前自动快照，可一键回滚。
                checkpointHook = fileCheckpointRoot?.let { root ->
                    io.github.mangi.eta.agent.checkpoint.FileCheckpointHook.create(
                        root = root,
                        runId = fileCheckpointRunId,
                    )
                },
            )
            AgentModelClient.ToolResult(
                content = enrichFileToolResult(detailed.content, resolved, identity, mapping),
                command = detailed.activityPayload?.encodeForWire(),
            )
        } catch (failure: FileToolException) {
            val base = errorJson(failure.code, failure.message ?: "文件操作失败")
            val resolved = resolution
            AgentModelClient.ToolResult(
                if (resolved != null) {
                    enrichFileToolResult(base, resolved, effectiveIdentity ?: "unknown", mappingContext())
                } else {
                    base
                },
            )
        } catch (_: IllegalArgumentException) {
            AgentModelClient.ToolResult(errorJson("INVALID_ARGUMENT", "文件环境、路径或参数无效"))
        } catch (failure: org.json.JSONException) {
            AgentModelClient.ToolResult(errorJson("INVALID_ARGUMENT", failure.message ?: "文件参数缺失或类型错误"))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            AgentModelClient.ToolResult(errorJson("CANCELLED", "文件操作已取消"))
        } catch (_: java.io.IOException) {
            AgentModelClient.ToolResult(errorJson("FILE_IO_ERROR", "文件环境不可访问"))
        }
    }

    /** 路径换算用的上下文：共享文件夹以实时配置为准，执行上下文快照为空时回退到快照。 */
    private fun mappingContext(): TerminalExecutionContext {
        val liveMounts = runCatching { linuxSharedMountsProvider() }.getOrDefault(emptyList())
        return if (liveMounts.isNotEmpty()) executionContext.copy(sharedMounts = liveMounts) else executionContext
    }

    /**
     * 给文件工具结果补上路径解析信息。成功且发生自动选环境/换算时标注来源，
     * 让模型下次直接用对 environment；失败时给出原始路径、实际尝试的
     * environment/identity/路径与另一命名空间的等价路径，不再只有一句“不存在”。
     */
    private fun enrichFileToolResult(
        content: String,
        resolved: ToolPathResolution,
        identity: String,
        mapping: TerminalExecutionContext,
    ): String {
        val json = runCatching { JSONObject(content) }.getOrNull() ?: return content
        val environmentName = if (resolved.linux) "linux" else "android"
        if (json.optBoolean("ok", false)) {
            if (!resolved.autoSelectedLinux && !resolved.translated) return content
            json.put("requested_path", resolved.requestedPath)
            if (resolved.autoSelectedLinux) json.put("environment_auto_selected", environmentName)
            if (resolved.translated) json.put("path_translated_from", resolved.requestedPath)
            resolved.note?.let { json.put("path_note", it) }
            return json.toString()
        }
        json.put("requested_path", resolved.requestedPath)
        json.put("attempted_path", resolved.path)
        json.put("environment", environmentName)
        json.put("identity", identity)
        if (resolved.autoSelectedLinux) json.put("environment_auto_selected", environmentName)
        if (resolved.translated) json.put("path_translated_from", resolved.requestedPath)
        val equivalent = if (resolved.linux) {
            mapping.androidPathOf(resolved.path)?.also { json.put("android_equivalent_path", it) }
        } else {
            mapping.linuxPathOf(resolved.path)?.also { json.put("linux_equivalent_path", it) }
        }
        val code = json.optString("code")
        if (code in setOf("FILE_NOT_FOUND", "FILE_ACCESS_DENIED", "NOT_REGULAR_FILE", "NOT_DIRECTORY")) {
            val detail = buildString {
                append("实际尝试：environment=").append(environmentName)
                append(" identity=").append(identity)
                append(" path=").append(JSONObject.quote(resolved.path))
                if (resolved.requestedPath != resolved.path) {
                    append("（原始路径 ").append(JSONObject.quote(resolved.requestedPath)).append(" 已换算）")
                }
                append("；存在性/权限检查在该命名空间内未通过")
                if (equivalent != null && equivalent != resolved.path) {
                    append("；另一命名空间等价路径为 ").append(JSONObject.quote(equivalent))
                }
                resolved.note?.let { append("；").append(it) }
                if (code == "FILE_ACCESS_DENIED") {
                    append("；若文件由另一身份创建（如 Linux root 解压），请改用对应 environment/identity 访问，不要反复重试同一组合")
                }
            }
            val message = json.optString("message")
            json.put("message", if (message.isBlank()) detail else "$message。$detail")
        } else {
            resolved.note?.let { json.put("path_note", it) }
        }
        return json.toString()
    }

    private fun normalizeIdentity(identity: String): String {
        val normalized = identity.lowercase()
        require(normalized == "root" || normalized == "user") {
            "identity 仅支持 root/user"
        }
        return normalized
    }

    private fun normalizeEnvironment(environment: String): TerminalEnvironment =
        when (environment.ifBlank { TerminalEnvironment.ANDROID.wireName }.lowercase()) {
            TerminalEnvironment.ANDROID.wireName -> TerminalEnvironment.ANDROID
            SELECTED_LINUX_WIRE_NAME -> executionContext.linuxEnvironment
            else -> throw IllegalArgumentException("environment 仅支持 android/linux")
        }

    private fun environmentPreflight(
        identity: String,
        environment: TerminalEnvironment,
        rootfsPath: String? = rootfsPathFor(environment),
    ): String? = when {
        environment.isLinux && identity != "root" && LinuxEnvironmentPaths.backendOf(rootfsPath) != LinuxExecutionBackend.PROOT ->
            errorJson("LINUX_ENVIRONMENT_REQUIRES_ROOT", "Linux 工具环境仅支持 root identity")
        environment.isLinux && !LinuxEnvironmentPaths.rootfsReady(rootfsPath) ->
            errorJson(
                "LINUX_ENVIRONMENT_NOT_READY",
                "Linux 工具环境尚未安装，请先在设置中完成环境配置",
            )
        identity == "root" && !rootAvailable() -> errorJson("ROOT_REQUIRED", "Root 授权不可用")
        environment.isLinux && LinuxEnvironmentPaths.backendOf(rootfsPath) == LinuxExecutionBackend.PROOT && identity == "root" ->
            errorJson("INVALID_IDENTITY", "免 Root Linux 使用普通应用身份，请使用 identity=user")
        else -> null
    }

    private fun defaultIdentity(environment: TerminalEnvironment): String =
        executionContext.identityFor(environment, rootAvailable())

    private fun shouldAutoCreateDir(safeCwd: String, environment: TerminalEnvironment, identity: String): Boolean {
        if (environment.isLinux) {
            return safeCwd == executionContext.linuxWorkspacePath ||
                safeCwd.startsWith("${executionContext.linuxWorkspacePath}/")
        }
        val workspace = executionContext.androidWorkspaceFor(identity)
        return safeCwd == workspace || safeCwd.startsWith("$workspace/")
    }

    private fun normalizeCwd(cwd: String?, environment: TerminalEnvironment, identity: String): String {
        val defaultCwd = if (environment.isLinux) executionContext.effectiveLinuxCwd else executionContext.androidCwdFor(identity)
        // cwd 写错命名空间时换算到目标环境（如 linux 终端传附件的 Android 宿主目录、
        // android 终端传 /tmp/...）；无法换算时原样保留。命令字符串内的路径不改写。
        val translatedCwd = cwd?.takeIf { it.isNotBlank() }?.let {
            mappingContext().translateCwd(it, environment.isLinux)
        }
        val requested = translatedCwd.orEmpty().ifEmpty { defaultCwd }
        require('\u0000' !in requested && requested.length <= 4096) { "工作目录无效或过长" }
        val environmentPath = when {
            requested == "~" || requested.startsWith("~/") || requested.startsWith("/") -> requested
            else -> "$defaultCwd/$requested"
        }
        return if (environment.isLinux) {
            val value = when { environmentPath == "~" -> "/root"; environmentPath.startsWith("~/") -> "/root/${environmentPath.removePrefix("~/")}"; else -> environmentPath }
            value
        } else if (identity == "user") {
            val value = when { environmentPath == "~" -> defaultCwd; environmentPath.startsWith("~/") -> "$defaultCwd/${environmentPath.removePrefix("~/")}"; else -> environmentPath }
            File(value).canonicalPath
        } else normalizePath(environmentPath)
    }

    private fun normalizePath(path: String): String {
        val raw = path
        require(raw.isNotEmpty() && '\u0000' !in raw) { "path 无效" }
        val effective = when {
            raw == "~" -> USER_STORAGE
            raw.startsWith("~/") -> USER_STORAGE + "/" + raw.removePrefix("~/")
            raw.startsWith("/") -> raw
            else -> "${TerminalRuntime.ROOT_WORKSPACE_PATH}/$raw"
        }
        // Root 可见的链接未必对 App UID 可见，交给目标 Shell 按真实命名空间解析。
        return effective
    }

    private fun startSessionProcess(
        identity: String,
        environment: TerminalEnvironment,
        rootfsPath: String?,
    ): Process? =
        processSupervisor.startShellProcess(
            identity = identity,
            command = null,
            mergeStderr = false,
            environment = environment,
            linuxRootfsPath = rootfsPath,
            linuxSharedMounts = sharedMountsFor(environment),
        )

    /** 共享挂载只在 Linux 会话建立时解析；Android 环境不涉及。 */
    private fun sharedMountsFor(environment: TerminalEnvironment): List<SharedFolderMount> =
        if (environment.isLinux) linuxSharedMountsProvider() else emptyList()

    private fun rootfsPathFor(environment: TerminalEnvironment): String? =
        if (environment.isLinux) executionContext.linuxRootfsPath else null

    private fun runText(
        identity: String,
        command: String,
        timeoutSeconds: Long,
        environment: TerminalEnvironment,
    ): ShellTextResult {
        val result = runProcess(
            identity = identity,
            command = command,
            timeoutSeconds = timeoutSeconds,
            stdin = null,
            environment = environment,
            maxOutputBytes = MAX_COMMAND_OUTPUT_BYTES,
        )
        return ShellTextResult(
            exitCode = result.exitCode,
            output = result.output.decodeToString().trimEnd(),
            stderr = result.stderr.decodeToString().trimEnd(),
            outputTruncated = result.outputTruncated,
            stderrTruncated = result.stderrTruncated,
        )
    }

    private fun runProcess(
        identity: String,
        command: String,
        timeoutSeconds: Long,
        stdin: ByteArray?,
        environment: TerminalEnvironment,
        maxOutputBytes: Int = Int.MAX_VALUE,
    ): OneShotShellResult =
        runOneShotShell(
            processSupervisor = processSupervisor,
            identity = identity,
            command = command,
            timeoutSeconds = timeoutSeconds,
            stdin = stdin,
            environment = environment,
            linuxRootfsPath = rootfsPathFor(environment),
            linuxSharedMounts = sharedMountsFor(environment),
            maxOutputBytes = maxOutputBytes,
        )

    private fun String.truncateForJson(): String =
        if (length <= MAX_OUTPUT_CHARS) this else take(MAX_OUTPUT_CHARS) + "\n...[truncated]"

    private fun errorJson(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message.take(300))
            .toString()

    private data class ShellTextResult(
        val exitCode: Int,
        val output: String,
        val stderr: String,
        val outputTruncated: Boolean = false,
        val stderrTruncated: Boolean = false,
    )
    private data class SessionCommandResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val cwd: String?,
        val timedOut: Boolean
    )

    private class TerminalSession(
        val id: String,
        val identity: String,
        val environment: TerminalEnvironment,
        val rootfsPath: String?,
        var cwd: String,
        val createdAt: Long,
        val process: Process,
        val stdout: ByteArrayOutputCollector,
        val stderr: ByteArrayOutputCollector
    ) {
        val lock = Any()

        var runtime: JSONObject? = null

        @Volatile
        var closed: Boolean = false

        lateinit var stdoutThread: Thread
        lateinit var stderrThread: Thread
        lateinit var waiterThread: Thread
    }

}
