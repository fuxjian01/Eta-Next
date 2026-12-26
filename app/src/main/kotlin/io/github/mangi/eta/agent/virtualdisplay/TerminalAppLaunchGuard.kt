package io.github.mangi.eta.agent.virtualdisplay

/**
 * 终端打开应用拦截（死命令的终端侧强制）。
 *
 * 打开应用类命令选择“拦截并提示改用 launch_app/open_uri”而不是自动注入 `--display`：终端命令是任意
 * Shell（复合命令、引号、会话、后台任务），注入参数无法可靠改写，且虚拟屏可能尚未创建；
 * 拦截已知启动动词是 fail-closed 的可靠做法。例外：简单单条 input 变更命令在虚拟屏
 * 活跃时由 [rewriteInputToVirtualDisplay] 自动补 `-d <虚拟屏id>` 路由到虚拟屏自愈。
 * `am start --display <虚拟屏id>` 同样拦截，
 * 统一走 launch_app/open_uri，由工具层确保虚拟屏已创建并记录 activeDisplayId。
 *
 * 边界：任意 Root Shell 无法被静态检查完全封死（如先写脚本文件再执行、解释器内拼命令），
 * 本守卫覆盖直接命令、复合命令、命令替换与 su/sh -c 包装；其余靠系统提示词死命令约束。
 */
internal object TerminalAppLaunchGuard {

    data class Blocked(val verb: String)

    fun inspect(command: String): Blocked? {
        for (segment in splitSegments(command)) {
            inspectSegment(segment)?.let { return it }
        }
        return null
    }

    private fun inspectSegment(segment: String): Blocked? {
        var tokens = tokenize(segment)
        // 去掉环境赋值与常见无害前缀，定位真正的命令动词。
        while (tokens.isNotEmpty()) {
            val head = tokens.first()
            when {
                ENV_ASSIGNMENT.matches(head) -> tokens = tokens.drop(1)
                basename(head) in PREFIX_COMMANDS -> tokens = tokens.drop(1)
                else -> break
            }
        }
        if (tokens.isEmpty()) return null
        val verb = basename(tokens.first())
        val rest = tokens.drop(1)
        return when (verb) {
            "su", "sh", "bash", "ash", "zsh", "dash" -> {
                val inner = shellInnerCommand(rest) ?: return null
                inspect(inner)
            }
            "am" -> {
                val sub = firstSubcommand(rest)
                when {
                    sub == "start" || sub == "start-activity" -> Blocked("am $sub")
                    rest.any { it in DISPLAY_MOVE_TOKENS } -> Blocked("am move-to-display")
                    else -> null
                }
            }
            "cmd" -> when {
                rest.firstOrNull() == "activity" -> {
                    val sub = firstSubcommand(rest.drop(1))
                    if (sub != null && sub.startsWith("start")) Blocked("cmd activity $sub") else null
                }
                rest.firstOrNull() == "input" -> inspectInput(rest.drop(1))
                rest.firstOrNull() == "statusbar" &&
                    rest.getOrNull(1)?.startsWith("expand") == true ->
                    Blocked("cmd statusbar ${rest[1]}")
                else -> null
            }
            "monkey" -> Blocked("monkey")
            "input" -> inspectInput(rest)
            else -> null
        }
    }

    /**
     * 自愈改写：简单单条 input 变更命令（tap/swipe/keyevent 等）在虚拟屏活跃时
     * 自动补 `-d <虚拟屏id>` 路由到虚拟屏执行，而不是报错或放行主屏。
     * 仅接受无引号/无复合分隔符/参数为安全 token 的命令；text 等自由文本、
     * 复合命令、脚本包装一律不改写，仍按拦截处理。无虚拟屏时返回 null。
     */
    fun rewriteInputToVirtualDisplay(command: String, virtualDisplayId: Int): String? {
        if (virtualDisplayId <= 0) return null
        val trimmed = command.trim()
        if (trimmed.isEmpty() || trimmed.any { it in UNSAFE_REWRITE_CHARS }) return null
        var tokens = trimmed.split(WHITESPACE).filter { it.isNotEmpty() }
        val prefix = when {
            basename(tokens.first()) == "input" -> {
                tokens = tokens.drop(1)
                "input"
            }
            basename(tokens.first()) == "cmd" && tokens.getOrNull(1) == "input" -> {
                tokens = tokens.drop(2)
                "cmd input"
            }
            else -> return null
        }
        // 已指定 display：仅 -d 0（主屏）可改写为虚拟屏，其余不碰。
        if (tokens.firstOrNull() == "-d") {
            if (tokens.getOrNull(1) != "0") return null
            tokens = tokens.drop(2)
        }
        val subcommand = tokens.firstOrNull() ?: return null
        if (subcommand !in INPUT_MUTATIONS || subcommand == "text") return null
        val args = tokens.drop(1)
        if (args.any { !SAFE_TOKEN.matches(it) }) return null
        return buildString {
            append(prefix).append(" -d ").append(virtualDisplayId)
            append(' ').append(subcommand)
            args.forEach { append(' ').append(it) }
        }
    }

