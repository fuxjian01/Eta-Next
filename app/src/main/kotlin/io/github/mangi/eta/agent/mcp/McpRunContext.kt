package io.github.mangi.eta.agent.mcp

import android.util.Base64
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import io.github.mangi.eta.data.repository.McpServerRepository
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

internal class McpRunTool(
    val modelName: String,
    val server: McpServerSetting,
    val definition: McpToolDefinition,
    val bearerToken: String?,
    val operation: McpRunOperation = McpRunOperation.DIRECT,
)

/**
 * 一次 run 使用冻结的 MCP 工具目录，设置变更从下一次 run 生效。
 *
 * 普通 MCP 工具全量保留（安全上限 [MAX_SNAPSHOT_TOOLS]）；与 REA 元工具合计在
 * [DIRECT_TOOL_LIMIT] 以内时直接展开，超出切 [McpCatalogTools] 目录模式只暴露两个元工具，
 * REA 的 rea_search_tools/rea_call_tool 仍并列暴露、互不冲突。
 */
internal class McpRunSnapshot(
    val tools: List<McpRunTool>,
    val truncated: Boolean = false,
) {
    private val byModelName = tools.associateBy(McpRunTool::modelName)

    /** 普通 MCP 工具（不含 REA 目录元工具）。 */
    val ordinaryTools: List<McpRunTool> = tools.filter { it.operation == McpRunOperation.DIRECT }

    val usesCatalogMode: Boolean get() = tools.size > DIRECT_TOOL_LIMIT

    fun serverSummaries(): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        ordinaryTools.forEach { tool ->
            counts[tool.server.name] = (counts[tool.server.name] ?: 0) + 1
        }
        return counts.entries.map { it.key to it.value }
    }

    fun resolve(modelName: String): McpRunTool? {
        byModelName[modelName]?.let { return it }
        // 兼容删除重加同名 MCP 服务器后，老会话继续按旧 UUID 工具名调用的场景：仅当唯一命中同名工具时回退。
        val legacyNorm = LEGACY_TOOL_NAME_REGEX.matchEntire(modelName)?.groupValues?.getOrNull(1)
            ?: return null
        val candidates = tools.filter { normalizeToolName(it.definition.name) == legacyNorm }
        return candidates.singleOrNull()
    }

    fun appendModelTools(destination: JSONArray) {
        if (usesCatalogMode) {
            McpCatalogTools.appendSchemas(this, destination)
            tools.filter { it.operation != McpRunOperation.DIRECT }
                .forEach { appendDirectTool(it, destination) }
            return
        }
        tools.forEach { appendDirectTool(it, destination) }
    }

    private fun appendDirectTool(tool: McpRunTool, destination: JSONArray) {
        val description = buildString {
            append("MCP 服务器「").append(tool.server.name).append("」提供的工具")
            tool.definition.description.trim().takeIf { it.isNotBlank() }?.let {
                append("。 ").append(it)
            }
        }
        destination.put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", tool.modelName)
                        .put("description", description)
                        .put("parameters", parseSchemaObject(tool.definition.inputSchemaJson)),
                ),
        )
    }

    companion object {
        val EMPTY = McpRunSnapshot(emptyList())

        suspend fun load(): McpRunSnapshot {
            val available = mutableListOf<Pair<McpServerSetting, String?>>()
            val now = System.currentTimeMillis()
            McpServerRepository.enabledServers().forEach { configured ->
                // OAuth 服务器在此静默刷新过期令牌；刷新失败且无缓存工具时跳过该服务器，不拖垮整次 run
                val bearerToken = runCatching {
                    McpOAuthManager.resolveAccessToken(configured)
                }.getOrElse { failure ->
                    if (failure is McpOAuthException) {
                        AndroidAgentLogger.warn(
                            "MCP OAuth token unavailable for run: serverId=${configured.id} code=${failure.code}",
                        )
                        if (configured.activeTools.isEmpty()) return@forEach
                        null
                    } else {
                        throw failure
                    }
                }
                val needsRefresh = needsDiscovery(configured, now)
                val server = if (needsRefresh) {
                    runCatching {
                        McpServerManager.discover(
                            configured,
                            bearerToken,
                            onUnauthorizedRefresh = { rejected ->
                                McpOAuthManager.refreshOnUnauthorized(configured, rejected)
                            },
                        ).also {
                            McpServerRepository.update(it)
                        }
                    }.getOrElse { throwable ->
                        AndroidAgentLogger.warn(
                            "MCP refresh failed for server=${configured.id}: type=${throwable.safeLogType()}",
                        )
                        if (configured.activeTools.isNotEmpty()) configured else return@forEach
                    }
                } else {
                    configured
                }
                available += server to bearerToken
            }
            val snapshot = project(available)
            if (snapshot.usesCatalogMode) {
                AndroidAgentLogger.info(
                    "MCP run tools catalog mode: enabled=${snapshot.ordinaryTools.size} " +
                        "servers=${snapshot.serverSummaries().size} direct_limit=$DIRECT_TOOL_LIMIT",
                )
            }
            if (snapshot.truncated) {
                AndroidAgentLogger.warn(
                    "MCP run tools snapshot truncated at safety limit=$MAX_SNAPSHOT_TOOLS",
                )
            }
            return snapshot
        }

        internal fun needsDiscovery(server: McpServerSetting, now: Long): Boolean =
            !BuiltinReaMcp.isVirtual(server) && (server.lastProtocolVersion == null ||
                server.lastProtocolVersion == McpProtocolMode.LATEST &&
                (server.toolsExpireAt == null || server.toolsExpireAt <= now))

        internal fun project(servers: List<Pair<McpServerSetting, String?>>): McpRunSnapshot {
            val builtin = servers.firstOrNull { it.first.id == BuiltinReaMcp.SERVER_ID }
                ?.let { (server, token) -> ReaMcpCatalog.project(server, token) }.orEmpty()
            // 普通工具全量进快照（目录模式下经 mcp_search_tools/mcp_call_tool 可达），
            // 只在安全上限处截断并标记，load() 负责打日志。
            val projected = mutableListOf<McpRunTool>()
            var truncated = false
            servers.filterNot { it.first.id == BuiltinReaMcp.SERVER_ID }.forEach { (server, bearerToken) ->
                server.activeTools.forEach { tool ->
                    if (projected.size >= MAX_SNAPSHOT_TOOLS) {
                        truncated = true
                        return@forEach
                    }
                    projected += McpRunTool(
                        modelName = modelToolName(server.id, tool.name),
                        server = server,
                        definition = tool,
                        bearerToken = bearerToken,
                    )
                }
            }
            return McpRunSnapshot(projected + builtin, truncated = truncated)
        }

        internal fun parseSchemaObject(rawSchema: String): JSONObject =
            runCatching { JSONObject(rawSchema) }.getOrElse { JSONObject().put("type", "object") }

        private fun normalizeToolName(toolName: String): String = toolName
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .trim('_')
            .take(30)
            .ifBlank { "tool" }

        private fun modelToolName(serverId: String, toolName: String): String {
            val serverPart = serverId.filter(Char::isLetterOrDigit).take(8).ifBlank { "server" }
            val normalized = toolName
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .trim('_')
                .take(30)
                .ifBlank { "tool" }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$serverId\u0000$toolName".toByteArray())
                .take(4)
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            return "mcp_${serverPart}_${normalized}_$digest"
        }

        private val LEGACY_TOOL_NAME_REGEX = Regex("^mcp_[A-Za-z0-9]{1,8}_(.+)_[0-9a-f]{8}$")

        const val DIRECT_TOOL_LIMIT = 64
        const val MAX_SNAPSHOT_TOOLS = 4_096
    }
}

