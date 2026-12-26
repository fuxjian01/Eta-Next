package io.github.mangi.eta.agent.model.format

import io.github.mangi.eta.agent.model.ToolCallDetail
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具详情脱敏：参数与结果在离开 Agent 循环前统一过一遍，
 * api key / token / password 等秘密值打码，超长文本限长并记录原始字符数。
 *
 * JSON 输入按结构递归处理：敏感键名下的值整体打码，其余字符串再做文本级扫描
 * （Bearer、赋值、请求头、URL 查询参数、常见令牌形状、PEM 私钥块）。
 * 非 JSON 或超大输入退化为文本级扫描。脱敏是尽力而为的展示防护，
 * 敏感工具整体不保留详情由调用方按 AgentSensitiveToolPolicy 决定。
 */
internal object ToolDetailRedactor {
    const val MASK = "***"

    /** 超过此长度的原始文本不再尝试 JSON 解析，只做文本扫描，避免大输入拖慢循环。 */
    private const val MAX_PROCESS_CHARS = 512_000

    fun argumentsDetail(argumentsJson: String): ToolCallDetail {
        val bounded = bounded(redactJsonOrText(argumentsJson), ToolCallDetail.MAX_ARGUMENTS_CHARS)
        return ToolCallDetail(
            argumentsText = bounded.text.takeIf { it.isNotBlank() },
            argumentsTruncated = bounded.truncated || argumentsJson.length > MAX_PROCESS_CHARS,
            argumentsOriginalChars = argumentsJson.length.takeIf { it > 0 },
        )
    }

    fun resultDetail(content: String, errorText: String?, durationMs: Long?): ToolCallDetail {
        val bounded = bounded(redactJsonOrText(content), ToolCallDetail.MAX_RESULT_CHARS)
        return ToolCallDetail(
            resultText = bounded.text.takeIf { it.isNotBlank() },
            resultTruncated = bounded.truncated || content.length > MAX_PROCESS_CHARS,
            resultOriginalChars = content.length.takeIf { it > 0 },
            errorText = errorText?.let { redactText(it) }
                ?.let { bounded(it, ToolCallDetail.MAX_ERROR_CHARS).text }
                ?.takeIf { it.isNotBlank() },
            durationMs = durationMs?.coerceAtLeast(0L),
        )
    }