    /** input 未指定非零 display 时作用于物理主屏（点桌面图标/按键切屏），死命令下拦截。 */
    private fun inspectInput(args: List<String>): Blocked? {
        var displayId: Int? = null
        var subcommand: String? = null
        var index = 0
        while (index < args.size) {
            val token = args[index]
            when {
                token == "-d" -> {
                    displayId = args.getOrNull(index + 1)?.toIntOrNull()
                    index += 2
                }
                token.startsWith("-") -> index++
                else -> {
                    subcommand = token
                    break
                }
            }
        }
        if (subcommand == null || subcommand !in INPUT_MUTATIONS) return null
        return if (displayId != null && displayId > 0) null else Blocked("input $subcommand")
    }

    private fun shellInnerCommand(args: List<String>): String? {
        val flagIndex = args.indexOf("-c")
        if (flagIndex < 0) return null
        return args.getOrNull(flagIndex + 1)?.takeIf(String::isNotBlank)
    }

    private fun firstSubcommand(args: List<String>): String? {
        var index = 0
        while (index < args.size) {
            val token = args[index]
            when {
                token in OPTIONS_WITH_VALUE -> index += 2
                token.startsWith("-") -> index++
                else -> return token
            }
        }
        return null
    }

    private fun basename(token: String): String = token.substringAfterLast('/')

    /** 按引号外的 ; & | 换行与命令替换边界切分复合命令。 */
    private fun splitSegments(command: String): List<String> {
        val segments = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var index = 0
        while (index < command.length) {
            val char = command[index]
            when {
                quote != null -> {
                    current.append(char)
                    if (char == quote && (quote == '\'' || index == 0 || command[index - 1] != '\\')) {
                        quote = null
                    }
                    index++
                }
                char == '\'' || char == '"' -> {
                    quote = char
                    current.append(char)
                    index++
                }
                char in SEGMENT_SEPARATORS -> {
                    segments += current.toString()
                    current.clear()
                    index++
                }
                else -> {
                    current.append(char)
                    index++
                }
            }
        }
        segments += current.toString()
        return segments
    }

    /** 引号感知的分词：引号内文本保持为单个 token，避免误伤 echo/grep 的字符串参数。 */
    private fun tokenize(segment: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var hasToken = false
        var index = 0
        while (index < segment.length) {
            val char = segment[index]
            when {
                quote != null -> {
                    if (char == quote && (quote == '\'' || index == 0 || segment[index - 1] != '\\')) {
                        quote = null
                    } else {
                        current.append(char)
                    }
                    index++
                }
                char == '\'' || char == '"' -> {
                    quote = char
                    hasToken = true
                    index++
                }
                char == '\\' && index + 1 < segment.length -> {
                    current.append(segment[index + 1])
                    hasToken = true
                    index += 2
                }
                char.isWhitespace() -> {
                    if (hasToken || current.isNotEmpty()) {
                        tokens += current.toString()
                        current.clear()
                        hasToken = false
                    }
                    index++
                }
                else -> {
                    current.append(char)
                    hasToken = true
                    index++
                }
            }
        }
        if (hasToken || current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    private val ENV_ASSIGNMENT = Regex("[A-Za-z_][A-Za-z0-9_]*=.*")
    private val PREFIX_COMMANDS = setOf("env", "sudo", "nohup", "setsid", "busybox", "toybox", "command", "exec")
    private val OPTIONS_WITH_VALUE = setOf("--user", "-u")
    private val DISPLAY_MOVE_TOKENS = setOf("move-to-display", "move-stack", "move-task", "move-root-task")
    private val INPUT_MUTATIONS = setOf(
        "tap", "swipe", "draganddrop", "keyevent", "text", "roll", "motionevent", "press", "keycombination",
    )
    private const val SEGMENT_SEPARATORS = ";&|\n()`"
    private const val UNSAFE_REWRITE_CHARS = ";&|<>()`$\n\r\'\"\\{}[]*?~#"
    private val WHITESPACE = Regex("\\s+")
    private val SAFE_TOKEN = Regex("[A-Za-z0-9_.\\-+:=/]+")
}