internal class McpToolExecutor(
    private val snapshot: McpRunSnapshot,
    private val prepareBuiltinRea: suspend (McpServerSetting) -> McpServerSetting = McpServerRepository::prepareBuiltinRea,
    private val clientFactory: (McpServerSetting, String?) -> McpClient = { server, token ->
        openMcpClient(server, token) { rejected ->
            McpOAuthManager.refreshOnUnauthorized(server, rejected)
        }
    },
) : AgentModelClient.ToolExecutor, AutoCloseable {
    private val lifecycleLock = Any()
    private val clients = mutableMapOf<String, McpClient>()
    private val preparedBuiltins = mutableMapOf<String, McpServerSetting>()
    private val preparationJob = SupervisorJob()
    private var closed = false

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        var tool: McpRunTool
        var arguments: JSONObject
        if (snapshot.usesCatalogMode && McpCatalogTools.isMetaTool(toolCall.name)) {
            val args = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }
                .getOrElse { return failure("INVALID_ARGUMENT", "MCP 目录参数不是 JSON object") }
            if (toolCall.name == McpCatalogTools.SEARCH_TOOL) {
                synchronized(lifecycleLock) {
                    if (closed) return failure("MCP_EXECUTOR_CLOSED", "MCP 工具执行器已关闭")
                }
                return AgentModelClient.ToolResult(
                    content = McpCatalogTools.search(snapshot, args).toString(),
                    sensitive = true,
                )
            }
            val targetName = args.optString("tool").trim()
            if (targetName.isEmpty()) {
                return failure(
                    "INVALID_ARGUMENT",
                    "缺少必填参数 tool，请先通过 ${McpCatalogTools.SEARCH_TOOL} 查询",
                )
            }
            val serverFilter = args.optString("server").trim().takeIf(String::isNotEmpty)
            arguments = when (val raw = args.opt("arguments")) {
                null, JSONObject.NULL -> JSONObject()
                is JSONObject -> raw
                else -> return failure("INVALID_ARGUMENT", "参数 arguments 必须是 JSON object")
            }
            tool = when (val resolution = McpCatalogTools.resolveTarget(snapshot, targetName, serverFilter)) {
                is McpCatalogTools.Resolution.Matched -> resolution.tool
                is McpCatalogTools.Resolution.Ambiguous -> return AgentModelClient.ToolResult(
                    content = McpCatalogTools.ambiguousPayload(resolution.candidates).toString(),
                    sensitive = true,
                )
                McpCatalogTools.Resolution.NotFound -> return failure(
                    code = "UNKNOWN_MCP_TOOL",
                    message = "未找到已启用的 MCP 工具，请先调用 ${McpCatalogTools.SEARCH_TOOL} 确认名称",
                )
            }
        } else {
            tool = snapshot.resolve(toolCall.name) ?: return failure(
                code = "UNKNOWN_MCP_TOOL",
                message = "MCP 工具未在本次运行中启用",
            )
            arguments = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }
                .getOrElse { return failure("INVALID_ARGUMENT", "MCP 工具参数不是 JSON object") }
        }
        synchronized(lifecycleLock) {
            if (closed) return failure("MCP_EXECUTOR_CLOSED", "MCP 工具执行器已关闭")
        }
        when (tool.operation) {
            McpRunOperation.CATALOG_SEARCH -> return runCatching {
                AgentModelClient.ToolResult(content = ReaMcpCatalog.search(tool.server, arguments).toString(), sensitive = true)
            }.getOrElse { failure("INVALID_ARGUMENT", it.message.orEmpty()) }
            McpRunOperation.CATALOG_CALL -> {
                val resolved = runCatching { ReaMcpCatalog.resolveCall(tool, arguments) }
                    .getOrElse { return failure("MCP_TOOL_NOT_ENABLED", it.message.orEmpty()) }
                tool = resolved.first
                arguments = resolved.second
            }
            McpRunOperation.DIRECT -> Unit
        }
        return runCatching {
            if (BuiltinReaMcp.isVirtual(tool.server)) {
                val frozen = tool.server
                val prepared = synchronized(lifecycleLock) { preparedBuiltins[frozen.id] }
                    ?: runBlocking(preparationJob + Dispatchers.IO) { prepareBuiltinRea(frozen) }.also {
                        synchronized(lifecycleLock) { preparedBuiltins[frozen.id] = it }
                    }
                require(prepared.tools.any { it.name == tool.definition.name }) {
                    "REA tool is missing after preparation: ${tool.definition.name}"
                }
                tool = McpRunTool(
                    tool.modelName, BuiltinReaMcp.withPreparedLaunch(frozen, prepared),
                    tool.definition, tool.bearerToken, tool.operation,
                )
            }
            val client = synchronized(lifecycleLock) {
                if (closed) return failure("MCP_EXECUTOR_CLOSED", "MCP 工具执行器已关闭")
                clients[tool.server.id] ?: clientFactory(tool.server, tool.bearerToken)
                    .also { clients[tool.server.id] = it }
            }
            adaptResult(tool, client.callTool(tool.definition, arguments))
        }.getOrElse { error ->
            // 会话过期、进程退出等原因如实交给模型；调用不会被自动重发。
            if (synchronized(lifecycleLock) { closed }) {
                failure("MCP_EXECUTOR_CLOSED", "MCP 工具执行器已关闭")
            } else {
                failure("MCP_CALL_FAILED", McpFailureText.describe(error))
            }
        }
    }

    fun contains(toolName: String): Boolean =
        snapshot.resolve(toolName) != null ||
            (snapshot.usesCatalogMode && McpCatalogTools.isMetaTool(toolName))

    override fun close() {
        val closing = synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            preparedBuiltins.clear()
            clients.values.toList().also { clients.clear() }
        }
        preparationJob.cancel()
        closing.forEach { runCatching { it.close() } }
    }

    private fun adaptResult(tool: McpRunTool, result: JSONObject): AgentModelClient.ToolResult {
        val resultType = result.optString("resultType")
        if (resultType == "input_required") {
            return failure(
                code = "MCP_INPUT_REQUIRED_UNSUPPORTED",
                message = "当前版本暂不支持 MCP 工具在执行中请求补充输入",
            )
        }
        if (tool.server.lastProtocolVersion == McpProtocolMode.LATEST && resultType != "complete") {
            return failure(
                code = "MCP_RESULT_TYPE_UNSUPPORTED",
                message = "MCP 工具返回了不支持的结果类型",
            )
        }
        val content = result.optJSONArray("content") ?: JSONArray()
        val textItems = JSONArray()
        val images = mutableListOf<AgentModelClient.ModelImage>()
        var textBytes = 0
        var imageBytes = 0
        var truncated = false
        var omittedItems = 0
        for (index in 0 until content.length()) {
            val item = content.optJSONObject(index) ?: continue
            when (item.optString("type")) {
                "text" -> {
                    val text = item.optString("text")
                    val remaining = MAX_TEXT_BYTES - textBytes
                    if (remaining > 0) {
                        val bounded = text.takeUtf8Bytes(remaining)
                        textItems.put(bounded)
                        textBytes += bounded.toByteArray().size
                        if (bounded.length < text.length) truncated = true
                    } else if (text.isNotEmpty()) {
                        truncated = true
                    }
                }
                "image" -> {
                    val mimeType = item.optString("mimeType")
                    val data = item.optString("data")
                    if (!mimeType.startsWith("image/") || data.isBlank()) {
                        omittedItems += 1
                        continue
                    }
                    val bytes = runCatching { Base64.decode(data, Base64.DEFAULT).size }.getOrNull()
                    if (bytes == null || bytes <= 0 || imageBytes + bytes > MAX_IMAGE_BYTES) {
                        omittedItems += 1
                        continue
                    }
                    images += AgentModelClient.ModelImage(
                        reference = "data:$mimeType;base64,$data",
                        mimeType = mimeType,
                        bytes = bytes,
                        source = "mcp",
                    )
                    imageBytes += bytes
                }
                "resource" -> {
                    val resource = item.optJSONObject("resource")
                    val resourceText = resource?.optString("text").orEmpty()
                    val remaining = MAX_TEXT_BYTES - textBytes
                    if (resourceText.isNotBlank() && remaining > 0) {
                        val bounded = resourceText.takeUtf8Bytes(remaining)
                        textItems.put(bounded)
                        textBytes += bounded.toByteArray().size
                        if (bounded.length < resourceText.length) truncated = true
                    } else if (resource?.has("blob") == true || resourceText.isNotBlank()) {
                        omittedItems += 1
                    }
                }
                "resource_link" -> {
                    val uri = item.optString("uri")
                    if (uri.isNotBlank()) {
                        val label = item.optString("name").ifBlank { item.optString("title") }
                        val rendered = if (label.isBlank()) uri else "$label: $uri"
                        val remaining = MAX_TEXT_BYTES - textBytes
                        if (remaining > 0) {
                            val bounded = rendered.takeUtf8Bytes(remaining)
                            textItems.put(bounded)
                            textBytes += bounded.toByteArray().size
                            if (bounded.length < rendered.length) truncated = true
                        } else {
                            truncated = true
                        }
                    } else {
                        omittedItems += 1
                    }
                }
                "audio" -> omittedItems += 1
                else -> omittedItems += 1
            }
        }
        val payload = JSONObject()
            .put("ok", !result.optBoolean("isError", false))
            .put("server", tool.server.name)
            .put("tool", tool.definition.name)
            .put("content", textItems)
        result.opt("structuredContent")?.takeUnless { it == JSONObject.NULL }?.let { structured ->
            val encoded = structured.toString()
            if (encoded.toByteArray().size <= MAX_STRUCTURED_BYTES) {
                payload.put("structured_content", structured)
            } else {
                truncated = true
            }
        }
        if (truncated) payload.put("truncated", true)
        if (omittedItems > 0) payload.put("omitted_items", omittedItems)
        if (result.optBoolean("isError", false)) payload.put("code", "MCP_TOOL_ERROR")
        return AgentModelClient.ToolResult(
            content = payload.toString(),
            images = images,
            sensitive = true,
        )
    }

    private fun failure(code: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
            sensitive = true,
        )

    private companion object {
        const val MAX_TEXT_BYTES = 64 * 1024
        const val MAX_STRUCTURED_BYTES = 64 * 1024
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
    }
}

internal fun String.takeUtf8Bytes(maxBytes: Int): String {
    if (toByteArray().size <= maxBytes) return this
    var low = 0
    var high = length
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (substring(0, middle).toByteArray().size <= maxBytes) low = middle else high = middle - 1
    }
    return substring(0, low)
}

internal class RoutingToolExecutor(
    private val local: AgentModelClient.ToolExecutor,
    private val mcp: McpToolExecutor,
) : AgentModelClient.ToolExecutor, AutoCloseable {
    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult =
        if (mcp.contains(toolCall.name)) mcp.execute(toolCall) else local.execute(toolCall)

    override fun close() {
        runCatching { mcp.close() }
        (local as? AutoCloseable)?.let { runCatching { it.close() } }
    }
}