    fun redactJsonOrText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return raw
        if (raw.length > MAX_PROCESS_CHARS) return redactText(raw.take(MAX_PROCESS_CHARS))
        val parsed: Any? = when {
            trimmed.startsWith("{") -> runCatching { JSONObject(trimmed) }.getOrNull()
            trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull()
            else -> null
        }
        return when (parsed) {
            is JSONObject -> redactObject(parsed).toString(2)
            is JSONArray -> redactArray(parsed).toString(2)
            else -> redactText(raw)
        }
    }

    fun redactText(raw: String): String {
        var text = raw
        text = PEM_BLOCK.replace(text) { MASK }
        text = AUTH_HEADER.replace(text) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        text = BEARER_TOKEN.replace(text) { "${it.groupValues[1]} $MASK" }
        text = JSON_SENSITIVE_PAIR.replace(text) { "${it.groupValues[1]}$MASK${it.groupValues[2]}" }
        text = SENSITIVE_ASSIGNMENT.replace(text) { "${it.groupValues[1]}=$MASK" }
        text = SENSITIVE_FLAG.replace(text) { "${it.groupValues[1]}$MASK" }
        text = URL_SENSITIVE_QUERY.replace(text) { "${it.groupValues[1]}$MASK" }
        text = KNOWN_TOKEN_SHAPE.replace(text) { MASK }
        return text
    }

    /** 键名是否指向秘密值；token 计数类键（max_tokens 等）不算。 */
    fun isSensitiveKey(key: String): Boolean {
        val normalized = key.lowercase().replace("-", "").replace("_", "").replace(" ", "")
        if (normalized in EXACT_SENSITIVE_KEYS) return true
        if (normalized.endsWith("tokens") || normalized.contains("tokencount") ||
            normalized.contains("tokenusage") || normalized.contains("tokenlimit")
        ) {
            return false
        }
        return SENSITIVE_KEY_PARTS.any { normalized.contains(it) } ||
            SENSITIVE_KEY_PARTS_CN.any { key.contains(it) }
    }

    /** 强敏感键：数值/布尔值也打码（如数字密码）；弱敏感键只打码字符串（如 token 计数）。 */
    private fun isStronglySensitiveKey(key: String): Boolean {
        val normalized = key.lowercase().replace("-", "").replace("_", "").replace(" ", "")
        return STRONG_KEY_PARTS.any { normalized.contains(it) } ||
            SENSITIVE_KEY_PARTS_CN.any { key.contains(it) }
    }

    private fun redactObject(source: JSONObject): JSONObject {
        val result = JSONObject()
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result.put(key, redactValue(key, source.opt(key)))
        }
        return result
    }

    private fun redactArray(source: JSONArray): JSONArray {
        val result = JSONArray()
        for (index in 0 until source.length()) {
            result.put(redactValue(null, source.opt(index)))
        }
        return result
    }

    private fun redactValue(key: String?, value: Any?): Any? = when {
        value == null || value === JSONObject.NULL -> value
        key != null && isSensitiveKey(key) &&
            (value is String || isStronglySensitiveKey(key)) -> MASK
        value is JSONObject -> redactObject(value)
        value is JSONArray -> redactArray(value)
        value is String -> redactStringValue(value)
        else -> value
    }

    private fun redactStringValue(value: String): String = when {
        value.startsWith("data:") && value.length > 256 ->
            "<data URI · ${value.length} chars>"
        value.length > 1_024 && BASE64_LIKE.matches(value.trim()) ->
            "<base64 · ${value.length} chars>"
        else -> redactText(value)
    }

    private data class Bounded(val text: String, val truncated: Boolean)

    private fun bounded(text: String, maxChars: Int): Bounded =
        if (text.length <= maxChars) {
            Bounded(text, truncated = false)
        } else {
            Bounded(text.take(maxChars), truncated = true)
        }

    private val EXACT_SENSITIVE_KEYS = setOf(
        "key", "auth", "bearer", "pwd", "pin", "otp", "secret", "token", "password",
    )

    private val SENSITIVE_KEY_PARTS = listOf(
        "apikey", "accesstoken", "authtoken", "refreshtoken", "idtoken", "token",
        "password", "passwd", "secret", "authorization", "cookie", "credential",
        "privatekey", "accesskey", "sessionid", "sessionkey", "verificationcode",
        "smscode", "otpcode",
    )

    private val STRONG_KEY_PARTS = listOf(
        "apikey", "password", "passwd", "secret", "privatekey", "accesskey",
        "verificationcode", "smscode", "otpcode",
    )

    private val SENSITIVE_KEY_PARTS_CN = listOf("密码", "密钥", "令牌", "验证码", "私钥")

    private val BASE64_LIKE = Regex("""[A-Za-z0-9+/=\s]+""")

    private val PEM_BLOCK = Regex(
        """-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----""",
    )

    private val AUTH_HEADER = Regex(
        """(?i)\b(Authorization|Proxy-Authorization|X-Api-Key|Cookie)(\s*:\s*)[^\r\n'"]+""",
    )

    private val BEARER_TOKEN = Regex(
        """(?i)\b(Bearer|Basic)\s+[A-Za-z0-9\-._~+/=]{8,}""",
    )

    /** 非 JSON 文本里形如 "api_key": "xxx" 的键值对（JSON 解析失败时的兜底）。 */
    private val JSON_SENSITIVE_PAIR = Regex(
        """(?i)("(?:[^"]*(?:api[_-]?key|access[_-]?token|auth[_-]?token|refresh[_-]?token|token|password|passwd|secret|authorization|cookie|credential|private[_-]?key|access[_-]?key|session[_-]?(?:id|key)|verification[_-]?code|sms[_-]?code|密码|密钥|令牌|验证码)[^"]*)"\s*:\s*")[^"]*(")""",
    )

    private val SENSITIVE_ASSIGNMENT = Regex(
        """(?i)\b([A-Z0-9_]*(?:API[_-]?KEY|ACCESS[_-]?TOKEN|AUTH[_-]?TOKEN|REFRESH[_-]?TOKEN|TOKEN|PASSWORD|PASSWD|SECRET|COOKIE|CREDENTIAL|PRIVATE[_-]?KEY|ACCESS[_-]?KEY|SESSION[_-]?(?:ID|KEY))[A-Z0-9_]*)\s*=\s*(?:"[^"]*"|'[^']*'|[^\s;&|]+)""",
    )

    private val SENSITIVE_FLAG = Regex(
        """(?i)(--?(?:password|passwd|token|api[-_]?key|secret|cookie)(?:\s*=\s*|\s+))(?:"[^"]*"|'[^']*'|[^\s;&|]+)""",
    )

    private val URL_SENSITIVE_QUERY = Regex(
        """(?i)([?&](?:api[_-]?key|access[_-]?token|auth[_-]?token|token|password|secret|signature|sig)=)[^&\s'"]+""",
    )

    private val KNOWN_TOKEN_SHAPE = Regex(
        """\b(?:sk-[A-Za-z0-9\-_]{16,}|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xox[baprs]-[A-Za-z0-9\-]{10,}|AKIA[A-Z0-9]{16}|AIza[A-Za-z0-9\-_]{20,}|eyJ[A-Za-z0-9\-_]+\.eyJ[A-Za-z0-9\-_]+\.[A-Za-z0-9\-_]+)\b""",
    )
}
