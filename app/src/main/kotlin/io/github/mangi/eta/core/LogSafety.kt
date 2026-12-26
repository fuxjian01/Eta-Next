package io.github.mangi.eta.core

private const val UNKNOWN_LOG_TOKEN = "unknown"

/** 返回不会携带异常消息或运行时数据的稳定异常类型。 */
internal fun Throwable.safeLogType(): String =
    javaClass.simpleName.takeIf { it.isNotBlank() } ?: Throwable::class.java.simpleName

/** 保留失败位置与原因类型，禁止异常消息、载荷或 suppressed 内容进入诊断日志。 */
internal fun Throwable.safeStackTrace(): String = buildString {
    var failure: Throwable? = this@safeStackTrace
    val visited = java.util.IdentityHashMap<Throwable, Boolean>()
    repeat(3) {
        val current = failure ?: return@buildString
        if (visited.put(current, true) != null) return@buildString
        if (isNotEmpty()) append("\nCaused by: ")
        append(current.safeLogType().take(128))
        val frames = current.stackTrace
        frames.take(16).forEach { frame ->
            append("\n at ")
            append(frame.className.take(256)).append('.').append(frame.methodName.take(128))
            append('(').append(frame.fileName?.take(128) ?: "unknown").append(':').append(frame.lineNumber).append(')')
        }
        if (frames.size > 16) append("\n ...")
        failure = current.cause
    }
}

/**
 * 将外部或模型生成的标识约束为低基数、单行的日志 token。
 */
internal fun String?.toSafeLogToken(maxLength: Int = 64): String {
    require(maxLength > 0) { "maxLength 必须大于 0" }
    val value = this ?: return UNKNOWN_LOG_TOKEN
    if (value.isEmpty() || value.length > maxLength) return UNKNOWN_LOG_TOKEN
    return value.takeIf { token ->
        token.all { character ->
            character in 'a'..'z' ||
                character in 'A'..'Z' ||
                character in '0'..'9' ||
                character == '.' ||
                character == '_' ||
                character == '-'
        }
    } ?: UNKNOWN_LOG_TOKEN
}

/**
 * 用户/模型可见的错误文案过滤：混淆构建下异常 message 可能是 li0、ph0 这类
 * 不透明代号，禁止直接外露。可读文案（含中文，或足够长的英文句子）原样保留，
 * 其余一律换成人话兜底。所有错误出口（工具回执、Runtime 失败、模型异常、
 * 工具行摘要）统一走这里，防同类代号从任一路径漏出（E-006）。
 */
internal fun readableErrorMessage(raw: String?, fallback: String): String {
    // 历史回执形如「失败 · ph0 · code=TOOL_ERROR」：整串含中文与空格，
    // 旧判据会放行并把代号段原样展示。先剔除纯混淆代号段（li0/ph0 类），
    // 剩余仍可读才保留；只剩「失败/code=」等骨架时换人话兜底。
    val segments = raw?.trim().orEmpty()
        .split('·')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !OPAQUE_CODE_SEGMENT.matches(it) }
    val meaningful = segments.filter {
        !it.startsWith("code=") && it !in setOf("失败", "错误", "异常")
    }
    val message = segments.joinToString(" · ")
    val readable = meaningful.isNotEmpty() && (
        message.any { it.code > 127 } ||
            (message.length >= 12 && message.contains(' '))
        )
    return if (readable) message.take(300) else fallback
}

private val OPAQUE_CODE_SEGMENT = Regex("^[a-z]{1,3}\\d{1,2}$")

/** 异常转可见文案：先过滤不透明代号，再兜底人话，绝不回退到混淆类名。 */
internal fun Throwable.readableMessage(fallback: String): String =
    readableErrorMessage(message, fallback)

/**
 * 异常转具体人话原因：可读 message 原样保留；不透明代号（li0/ph0）或空 message
 * 按异常类别给原因，绝不外露混淆类名。阶段归属（模型请求/工具执行/…）由调用方
 * 另行标注，禁止把所有失败一律说成「模型请求失败」。
 */
internal fun Throwable.humanFailureReason(): String {
    val readable = readableErrorMessage(message, "")
    // 空指针/类转换的英文 message 常带混淆字段名，只保留中文可读部分。
    val chinese = readable.takeIf { text -> text.any { it.code > 127 } }
    return when (this) {
        is InterruptedException -> "等待被打断（插话/接管/停止）"
        is java.net.SocketTimeoutException -> "等待超时"
        is java.net.UnknownHostException -> "网络无法解析服务商地址，请检查网络"
        is javax.net.ssl.SSLException -> "安全连接失败（证书或加密握手异常）"
        is java.io.InterruptedIOException -> "读写等待超时"
        is java.io.IOException -> chinese ?: "网络或存储读写失败"
        is SecurityException -> chinese ?: "没有所需权限"
        is IllegalArgumentException -> readable.ifBlank { "参数不合法" }
        is IllegalStateException -> readable.ifBlank { "当前状态不允许此操作" }
        is NullPointerException -> chinese ?: "内部数据缺失"
        is ClassCastException -> chinese ?: "内部数据类型不匹配"
        // LinkageError 是类/方法链接失败（如 NoSuchMethodError），不是任何
        // 组件版本判定；旧文案「组件版本不兼容」会误导用户以为设备不兼容。
        is LinkageError -> "组件加载异常"
        is StackOverflowError -> "数据嵌套过深或递归过深"
        is OutOfMemoryError -> "内存不足"
        else -> if (javaClass.name.endsWith("JSONException")) {
            chinese ?: "数据解析失败"
        } else {
            readable.ifBlank { "内部异常" }
        }
    }
}
